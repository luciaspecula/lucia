package com.openminis.app.sandbox.offload

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Persistent GATT connections for android-bluetooth.
 *
 * Connections outlive a single CLI call: the agent connects once, then reads,
 * writes and subscribes. Notifications are queued per device and drained by
 * `gatt notifications`, so a watch can wake the agent instead of being polled.
 */
@SuppressLint("MissingPermission")
internal object BluetoothGattManager {

    private class Link(val gatt: BluetoothGatt) {
        val ready = CountDownLatch(1)
        val opDone = ConcurrentHashMap<String, CountDownLatch>()
        val lastValue = ConcurrentHashMap<String, ByteArray>()
        val notifications = mutableListOf<JSONObject>()
        var servicesDiscovered = false
        var mtu = 23
    }

    private val links = ConcurrentHashMap<String, Link>()
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun isConnected(mac: String): Boolean = links[mac]?.servicesDiscovered == true

    fun connect(context: Context, device: BluetoothDevice, timeoutMs: Long): JSONObject {
        val mac = device.address.uppercase()
        links[mac]?.let { existing ->
            if (existing.servicesDiscovered) {
                return JSONObject().put("ok", true).put("already", true).put("mac", mac)
            }
            close(mac)
        }
        val holder = arrayOfNulls<Link>(1)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    holder[0]?.ready?.countDown()
                    links.remove(mac)
                    try { g.close() } catch (_: Throwable) {}
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                holder[0]?.let { it.servicesDiscovered = (status == BluetoothGatt.GATT_SUCCESS); it.ready.countDown() }
            }

            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                @Suppress("DEPRECATION") val v = c.value ?: ByteArray(0)
                finish(mac, c.uuid.toString(), v, status)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION") val v = c.value ?: ByteArray(0)
                val link = links[mac] ?: return
                synchronized(link.notifications) {
                    link.notifications.add(
                        JSONObject()
                            .put("ts", System.currentTimeMillis())
                            .put("uuid", c.uuid.toString())
                            .put("hex", hex(v))
                            .put("text", safeText(v))
                    )
                    while (link.notifications.size > 200) link.notifications.removeAt(0)
                }
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                finish(mac, c.uuid.toString(), ByteArray(0), status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                finish(mac, "cccd:" + d.characteristic.uuid.toString(), ByteArray(0), status)
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) holder[0]?.mtu = mtu
            }
        }

        val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: return JSONObject().put("error", "connect_failed")
        val link = Link(gatt)
        holder[0] = link
        links[mac] = link
        val ok = link.ready.await(timeoutMs, TimeUnit.MILLISECONDS) && link.servicesDiscovered
        if (!ok) { close(mac); return JSONObject().put("error", "timeout_or_discovery_failed") }
        // MTU: без него каждая запись — 20 байт. Просим максимум, сколько дадут.
        runCatching { link.gatt.requestMtu(517) }
        Thread.sleep(120)
        return JSONObject().put("ok", true).put("mac", mac)
            .put("services", link.gatt.services.size).put("mtu", link.mtu)
    }

    private fun finish(mac: String, key: String, value: ByteArray, status: Int) {
        val link = links[mac] ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) link.lastValue[key] = value
        link.lastValue["status:$key"] = byteArrayOf(status.toByte())
        link.opDone.remove(key)?.countDown()
    }

    fun close(mac: String): JSONObject {
        val link = links.remove(mac.uppercase()) ?: return JSONObject().put("ok", true).put("already", true)
        try { link.gatt.disconnect(); link.gatt.close() } catch (_: Throwable) {}
        return JSONObject().put("ok", true)
    }

    fun services(mac: String): JSONObject {
        val link = links[mac.uppercase()] ?: return JSONObject().put("error", "not_connected")
        val arr = JSONArray()
        link.gatt.services.forEach { s ->
            val chars = JSONArray()
            s.characteristics.forEach { c ->
                chars.put(JSONObject().put("uuid", c.uuid.toString()).put("properties", props(c.properties)))
            }
            arr.put(JSONObject().put("uuid", s.uuid.toString()).put("characteristics", chars))
        }
        return JSONObject().put("mac", mac).put("services", arr)
    }

    fun read(mac: String, uuid: String, timeoutMs: Long): JSONObject {
        val link = links[mac.uppercase()] ?: return JSONObject().put("error", "not_connected")
        val c = find(link, uuid) ?: return JSONObject().put("error", "characteristic_not_found")
        val latch = CountDownLatch(1)
        link.opDone[uuid] = latch
        if (!link.gatt.readCharacteristic(c)) return JSONObject().put("error", "read_not_started")
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return JSONObject().put("error", "timeout")
        val v = link.lastValue[uuid] ?: ByteArray(0)
        return JSONObject().put("uuid", uuid).put("hex", hex(v)).put("text", safeText(v)).put("bytes", v.size)
    }

    fun write(mac: String, uuid: String, payload: ByteArray, withResponse: Boolean, timeoutMs: Long): JSONObject {
        val link = links[mac.uppercase()] ?: return JSONObject().put("error", "not_connected")
        val c = find(link, uuid) ?: return JSONObject().put("error", "characteristic_not_found")
        val latch = CountDownLatch(1)
        link.opDone[uuid] = latch
        c.writeType = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                      else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        @Suppress("DEPRECATION") c.value = payload
        if (!link.gatt.writeCharacteristic(c)) return JSONObject().put("error", "write_not_started")
        if (withResponse && !latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return JSONObject().put("error", "timeout")
        return JSONObject().put("ok", true).put("uuid", uuid).put("bytes", payload.size)
    }

    fun subscribe(mac: String, uuid: String, enable: Boolean, timeoutMs: Long): JSONObject {
        val link = links[mac.uppercase()] ?: return JSONObject().put("error", "not_connected")
        val c = find(link, uuid) ?: return JSONObject().put("error", "characteristic_not_found")
        if (!link.gatt.setCharacteristicNotification(c, enable)) return JSONObject().put("error", "notify_failed")
        val d = c.getDescriptor(CCCD) ?: return JSONObject().put("ok", true).put("cccd", false)
        val key = "cccd:$uuid"
        val latch = CountDownLatch(1)
        link.opDone[key] = latch
        @Suppress("DEPRECATION") d.value =
            if (enable) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        link.gatt.writeDescriptor(d)
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return JSONObject().put("ok", true).put("uuid", uuid).put("subscribed", enable)
    }

    fun drain(mac: String, limit: Int): JSONObject {
        val link = links[mac.uppercase()] ?: return JSONObject().put("error", "not_connected")
        val out = JSONArray()
        synchronized(link.notifications) {
            val take = link.notifications.take(limit)
            repeat(take.size) { link.notifications.removeAt(0) }
            take.forEach { out.put(it) }
            return JSONObject().put("mac", mac).put("count", out.length())
                .put("notifications", out).put("pending", link.notifications.size)
        }
    }

    private fun find(link: Link, uuid: String): BluetoothGattCharacteristic? {
        val u = runCatching { UUID.fromString(uuid) }.getOrNull() ?: return null
        link.gatt.services.forEach { s -> s.getCharacteristic(u)?.let { return it } }
        return null
    }

    private fun props(p: Int): JSONArray {
        val a = JSONArray()
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) a.put("read")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) a.put("write")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) a.put("write_no_response")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) a.put("notify")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) a.put("indicate")
        return a
    }

    /** Полезная нагрузка одной записи: MTU минус 3 байта ATT-заголовка. */
    fun chunkSize(mac: String): Int = ((links[mac.uppercase()]?.mtu ?: 23) - 3).coerceIn(20, 512)

    /**
     * Пишет кадрами по MTU, последовательно и с подтверждением.
     * Транспорт сам режет поток — кодек об этом не знает, как TCP не знает про приложения.
     */
    fun writeChunked(mac: String, uuid: String, payload: ByteArray, timeoutMs: Long): JSONObject {
        val size = chunkSize(mac)
        if (payload.size <= size) return write(mac, uuid, payload, true, timeoutMs)
        var offset = 0
        var parts = 0
        while (offset < payload.size) {
            val end = minOf(offset + size, payload.size)
            val r = write(mac, uuid, payload.copyOfRange(offset, end), true, timeoutMs)
            if (!r.optBoolean("ok")) return r.put("sent_bytes", offset).put("parts", parts)
            offset = end
            parts++
        }
        return JSONObject().put("ok", true).put("uuid", uuid).put("bytes", payload.size).put("parts", parts)
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun safeText(b: ByteArray): String =
        if (b.all { it in 32..126 || it == 10.toByte() || it == 13.toByte() || it == 9.toByte() })
            String(b, Charsets.US_ASCII) else ""
}
