package com.openminis.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search over the settings tree and the shape of the tree itself.
 *
 * Search is exercised on a SYNTHETIC tree with a fake resolver: the Robolectric
 * application in this flavor cannot resolve the app's string resources
 * (Resources$NotFoundException), while the search logic itself is pure. The real
 * tree is checked structurally — no strings resolved.
 */
class SettingsTreeSearchTest {

    private val strings = mapOf(
        1 to "Appearance",
        2 to "Theme and colours",
        3 to "Updates",
        4 to "Check for updates automatically",
        5 to "Backup",
        6 to "Restore from a snapshot",
        7 to "Logs",
    )
    private val resolve: (Int) -> String = { strings[it] ?: "res:$it" }

    private fun leaf(id: String, title: Int, subtitle: Int?, route: String?) = SettingsLeaf(
        id = id,
        titleRes = title,
        subtitleRes = subtitle,
        icon = Icons.Filled.Settings,
        iconColor = Color.Unspecified,
        route = route,
        action = if (route == null) SettingsLeafAction.FEEDBACK else SettingsLeafAction.NAVIGATE,
    )

    private fun group(id: String, title: Int, leaves: List<SettingsLeaf>) = SettingsGroup(
        id = id,
        titleRes = title,
        subtitleRes = 0,
        icon = Icons.Filled.Settings,
        iconColor = Color.Unspecified,
        leaves = leaves,
    )

    private val fakeTree = listOf(
        group(
            "look", 1,
            listOf(
                leaf("theme", 2, null, "theme"),
                leaf("updates", 3, 4, "updates"),
            ),
        ),
        group(
            "data", 5,
            listOf(
                leaf("restore", 6, null, "restore"),
                leaf("logs", 7, null, "logs"),
            ),
        ),
    )

    private fun search(q: String) = searchSettings(fakeTree, q, resolve)

    @Test
    fun `a blank query returns no hits so the screen can show the groups`() {
        assertTrue(search("").isEmpty())
        assertTrue(search("   ").isEmpty())
    }

    @Test
    fun `search is case-insensitive on the title`() {
        val lower = search("theme").map { it.leaf.id }
        val upper = search("THEME").map { it.leaf.id }
        val mixed = search("ThEmE").map { it.leaf.id }
        assertEquals(listOf("theme"), lower)
        assertEquals(lower, upper)
        assertEquals(lower, mixed)
    }

    @Test
    fun `a query matching only the subtitle still finds the leaf`() {
        val ids = search("automatically").map { it.leaf.id }
        assertEquals(listOf("updates"), ids)
    }

    @Test
    fun `a query matching a group returns all of its leaves with that group`() {
        val hits = search("BACKUP")
        val group = hits.map { it.group.id }.toSet()
        assertEquals(setOf("data"), group)
        // "Backup" matches the group title and the "Restore" leaf only via the group.
        assertTrue(hits.map { it.leaf.id }.contains("restore"))
        assertTrue(hits.map { it.leaf.id }.contains("logs"))
        for (h in hits) assertEquals("data", h.group.id)
    }

    @Test
    fun `a gibberish query returns nothing`() {
        assertTrue(search("zzqqxxyy-not-a-setting-1741").isEmpty())
    }

    @Test
    fun `surrounding whitespace of the query is ignored`() {
        assertEquals(
            search("theme").map { it.leaf.id },
            search("  theme \n").map { it.leaf.id },
        )
    }

    @Test
    fun `the real tree has seven groups and at least 28 leaves`() {
        val tree = settingsTree()
        assertEquals(7, tree.size)
        assertTrue("leaves=${tree.sumOf { it.leaves.size }}", tree.sumOf { it.leaves.size } >= 28)
    }

    @Test
    fun `leaf ids and routes are unique and no leaf is lost`() {
        val tree = settingsTree()
        val leaves = tree.flatMap { it.leaves }
        assertEquals(leaves.size, leaves.map { it.id }.toSet().size)
        val routes = leaves.mapNotNull { it.route }
        assertEquals(routes.size, routes.toSet().size)
        assertTrue(routes.size >= 25)
        assertTrue(tree.all { it.leaves.isNotEmpty() })
        assertEquals(tree.map { it.id }.toSet().size, tree.size)
    }

    @Test
    fun `every navigate leaf has a route and every action leaf has none`() {
        for (leaf in settingsTree().flatMap { it.leaves }) {
            when (leaf.action) {
                SettingsLeafAction.NAVIGATE -> assertTrue("${leaf.id} has a route", leaf.route != null)
                else -> assertNull(leaf.id, leaf.route)
            }
        }
    }
}
