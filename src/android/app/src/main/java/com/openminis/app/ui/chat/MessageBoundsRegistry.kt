package com.openminis.app.ui.chat

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Rect

/**
 * Per-conversation registry of currently-laid-out message bounds. Lets the
 * outer [androidx.compose.foundation.text.selection.SelectionContainer]'s
 * custom [androidx.compose.ui.platform.TextToolbar] look up which message
 * a selection rect belongs to so it can offer "Copy Markdown" / "Copy Rich
 * Text" of the originating message's full markdown.
 *
 * The registry is keyed by message id and stores the message's bounds in
 * window coordinates plus a snapshot of its joined markdown source. Each
 * `AssistantMessageView` writes into the registry via `onGloballyPositioned`
 * and clears its entry on dispose.
 *
 * Lookup picks the message whose bounds vertically contain the y-center of
 * the query rect — selection rects are typically short horizontal ranges,
 * but they cleanly belong to a single message in the y axis. When no entry
 * matches (cross-message selection or a rect that misses everything) the
 * lookup returns null and the caller falls back to the system Copy bar
 * behavior.
 *
 * [T-wave-d2-alloc] `onGloballyPositioned` fires on EVERY scroll frame for
 * every visible tracked row, so the write path must not allocate: entries
 * are mutable holders updated in place, and the (messageId, slotKey) Pair
 * key is built once per row by the caller ([BoundsTrackedBlock] remembers
 * it) instead of per frame. Only the vertical extent is stored — that is
 * all [markdownAt] ever reads.
 */
class MessageBoundsRegistry {
    /**
     * One slot per (messageId, slotKey) so a message that flattens into
     * multiple LazyColumn items (text block + tool pills + ...) can register
     * each piece independently. The markdown is the message-wide markdown,
     * shared across all of that message's slots.
     *
     * Mutable so a scroll frame updates the existing holder instead of
     * allocating a replacement; never escapes the registry.
     */
    private class Entry(var top: Float, var bottom: Float, var markdown: String)

    // Single insertion-ordered map (same iteration order the previous
    // Pair-keyed data-class version had) — lookup semantics unchanged.
    private val entries = mutableMapOf<Pair<String, String>, Entry>()

    /** Stable key for a slot; callers remember it once per row. */
    fun key(messageId: String, slotKey: String): Pair<String, String> = messageId to slotKey

    fun put(messageId: String, slotKey: String, bounds: Rect, markdown: String) {
        put(messageId to slotKey, bounds.top, bounds.bottom, markdown)
    }

    /**
     * Allocation-free hot path: [key] is remembered by the caller, [top]/
     * [bottom] come from `positionInWindow()` (an Offset value class) plus
     * the node height — no Rect, no Pair, no Entry churn per scroll frame.
     */
    fun put(key: Pair<String, String>, top: Float, bottom: Float, markdown: String) {
        val existing = entries[key]
        if (existing == null) {
            entries[key] = Entry(top, bottom, markdown)
        } else {
            existing.top = top
            existing.bottom = bottom
            existing.markdown = markdown
        }
    }

    fun remove(messageId: String, slotKey: String) {
        entries.remove(messageId to slotKey)
    }

    fun remove(key: Pair<String, String>) {
        entries.remove(key)
    }

    /**
     * Find the markdown for the message whose bounds vertically contain
     * [rect]'s y-center. Returns null if no slot matches.
     */
    fun markdownAt(rect: Rect): String? {
        val y = (rect.top + rect.bottom) / 2f
        for (entry in entries.values) {
            if (y >= entry.top && y <= entry.bottom) return entry.markdown
        }
        return null
    }

    /**
     * Direct messageId → markdown lookup, used by the MinisTextKit selection
     * toolbar so it can resolve the parent message's source even when both
     * selection endpoints' shards have scrolled out of the viewport. Falls
     * back to any registered slot for that message (any slot's markdown ==
     * the message-wide joined markdown by construction in buildFlatChatItems).
     */
    fun markdownFor(messageId: String): String? {
        for ((key, entry) in entries) {
            if (key.first == messageId) return entry.markdown
        }
        return null
    }
}

val LocalMessageBoundsRegistry = compositionLocalOf<MessageBoundsRegistry?> { null }