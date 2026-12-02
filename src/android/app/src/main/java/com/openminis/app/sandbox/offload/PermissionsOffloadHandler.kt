package com.openminis.app.sandbox.offload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-permissions — one place to see and ask for everything the body needs.
 *
 * Usage:
 *   android-permissions [status]        what is granted, what is missing
 *   android-permissions grant --all     ask for every missing runtime permission
 *   android-permissions grant camera mic location …
 *
 * Runtime permissions are asked through the standard dialog. Special gates
 * (All files access, notification access, battery exemption) open Settings once.
 */
class PermissionsOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("all"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "status"

        return try {
            when (sub) {
                "status" -> ok(status(), args)
                "grant" -> {
                    val wanted = if (args.hasFlag("all")) GROUPS.keys.toList() else args.positional.drop(1)
                    if (wanted.isEmpty()) {
                        return NativeOffloadResult(2, "android-permissions: grant needs groups or --all\n$HELP")
                    }
                    ok(grant(wanted), args)
                }
                else -> NativeOffloadResult(2, "android-permissions: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun granted(perm: String): Boolean =
        context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    private fun status(): JSONObject {
        val runtime = JSONObject()
        GROUPS.forEach { (name, perms) ->
            val missing = perms.filterNot { granted(it) }
            runtime.put(name, JSONObject()
                .put("granted", missing.isEmpty())
                .put("missing", JSONArray(missing)))
        }
        val special = JSONObject()
            .put("all_files", Environment.isExternalStorageManager())
            .put("battery_exemption", (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isIgnoringBatteryOptimizations(context.packageName) ?: false)
            .put("overlay", Settings.canDrawOverlays(context))
            .put("notification_access", notificationAccessEnabled())
            .put("accessibility", accessibilityEnabled())
        return JSONObject().put("runtime", runtime).put("special", special)
    }

    private fun grant(wanted: List<String>): JSONObject {
        val asked = JSONArray()
        val unknown = JSONArray()
        val results = JSONObject()

        val perms = mutableListOf<String>()
        wanted.forEach { g ->
            val list = GROUPS[g.lowercase()]
            if (list == null) unknown.put(g) else perms.addAll(list.filterNot { granted(it) })
        }
        if (perms.isNotEmpty()) {
            runBlocking { OffloadPermissionManager.requestAndroidPermission(perms.distinct()) }
            perms.distinct().forEach { results.put(it, granted(it)); asked.put(it) }
        }

        val gates = JSONObject()
        if (wanted.any { it.equals("storage", true) || it.equals("all", true) } &&
            !Environment.isExternalStorageManager()) {
            gates.put("all_files", requestGate(
                "all_files", "All files access",
                "Needed to read and write the shared storage.",
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            ) { Environment.isExternalStorageManager() })
        }
        if (wanted.any { it.equals("battery", true) || it.equals("all", true) }) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            gates.put("battery", requestGate(
                "battery", "Battery exemption",
                "Keeps background work alive when the screen is off.",
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            ) { pm?.isIgnoringBatteryOptimizations(context.packageName) == true })
        }
        return JSONObject().put("asked", asked).put("results", results)
            .put("gates", gates).put("unknown", unknown)
    }

    private fun requestGate(
        id: String,
        title: String,
        message: String,
        settingsAction: String,
        check: () -> Boolean,
    ): Boolean {
        runBlocking {
            OffloadPermissionManager.requestSettingsGate(
                OffloadPermissionManager.SettingsGateRequest(
                    id = id,
                    title = title,
                    message = message,
                    settingsAction = settingsAction,
                    requiresPackageUri = true,
                    positiveLabel = "Open Settings",
                ),
                check,
            )
        }
        return check()
    }

    private fun notificationAccessEnabled(): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        return flat.split(":").any { it.startsWith(context.packageName + "/") }
    }

    private fun accessibilityEnabled(): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return flat.split(":").any { it.startsWith(context.packageName + "/") }
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val GROUPS: Map<String, List<String>> = buildMap {
            put("camera", listOf(Manifest.permission.CAMERA))
            put("mic", listOf(Manifest.permission.RECORD_AUDIO))
            put("location", listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            put("contacts", listOf(Manifest.permission.READ_CONTACTS))
            put("calendar", listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            put("phone", listOf(Manifest.permission.READ_PHONE_STATE))
            put("sensors", if (Build.VERSION.SDK_INT >= 33)
                listOf("android.permission.ACTIVITY_RECOGNITION", "android.permission.HIGH_SAMPLING_RATE_SENSORS")
            else listOf("android.permission.ACTIVITY_RECOGNITION"))
            if (Build.VERSION.SDK_INT >= 31) {
                put("bluetooth", listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
            }
            if (Build.VERSION.SDK_INT >= 33) {
                put("notifications", listOf(Manifest.permission.POST_NOTIFICATIONS))
                put("wifi", listOf("android.permission.NEARBY_WIFI_DEVICES"))
            }
        }

        val HELP = """
            android-permissions — see and request what the body needs.

            Usage:
              android-permissions [status]
              android-permissions grant --all
              android-permissions grant camera mic location contacts calendar sensors bluetooth notifications wifi phone storage battery

            Runtime permissions use the standard dialog; All files access and battery
            exemption open Settings once. Nothing is granted silently.
        """.trimIndent()
    }
}
