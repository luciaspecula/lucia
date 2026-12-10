package com.openminis.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.BuildConfig
import com.openminis.app.R
import com.openminis.app.ui.components.openExternalUrl
import com.openminis.app.ui.navigation.Routes

/**
 * [T-settings-tree] Settings ROOT: a search field on top plus the list of
 * semantic groups from [settingsTree]. Tapping a group pushes the
 * `settings_group/{id}` route ([SettingsGroupScreen], second level); its
 * leaves open the existing detail screens (third level).
 *
 * SEARCH: a non-empty query flattens ALL leaves of ALL groups (title +
 * subtitle, case-insensitive; a matching group title contributes all its
 * leaves). Results are a flat list with a "Group › item" breadcrumb subtitle;
 * tapping a result navigates straight to the target screen. An empty query
 * shows the group tree again.
 *
 * Design is unified on SettingsComponents (SettingsScaffold / SettingsSection
 * / SettingsRow) — the old private SettingsSection/SettingsItem clones are gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    val context = LocalContext.current
    val tree = remember { settingsTree() }
    var query by remember { mutableStateOf("") }
    var showFeedbackSheet by remember { mutableStateOf(false) }

    val onLeafClick: (SettingsLeaf) -> Unit = { leaf ->
        handleSettingsLeafClick(
            leaf = leaf,
            context = context,
            onNavigate = onNavigate,
            onFeedback = { showFeedbackSheet = true },
        )
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
    ) {
        // -- Search across every settings item (root, top) --
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text(stringResource(R.string.settings_search_hint)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.settings_search_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            ),
        )

        if (query.isBlank()) {
            // -- Group tree (level 1) --
            SettingsSection {
                tree.forEachIndexed { index, group ->
                    SettingsRow(
                        title = stringResource(group.titleRes),
                        subtitle = stringResource(group.subtitleRes),
                        icon = group.icon,
                        iconColor = group.iconColor,
                        onClick = { onNavigate(Routes.settingsGroup(group.id)) },
                        showDivider = index < tree.lastIndex,
                    )
                }
            }
        } else {
            // -- Flat search results with "Group › item" breadcrumbs --
            val hits = searchSettings(tree, query) { res -> context.getString(res) }
            if (hits.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_search_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                )
            } else {
                SettingsLeafSection(
                    leaves = hits.map { it.leaf },
                    header = stringResource(R.string.settings_search_results),
                    subtitleOverride = { leaf ->
                        val hit = hits.first { it.leaf.id == leaf.id }
                        val groupTitle = context.getString(hit.group.titleRes)
                        val subtitle = leaf.subtitleRes?.let { context.getString(it) }
                        if (subtitle.isNullOrBlank()) groupTitle else "$groupTitle › $subtitle"
                    },
                    onLeafClick = onLeafClick,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showFeedbackSheet) {
        SettingsFeedbackSheet(onDismiss = { showFeedbackSheet = false })
    }
}

/**
 * Feedback bottom sheet (bug report / email). Shared by the root search
 * results and the group screens — both can reach the Feedback leaf.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsFeedbackSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            FeedbackSheetItem(
                icon = Icons.Outlined.BugReport,
                title = stringResource(R.string.settings_submit_github_issues),
                onClick = {
                    onDismiss()
                    openExternalUrl(context, buildBugReportUrl())
                },
            )
            FeedbackSheetItem(
                icon = Icons.Outlined.Email,
                title = stringResource(R.string.settings_feedback_email),
                onClick = {
                    onDismiss()
                    openExternalUrl(context, buildFeedbackMailto())
                },
            )
        }
    }
}

@Composable
private fun FeedbackSheetItem(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Build the GitHub Issues "new bug report" URL with the body pre-filled
 * from the existing bug-report template. Platform / OS version / app
 * version / device model are injected so the report arrives ready to
 * triage instead of asking the user to fill in environment details.
 *
 * URL shape:
 *   https://github.com/luciaspecula/lucia/issues/new
 *     ?template=bug_report.md
 *     &title=[Bug]
 *     &body=<percent-encoded markdown>
 *
 * The body is a Markdown template with sections for Problem Summary,
 * Basic Information (table — auto-filled), Steps to Reproduce, Error
 * Details (fenced code block), Expected Behavior, and Additional
 * Information.
 */
private fun buildBugReportUrl(): String {
    val osVersion = android.os.Build.VERSION.RELEASE
    val sdkInt = android.os.Build.VERSION.SDK_INT
    val versionName = BuildConfig.VERSION_NAME
    val versionCode = BuildConfig.VERSION_CODE
    val manufacturer = android.os.Build.MANUFACTURER
    val model = android.os.Build.MODEL

    // Body matches the spec template. Triple-backtick fences are written
    // as "```" — they survive percent-encoding cleanly. Indentation here
    // is significant: trimIndent() removes the common Kotlin indentation
    // but preserves the Markdown structure as-is.
    val body = """
        ## 📝 Problem Summary

        <!-- Briefly describe the issue you encountered -->


        ## 📱 Basic Information

        | Field | Value |
        |-------|-------|
        | Platform | Android |
        | OS Version | Android $osVersion (API $sdkInt) |
        | Lucia Version | $versionName (build $versionCode) |
        | Device Model | $manufacturer $model |

        ## 🔁 Steps to Reproduce

        1.
        2.
        3.

        ## ❌ Error Details

        ```
        paste error here
        ```

        ## ✅ Expected Behavior



        ## 🗂️ Additional Information

    """.trimIndent()

    val encodedBody = java.net.URLEncoder.encode(body, "UTF-8")
    // Title carries a "[Bug] " prefix with a trailing space so the cursor
    // lands after it on GitHub's page; encode the space as %20 explicitly
    // since URLEncoder turns spaces into '+' which GitHub also accepts but
    // the spec calls for the literal "[Bug] " form.
    val title = java.net.URLEncoder.encode("[Bug] ", "UTF-8")
    return "https://github.com/luciaspecula/lucia/issues/new" +
        "?template=bug_report.md" +
        "&title=$title" +
        "&body=$encodedBody"
}

/**
 * Compose a `mailto:` URL with a prefilled subject and body that include
 * app version, Android version, and device model. Mirrors iOS
 * `ContentView.makeFeedbackEmailURL()`.
 */
private fun buildFeedbackMailto(): String {
    val body = """
        Please describe your feedback:


        ---
        App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
        Android Version: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})
        Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}

        Screenshot (optional): Please attach a screenshot if relevant.
    """.trimIndent()
    val subject = java.net.URLEncoder.encode("Lucia Feedback", "UTF-8")
    val encodedBody = java.net.URLEncoder.encode(body, "UTF-8")
    return "mailto:carlsonchik@gmail.com?subject=$subject&body=$encodedBody"
}