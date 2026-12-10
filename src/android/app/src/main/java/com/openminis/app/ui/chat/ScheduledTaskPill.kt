package com.openminis.app.ui.chat

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.openminis.app.R
import com.openminis.app.agent.jobs.AgentJobRegistry
import com.openminis.app.logging.AppLogger
import com.openminis.app.scheduled.ScheduledSessionHold
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.scheduled.ScheduledTaskMarker
import kotlinx.coroutines.delay

/**
 * [T-port-sched-pill] Pills hidden with "Hide this countdown", per chat: the
 * ids of the tasks live at the time. In memory only, like iOS.
 */
internal object ScheduledPillDismissals {
    val hidden = mutableStateMapOf<String, Set<String>>()

    fun hide(ids: Set<String>, sessionId: String) {
        hidden[sessionId] = (hidden[sessionId] ?: emptySet()) + ids
    }

    /** Forget tasks no longer live, so the entry empties once the hidden batch is over. */
    fun prune(live: Set<String>, sessionId: String) {
        val h = hidden[sessionId] ?: return
        val kept = h intersect live
        if (kept != h) { if (kept.isEmpty()) hidden.remove(sessionId) else hidden[sessionId] = kept }
    }
}

/**
 * [T-sched-header-clock] A small amber clock icon in the chat's top bar title
 * row (beside the chat name and the MonitorHeart state icon) while the chat
 * has a scheduled task still to run - only tasks that keep this chat active,
 * by the same rule as busy / Stop (ScheduledSessionHold). Replaces the big
 * centred countdown pill that used to sit under the top bar: the ticking
 * clock, "+N", the ring and the run counter no longer distract from the
 * messages; all of that lives behind the icon, in the task's own sheet.
 * The icon emits nothing when no run is pending, so it takes no space.
 *
 * - Tap opens the task page (the scheduled card's own sheet: label, next
 *   run time, countdown, run counter).
 * - Long-press (with a haptic) offers "Run Now" (when claimable), "Hide This
 *   Countdown" and "Cancel All Scheduled Tasks" (confirmed first, the Stop
 *   scope: ScheduledTaskManager.disableAllCreatedBy). The same actions are
 *   exposed to TalkBack, and the spoken description still carries the task
 *   title, phase, run number and the time left.
 * - Ticks once a second only while shown and the screen is resumed.
 * - [currentSessionId] supplies the chat's REAL id (ChatViewModel.currentSessionId),
 *   not ChatScreen's route id, which stays "__new__…" for a chat started fresh.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScheduledTaskPill(currentSessionId: () -> String) {
    val context = LocalContext.current
    val manager = remember { ScheduledTaskManager(context.applicationContext) }
    val tasksFlow = remember { manager.store().observe() }
    val tasks by tasksFlow.collectAsState(initial = remember { manager.store().all() })
    val running by ScheduledSessionHold.runningTaskIds.collectAsState()
    val agentJobs by AgentJobRegistry.jobs.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // [T-port-sched-pill-visible] Read on every composition: a draft chat
    // gets its real id on the first message, before any task can name it,
    // and the task-list change that follows recomposes this with the real id.
    val sessionId = currentSessionId()

    val jobs = ScheduledPillModel.jobs(sessionId, tasks, running.keys, now) {
        ScheduledSessionHold.upstreamUnfinished(it, tasks, running.keys, agentJobs, now)
    }
    val liveIds = jobs.mapTo(HashSet()) { it.id }
    LaunchedEffect(liveIds) { ScheduledPillDismissals.prune(liveIds, sessionId) }
    val hidden = ScheduledPillDismissals.hidden[sessionId] ?: emptySet()
    val state = if (ScheduledPillModel.isDismissed(liveIds, hidden)) null else ScheduledPillModel.state(jobs)

    val lifecycleOwner = LocalLifecycleOwner.current
    val shown = state != null
    LaunchedEffect(shown, lifecycleOwner) {
        if (!shown) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1_000L - now % 1_000L)
            }
        }
    }

    var openTask by remember { mutableStateOf<ScheduledTask?>(null) }
    var confirmCancelAll by remember { mutableStateOf(false) }

    val s = state
    if (s != null) {
        val haptics = LocalHapticFeedback.current
        var menuOpen by remember { mutableStateOf(false) }
        val remainingMs = s.job.nextFireAt?.let { it - now }
        val spoken = spokenText(s, remainingMs)
        val hint = stringResource(R.string.sched_pill_a11y_hint)
        val hideLabel = stringResource(R.string.sched_pill_hide)
        val cancelLabel = stringResource(R.string.sched_pill_cancel_all)
        val runNowLabel = stringResource(R.string.sched_pill_run_now)
        // [T-sched-run-now] The same state the old pill drew (phase + the
        // running set it collects), plus a start already in progress. Read
        // on every composition, including while the menu is open; the tap
        // re-checks atomically in ScheduledRunNow.start.
        val offerRunNow = com.openminis.app.scheduled.ScheduledRunNow.canOffer(
            countdown = s.phase == ScheduledPillModel.Phase.COUNTDOWN,
            nextFireAt = s.job.nextFireAt,
            running = s.job.id in running.keys,
            starting = com.openminis.app.scheduled.ScheduledRunNow.isStarting(s.job.id),
        )
        val onOpen: () -> Unit = { openTask = tasks.firstOrNull { it.id == s.job.id } }
        val onHide: () -> Unit = {
            AppLogger.info("SchedPill", "hide session=${sessionId.take(8)} tasks=${liveIds.size}")
            ScheduledPillDismissals.hide(liveIds, sessionId)
        }
        val onRunNow: () -> Unit = {
            // The run this menu showed; the claim fails if it is no longer pending.
            val shownRun = tasks.firstOrNull { it.id == s.job.id }
                ?.let { com.openminis.app.scheduled.ScheduledTaskManager.pendingRunKey(it, now) }
            val started = com.openminis.app.scheduled.ScheduledRunNow.start(
                context, s.job.id, manager, expectedRunKey = shownRun,
            )
            AppLogger.info("SchedPill", "run now session=${sessionId.take(8)} task=${s.job.id.take(8)} started=$started")
        }
        Box(modifier = Modifier.padding(start = 2.dp)) {
            Icon(
                imageVector = if (s.phase == ScheduledPillModel.Phase.WAITING) Icons.Outlined.HourglassEmpty else Icons.Outlined.Schedule,
                contentDescription = null,
                tint = ScheduledAccent,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onOpen,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuOpen = true
                        },
                    )
                    .clearAndSetSemantics {
                        contentDescription = spoken
                        role = Role.Button
                        onClick(label = hint) { onOpen(); true }
                        customActions = listOfNotNull(
                            if (offerRunNow) CustomAccessibilityAction(runNowLabel) { onRunNow(); true } else null,
                            CustomAccessibilityAction(hideLabel) { onHide(); true },
                            CustomAccessibilityAction(cancelLabel) { confirmCancelAll = true; true },
                        )
                    }
                    .padding(1.dp),
            )
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                // [T-sched-run-now] First item, only while the run has not
                // started. A run that starts while the menu is open removes it.
                if (offerRunNow) {
                    DropdownMenuItem(
                        text = { Text(runNowLabel) },
                        leadingIcon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                        onClick = { menuOpen = false; onRunNow() },
                    )
                }
                DropdownMenuItem(
                    text = { Text(hideLabel) },
                    leadingIcon = { Icon(Icons.Outlined.VisibilityOff, contentDescription = null) },
                    onClick = { menuOpen = false; onHide() },
                )
                DropdownMenuItem(
                    text = { Text(cancelLabel, color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Outlined.Cancel, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { menuOpen = false; confirmCancelAll = true },
                )
            }
        }
    }

    openTask?.let { t ->
        ScheduledTaskDetailSheet(
            marker = ScheduledTaskMarker(taskId = t.id, label = t.label, nextFireAtMs = t.nextTriggerMs(), prompt = t.prompt),
            hostSessionId = sessionId,
            onDismiss = { openTask = null },
        )
    }
    if (confirmCancelAll) {
        AlertDialog(
            onDismissRequest = { confirmCancelAll = false },
            title = { Text(stringResource(R.string.sched_pill_cancel_all_title)) },
            text = { Text(stringResource(R.string.sched_pill_cancel_all_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancelAll = false
                    val n = manager.disableAllCreatedBy(sessionId, "user cancelled all from the timer pill")
                    AppLogger.info("SchedPill", "cancel all session=${sessionId.take(8)} cancelled=$n")
                }) { Text(stringResource(R.string.sched_pill_cancel_all_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancelAll = false }) { Text(stringResource(R.string.sched_pill_not_now)) }
            },
        )
    }
}private fun formatMeasures(locale: java.util.Locale, width: MeasureFormat.FormatWidth, c: ScheduledPillModel.Coarse): String {
    val measures = buildList {
        if (c.days > 0) {
            add(Measure(c.days, MeasureUnit.DAY))
            if (c.hours > 0) add(Measure(c.hours, MeasureUnit.HOUR))
        } else {
            if (c.hours > 0) add(Measure(c.hours, MeasureUnit.HOUR))
            if (c.minutes > 0 || c.hours == 0L) add(Measure(c.minutes, MeasureUnit.MINUTE))
        }
    }
    return runCatching { MeasureFormat.getInstance(locale, width).formatMeasures(*measures.toTypedArray()) }
        .getOrDefault("")
}

/** The countdown for TalkBack, one sentence-like line (iOS accessibilityText). */
@Composable
private fun spokenText(state: ScheduledPillModel.State, remainingMs: Long?): String {
    val parts = mutableListOf(stringResource(R.string.sched_pill_a11y_title), state.job.title)
    parts += when (state.phase) {
        ScheduledPillModel.Phase.RUNNING -> stringResource(R.string.sched_pill_a11y_running)
        ScheduledPillModel.Phase.WAITING -> stringResource(R.string.sched_pill_a11y_waiting)
        ScheduledPillModel.Phase.COUNTDOWN -> state.job.remaining
            ?.let { stringResource(R.string.sched_pill_a11y_upcoming_left, it) }
            ?: stringResource(R.string.sched_pill_a11y_upcoming)
    }
    ScheduledPillModel.runNumber(state.job, state.phase == ScheduledPillModel.Phase.RUNNING)?.let { n ->
        parts += state.job.runTotal?.let { stringResource(R.string.sched_pill_a11y_run_of, n, it) }
            ?: stringResource(R.string.sched_pill_a11y_run, n)
    }
    if (remainingMs != null && state.phase != ScheduledPillModel.Phase.WAITING) {
        val locale = LocalContext.current.resources.configuration.locales[0]
        val s = (remainingMs.coerceAtLeast(0) + 999) / 1000
        val spoken = when {
            s >= 86_400 -> formatMeasures(locale, MeasureFormat.FormatWidth.WIDE, ScheduledPillModel.Coarse(s / 86_400, (s % 86_400) / 3600, 0))
            s >= 3600 -> formatMeasures(locale, MeasureFormat.FormatWidth.WIDE, ScheduledPillModel.Coarse(0, s / 3600, (s % 3600) / 60))
            else -> runCatching {
                val m = buildList {
                    if (s / 60 > 0) add(Measure(s / 60, MeasureUnit.MINUTE))
                    add(Measure(s % 60, MeasureUnit.SECOND))
                }
                MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).formatMeasures(*m.toTypedArray())
            }.getOrDefault("")
        }
        if (spoken.isNotEmpty()) parts += stringResource(R.string.sched_pill_a11y_next_in, spoken)
    }
    if (state.others > 0) parts += stringResource(R.string.sched_pill_a11y_more, state.others)
    return parts.joinToString(", ")
}