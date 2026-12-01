package com.openminis.app.wrist

import android.bluetooth.BluetoothAdapter
import android.content.Context
import com.openminis.app.sandbox.offload.BluetoothGattManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Транспорт: только «передать байты» и «принять байты».
 *
 * Ничего не знает о смысле кадра. Новый способ связи (USB, второй BLE-профиль,
 * Wi-Fi у других часов) добавляется как ещё одна реализация — протокол не меняется.
 */
interface WristTransport {
    val name: String
    /** Может ли сам принимать без опроса (подписка/реклама) или только по запросу. */
    val pushCapable: Boolean
    fun open(): Boolean
    fun send(bytes: ByteArray): Boolean
    /** Забрать накопленное; пустой список, если ничего нет. */
    fun receive(limit: Int = 50): List<ByteArray>
    fun close()
    fun info(): JSONObject
}

/**
 * BLE GATT: подключение живёт между вызовами, уведомления копятся в очередь.
 * UUID характеристик берутся из профиля устройства, а не зашиваются в код.
 */
class GattTransport(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    private val mac: String,
    private val writeUuid: String,
    private val notifyUuid: String?,
) : WristTransport {
    override val name = "gatt"
    override val pushCapable = notifyUuid != null

    override fun open(): Boolean {
        if (BluetoothGattManager.isConnected(mac)) return true
        val device = runCatching { adapter.getRemoteDevice(mac) }.getOrNull() ?: return false
        val r = BluetoothGattManager.connect(context, device, 8000)
        if (!r.optBoolean("ok")) return false
        notifyUuid?.let { BluetoothGattManager.subscribe(mac, it, true, 5000) }
        return true
    }

    override fun send(bytes: ByteArray): Boolean =
        BluetoothGattManager.write(mac, writeUuid, bytes, withResponse = false, timeoutMs = 5000)
            .optBoolean("ok")

    override fun receive(limit: Int): List<ByteArray> {
        val u = notifyUuid ?: return emptyList()
        val r = BluetoothGattManager.drain(mac, limit)
        val arr = r.optJSONArray("notifications") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val hex = arr.getJSONObject(i).optString("hex")
            runCatching {
                ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            }.getOrNull()
        }
    }

    override fun close() { BluetoothGattManager.close(mac) }

    override fun info(): JSONObject = JSONObject()
        .put("transport", name).put("mac", mac)
        .put("write_uuid", writeUuid).put("notify_uuid", notifyUuid ?: JSONObject.NULL)
        .put("connected", BluetoothGattManager.isConnected(mac))
}

/**
 * HTTP: часы сами держат сервер (наша плата ESP32-S3 умеет), агент приходит к ним.
 * Годится для Wi-Fi-часов любого производителя, у которых есть свой API.
 */
class HttpTransport(
    private val base: String,
    private val token: String?,
    private val sayPath: String = "/say",
    private val eventsPath: String = "/events",
) : WristTransport {
    override val name = "http"
    override val pushCapable = false
    private var since = 0L

    override fun open(): Boolean = runCatching { request("GET", "/status", null) != null }.getOrDefault(false)

    override fun send(bytes: ByteArray): Boolean {
        val body = JSONObject().put("text", bytes.toString(Charsets.UTF_8)).toString()
        return runCatching { request("POST", sayPath, body) != null }.getOrDefault(false)
    }

    override fun receive(limit: Int): List<ByteArray> {
        val raw = request("GET", "$eventsPath?since=$since", null) ?: return emptyList()
        val arr = JSONObject(raw).optJSONArray("events") ?: return emptyList()
        val out = mutableListOf<ByteArray>()
        for (i in 0 until minOf(arr.length(), limit)) {
            val e = arr.getJSONObject(i)
            since = maxOf(since, e.optLong("id"))
            out.add(e.toString().toByteArray(Charsets.UTF_8))
        }
        return out
    }

    override fun close() {}

    override fun info(): JSONObject = JSONObject().put("transport", name).put("base", base)

    private fun request(method: String, path: String, body: String?): String? {
        val conn = (URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5000
            readTimeout = 8000
            token?.let { setRequestProperty("X-Token", it) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode / 100 != 2) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Throwable) { null } finally { conn.disconnect() }
    }
}

/**
 * Только чтение: устройство кричит состояние в рекламных пакетах BLE.
 * Дёшево по энергии и не требует соединения — но канал односторонний.
 */
class AdvertisingTransport(
    private val read: (String) -> ByteArray?,
    private val companyId: String,
) : WristTransport {
    override val name = "ble-adv"
    override val pushCapable = true
    override fun open() = true
    override fun send(bytes: ByteArray) = false
    override fun receive(limit: Int): List<ByteArray> = listOfNotNull(read(companyId))
    override fun close() {}
    override fun info(): JSONObject = JSONObject().put("transport", name).put("company_id", companyId).put("writable", false)
}

object WristTransports {
    /** Строит транспорт по профилю. Новый тип добавляется одной веткой. */
    fun build(context: Context, adapter: BluetoothAdapter?, profile: WristProfile): WristTransport? =
        when (profile.transport) {
            "gatt" -> adapter?.let {
                GattTransport(context, it, profile.address,
                    profile.params["write_uuid"] ?: return null,
                    profile.params["notify_uuid"])
            }
            "http" -> HttpTransport(
                profile.address,
                profile.params["token"],
                profile.params["say_path"] ?: "/say",
                profile.params["events_path"] ?: "/events",
            )
            else -> null
        }
}
