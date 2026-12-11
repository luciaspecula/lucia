package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Lucia wave 8.2: say so when the message was not asked for.
 *
 * A scheduled fire arrives as a user-role envelope carrying `<scheduled_task`;
 * the reply that follows is the agent speaking on its own. Without a mark it
 * looks identical to an answer, and "she wrote first" quietly becomes "she
 * answered something" — which is a different relationship.
 *
 * Detection reads the transcript, not a new DB column: no migration, and it
 * stays correct for messages written before this feature existed.
 */
object MessageOrigin {

    private const val FIRE_TAG = "<scheduled_task"
    private const val CALLBACK_TAG = "<agent_callback"

    /** True when the nearest preceding user turn was a scheduled fire. */
    fun selfInitiated(messages: List<ChatMessage>, assistantId: String): Boolean {
        // [T-wave-d2-alloc] O(1) via the transcript index MessageStamp already
        // rebuilds once per list instance — was an O(n) indexOfFirst per
        // visible header per stream tick.
        val idx = MessageStamp.indexOf(messages, assistantId)
        if (idx < 0) return false
        for (i in idx - 1 downTo 0) {
            val m = messages[i]
            if (m.role != "user") continue
            val c = m.content
            return c.contains(FIRE_TAG) && !c.contains(CALLBACK_TAG)
        }
        return false
    }
}

@Composable
fun SelfInitiatedBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(start = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "✳",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
        Text(
            text = " написала сама",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(start = 3.dp),
        )
    }
}
