package com.openminis.app.sandbox.offload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellSignalStrength
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-cell — the cellular side: SIMs, signal, serving and neighbour cells.
 *
 * Why it exists: "no network" is three different things on a phone — no Wi-Fi
 * coverage, a dead cellular link, or a carrier that answers but throttles.
 * Signal numbers tell them apart in a way that reachability cannot.
 *
 * Usage:
 *   android-cell                     active SIMs
 *   android-cell signal [--sim N]    serving network and its RSRP/RSRQ/SINR
 *   android-cell cells [--fresh]     serving + neighbour cells (needs location)
 *
 * Values are reported as the OS gives them; the tool never converts RSRP into
 * "bars", because bars are a marketing invention, not a measurement.
 */
class CellOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("fresh", "json"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return NativeOffloadResult(1, "android-cell: no telephony service\n")

        return when (val sub = args.positional.firstOrNull() ?: "sims") {
            "sims", "status" -> sims(tm, args, context)
            "signal" -> signal(tm, args)
            "cells" -> cells(tm, args)
            else -> NativeOffloadResult(2, "android-cell: unknown subcommand '$sub'\n$HELP")
        }
    }

    private fun sims(tm: TelephonyManager, args: OffloadArgs, context: Context): NativeOffloadResult {
        val out = JSONObject()
        out.put("sims", tm.activeModemCount)
        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
            as? android.telephony.SubscriptionManager
        val sims = JSONArray()
        for (i in 0 until tm.activeModemCount) {
            val slot = JSONObject()
            slot.put("slot", i)
            runCatching {
                // getSubscriptionId(slot) is not a public SDK call; the public
                // route to the same number is SubscriptionManager by slot index.
                sm?.getActiveSubscriptionInfoForSimSlotIndex(i)?.subscriptionId
                    ?.let { slot.put("carrierId", it) }
            }
            sims.put(slot)
        }
        // Carrier name is readable without extra permissions once the link is up.
        runCatching { tm.networkOperatorName?.takeIf { it.isNotBlank() } }
            .getOrNull()?.let { out.put("operator", it) }
        runCatching { tm.simOperatorName?.takeIf { it.isNotBlank() } }
            .getOrNull()?.let { out.put("simOperator", it) }
        // [T-lucia-cell-public-api] A5: dataNetworkType needs READ_PHONE_STATE;
        // without it the call throws SecurityException. Degrade gracefully
        // instead of crashing the whole report. (The hidden-API variant
        // getDataNetworkTypeForSubscriber is NOT used — public property only.)
        val netType = runCatching { tm.dataNetworkType }.getOrNull()
        out.put("networkType", if (netType != null) networkType(netType) else "unknown (READ_PHONE_STATE not granted)")
        runCatching { tm.isNetworkRoaming }.getOrNull()?.let { out.put("roaming", it) }
        out.put("details", sims)
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun signal(tm: TelephonyManager, args: OffloadArgs): NativeOffloadResult {
        val out = JSONObject()
        // [T-lucia-cell-public-api] A5: dataNetworkType needs READ_PHONE_STATE;
        // without it the call throws SecurityException. Degrade gracefully
        // instead of crashing the whole report. (The hidden-API variant
        // getDataNetworkTypeForSubscriber is NOT used — public property only.)
        val netType = runCatching { tm.dataNetworkType }.getOrNull()
        out.put("networkType", if (netType != null) networkType(netType) else "unknown (READ_PHONE_STATE not granted)")
        val info = lastSignal(tm)
        if (info == null) {
            out.put("signal", "unavailable")
            out.put("note", "the OS reports nothing; it refuses without location or in airplane mode")
            return NativeOffloadResult(1, OffloadOutput.formatBody(out.toString(2), args) + "\n")
        }
        out.put("level", info.level) // 0..4, as the OS defines it
        out.put("dbm", info.dbm)
        out.put("asu", info.asuLevel)
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun cells(tm: TelephonyManager, args: OffloadArgs): NativeOffloadResult {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            val res = runBlocking {
                OffloadPermissionManager.requestAndroidPermission(listOf(Manifest.permission.ACCESS_FINE_LOCATION))
            }
            if (res != OffloadPermissionManager.AndroidPermissionResult.GRANTED) {
                return NativeOffloadResult(1, "android-cell: cells needs ACCESS_FINE_LOCATION (permission_denied)\n")
            }
        }
        val all: List<CellInfo> = runCatching { tm.allCellInfo ?: emptyList() }.getOrDefault(emptyList())
        val arr = JSONArray()
        all.forEach { ci ->
            val o = JSONObject()
            o.put("registered", ci.isRegistered)
            o.put("type", ci.javaClass.simpleName)
            val ss: CellSignalStrength? = when (ci) {
                is CellInfoLte -> ci.cellSignalStrength
                is CellInfoGsm -> ci.cellSignalStrength
                is CellInfoNr -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ci.cellSignalStrength else null
                else -> null
            }
            ss?.let { s ->
                o.put("level", s.level)
                o.put("dbm", s.dbm)
                o.put("asu", s.asuLevel)
            }
            arr.put(o)
        }
        val out = JSONObject()
        out.put("count", arr.length())
        out.put("cells", arr)
        out.put("cellInfoSources", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tm.allCellInfo.size else -1)
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun lastSignal(tm: TelephonyManager): CellSignalStrength? {
        val list = runCatching { tm.allCellInfo ?: emptyList() }.getOrDefault(emptyList())
        return list.firstOrNull { it.isRegistered }?.let { ci ->
            when (ci) {
                is CellInfoLte -> ci.cellSignalStrength
                is CellInfoGsm -> ci.cellSignalStrength
                is CellInfoNr -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ci.cellSignalStrength else null
                else -> null
            }
        }
    }

    private fun networkType(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> "unknown"
        else -> "type_$type"
    }

    private companion object {
        const val HELP = """android-cell — cellular state

  android-cell                     SIMs, operator, network type, roaming
  android-cell signal              serving cell level/dBm/asu
  android-cell cells [--fresh]     serving and neighbour cells
"""
    }
}