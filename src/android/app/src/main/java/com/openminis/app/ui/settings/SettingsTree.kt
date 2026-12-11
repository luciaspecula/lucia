package com.openminis.app.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.FrontHand
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.openminis.app.R
import com.openminis.app.ui.chat.HelperAccentStatic
import com.openminis.app.ui.components.openExternalUrl
import com.openminis.app.ui.navigation.Routes

/**
 * [T-settings-tree] Semantic settings tree: root = 7 groups, each group is a
 * second-level list screen (route `settings_group/{id}`), each leaf opens an
 * existing detail screen (third level). Every former root row lives in exactly
 * one group; nothing was dropped. The root screen also offers a search field
 * that flattens ALL leaves (see SettingsScreen).
 *
 * The tree is pure data (string res ids + routes) so both the root screen, the
 * group screens and the search filter share one source of truth.
 */

/** What tapping a leaf does. NAVIGATE pushes [SettingsLeaf.route]. */
enum class SettingsLeafAction { NAVIGATE, PRIVACY, FEEDBACK }

data class SettingsLeaf(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int? = null,
    val icon: ImageVector,
    val iconColor: Color,
    val route: String? = null,
    val action: SettingsLeafAction = SettingsLeafAction.NAVIGATE,
)

data class SettingsGroup(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val icon: ImageVector,
    val iconColor: Color,
    val leaves: List<SettingsLeaf>,
)

/** Canonical privacy policy URL (iOS parity, was inline in SettingsScreen). */
const val SETTINGS_PRIVACY_URL =
    "https://github.com/luciaspecula/lucia/blob/main/PRIVACY.md"

/**
 * The whole settings tree. Order of groups = order on the root screen;
 * order of leaves = order inside each group screen.
 */
fun settingsTree(): List<SettingsGroup> = listOf(
    // -- Personality --
    SettingsGroup(
        id = "personality",
        titleRes = R.string.settings_group_personality,
        subtitleRes = R.string.settings_group_personality_subtitle,
        icon = Icons.Outlined.AutoAwesome,
        iconColor = Color(0xFFFF9500),
        leaves = listOf(
            SettingsLeaf(
                id = "soul",
                titleRes = R.string.settings_soul,
                subtitleRes = R.string.settings_soul_subtitle,
                icon = Icons.Outlined.AutoAwesome,
                iconColor = Color(0xFFFF9500),
                route = Routes.SOUL,
            ),
            SettingsLeaf(
                id = "potok",
                titleRes = R.string.potok_title,
                subtitleRes = R.string.potok_subtitle,
                icon = Icons.Outlined.MonitorHeart,
                iconColor = Color(0xFFFF375F),
                route = Routes.POTOK_SETTINGS,
            ),
            SettingsLeaf(
                id = "voice",
                titleRes = R.string.voice_settings_title,
                subtitleRes = R.string.voice_settings_subtitle,
                icon = Icons.Outlined.RecordVoiceOver,
                iconColor = Color(0xFF34C759),
                route = Routes.VOICE,
            ),
            SettingsLeaf(
                id = "vneshnee",
                titleRes = R.string.vneshnee_title,
                subtitleRes = R.string.vneshnee_enabled_subtitle,
                icon = Icons.Outlined.Newspaper,
                iconColor = Color(0xFF32ADE6),
                route = Routes.VNESHNEE,
            ),
        ),
    ),
    // -- Memory & Knowledge --
    SettingsGroup(
        id = "memory",
        titleRes = R.string.settings_group_memory,
        subtitleRes = R.string.settings_group_memory_subtitle,
        icon = Icons.Outlined.Psychology,
        iconColor = Color(0xFF5856D6),
        leaves = listOf(
            SettingsLeaf(
                id = "memory",
                titleRes = R.string.settings_memory,
                subtitleRes = R.string.settings_memory_subtitle,
                icon = Icons.Outlined.Psychology,
                iconColor = Color(0xFF5856D6),
                route = Routes.MEMORY,
            ),
            SettingsLeaf(
                id = "diary",
                titleRes = R.string.settings_diary,
                subtitleRes = R.string.settings_diary_subtitle,
                icon = Icons.Outlined.Description,
                iconColor = Color(0xFFAF52DE),
                route = Routes.DIARY,
            ),
            SettingsLeaf(
                id = "skills",
                titleRes = R.string.settings_skills,
                subtitleRes = R.string.settings_skills_subtitle,
                icon = Icons.Outlined.Extension,
                iconColor = Color(0xFF007AFF),
                route = Routes.SKILLS,
            ),
            SettingsLeaf(
                id = "shared_folders",
                titleRes = R.string.settings_shared_folders,
                subtitleRes = R.string.settings_shared_folders_subtitle,
                icon = Icons.Outlined.Folder,
                iconColor = Color(0xFF34C759),
                route = Routes.SHARED_FOLDERS,
            ),
        ),
    ),
    // -- Models & Mind --
    SettingsGroup(
        id = "models",
        titleRes = R.string.settings_group_models,
        subtitleRes = R.string.settings_group_models_subtitle,
        icon = Icons.Outlined.SmartToy,
        iconColor = Color(0xFF007AFF),
        leaves = listOf(
            SettingsLeaf(
                id = "providers",
                titleRes = R.string.settings_manage_providers,
                subtitleRes = R.string.settings_manage_providers_subtitle,
                icon = Icons.Outlined.Lock,
                iconColor = Color(0xFF007AFF),
                route = Routes.PROVIDER_LIST,
            ),
            SettingsLeaf(
                id = "model_groups",
                titleRes = R.string.settings_model_groups,
                subtitleRes = R.string.settings_model_groups_subtitle,
                icon = Icons.Outlined.Settings,
                iconColor = Color(0xFF007AFF),
                route = Routes.MODEL_GROUPS,
            ),
            SettingsLeaf(
                id = "agents",
                titleRes = R.string.settings_agents,
                subtitleRes = R.string.settings_agents_subtitle,
                icon = Icons.Outlined.Groups,
                iconColor = HelperAccentStatic,
                route = Routes.AGENTS,
            ),
            SettingsLeaf(
                id = "prompt_boost",
                titleRes = R.string.settings_prompt_boost,
                subtitleRes = R.string.settings_prompt_boost_subtitle,
                icon = Icons.Outlined.Bolt,
                iconColor = Color(0xFF34C759),
                route = Routes.PROMPT_BOOST,
            ),
            SettingsLeaf(
                id = "mcp",
                titleRes = R.string.settings_mcp,
                subtitleRes = R.string.settings_mcp_subtitle,
                icon = Icons.Outlined.Dashboard,
                iconColor = Color(0xFF30B0C7),
                route = Routes.MCP,
            ),
            SettingsLeaf(
                id = "usage",
                titleRes = R.string.settings_token_usage,
                subtitleRes = R.string.settings_token_usage_subtitle,
                icon = Icons.Outlined.BarChart,
                iconColor = Color(0xFF007AFF),
                route = Routes.USAGE_STATS,
            ),
        ),
    ),
    // -- Tools & Access --
    SettingsGroup(
        id = "tools",
        titleRes = R.string.settings_group_tools,
        subtitleRes = R.string.settings_group_tools_subtitle,
        icon = Icons.Outlined.Handyman,
        iconColor = Color(0xFF5E5CE6),
        leaves = listOf(
            SettingsLeaf(
                id = "permissions",
                titleRes = R.string.settings_section_permissions,
                subtitleRes = R.string.settings_permissions_subtitle,
                icon = Icons.Outlined.Shield,
                iconColor = Color(0xFF007AFF),
                route = Routes.PERMISSIONS,
            ),
            // [T-settings-tree][A1-nav-graph] SystemPermissionsScreen (a11y
            // service status, OEM autostart/battery guidance, restricted-
            // settings unlock) had NO entry anywhere after the tree refactor:
            // route `system_permissions` was a true orphan. Restore its entry
            // next to the app-level Permissions leaf.
            SettingsLeaf(
                id = "system_permissions",
                titleRes = R.string.system_permissions_title,
                subtitleRes = R.string.system_permissions_subtitle,
                icon = Icons.Outlined.FrontHand,
                iconColor = Color(0xFF34C759),
                route = Routes.SYSTEM_PERMISSIONS,
            ),
            SettingsLeaf(
                id = "agent_tools",
                titleRes = R.string.settings_agent_tools,
                subtitleRes = R.string.settings_agent_tools_subtitle,
                icon = Icons.Outlined.Handyman,
                iconColor = Color(0xFF5E5CE6),
                route = Routes.AGENT_TOOLS,
            ),
            SettingsLeaf(
                id = "env_vars",
                titleRes = R.string.settings_env_vars,
                subtitleRes = R.string.settings_env_vars_subtitle,
                icon = Icons.Outlined.Terminal,
                iconColor = Color(0xFF34C759),
                route = Routes.ENV_VARS,
            ),
        ),
    ),
    // -- Data & Storage --
    SettingsGroup(
        id = "data",
        titleRes = R.string.settings_group_data,
        subtitleRes = R.string.settings_group_data_subtitle,
        icon = Icons.Outlined.Inventory2,
        iconColor = Color(0xFF34C759),
        leaves = listOf(
            SettingsLeaf(
                id = "storage",
                titleRes = R.string.settings_section_storage,
                subtitleRes = R.string.settings_storage_subtitle,
                icon = Icons.Outlined.Inventory2,
                iconColor = Color(0xFF007AFF),
                route = Routes.STORAGE,
            ),
            SettingsLeaf(
                id = "mounted_folders",
                titleRes = R.string.settings_mount_external_folders,
                subtitleRes = R.string.settings_mount_external_folders_subtitle,
                icon = Icons.Outlined.FolderShared,
                iconColor = Color(0xFFFF9500),
                route = Routes.MOUNTED_FOLDERS,
            ),
            SettingsLeaf(
                id = "backup",
                titleRes = R.string.settings_backup_restore,
                subtitleRes = R.string.settings_backup_restore_subtitle,
                icon = Icons.Outlined.Backup,
                iconColor = Color(0xFF34C759),
                route = Routes.BACKUP,
            ),
        ),
    ),
    // -- Network --
    SettingsGroup(
        id = "network",
        titleRes = R.string.network_title,
        subtitleRes = R.string.settings_group_network_subtitle,
        icon = Icons.Outlined.Lan,
        iconColor = Color(0xFF007AFF),
        leaves = listOf(
            SettingsLeaf(
                id = "network_routing",
                titleRes = R.string.network_routing_title,
                icon = Icons.Outlined.Lan,
                iconColor = Color(0xFF007AFF),
                route = Routes.NETWORK,
            ),
            SettingsLeaf(
                id = "tailscale",
                titleRes = R.string.network_tailscale,
                icon = Icons.Outlined.VpnLock,
                iconColor = Color(0xFF5856D6),
                route = Routes.NETWORK_TAILSCALE,
            ),
            SettingsLeaf(
                id = "proxies",
                titleRes = R.string.network_proxies,
                icon = Icons.Outlined.Router,
                iconColor = Color(0xFFFF9500),
                route = Routes.NETWORK_PROXIES,
            ),
            SettingsLeaf(
                id = "container_dns",
                titleRes = R.string.network_container_dns,
                icon = Icons.Outlined.Dns,
                iconColor = Color(0xFF8E8E93),
                route = Routes.CONTAINER_DNS,
            ),
        ),
    ),
    // -- System --
    SettingsGroup(
        id = "system",
        titleRes = R.string.settings_group_system,
        subtitleRes = R.string.settings_group_system_subtitle,
        icon = Icons.Outlined.Settings,
        iconColor = Color(0xFF8E8E93),
        leaves = listOf(
            SettingsLeaf(
                id = "appearance",
                titleRes = R.string.settings_section_appearance,
                subtitleRes = R.string.settings_appearance_subtitle,
                icon = Icons.Outlined.Palette,
                iconColor = Color(0xFF5856D6),
                route = Routes.APPEARANCE,
            ),
            SettingsLeaf(
                id = "background",
                titleRes = R.string.bg_section_header,
                subtitleRes = R.string.bg_section_subtitle,
                icon = Icons.Outlined.BatteryFull,
                iconColor = Color(0xFFFF9500),
                route = Routes.BACKGROUND,
            ),
            SettingsLeaf(
                id = "logs",
                titleRes = R.string.settings_section_logs,
                subtitleRes = R.string.settings_logs_subtitle,
                icon = Icons.Outlined.Description,
                iconColor = Color(0xFF007AFF),
                route = Routes.LOGS,
            ),
            SettingsLeaf(
                id = "about",
                titleRes = R.string.settings_about_minis,
                subtitleRes = R.string.settings_about_subtitle,
                icon = Icons.Outlined.Info,
                iconColor = Color(0xFF007AFF),
                route = Routes.ABOUT,
            ),
            SettingsLeaf(
                id = "privacy",
                titleRes = R.string.settings_privacy_policy,
                icon = Icons.Outlined.FrontHand,
                iconColor = Color(0xFF007AFF),
                action = SettingsLeafAction.PRIVACY,
            ),
            SettingsLeaf(
                id = "feedback",
                titleRes = R.string.settings_feedback,
                icon = Icons.Outlined.Feedback,
                iconColor = Color(0xFF007AFF),
                action = SettingsLeafAction.FEEDBACK,
            ),
        ),
    ),
)

/** A search hit: the leaf plus the group it belongs to (for the breadcrumb). */
data class SettingsSearchHit(val group: SettingsGroup, val leaf: SettingsLeaf)

/**
 * Flatten the tree for search. A leaf matches when the (already localized,
 * lowercase) query occurs in its title or subtitle; a group whose title
 * matches contributes ALL of its leaves. [resolve] turns a string res id into
 * the localized string (callers pass `context::getString` or stringResource).
 */
fun searchSettings(
    tree: List<SettingsGroup>,
    query: String,
    resolve: (Int) -> String,
): List<SettingsSearchHit> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    val hits = mutableListOf<SettingsSearchHit>()
    for (group in tree) {
        val groupMatches = resolve(group.titleRes).lowercase().contains(q)
        for (leaf in group.leaves) {
            val title = resolve(leaf.titleRes).lowercase()
            val subtitle = leaf.subtitleRes?.let { resolve(it).lowercase() }.orEmpty()
            if (groupMatches || title.contains(q) || subtitle.contains(q)) {
                hits += SettingsSearchHit(group, leaf)
            }
        }
    }
    return hits
}

/**
 * Shared leaf-tap dispatcher for the root search results and group screens.
 * NAVIGATE pushes the leaf's route; PRIVACY opens the policy URL; FEEDBACK
 * asks the hosting screen to show the feedback bottom sheet.
 */
fun handleSettingsLeafClick(
    leaf: SettingsLeaf,
    context: Context,
    onNavigate: (String) -> Unit,
    onFeedback: () -> Unit,
) {
    when (leaf.action) {
        SettingsLeafAction.PRIVACY -> openExternalUrl(context, SETTINGS_PRIVACY_URL)
        SettingsLeafAction.FEEDBACK -> onFeedback()
        SettingsLeafAction.NAVIGATE -> leaf.route?.let(onNavigate)
    }
}