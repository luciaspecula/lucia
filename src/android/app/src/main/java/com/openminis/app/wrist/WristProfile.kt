package com.openminis.app.wrist

import android.bluetooth.BluetoothAdapter
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Профиль устройства: чем говорить и по какому транспорту.
 *
 * Хранится JSON-файлом, а не в коде. Новые часы = новая запись в файле.
 * Ни транспорт, ни кодек при этом не переписываются.
 *
 * {
 *   "name": "watch-esp32",
 *   "transport": "gatt",              // gatt | http | ble-adv
 *   "address": "AA:BB:CC:DD:EE:FF",   // MAC или base URL
 *   "codec": "tlv",                   // jsonl | tlv | свой
 *   "params": { "write_uuid": "…", "notify_uuid": "…" },
 *   "caps": ["display", "tap", "battery", "imu"]
 * }
 */
data class WristProfile(
    val name: String,
    val transport: String,
    val address: String,
    val codec: String,
    val params: Map<String, String> = emptyMap(),
    val caps: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("transport", transport).put("address", address).put("codec", codec)
        .put("params", JSONObject(params as Map<*, *>))
        .put("caps", JSONArray(caps))

    companion object {
        fun fromJson(o: JSONObject): WristProfile {
            val p = mutableMapOf<String, String>()
            o.optJSONObject("params")?.let { po -> po.keys().forEach { p[it] = po.optString(it) } }
            val caps = mutableListOf<String>()
            o.optJSONArray("caps")?.let { a -> for (i in 0 until a.length()) caps.add(a.getString(i)) }
            return WristProfile(
                o.optString("name", "device"),
                o.optString("transport", "gatt"),
                o.optString("address", ""),
                o.optString("codec", "jsonl"),
                p, caps,
            )
        }
    }
}

/** Реестр профилей на диске. Правится руками или через CLI, код не трогается. */
class WristProfiles(private val file: File) {
    private val cache = ConcurrentHashMap<String, WristProfile>()

    init { reload() }

    fun reload() {
        cache.clear()
        if (!file.exists()) return
        runCatching {
            val arr = JSONObject(file.readText()).optJSONArray("devices") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val p = WristProfile.fromJson(arr.getJSONObject(i))
                cache[p.name] = p
            }
        }
    }

    fun all(): List<WristProfile> = cache.values.sortedBy { it.name }
    fun get(name: String): WristProfile? = cache[name]

    fun put(p: WristProfile) {
        cache[p.name] = p
        save()
    }

    fun remove(name: String): Boolean {
        val had = cache.remove(name) != null
        if (had) save()
        return had
    }

    private fun save() {
        val arr = JSONArray()
        all().forEach { arr.put(it.toJson()) }
        file.parentFile?.mkdirs()
        file.writeText(JSONObject().put("version", 1).put("devices", arr).toString(2))
    }
}

/**
 * Шина: профиль → кодек → транспорт и обратно.
 * Единственное место, где слои соединяются; каждый из них заменяем по отдельности.
 */
class WristBus(
    private val context: Context,
    private val adapter: BluetoothAdapter?,
    private val profiles: WristProfiles,
) {
    private val open = ConcurrentHashMap<String, WristTransport>()

    fun send(device: String, frame: Frame): JSONObject {
        val p = profiles.get(device) ?: return JSONObject().put("error", "unknown_device")
        val codec = WristCodecs.byName(p.codec) ?: return JSONObject().put("error", "unknown_codec")
        val t = open.getOrPut(device) {
            WristTransports.build(context, adapter, p) ?: return JSONObject().put("error", "unsupported_transport")
        }
        if (!t.open()) return JSONObject().put("error", "open_failed")
        val ok = t.send(codec.encode(frame))
        return JSONObject().put("ok", ok).put("device", device).put("codec", codec.name).put("transport", t.name)
    }

    fun receive(device: String, limit: Int = 50): JSONObject {
        val p = profiles.get(device) ?: return JSONObject().put("error", "unknown_device")
        val codec = WristCodecs.byName(p.codec) ?: return JSONObject().put("error", "unknown_codec")
        val t = open.getOrPut(device) {
            WristTransports.build(context, adapter, p) ?: return JSONObject().put("error", "unsupported_transport")
        }
        if (!t.open()) return JSONObject().put("error", "open_failed")
        val frames = JSONArray()
        t.receive(limit).forEach { raw -> codec.decode(raw)?.let { frames.put(it.toJson()) } }
        return JSONObject().put("device", device).put("count", frames.length()).put("frames", frames)
    }

    fun close(device: String) { open.remove(device)?.close() }

    fun info(): JSONObject {
        val arr = JSONArray()
        profiles.all().forEach { p ->
            arr.put(p.toJson().put("codec_known", WristCodecs.byName(p.codec) != null))
        }
        return JSONObject().put("devices", arr).put("codecs", JSONArray(WristCodecs.names()))
    }
}
