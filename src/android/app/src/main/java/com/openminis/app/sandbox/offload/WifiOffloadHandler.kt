package com.openminis.app.sandbox.offload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-wifi — the phone's own view of the network it is on.
 *
 * What an HTTP client sees is reachability. What a person means by "the
 * network" is the SSID, the band, the signal, the gateway — and without those
 * an agent cannot tell "offline" from "captive portal" from "slow mobile".
 *
 * Usage:
 *   android-wifi                      current connection (SSID, band, RSSI, IP, DNS)
 *   android-wifi scan [--fresh] [--max N]
 *   android-wifi --json               machine-readable envelope
 *
 * Scanning is throttled by Android to a few fresh sweeps per two minutes, so
 * the result says whether it came from the cache instead of pretending.
 */
class WifiOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("fresh", "json"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        return when (val sub = args.positional.firstOrNull() ?: "status") {
            "status" -> status(args)
            "scan" -> scan(args)
            else -> NativeOffloadResult(2, "android-wifi: unknown subcommand '$sub'\n$HELP")
        }
    }

    private fun status(args: OffloadArgs): NativeOffloadResult {
        val out = JSONObject()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val link: LinkProperties? = net?.let { cm.getLinkProperties(it) }

        out.put("connected", caps != null)
        if (caps != null) {
            val transports = JSONArray()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transports.put("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transports.put("cellular")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) transports.put("ethernet")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) transports.put("vpn")
            out.put("transports", transports)
            out.put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            out.put("metered", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { out.put("downKbps", it) }
        }
        link?.let { lp ->
            out.put("interface", lp.interfaceName.orEmpty())
            out.put("addresses", JSONArray(lp.linkAddresses.map { it.address.hostAddress.orEmpty() }))
            val dns = lp.dnsServers.mapNotNull { it.hostAddress }
            if (dns.isNotEmpty()) out.put("dns", JSONArray(dns))
        }

        // SSID and RSSI need location on Android 10+; say why, never fake it.
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            out.put("ssid", "permission_denied: ACCESS_FINE_LOCATION")
            out.put("note", "everything above works without location; SSID/RSSI need it")
        } else {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            runCatching {
                val info = wifi?.connectionInfo ?: return@runCatching
                @Suppress("DEPRECATION")
                val ssid = info.ssid?.trim('"')
                out.put("ssid", if (ssid.isNullOrEmpty() || ssid == "<unknown ssid>") "unknown" else ssid)
                out.put("rssiDbm", info.rssi)
                out.put("linkSpeedMbps", info.linkSpeed)
                out.put("frequencyMhz", info.frequency)
                out.put("band", bandOf(info.frequency))
                out.put("ip", intToIp(info.ipAddress))
            }.onFailure { e -> out.put("wifi", "unavailable: ${e.message}") }
        }
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun scan(args: OffloadArgs): NativeOffloadResult {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            val res = runBlocking {
                OffloadPermissionManager.requestAndroidPermission(listOf(Manifest.permission.ACCESS_FINE_LOCATION))
            }
            if (res != OffloadPermissionManager.AndroidPermissionResult.GRANTED) {
                return NativeOffloadResult(1, "android-wifi: scan needs ACCESS_FINE_LOCATION (permission_denied)\n")
            }
        }
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return NativeOffloadResult(1, "android-wifi: no Wi-Fi service on this device\n")
        if (!wifi.isWifiEnabled) return NativeOffloadResult(1, "android-wifi: Wi-Fi is off (wifi_off)\n")

        // A fresh sweep is throttled (~4 per 2 min); starting one and reading
        // the cache shortly after is the honest compromise.
        var cached = true
        if (args.hasFlag("fresh")) {
            cached = !wifi.startScan()
            if (!cached) Thread.sleep(1200)
        }
        val results: List<ScanResult> = runCatching { wifi.scanResults }.getOrDefault(emptyList())
        val limit = (args.get("max")?.toIntOrNull() ?: 20).coerceIn(1, 100)

        val arr = JSONArray()
        results.sortedByDescending { it.level }.take(limit).forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("ssid", r.SSID ?: "")
                    put("bssid", r.BSSID ?: "")
                    put("rssiDbm", r.level)
                    put("frequencyMhz", r.frequency)
                    put("band", bandOf(r.frequency))
                },
            )
        }
        val out = JSONObject()
        out.put("cached", cached)
        out.put("count", arr.length())
        out.put("networks", arr)
        if (cached) out.put("note", "system cache; Android throttles fresh scans to a few per two minutes")
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun bandOf(mhz: Int): String = when {
        mhz in 2400..2500 -> "2.4GHz"
        mhz in 4900..5900 -> "5GHz"
        mhz >= 5925 -> "6GHz"
        else -> "unknown"
    }

    private fun intToIp(ip: Int): String =
        "${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}.${ip shr 24 and 0xff}"

    private companion object {
        const val HELP = """android-wifi — current network

  android-wifi                    SSID, band, RSSI, IP, DNS, metered?
  android-wifi scan [--fresh]     nearby access points (--max N, default 20)
  --json                          machine-readable envelope
"""
    }
}