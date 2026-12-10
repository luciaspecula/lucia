package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * [T-settings-tree] Second level of the settings tree: one semantic group
 * (Personality, Memory & Knowledge, Models & Mind, …) rendered as a single
 * grouped card of leaf rows. Leaves open the EXISTING detail screens (third
 * level) — no detail screen is duplicated here.
 *
 * Shares its row rendering ([SettingsLeafSection]) with the root screen's
 * search results so the design is identical everywhere (SettingsComponents).
 */

/**
 * A grouped card of leaf rows. [subtitleOverride] lets the root search results
 * prefix the breadcrumb "Group › …"; null keeps the leaf's own subtitle.
 * The About row carries the update badge dot, exactly as the old root did.
 */
@Composable
fun SettingsLeafSection(
    leaves: List<SettingsLeaf>,
    header: String? = null,
    footer: String? = null,
    subtitleOverride: ((SettingsLeaf) -> String?)? = null,
    onLeafClick: (SettingsLeaf) -> Unit,
) {
    // [T-update-channels] The update badge's Settings layer.
    val updateBadge by com.openminis.app.data.UpdateStateStore.hasUpdateBadge.collectAsState()
    SettingsSection(header = header, footer = footer) {
        leaves.forEachIndexed { index, leaf ->
            SettingsRow(
                title = stringResource(leaf.titleRes),
                subtitle = subtitleOverride?.invoke(leaf)
                    ?: leaf.subtitleRes?.let { stringResource(it) },
                icon = leaf.icon,
                iconColor = leaf.iconColor,
                onClick = { onLeafClick(leaf) },
                showDivider = index < leaves.lastIndex,
                trailing = if (leaf.id == "about" && updateBadge) {
                    { UpdateBadgeDot() }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
fun SettingsGroupScreen(
    groupId: String,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    val context = LocalContext.current
    val group = remember(groupId) { settingsTree().firstOrNull { it.id == groupId } }
    if (group == null) {
        // Unknown group id (stale deep link / back stack) — nothing to show.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var showFeedbackSheet by remember { mutableStateOf(false) }
    SettingsScaffold(
        title = stringResource(group.titleRes),
        onBack = onBack,
    ) {
        SettingsLeafSection(
            leaves = group.leaves,
            footer = stringResource(group.subtitleRes),
            onLeafClick = { leaf ->
                handleSettingsLeafClick(
                    leaf = leaf,
                    context = context,
                    onNavigate = onNavigate,
                    onFeedback = { showFeedbackSheet = true },
                )
            },
        )
        Spacer(Modifier.height(24.dp))
    }
    if (showFeedbackSheet) {
        SettingsFeedbackSheet(onDismiss = { showFeedbackSheet = false })
    }
}