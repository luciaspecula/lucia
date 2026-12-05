package com.openminis.app.sandbox.offload

import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * android-nfc — the radio state, and one tag if a person taps it.
 *
 * Reading a tag needs the foreground: Android delivers tag intents to the
 * focused activity, and a headless call has none. [read] therefore enables the
 * reader for the caller's window (NFC settings > allow while unlocked) and
 * waits for a tap, with a timeout — instead of silently reporting "no tag".
 *
 * Usage:
 *   android-nfc                  adapter state, enabled, secure NFC?
 *   android-nfc read [--timeout SEC]
 */
class NfcOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("json"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)

        val adapter = NfcAdapter.getDefaultAdapter(context)
            ?: return NativeOffloadResult(1, "android-nfc: this device has no NFC adapter\n")

        return when (val sub = args.positional.firstOrNull() ?: "status") {
            "status" -> status(adapter, args)
            "read" -> read(args)
            else -> NativeOffloadResult(2, "android-nfc: unknown subcommand '$sub'\n$HELP")
        }
    }

    private fun status(adapter: NfcAdapter, args: OffloadArgs): NativeOffloadResult {
        val out = JSONObject()
        out.put("present", true)
        out.put("enabled", adapter.isEnabled)
        runCatching { adapter.isSecureNfcSupported }.getOrNull()?.let { out.put("secureNfc", it) }
        if (!adapter.isEnabled) out.put("hint", "NFC is off in system settings; the tool never turns it on")
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    /**
     * Reads one tag. The reader must be attached to an activity, so this
     * returns `needs_screen` when the app is not in the foreground: pretending
     * otherwise would be a lie the caller could not detect.
     */
    private fun read(args: OffloadArgs): NativeOffloadResult {
        val adapter = NfcAdapter.getDefaultAdapter(context)
            ?: return NativeOffloadResult(1, "android-nfc: this device has no NFC adapter\n")
        if (!adapter.isEnabled) return NativeOffloadResult(1, "android-nfc: NFC is off (nfc_off)\n")

        val timeout = (args.get("timeout")?.toLongOrNull() ?: 30L).coerceIn(5L, 120L)
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<JSONObject>(1)

        // The dispatcher lives on a real window; without one we can only report
        // honestly. Reading on a headless call is a platform limitation, not a
        // missing feature of this tool.
        val ok = runCatching {
            val activity = ActivityHolder.current
                ?: return NativeOffloadResult(1, "android-nfc: needs_screen — open Minis to tap a tag\n")
            val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V

            val callback = NfcAdapter.ReaderCallback { tag: Tag ->
                runCatching {
                    holder[0] = describe(tag)
                }
                latch.countDown()
            }
            adapter.enableReaderMode(activity, callback, flags, Bundle())
            Handler(Looper.getMainLooper()).post {
                try {
                    if (!latch.await(timeout, TimeUnit.SECONDS)) holder[0] = JSONObject().put("error", "timeout")
                } catch (_: InterruptedException) {
                    holder[0] = JSONObject().put("error", "interrupted")
                } finally {
                    runCatching { adapter.disableReaderMode(activity) }
                }
            }
            true
        }.getOrElse { e ->
            return NativeOffloadResult(1, "android-nfc: ${e.message}\n")
        }
        if (!ok) return NativeOffloadResult(1, "android-nfc: cannot start the reader\n")

        // Block this call until the tap arrives: the caller asked for a tag.
        latch.await(timeout + 2, TimeUnit.SECONDS)
        val result = holder[0] ?: return NativeOffloadResult(1, "android-nfc: no tag within ${timeout}s\n")
        if (result.has("error")) return NativeOffloadResult(1, "android-nfc: ${result.optString("error")}\n")
        return NativeOffloadResult(0, result.toString(2) + "\n")
    }

    private fun describe(tag: Tag): JSONObject {
        val out = JSONObject()
        out.put("id", tag.id.joinToString("") { "%02x".format(it) })
        out.put("technologies", JSONArray(tag.techList.toList()))
        val ndef = runCatching { Ndef.get(tag) }.getOrNull()
        if (ndef != null) {
            runCatching {
                ndef.connect()
                val msg = ndef.ndefMessage
                val records = JSONArray()
                msg?.records?.forEach { r ->
                    val rec = JSONObject()
                    runCatching { rec.put("type", String(r.type, Charsets.UTF_8)) }
                    runCatching { rec.put("text", String(r.payload, Charsets.UTF_8).trim()) }
                    records.put(rec)
                }
                out.put("ndef", records)
            }.onFailure { e -> out.put("ndefError", e.message) }
            runCatching { ndef.close() }
        }
        // A rough hint about what the tag is, without pretending to decode it.
        out.put("hint", when {
            NfcA::class.java.name in tag.techList -> "NfcA (ISO 14443-3A)"
            NfcB::class.java.name in tag.techList -> "NfcB"
            NfcF::class.java.name in tag.techList -> "NfcF (FeliCa)"
            NfcV::class.java.name in tag.techList -> "NfcV (ISO 15693)"
            else -> "unknown"
        })
        return out
    }

    private companion object {
        const val HELP = """android-nfc — NFC state and one tag

  android-nfc                    adapter present/enabled
  android-nfc read [--timeout N] wait for a tap (needs the app on screen)
"""
    }
}

/** The activity a reader callback attaches to; set by the app while visible. */
object ActivityHolder {
    @Volatile var current: android.app.Activity? = null
}