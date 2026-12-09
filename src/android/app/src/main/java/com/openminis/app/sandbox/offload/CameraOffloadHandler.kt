package com.openminis.app.sandbox.offload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * android-camera — a still frame, no UI.
 *
 *   android-camera list
 *   android-camera photo [--camera back|front|<id>] [--max-size PX] [--flash auto|on|off|torch] [--ev N]
 *
 * Background: since Android 9 the camera is closed to background apps. To shoot
 * while the screen is elsewhere the app must run a foreground service with
 * foregroundServiceType="camera" — that is the "life in the pocket" work, not a
 * workaround inside this handler. Without it the call returns camera_background
 * honestly instead of pretending.
 */
class CameraOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val manager get() = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "photo"

        return try {
            when (sub) {
                "list" -> ok(list(), args)
                "photo" -> ok(photo(args, request.sessionId), args)
                else -> NativeOffloadResult(2, "android-camera: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: SecurityException) {
            error("permission_denied", "CAMERA permission required")
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun list(): JSONObject {
        val arr = JSONArray()
        manager.cameraIdList.forEach { id ->
            val c = manager.getCameraCharacteristics(id)
            arr.put(JSONObject()
                .put("id", id)
                .put("facing", when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    else -> "external"
                })
                .put("flash", c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)
                .put("jpeg_sizes", sizes(c)))
        }
        return JSONObject().put("count", arr.length()).put("cameras", arr)
    }

    private fun sizes(c: CameraCharacteristics): JSONArray {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val out = JSONArray()
        map?.getOutputSizes(ImageFormat.JPEG)?.take(6)?.forEach { out.put("${it.width}x${it.height}") }
        return out
    }

    private fun pickId(want: String?): String? {
        if (want == null) return facing(CameraCharacteristics.LENS_FACING_BACK) ?: manager.cameraIdList.firstOrNull()
        if (want in manager.cameraIdList) return want
        return when (want.lowercase()) {
            "front" -> facing(CameraCharacteristics.LENS_FACING_FRONT)
            "back" -> facing(CameraCharacteristics.LENS_FACING_BACK)
            else -> null
        }
    }

    private fun facing(f: Int): String? = manager.cameraIdList.firstOrNull {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == f
    }

    private fun photo(args: OffloadArgs, sessionId: String?): JSONObject {
        val id = pickId(args.get("camera")) ?: return JSONObject().put("error", "no_camera")
        val maxSize = (args.get("max-size")?.toIntOrNull() ?: 1600).coerceIn(320, 4096)
        val flash = args.get("flash")?.lowercase() ?: "off"
        // [T-lucia-camera-ev] A4: exposure compensation in EV stops. Dark
        // scenes (especially the front camera, which has no flash) need +EV;
        // --ev=-2 pulls highlights back. Negative values must use the --ev=-2
        // form: OffloadArgs treats a bare "-2" after --ev as a boolean flag.
        val evRequest = args.get("ev")?.toFloatOrNull()
        var appliedEv: Float? = null
        val timeoutMs = (args.get("timeout")?.toLongOrNull() ?: 12000L).coerceIn(2000L, 30000L)

        val thread = HandlerThread("lucia-camera").apply { start() }
        val handler = Handler(thread.looper)
        val chars = manager.getCameraCharacteristics(id)
        val jpegSizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
        val size = jpegSizes?.minByOrNull { kotlin.math.abs(it.width - maxSize) }
            ?: android.util.Size(1280, 960)

        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        val gotImage = CountDownLatch(1)
        val opened = CountDownLatch(1)
        val captured = CountDownLatch(1)
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var failure: String? = null

        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                val front = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
                lastShot = save(bytes, maxSize, id, sessionId, sensorOrientation, front)
            } catch (e: Throwable) {
                failure = e.message
            } finally {
                img.close()
                gotImage.countDown()
            }
        }, handler)

        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { device = camera; opened.countDown() }
                override fun onDisconnected(camera: CameraDevice) {
                    failure = "camera_disconnected"; camera.close(); opened.countDown(); captured.countDown()
                }
                override fun onError(camera: CameraDevice, err: Int) {
                    failure = when (err) {
                        ERROR_CAMERA_DISABLED -> "camera_disabled_by_policy"
                        ERROR_CAMERA_IN_USE -> "camera_in_use"
                        ERROR_MAX_CAMERAS_IN_USE -> "too_many_cameras"
                        else -> "camera_background_or_error_$err"
                    }
                    camera.close(); opened.countDown(); captured.countDown()
                }
            }, handler)

            if (!opened.await(timeoutMs, TimeUnit.MILLISECONDS)) return JSONObject().put("error", "open_timeout")
            failure?.let { return JSONObject().put("error", it) }
            val cam = device ?: return JSONObject().put("error", "open_failed")

            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                if (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) {
                    when (flash) {
                        "torch" -> { set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH) }
                        "on" -> { set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH) }
                        "auto" -> { set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH) }
                        else -> { set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF) }
                    }
                }
                if (evRequest != null) {
                    val range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                    val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
                    if (range != null && step > 0f) {
                        val steps = (evRequest / step).toInt().coerceIn(range.lower, range.upper)
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps)
                        appliedEv = steps * step
                    }
                }
            }

            @Suppress("DEPRECATION")
            cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    runCatching { s.capture(req.build(), null, handler) }
                        .onFailure { failure = it.message; captured.countDown() }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    failure = "session_config_failed"; captured.countDown()
                }
            }, handler)

            captured.await(1500, TimeUnit.MILLISECONDS)
            if (!gotImage.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                return JSONObject().put("error", failure ?: "capture_timeout")
            }
            val shot = lastShot ?: return JSONObject().put("error", failure ?: "no_file")
            val f = shot.first
            // [T-lucia-camera-path] The response names the SANDBOX path the
            // caller can open, plus a minis:// URL the chat renders inline —
            // no more manual cp out of filesDir/offloads. host_path stays for
            // diagnostics (and for the legacy fallback when no mount exists).
            val body = JSONObject().put("ok", true)
                .put("path", shot.second)
                .put("host_path", f.absolutePath)
                .put("bytes", f.length())
                .put("camera", id)
                .put("requested_size", "${size.width}x${size.height}")
            appliedEv?.let { body.put("ev", it.toDouble()) }
            if (shot.second.startsWith("/var/minis/attachments/")) {
                body.put("minis_url", "minis://attachments/" + f.name)
            }
            return body
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader.close() }
            thread.quitSafely()
        }
    }

    @Volatile private var lastShot: Pair<File, String>? = null

    /**
     * [T-lucia-camera-path] Save into the CALLER session's attachments dir
     * (same mechanism as minis-model-use media writes), so the file is at
     * /var/minis/attachments inside the sandbox and minis:// renders it.
     * Falls back to the global mount, then honestly to filesDir/offloads.
     *
     * [T-lucia-camera-orient] Re-encoding strips EXIF, so orientation must be
     * baked into the pixels BEFORE compress: honour the HAL's EXIF tag when
     * present, otherwise rotate by SENSOR_ORIENTATION (device assumed in its
     * natural portrait — this is a no-UI capture). Front camera is rotated
     * but NOT mirrored: the saved frame matches what others see, mirroring
     * is a preview convention.
     */
    private fun save(
        jpeg: ByteArray,
        maxSize: Int,
        cameraId: String,
        sessionId: String?,
        sensorOrientation: Int,
        front: Boolean,
    ): Pair<File, String> {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "photo-$stamp-$cameraId.jpg"
        val attachDir = sessionScopedAttachments(sessionId)
            ?: com.openminis.app.sandbox.PRootKernel.resolveHostPath("/var/minis/attachments")
        val dir = attachDir ?: File(context.filesDir, "offloads")
        dir.mkdirs()
        val out = File(dir, name)
        val responsePath = if (attachDir != null) "/var/minis/attachments/$name" else out.absolutePath

        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        if (bmp == null) { FileOutputStream(out).use { it.write(jpeg) }; return out to responsePath }
        val oriented = orient(bmp, jpeg, sensorOrientation, front)
        val scale = maxSize.toFloat() / maxOf(oriented.width, oriented.height)
        val final = if (scale < 1f)
            Bitmap.createScaledBitmap(oriented, (oriented.width * scale).toInt(), (oriented.height * scale).toInt(), true)
        else oriented
        FileOutputStream(out).use { final.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (final !== oriented) final.recycle()
        oriented.recycle()
        return out to responsePath
    }

    /** Caller session's own attachments host dir — see ModelUseOffloadHandler's
     *  sessionScopedHostFile for why the global bind-mount map is not enough. */
    private fun sessionScopedAttachments(sessionId: String?): File? {
        if (sessionId == null) return null
        return File(context.filesDir, "minis-sessions/$sessionId/attachments")
    }

    private fun orient(bmp: Bitmap, jpeg: ByteArray, sensorOrientation: Int, front: Boolean): Bitmap {
        val exifOrientation = runCatching {
            android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
                .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_UNDEFINED)
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_UNDEFINED)
        val m = android.graphics.Matrix()
        when (exifOrientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> {
                // NORMAL or UNDEFINED: no usable EXIF from the HAL.
                if (sensorOrientation != 0) m.postRotate(sensorOrientation.toFloat())
            }
        }
        if (m.isIdentity) return bmp
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val HELP = """
            android-camera — a still frame without UI.

              android-camera list
              android-camera photo [--camera back|front|<id>] [--max-size PX] [--flash off|auto|on|torch] [--ev N]
                       EV: exposure compensation in stops; negative as --ev=-2.
                       Dark scene without flash? Try --ev 2 (front camera too).

            The photo lands in /var/minis/attachments (the caller session's own
            dir); the response carries path, minis_url and host_path. Pixels are
            saved upright (EXIF honoured, sensor-orientation fallback).

            Since Android 9 the camera is closed to background apps: shooting with the
            screen elsewhere needs a foreground service of type camera. Until then the
            call returns camera_background_or_error_* honestly.
        """.trimIndent()
    }
}
