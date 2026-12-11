package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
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
     * Previous message's stamp and id→position lookups, without an O(n) scan
     * per row: one immutable snapshot per list instance, rebuilt only when the
     * transcript list identity changes. A single holder (instead of separate
     * volatile fields) also removes the torn-read window between the cached
     * list and the cached maps.
     */
    private class Cache(
        val list: List<ChatMessage>,
        val prev: Map<String, Long>,
        val indexById: Map<String, Int>,
    )

    @Volatile private var cache: Cache? = null

    private fun cacheFor(messages: List<ChatMessage>): Cache {
        val c = cache
        if (c != null && c.list === messages) return c
        val prev = HashMap<String, Long>(messages.size * 2)
        val index = HashMap<String, Int>(messages.size * 2)
        var last: Long? = null
        for ((i, msg) in messages.withIndex()) {
            val t = msg.createdAt ?: msg.completedAt
            if (t != null) { prev[msg.id] = last ?: 0L; last = t }
            index[msg.id] = i
        }
        val nc = Cache(messages, prev, index)
        cache = nc
        return nc
    }

    fun prevOf(messages: List<ChatMessage>, id: String): Long? {
        val v = cacheFor(messages).prev[id] ?: return null
        return if (v == 0L) null else v
    }

    /** O(1) id→message lookup for row renderers (was a per-row firstOrNull scan). */
    fun messageOf(messages: List<ChatMessage>, id: String): ChatMessage? {
        val i = cacheFor(messages).indexById[id] ?: return null
        return messages.getOrNull(i)
    }

    /** O(1) id→index lookup; -1 when absent (same contract as indexOfFirst). */
    fun indexOf(messages: List<ChatMessage>, id: String): Int =
        cacheFor(messages).indexById[id] ?: -1

    /**
     * Local calendar day bucket. Same instant→day mapping a Calendar's
     * (YEAR, DAY_OF_YEAR) pair gives, without allocating two Calendar
     * instances per call — this runs per visible header per stream tick.
     * getOffset(millis) keeps DST transitions on the correct side.
     */
    private fun localDay(millis: Long): Long {
        val offset = java.util.TimeZone.getDefault().getOffset(millis)
        return Math.floorDiv(millis + offset, 86_400_000L)
    }

    /** True when [prev] is missing or falls on another calendar day. */
    fun isFirstOfDay(millis: Long, prev: Long?): Boolean {
        if (prev == null) return true
        return localDay(millis) != localDay(prev)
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
