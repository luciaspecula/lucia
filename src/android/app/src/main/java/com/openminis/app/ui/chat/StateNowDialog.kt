package com.openminis.app.ui.chat

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.agent.SilenceDecision
import com.openminis.app.agent.potok.PotokHeart
import com.openminis.app.diary.DiaryStore
import com.openminis.app.scheduled.ScheduledTaskStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lucia wave 8.4: "what's with me now" — a console-style state window opened
 * from the chat header. No previews, no images: just the raw fields of the
 * inner life, read lazily on open.
 *
 * Sources (all read on IO, none of them blocks composition):
 *  - drives:   PotokHeart.get(ctx).snapshot() — SharedPreferences-backed model
 *  - dream:    DiaryStore.list(kind = DREAM, limit = 1)
 *  - outside:  DiaryStore.list(kind = WORLD, limit = 1)
 *  - initiative: nearest ScheduledTask.nextTriggerMs() among enabled tasks
 *    whose label mentions Инициатива / Поток / initiative / potok
 *  - silence:  SilenceDecision.journal(1) — last declared reason + ts
 */

private data class StateNowData(
    val drivesLine: String,
    val dream: DiaryStore.Entry?,
    val world: DiaryStore.Entry?,
    val initiativeInMin: Long?,
    val silenceReason: String?,
    val silenceTs: Long?,
)

private suspend fun loadStateNow(context: Context): StateNowData = withContext(Dispatchers.IO) {
    val heart = runCatching { PotokHeart.get(context).snapshot() }.getOrNull()
    val drivesLine = if (heart == null) "—" else listOf(
        "curiosity", "anxiety", "social", "unfinished", "fatigue",
    ).joinToString("  ") { key -> "$key=${"%.2f".format(Locale.US, heart.optDouble(key, 0.0))}" }

    val diary = runCatching { DiaryStore(context) }.getOrNull()
    val dream = diary?.let { runCatching { it.list(kind = DiaryStore.Kind.DREAM, limit = 1).firstOrNull() }.getOrNull() }
    val world = diary?.let { runCatching { it.list(kind = DiaryStore.Kind.WORLD, limit = 1).firstOrNull() }.getOrNull() }
    runCatching { diary?.close() }

    val now = System.currentTimeMillis()
    val nextInitiativeMs = runCatching {
        ScheduledTaskStore(context).all()
            .filter { t ->
                t.enabled && listOf("инициатива", "поток", "initiative", "potok")
                    .any { t.label.contains(it, ignoreCase = true) }
            }
            .mapNotNull { it.nextTriggerMs(now) }
            .minOrNull()
    }.getOrNull()
    val initiativeInMin = nextInitiativeMs?.let {
        ((it - now + 59_999L) / 60_000L).coerceAtLeast(0L)
    }

    val lastSilence = runCatching {
        SilenceDecision.init(context)
        SilenceDecision.journal(1).optJSONObject(0)
    }.getOrNull()

    StateNowData(
        drivesLine = drivesLine,
        dream = dream,
        world = world,
        initiativeInMin = initiativeInMin,
        silenceReason = lastSilence?.optString("reason")?.takeIf { it.isNotBlank() },
        silenceTs = lastSilence?.optLong("ts")?.takeIf { it > 0L },
    )
}

private fun formatTs(ts: Long): String =
    SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(ts))

private fun clipBody(body: String, limit: Int = 200): String {
    val flat = body.replace('\n', ' ').trim()
    return if (flat.length > limit) flat.take(limit) + "…" else flat
}

@Composable
fun StateNowDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Lazy: nothing is read until the dialog is actually composed (opened).
    var data by remember { mutableStateOf<StateNowData?>(null) }
    LaunchedEffect(Unit) { data = loadStateNow(context) }

    val bg = Color(0xFF101418)
    val labelColor = Color(0xFF7F9C8F)
    val valueColor = Color(0xFFB8C4BE)
    val mono = FontFamily.Monospace

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(10.dp),
        containerColor = bg,
        title = {
            Text(
                text = stringResource(R.string.state_now_title),
                fontFamily = mono,
                fontSize = 15.sp,
                color = valueColor,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                val d = data
                if (d == null) {
                    Text(
                        text = stringResource(R.string.state_now_loading),
                        fontFamily = mono,
                        fontSize = 12.sp,
                        color = labelColor,
                    )
                } else {
                    StateNowField(stringResource(R.string.state_now_drives), d.drivesLine, mono, labelColor, valueColor)
                    StateNowEntryField(
                        label = stringResource(R.string.state_now_dream),
                        entry = d.dream,
                        mono = mono, labelColor = labelColor, valueColor = valueColor,
                    )
                    StateNowEntryField(
                        label = stringResource(R.string.state_now_world),
                        entry = d.world,
                        mono = mono, labelColor = labelColor, valueColor = valueColor,
                    )
                    StateNowField(
                        label = stringResource(R.string.state_now_initiative),
                        value = d.initiativeInMin?.let { stringResource(R.string.state_now_in_minutes, it) }
                            ?: stringResource(R.string.state_now_no_initiative),
                        mono = mono, labelColor = labelColor, valueColor = valueColor,
                    )
                    StateNowField(
                        label = stringResource(R.string.state_now_silence),
                        value = d.silenceReason?.let { reason ->
                            reason + (d.silenceTs?.let { "  [${formatTs(it)}]" } ?: "")
                        } ?: stringResource(R.string.state_now_none),
                        mono = mono, labelColor = labelColor, valueColor = valueColor,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.common_close),
                    fontFamily = mono,
                    color = labelColor,
                )
            }
        },
    )
}

@Composable
private fun StateNowField(
    label: String,
    value: String,
    mono: FontFamily,
    labelColor: Color,
    valueColor: Color,
) {
    Text(
        text = "$label:",
        fontFamily = mono,
        fontSize = 11.sp,
        color = labelColor,
        modifier = Modifier.padding(top = 8.dp),
    )
    Text(
        text = value,
        fontFamily = mono,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = valueColor,
    )
}

@Composable
private fun StateNowEntryField(
    label: String,
    entry: DiaryStore.Entry?,
    mono: FontFamily,
    labelColor: Color,
    valueColor: Color,
) {
    val none = stringResource(R.string.state_now_none)
    val value = if (entry == null) none else buildString {
        append(entry.title.ifBlank { "—" })
        append("  [").append(formatTs(entry.ts)).append("]\n")
        append(clipBody(entry.body).ifBlank { none })
    }
    StateNowField(label, value, mono, labelColor, valueColor)
    Spacer(modifier = Modifier.height(0.dp))
}