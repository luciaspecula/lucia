package com.openminis.app.imagerepro

import com.openminis.app.ProductionSources
import com.openminis.app.data.ContextSizeMeter
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * Image-pipeline repro, Android: history — what the live turn holds, what is
 * persisted, what a reload rebuilds — and the facts behind P-a1/2/3/8/9.
 *
 * ChatViewModel cannot be constructed in a JVM test (Room + Context), and its
 * send / persist / rebuild functions are private. So each fact is pinned two
 * ways: the real downstream function where one exists (ContextSizeMeter), and
 * the exact production lines as anchors. An anchor that no longer exists
 * fails the test, so these never silently describe code that has moved on;
 * they also pin the shapes ImageReproWire builds for the wire tests.
 */
class ImageReproHistoryFactsTest {

    private val vm by lazy { ProductionSources.read("ui/chat/ChatViewModel.kt") }

    private fun fn(signature: String): String {
        val start = vm.indexOf(signature)
        assertTrue("anchor missing: $signature", start >= 0)
        return vm.substring(start).substringBefore("\n    }\n")
    }

    private fun assertOrdered(src: String, vararg anchors: String) {
        var at = -1
        for (a in anchors) {
            val i = src.indexOf(a, at + 1)
            assertTrue("anchor missing or out of order: $a", i > at)
            at = i
        }
    }

    // ── P-a1: one image, two holders, counted twice ─────────────────────────

    /** (A) P-a1: the live and rebuilt user turns put the SAME array in imageParts and contentParts.ImageData. */
    @Test fun `P-a1 shape - send path and rebuild both hold each image twice`() {
        // [T-android-image-retests] addModelImage / liveUserTurn / toLLMMessage moved from
        // ChatViewModel into ChatAttachmentIngest / ChatHistoryRebuild (same file).
        val helper = fn("fun addModelImage(")
        assertOrdered(helper,
            "if (path != null) add(AgentContentPart.Text(\"[attached image: \$path]\"))",
            "add(AgentContentPart.ImageData(part.data, part.mimeType, linuxPath = path",
            "if (note != null) add(AgentContentPart.Text(note))")
        assertOrdered(vm,
            "agentHistory.add(ChatAttachmentIngest.liveUserTurn(",
            "modelBody, imageParts, prepared.imageUploadPaths, prepared.imageModelNotes,")
        val live = fn("fun liveUserTurn(")
        assertOrdered(live,
            "addModelImage(userContentParts, part, imageUploadPaths.getOrNull(idx), imageModelNotes.getOrNull(idx), visionPlaceholderFor)",
            "imageParts = imageParts,",
            "contentParts = userContentParts,")
        val rebuild = fn("fun toLLMMessage(")
        assertOrdered(rebuild,
            "imageParts.add(LLMMessage.ImagePart(bytes, sendMime, linuxPath = restoredPath",
            "contentParts.add(AgentContentPart.ImageData(bytes, sendMime, linuxPath = restoredPath")
    }

    /** (A) P-a1: ContextSizeMeter counts that image twice (real function, live-shaped message). */
    @Test fun `P-a1 estimateTokens counts a user image twice`() {
        val img = ImageReproFixtures.jpeg(64, 32)
        val live = ImageReproWire.liveUserTurn("look", img, "image/jpeg", "/var/minis/attachments/uploads/a.jpg")
        val once = live.copy(imageParts = emptyList())
        val perImage = ContextSizeMeter.imageTokens(img)
        val both = ContextSizeMeter.estimateTokens(live)
        val single = ContextSizeMeter.estimateTokens(once)
        println("[REPRO] P-a1 tokens | live-shaped=$both without-imageParts=$single imageTokens=$perImage (JVM: BitmapFactory stub → fallback ${perImage})")
        assertTrue(perImage > 0)
        assertEquals(single + perImage, both)
    }

    /** (B) P-a1: an image is counted once. */
    @Ignore("known gap P-a1: ContextPolicy.estimateTokens adds imageParts on top of contentParts.ImageData")
    @Test fun `desired - a user image is counted once`() {
        val img = ImageReproFixtures.jpeg(64, 32)
        val live = ImageReproWire.liveUserTurn("look", img, "image/jpeg", "/var/minis/attachments/uploads/a.jpg")
        assertEquals(ContextSizeMeter.estimateTokens(live.copy(imageParts = emptyList())), ContextSizeMeter.estimateTokens(live))
    }

    /** (A) the agent loop never passes a top-level imageParts, so the OpenAI Responses duplicate (wire test) does not occur there. */
    @Test fun `agent loop streamMessage call passes no top-level imageParts`() {
        val loop = vm.substring(vm.indexOf("suspend fun runAgentLoop"))
        val call = loop.substring(loop.indexOf("currentProvider.streamMessage(")).substringBefore("\n                        )\n")
        // [T-ctx-builder] the budget runs inside RequestContextBuilder.build; the loop
        // passes its audited/budgeted output (requestMessages), never raw imageParts.
        assertTrue(call.contains("requestMessages,"))
        assertFalse(call.contains("imageParts"))
        val build = vm.substringAfter("    fun build(input: Input, onOutbound").substringBefore("\n    }\n")
        assertTrue(build.contains("applyRequestBudget(outbound, input.resolveAttachmentsRoot)"))
    }

    // ── P-a2 / S7: tool images are not persisted ────────────────────────────

    /** (A) P-a2 / S7: live tool results carry the image; persistence writes text only; reload restores text only. */
    @Test fun `P-a2 tool images reach the live history but are neither persisted nor rebuilt`() {
        assertTrue("live: the tool's image goes into the ToolResult", vm.contains("imageData = result.imageData,"))
        // [T-android-image-retests] persistToolResultMessage now delegates to ToolResultWrap.persist,
        // which builds the JSON in ChatPartsJson.toolResultPartsJson.
        val json = fn("fun toolResultPartsJson(")
            .substringAfter("append(\"\"\"").substringBefore("\"\"\")")
        assertTrue(json.contains("\"type\":\"toolResult\""))
        for (key in listOf("image", "Image", "mediaRef", "linuxPath")) {
            assertFalse("persisted toolResult JSON has '$key'", json.contains(key))
        }
        val rebuild = fn("fun toLLMMessage(")
        val branch = rebuild.substringAfter("\"toolResult\" -> {").substringBefore("\"mediaRef\" -> {")
        assertTrue(branch.contains("AgentContentPart.ToolResult("))
        assertFalse("rebuilt ToolResult has no image", branch.contains("imageData"))
    }

    /** (B) P-a2: the tool image is written somewhere a reload can find it. */
    @Ignore("known gap #412 / P-a2: persistToolResultMessage stores output text only")
    @Test fun `desired - persisted tool result references its image`() {
        val json = fn("fun toolResultPartsJson(")
        assertTrue(json.contains("image"))
    }

    // ── P-a3: rebuild reads the whole original; a missing file is skipped ──

    /** (A) P-a3: exists-check → continue, full readBytes, THEN the (path,size,mtime)-cached downscale. */
    @Test fun `P-a3 rebuild reads the full original before the cache, and skips a missing file silently`() {
        val rebuild = fn("fun toLLMMessage(")
        assertOrdered(rebuild,
            "if (!mime.startsWith(\"image/\")) continue",
            "if (!file.exists()) continue",
            "val original = try { file.readBytes() } catch (_: Exception) { continue }",
            "val downscaled = ImageBudget.downscaleForModel(file, original)")
        val image = rebuild.substringAfter("if (!mime.startsWith(\"image/\")) continue").substringBefore("val downscaled =")
        assertFalse("no placeholder for a missing image", image.contains("Text("))
        // The cache needs the bytes already read: they are a parameter.
        val budget = ProductionSources.read("provider/ImageBudget.kt")
        assertTrue(budget.contains("fun downscaleForModel(file: java.io.File, bytes: ByteArray): Downscaled? {"))
        // Contrast: a missing PASTED file does get a placeholder (T-android-paste-missing-file).
        assertTrue(rebuild.contains("val resolved = body ?: PastedMedia.MISSING_PLACEHOLDER"))
    }

    /** (B) P-a3: a missing image becomes visible text, like a missing pasted file. */
    @Ignore("known gap P-a3: toLLMMessage `if (!file.exists()) continue` drops the image with no trace")
    @Test fun `desired - a missing image file leaves a placeholder`() {
        val rebuild = fn("fun toLLMMessage(")
        assertFalse(rebuild.contains("if (!file.exists()) continue"))
    }

    // ── N1: caption only on the live turn ───────────────────────────────────

    /** (A) N1: the "[attached image: <path>]" caption is built live, never persisted, never rebuilt. */
    @Test fun `N1 attached-image caption exists only on the live turn`() {
        val persisted = fn("\n    fun buildUserPartsJson(")
        assertFalse(persisted.contains("attached image"))
        assertTrue(persisted.contains("parts.addAll(mediaRefPartsJson)"))
        val rebuild = fn("fun toLLMMessage(")
        assertFalse(rebuild.contains("attached image"))
        assertTrue(fn("fun addModelImage(").contains("[attached image: \$path]"))
    }

    // ── S6: one producer for every send path ────────────────────────────────

    /**
     * (A) S6: Android has no separate queue serializer. The three send entries
     * — sendMessage (normal + edit-resend), drainQueuedPrompts (queue flush
     * mid-run) and injectQueuedPromptsAsNewTurn (queue flush as a new turn) —
     * each call prepareUserAttachments and then addModelImage, so a queued
     * image and a normally sent image are built by the same two functions.
     */
    @Test fun `S6 every send path builds images through the same two functions`() {
        // [T-android-image-retests] the send paths now call ChatAttachmentIngest.liveUserTurn
        // (sendMessage) or ChatAttachmentIngest.queuedTurn (both queue flush paths); both go
        // through addModelImage, and all three still prepare through prepareUserAttachments.
        val liveTurns = Regex(Regex.escape("ChatAttachmentIngest.liveUserTurn(")).findAll(vm).count()
        val queuedTurns = Regex(Regex.escape("ChatAttachmentIngest.queuedTurn(")).findAll(vm).count()
        val prepares = Regex(Regex.escape("val prepared = prepareUserAttachments(")).findAll(vm).count()
        println("[REPRO] S6 liveUserTurn=$liveTurns queuedTurn=$queuedTurns prepareUserAttachments=$prepares")
        assertEquals(1, liveTurns)
        assertEquals(2, queuedTurns)
        assertEquals(3, prepares)
        for (entry in listOf("private fun sendMessage(", "private suspend fun drainQueuedPrompts(", "private suspend fun injectQueuedPromptsAsNewTurn(")) assertTrue("send entry missing: $entry", vm.contains(entry))
        for (src in listOf(fn("fun liveUserTurn("), fn("fun queuedTurn("))) {
            assertTrue("every turn goes through addModelImage",
                src.contains("addModelImage(") && src.contains("imageUploadPaths.getOrNull(idx)") && src.contains("imageModelNotes.getOrNull(idx)"))
        }
        // The only two places that create a user ImageData part.
        val ctor = Regex(Regex.escape("AgentContentPart.ImageData(")).findAll(vm).count()
        assertEquals("addModelImage + toLLMMessage", 2, ctor)
        val ingest = fn("fun ingestImage(")
        assertOrdered(ingest,
            "mediaStore.saveMedia(",
            "val downscaled = ImageBudget.downscaleForModel(rawBytes)",
            "val uploadOk = try { dest.writeBytes(rawBytes); true }",
            "val inferenceMime = ImageBudget.sniffFormat(inferenceBytes).mimeType ?: mimeType")
    }

    // ── disk copies per source ──────────────────────────────────────────────

    /** (A) Disk: attachments = 2 copies of the ORIGINAL; screenshots = 2 copies of the original JPEG; the model copy is never written. */
    @Test fun `disk copies - originals only, never the model copy`() {
        val ingest = fn("fun ingestImage(")
        assertTrue(ingest.contains("data = rawBytes,"))                  // media/yyyy/MM/dd/<sid>/<uuid>.<ext>
        assertTrue(ingest.contains("dest.writeBytes(rawBytes)"))         // minis-sessions/<sid>/attachments/uploads/<name>
        assertFalse(ingest.contains("writeBytes(inferenceBytes)"))
        // [T-ctx-builder] browser_use now builds its result in BrowserArtifacts.toolResult;
        // executeBrowserUseTool passes ::persistBrowserArtifact as the `persist` parameter.
        val browserTool = vm.substringAfter("internal object BrowserArtifacts {")
        assertTrue(browserTool.contains("val persistPath = persist(filename, raw)"))
        assertFalse(browserTool.contains("persist(filename, inferenceBytes)"))
        val manager = ProductionSources.read("browser/BrowserUseManager.kt")
        assertTrue(manager.contains("File(webView.context.cacheDir, \"browser_screenshots\")"))
        assertTrue(manager.contains("val file = saveBitmapToFile(bitmap, \"screenshot\")"))
        val read = ProductionSources.read("tools/ReadImageTool.kt")
        assertFalse("read_image writes nothing", read.contains("writeBytes") || read.contains("outputStream()"))
    }

    /** (A) N3: the persisted screenshot name has 1-second resolution, so two shots in one second share a file. */
    @Test fun `N3 two screenshots in the same second overwrite one persisted file`() {
        // [T-ctx-builder] both moved into BrowserArtifacts (same file).
        val artifacts = vm.substringAfter("internal object BrowserArtifacts {")
        assertTrue(artifacts.contains("val filename = \"screenshot_\${clockMs() / 1000}.jpg\""))
        val persist = artifacts.substringAfter("fun persist(").substringBefore("\n    }\n")
        assertTrue(persist.contains("file.writeBytes(data)"))
        assertFalse("no exists()/unique-name guard", persist.contains("exists()"))
    }

    // ── P-a8 / P-a9 ─────────────────────────────────────────────────────────

    /**
     * (A) P-a8: ImageBudgetCallSiteTest's OLD assertion — `effectiveAgentHistory()`
     * inside the 700 chars after `streamMessage(` — is false on today's source
     * because 7b960155e binds it to `outboundHistory` first; d37fe1522 updated
     * the guard. A stale guard, not a behaviour change.
     */
    @Test fun `P-a8 the old call-site assertion fails only because the history is bound to a val first`() {
        // [T-ctx-builder] The request is built by RequestContextBuilder.build before the call;
        // the outbound history is the build() lambda parameter.
        val loop = vm.substring(vm.indexOf("suspend fun runAgentLoop"))
        val callIdx = loop.indexOf("currentProvider.streamMessage(")
        val window = loop.substring(callIdx, callIdx + 700)
        assertTrue("outgoing history must be budgeted", window.contains("currentProvider.streamMessage(\n                            requestMessages,"))
        assertFalse("old assertion", window.contains("effectiveAgentHistory()"))
        val before = loop.substring(0, callIdx)
        val bind = before.lastIndexOf("val requestContext = RequestContextBuilder.build(requestContextInput())")
        assertTrue("bound in the same block, just before the call", bind >= 0 && callIdx - bind < 3_000)
        val between = before.substring(bind)
        assertTrue(between.contains("{ outboundHistory ->"))
        assertTrue(between.contains("recordContextDispatch(outboundHistory, currentProvider.model)"))
    }

    /** (A) P-a9: no takeover image source — takeover hands the tab back; no takeover path builds an image part. */
    @Test fun `P-a9 Android has no takeover image source`() {
        val pool = ProductionSources.read("browser/BrowserTabPool.kt")
        assertTrue(pool.contains("This is the \"Takeover\" action"))
        val takeover = pool.substringAfter("This is the \"Takeover\" action").substringBefore("\n    }\n")
        for (t in listOf("base64", "Bitmap", "screenshot", "ImageData", "imageData")) assertFalse(takeover.contains(t))
        val imageProducers = ProductionSources.allKotlinFiles()
            .filter { f -> f.readText().let { it.contains("ImageData(") || Regex("imageData = [a-zA-Z]").containsMatchIn(it) } }
            .map { it.name }
        println("[REPRO] P-a9 files that build image parts: $imageProducers")
        assertFalse(imageProducers.any { it.contains("Takeover", ignoreCase = true) })
        assertFalse(vm.contains("takeover", ignoreCase = true) && vm.substringAfter("takeover").contains("ImageData("))
    }
}
