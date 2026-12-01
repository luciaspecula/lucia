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
 *   android-camera photo [--camera back|front|<id>] [--max-size PX] [--flash auto|on|off|torch]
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
                "photo" -> ok(photo(args), args)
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

    private fun photo(args: OffloadArgs): JSONObject {
        val id = pickId(args.get("camera")) ?: return JSONObject().put("error", "no_camera")
        val maxSize = (args.get("max-size")?.toIntOrNull() ?: 1600).coerceIn(320, 4096)
        val flash = args.get("flash")?.lowercase() ?: "off"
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
                val file = save(bytes, maxSize, id)
                lastFile = file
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
            val f = lastFile ?: return JSONObject().put("error", failure ?: "no_file")
            return JSONObject().put("ok", true)
                .put("path", f.absolutePath)
                .put("bytes", f.length())
                .put("camera", id)
                .put("requested_size", "${size.width}x${size.height}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader.close() }
            thread.quitSafely()
        }
    }

    @Volatile private var lastFile: File? = null

    private fun save(jpeg: ByteArray, maxSize: Int, cameraId: String): File {
        val dir = File(context.filesDir, "offloads").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "photo-$stamp-$cameraId.jpg")
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        if (bmp == null) { FileOutputStream(out).use { it.write(jpeg) }; return out }
        val scale = maxSize.toFloat() / maxOf(bmp.width, bmp.height)
        val final = if (scale < 1f)
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        else bmp
        FileOutputStream(out).use { final.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (final !== bmp) final.recycle()
        bmp.recycle()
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
              android-camera photo [--camera back|front|<id>] [--max-size PX] [--flash off|auto|on|torch]

            Since Android 9 the camera is closed to background apps: shooting with the
            screen elsewhere needs a foreground service of type camera. Until then the
            call returns camera_background_or_error_* honestly.
        """.trimIndent()
    }
}
