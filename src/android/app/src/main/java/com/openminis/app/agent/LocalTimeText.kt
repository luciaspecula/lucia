package com.openminis.app.agent

import java.time.LocalTime
import java.util.Locale

/**
 * [T-android-prompt-clock] Время суток для системного промпта.
 *
 * Денис 17.12: Люся написала «Пусть вечер будет спокойным» утром — в промпте
 * была дата и часовой пояс, но не было времени вовсе, и модель фантазировала.
 *
 * Строка добавляется в конец промпта («Runtime context»), не в начало: голова
 * промпта должна оставаться байт-стабильной, иначе префиксный кэш провайдера
 * разваливается на каждой смене минуты (это уже проходили до T122).
 */
object LocalTimeText {

    /** Слово для часа суток: 5–11 утро, 12–16 день, 17–22 вечер, 23–4 ночь. */
    fun partOfDay(hour: Int): String = when (hour) {
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        in 17..22 -> "evening"
        else -> "night"
    }

    /** Строка для Runtime context: «- Current time: 09:14 local (morning)». */
    fun line(now: LocalTime = LocalTime.now()): String = String.format(
        Locale.US,
        "- Current time: %02d:%02d local (%s)",
        now.hour, now.minute, partOfDay(now.hour),
    )
}
