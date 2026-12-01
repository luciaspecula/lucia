package com.openminis.app.sandbox.offload

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * android-bluetooth — adapter, bonded devices, scan, and a real GATT client.
 *
 *   android-bluetooth [status]
 *   android-bluetooth paired
 *   android-bluetooth scan [--duration SEC] [--le-only|--classic-only] [--max N]
 *   android-bluetooth gatt connect <mac> | disconnect <mac> | services <mac>
 *   android-bluetooth gatt read <mac> <uuid>
 *   android-bluetooth gatt write <mac> <uuid> --text "…" | --hex 0102
 *   android-bluetooth gatt subscribe <mac> <uuid> [--off]
 *   android-bluetooth gatt notifications <mac> [--limit N]
 *
 * Never turns Bluetooth on. Notifications are queued so a device can wake the agent.
 */
@SuppressLint("MissingPermission")
class BluetoothOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(
            request.argv.drop(1),
            booleanFlags = setOf("le-only", "classic-only", "off", "no-response"),
        )
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "status"

        return try {
            val a = adapter ?: return error("unsupported", "no Bluetooth adapter")
            when (sub) {
                "status" -> ok(status(a), args)
                "paired" -> { need(scan = false)?.let { return it }; ok(paired(a), args) }
                "scan" -> { need(scan = true)?.let { return it }; ok(scan(a, args), args) }
                "gatt" -> { need(scan = false)?.let { return it }; ok(gatt(a, args), args) }
                else -> NativeOffloadResult(2, "android-bluetooth: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun need(scan: Boolean): NativeOffloadResult? {
        val perms = if (Build.VERSION.SDK_INT >= 31) {
            buildList {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                if (scan) add(Manifest.permission.BLUETOOTH_SCAN)
            }
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = perms.filterNot { has(it) }
        if (missing.isEmpty()) return null
        runBlocking { OffloadPermissionManager.requestAndroidPermission(missing) }
        val still = perms.filterNot { has(it) }
        return if (still.isEmpty()) null
        else error("permission_denied", "missing: ${still.joinToString()}")
    }

    private fun status(a: BluetoothAdapter): JSONObject = JSONObject()
        .put("supported", true)
        .put("enabled", a.isEnabled)
        .put("name", runCatching { a.name }.getOrNull() ?: "unknown")
        .put("state", if (a.isEnabled) "on" else "off")
        .put("le_supported", context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))
        .put("bonded_count", runCatching { a.bondedDevices.size }.getOrDefault(0))
        .put("scan_mode", a.scanMode)

    private fun paired(a: BluetoothAdapter): JSONObject {
        if (!a.isEnabled) return JSONObject().put("error", "bluetooth_disabled")
        val arr = JSONArray()
        a.bondedDevices.forEach { d ->
            arr.put(JSONObject()
                .put("address", d.address)
                .put("name", runCatching { d.name }.getOrNull() ?: "")
                .put("type", typeName(d.type))
                .put("bond_state", d.bondState))
        }
        return JSONObject().put("count", arr.length()).put("devices", arr)
    }

    private fun scan(a: BluetoothAdapter, args: OffloadArgs): JSONObject {
        if (!a.isEnabled) return JSONObject().put("error", "bluetooth_disabled")
        val duration = (args.get("duration")?.toIntOrNull() ?: 8).coerceIn(1, 30)
        val max = (args.get("max")?.toIntOrNull() ?: 100).coerceIn(1, 300)
        val leOnly = args.hasFlag("le-only")
        val classicOnly = args.hasFlag("classic-only")
        val seen = ConcurrentHashMap<String, JSONObject>()

        var leError: String? = null
        val leScanner = if (!classicOnly) a.bluetoothLeScanner else null
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device ?: return
                val key = d.address.uppercase()
                val rec = result.scanRecord
                val prev = seen[key]
                val best = maxOf(prev?.optInt("rssi_dbm", -200) ?: -200, result.rssi)
                seen[key] = JSONObject()
                    .put("address", key)
                    .put("name", runCatching { d.name }.getOrNull() ?: rec?.deviceName ?: "")
                    .put("rssi_dbm", best)
                    .put("source", if (prev != null && prev.optString("source") == "classic") "both" else "le")
                    .put("type", typeName(d.type))
                    .put("connectable", result.isConnectable)
                    .put("tx_power", rec?.txPowerLevel ?: JSONObject.NULL)
                    .put("manufacturer_data", manufacturerJson(rec?.manufacturerSpecificData))
                    .put("service_data", serviceDataJson(rec))
                    .put("seen_count", (prev?.optInt("seen_count", 0) ?: 0) + 1)
            }
            override fun onScanFailed(errorCode: Int) { leError = "le_scan_failed_$errorCode" }
        }
        if (leScanner != null) {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            runCatching { leScanner.startScan(null, settings, cb) }.onFailure { leError = it.message }
        }

        var receiver: BroadcastReceiver? = null
        if (!leOnly) {
            receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    if (i?.action != BluetoothDevice.ACTION_FOUND) return
                    val d: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
                    val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    val key = d.address.uppercase()
                    val prev = seen[key]
                    seen[key] = JSONObject()
                        .put("address", key)
                        .put("name", runCatching { d.name }.getOrNull() ?: "")
                        .put("rssi_dbm", maxOf(prev?.optInt("rssi_dbm", -200) ?: -200, rssi))
                        .put("source", if (prev != null && prev.optString("source") == "le") "both" else "classic")
                        .put("type", typeName(d.type))
                        .put("seen_count", (prev?.optInt("seen_count", 0) ?: 0) + 1)
                }
            }
            context.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
            runCatching { a.startDiscovery() }
        }

        Thread.sleep(duration * 1000L)
        runCatching { leScanner?.stopScan(cb) }
        runCatching { if (!leOnly) a.cancelDiscovery() }
        receiver?.let { runCatching { context.unregisterReceiver(it) } }

        val list = seen.values.sortedByDescending { it.optInt("rssi_dbm", -200) }.take(max)
        val arr = JSONArray().apply { list.forEach { put(it) } }
        val out = JSONObject().put("duration_s", duration).put("count", arr.length()).put("devices", arr)
        leError?.let { out.put("le_error", it) }
        return out
    }

    private fun gatt(a: BluetoothAdapter, args: OffloadArgs): JSONObject {
        val pos = args.positional.drop(1)
        val op = pos.firstOrNull() ?: return JSONObject().put("error", "gatt needs an operation")
        val mac = pos.getOrNull(1)?.uppercase() ?: return JSONObject().put("error", "mac required")
        val timeout = (args.get("timeout")?.toLongOrNull() ?: 8000L).coerceIn(500L, 30000L)
        return when (op) {
            "connect" -> {
                val device = runCatching { a.getRemoteDevice(mac) }.getOrNull()
                    ?: return JSONObject().put("error", "bad_mac")
                BluetoothGattManager.connect(context, device, timeout)
            }
            "disconnect" -> BluetoothGattManager.close(mac)
            "services" -> BluetoothGattManager.services(mac)
            "read" -> {
                val u = pos.getOrNull(2) ?: return JSONObject().put("error", "uuid required")
                BluetoothGattManager.read(mac, u, timeout)
            }
            "write" -> {
                val u = pos.getOrNull(2) ?: return JSONObject().put("error", "uuid required")
                val payload = args.get("hex")?.let { hexToBytes(it) }
                    ?: args.get("text")?.toByteArray(Charsets.UTF_8)
                    ?: return JSONObject().put("error", "--text or --hex required")
                BluetoothGattManager.write(mac, u, payload, !args.hasFlag("no-response"), timeout)
            }
            "subscribe" -> {
                val u = pos.getOrNull(2) ?: return JSONObject().put("error", "uuid required")
                BluetoothGattManager.subscribe(mac, u, !args.hasFlag("off"), timeout)
            }
            "notifications" -> BluetoothGattManager.drain(mac, (args.get("limit")?.toIntOrNull() ?: 50).coerceIn(1, 200))
            else -> JSONObject().put("error", "unknown gatt operation '$op'")
        }
    }

    private fun manufacturerJson(sparse: android.util.SparseArray<ByteArray>?): JSONObject {
        val o = JSONObject()
        if (sparse == null) return o
        for (i in 0 until sparse.size()) o.put(sparse.keyAt(i).toString(), BluetoothGattManager.hex(sparse.valueAt(i)))
        return o
    }

    private fun serviceDataJson(rec: android.bluetooth.le.ScanRecord?): JSONObject {
        val o = JSONObject()
        rec?.serviceData?.forEach { (uuid, bytes) -> o.put(uuid.toString(), BluetoothGattManager.hex(bytes)) }
        return o
    }

    private fun hexToBytes(s: String): ByteArray {
        val clean = s.replace(" ", "").replace(":", "")
        if (clean.length % 2 != 0) return ByteArray(0)
        return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun typeName(t: Int) = when (t) {
        BluetoothDevice.DEVICE_TYPE_LE -> "le"
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "classic"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "dual"
        else -> "unknown"
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val HELP = """
            android-bluetooth — adapter, paired devices, scan, GATT client.

              android-bluetooth [status] | paired
              android-bluetooth scan [--duration SEC] [--le-only|--classic-only] [--max N]
              android-bluetooth gatt connect <mac> | disconnect <mac> | services <mac>
              android-bluetooth gatt read <mac> <uuid>
              android-bluetooth gatt write <mac> <uuid> --text "…" | --hex 0102 [--no-response]
              android-bluetooth gatt subscribe <mac> <uuid> [--off]
              android-bluetooth gatt notifications <mac> [--limit N]

            Never turns Bluetooth on. Scan reads advertising payloads (manufacturer/service data),
            so a device can speak without a connection.
        """.trimIndent()
    }
}
