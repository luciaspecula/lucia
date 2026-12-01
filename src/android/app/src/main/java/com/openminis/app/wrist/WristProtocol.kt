package com.openminis.app.wrist

import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * Протокол общения с носимым устройством — отдельно от транспорта.
 *
 * Транспорт (GATT, реклама BLE, HTTP, USB) умеет только «передать байты» и
 * «принять байты». Что эти байты значат — решает кодек. Часы другого makers
 * могут говорить иначе: добавляется кодек и профиль, транспорт не трогается.
 */

/** Один кадр: тип, идентификатор, полезная нагрузка. */
data class Frame(
    val type: String,
    val id: Long = 0,
    val payload: Map<String, Any?> = emptyMap(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("t", type)
        if (id != 0L) o.put("id", id)
        payload.forEach { (k, v) -> o.put(k, v) }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Frame {
            val map = mutableMapOf<String, Any?>()
            o.keys().forEach { k -> if (k != "t" && k != "id") map[k] = o.get(k) }
            return Frame(o.optString("t", "?"), o.optLong("id", 0), map)
        }
    }
}

interface WristCodec {
    val name: String
    val version: Int
    fun encode(frame: Frame): ByteArray
    /** Возвращает null, если кадр ещё не полный (транспорт отдаёт куски). */
    fun decode(bytes: ByteArray): Frame?
}

/**
 * v1: JSON, одна строка на кадр, разделитель — \n.
 * Читаемо глазами, отлаживается без осциллографа. Дороже по байтам.
 */
class JsonLineCodec : WristCodec {
    override val name = "jsonl"
    override val version = 1
    override fun encode(frame: Frame): ByteArray = (frame.toJson().toString() + "\n").toByteArray(Charsets.UTF_8)
    override fun decode(bytes: ByteArray): Frame? {
        val s = bytes.toString(Charsets.UTF_8).trim()
        if (s.isEmpty() || !s.startsWith("{")) return null
        return runCatching { Frame.fromJson(JSONObject(s)) }.getOrNull()
    }
}

/**
 * v2: компактный TLV для узких каналов (реклама BLE — 20–30 байт).
 *
 *   [0]    версия (2)
 *   [1]    тип кадра (см. TYPES)
 *   [2..3] id, uint16 LE
 *   [4]    длина полезной нагрузки
 *   [5..]  нагрузка: пары (ключ-байт, длина-байт, значение)
 *
 * Ключи — однобуквенные: t=текст, p=процент, s=состояние, a=действие.
 */
class TlvCodec : WristCodec {
    override val name = "tlv"
    override val version = 2

    override fun encode(frame: Frame): ByteArray {
        val body = ByteBuffer.allocate(256)
        frame.payload.forEach { (k, v) ->
            val key = k.firstOrNull()?.code?.toByte() ?: return@forEach
            val value = when (v) {
                is Number -> byteArrayOf(v.toInt().toByte())
                is Boolean -> byteArrayOf(if (v) 1 else 0)
                else -> v.toString().toByteArray(Charsets.UTF_8)
            }
            if (body.remaining() < value.size + 2) return@forEach
            body.put(key).put(value.size.toByte()).put(value)
        }
        val payload = body.array().copyOf(body.position())
        val out = ByteBuffer.allocate(5 + payload.size)
        out.put(version.toByte())
        out.put((TYPES[frame.type] ?: 0).toByte())
        out.put((frame.id and 0xFF).toByte()).put(((frame.id shr 8) and 0xFF).toByte())
        out.put(payload.size.toByte())
        out.put(payload)
        return out.array()
    }

    override fun decode(bytes: ByteArray): Frame? {
        if (bytes.size < 5 || bytes[0].toInt() != version) return null
        val type = NAMES[bytes[1].toInt()] ?: return null
        val id = (bytes[2].toInt() and 0xFF) or ((bytes[3].toInt() and 0xFF) shl 8)
        val len = bytes[4].toInt() and 0xFF
        if (bytes.size < 5 + len) return null
        val map = mutableMapOf<String, Any?>()
        var i = 5
        while (i < 5 + len - 1) {
            val key = bytes[i].toInt().toChar().toString()
            val n = bytes[i + 1].toInt() and 0xFF
            if (i + 2 + n > 5 + len) break
            val raw = bytes.copyOfRange(i + 2, i + 2 + n)
            map[key] = if (n == 1) raw[0].toInt() and 0xFF else raw.toString(Charsets.UTF_8)
            i += 2 + n
        }
        return Frame(type, id.toLong(), map)
    }

    private companion object {
        val TYPES = mapOf("say" to 1, "tap" to 2, "battery" to 3, "state" to 4, "boot" to 5, "ack" to 6)
        val NAMES = TYPES.entries.associate { (k, v) -> v to k }
    }
}

object WristCodecs {
    private val all = listOf(JsonLineCodec(), TlvCodec())
    fun byName(name: String): WristCodec? = all.firstOrNull { it.name == name }
    fun names(): List<String> = all.map { it.name }
}
