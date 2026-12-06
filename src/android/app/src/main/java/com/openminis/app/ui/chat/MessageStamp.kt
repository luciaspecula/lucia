package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Lucia wave 8.6: a stamp before every message.
 *
 * `[HH:mm]` normally, `[yy.MM.dd.HH:mm]` for the first message of a day — the
 * transcript is read days later, and "21:40" alone stops meaning anything once
 * the conversation spans a week.
 *
 * The label is deliberately quiet: small, low-contrast, no icon. It answers
 * "when", it does not compete with the message.
 */
object MessageStamp {

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
    private val dayFmt = SimpleDateFormat("yy.MM.dd.HH:mm", Locale.US)

    fun format(millis: Long, firstOfDay: Boolean): String =
        "[" + (if (firstOfDay) dayFmt else timeFmt).format(Date(millis)) + "]"


    /**
     * Previous message's stamp, without an O(n) scan per row: the map is built
     * once per list instance and reused while the transcript recomposes.
     */
    @Volatile private var cachedList: List<ChatMessage>? = null
    @Volatile private var cachedPrev: Map<String, Long> = emptyMap()

    fun prevOf(messages: List<ChatMessage>, id: String): Long? {
        if (cachedList !== messages) {
            val m = HashMap<String, Long>(messages.size * 2)
            var last: Long? = null
            for (msg in messages) {
                val t = msg.createdAt ?: msg.completedAt
                if (t != null) { m[msg.id] = last ?: 0L; last = t }
            }
            cachedPrev = m
            cachedList = messages
        }
        val v = cachedPrev[id] ?: return null
        return if (v == 0L) null else v
    }

    /** True when [prev] is missing or falls on another calendar day. */
    fun isFirstOfDay(millis: Long, prev: Long?): Boolean {
        if (prev == null) return true
        val a = Calendar.getInstance().apply { timeInMillis = millis }
        val b = Calendar.getInstance().apply { timeInMillis = prev }
        return a.get(Calendar.YEAR) != b.get(Calendar.YEAR) ||
            a.get(Calendar.DAY_OF_YEAR) != b.get(Calendar.DAY_OF_YEAR)
    }
}

@Composable
fun MessageTimeLabel(millis: Long?, firstOfDay: Boolean, modifier: Modifier = Modifier) {
    if (millis == null || millis <= 0L) return
    Text(
        text = MessageStamp.format(millis, firstOfDay),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        modifier = modifier.padding(start = 4.dp, top = 2.dp, bottom = 1.dp),
    )
}
