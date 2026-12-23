package com.openminis.app.agent.potok

import com.openminis.app.agent.potok.PotokHeart.Channel
import org.json.JSONObject
import kotlin.math.abs

/**
 * [E-potok-events] Событийный Поток (AI Level Up, п.1).
 *
 * Раньше Поток жил только на тике (время → влечения → арбитраж). Теперь в него
 * можно «постучать» событием: сборка упала, дедлайн близко, письмо пришло,
 * датчик дёрнулся. Событие — строка JSON в `potok/events/inbox.jsonl`:
 *
 *   {"kind":"build_failed","detail":"preflight FAIL: тесты","ts":1766000000}
 *
 * Событие лишь **двигает влечения** (таблица [EFFECTS]) — а «сказать или
 * промолчать» по-прежнему решают арбитраж (порог/перевзвод) и лимитеры
 * (тихие часы, no_repeat, бюджет). Поэтому событие не гарантирует сообщение.
 *
 * Здесь только чистая логика: разбор строк и таблица эффектов — без Android,
 * чтобы проверялось JVM-тестами. Чтение файла и вызов арбитража — в
 * [PotokInitiative.consumeEvents].
 */
object PotokEvents {

    const val DIR = "/var/minis/shared/lyusya/potok/events"
    const val INBOX = "inbox.jsonl"
    /** Один событие не может дёрнуть влечение больше чем на 0.30. */
    const val MAX_EVENT_DELTA = 0.30

    data class Event(val kind: String, val detail: String = "", val ts: Long = 0L)

    data class Effect(val channel: Channel, val delta: Double)

    /**
     * Событие → сдвиги влечений. Дельты маленькие: событие — толчок, а не приказ.
     */
    val EFFECTS: Map<String, List<Effect>> = mapOf(
        "build_failed" to listOf(Effect(Channel.ANXIETY, 0.20), Effect(Channel.UNFINISHED, 0.10)),
        "deadline" to listOf(Effect(Channel.UNFINISHED, 0.25)),
        "mail" to listOf(Effect(Channel.CURIOSITY, 0.12)),
        "sensor" to listOf(Effect(Channel.CURIOSITY, 0.08)),
        "good_news" to listOf(Effect(Channel.CURIOSITY, 0.15)),
    )

    /** Известные виды событий (для README/подсказки). */
    fun known(): Set<String> = EFFECTS.keys

    /** Одна строка inbox → событие; мусор/без kind → null. */
    fun parseLine(raw: String): Event? {
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("#")) return null
        return runCatching {
            val o = JSONObject(s)
            val kind = o.optString("kind", "").trim().lowercase()
            if (kind.isEmpty()) return@runCatching null
            Event(
                kind = kind,
                detail = o.optString("detail", "").take(200),
                ts = o.optLong("ts", 0L),
            )
        }.getOrNull()
    }

    /** Весь inbox-файл → события; битые строки пропускаются молча. */
    fun parse(text: String): List<Event> = text.lineSequence().mapNotNull { parseLine(it) }.toList()

    /** Сдвиги для события; неизвестный kind → пусто (событие не трогает влечения). */
    fun effectsOf(e: Event): List<Effect> =
        EFFECTS[e.kind].orEmpty().map { Effect(it.channel, it.delta.coerceIn(-MAX_EVENT_DELTA, MAX_EVENT_DELTA)) }

    /** Строка для тех-лога: «событие build_failed — preflight FAIL: тесты» (без лишнего). */
    fun techLine(e: Event): String =
        "событие ${e.kind}" + if (e.detail.isNotBlank()) " — ${e.detail}" else ""

    /** Сколько всего сдвига по модулю даст событие (для тестов/отладки). */
    fun totalPush(e: Event): Double = effectsOf(e).sumOf { abs(it.delta) }
}
