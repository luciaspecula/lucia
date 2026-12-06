package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Lucia wave 8.7: «/3» in the top-left of the chat bar.
 *
 * Not a prefix stamped on messages — a regular code stops being a signal and
 * becomes decoration. This is the cheatsheet within reach at the moment of
 * reading, which is when it is actually needed.
 */
@Composable
fun ThirdProtocolLink(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text = "/3",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
