package com.openminis.app.ui.sessions

import android.content.Context
import android.content.SharedPreferences

/**
 * How a group that has no saved fold state yet is shown the first time
 * (Внешний вид → «Группы по умолчанию»).
 *
 * @property pref stored value of `session.groups.defaultMode`.
 */
internal enum class GroupDefaultMode(val pref: String) {
    /** As the user last left it; a group never touched is collapsed. */
    LAST("last"),
    COLLAPSED("collapsed"),
    EXPANDED("expanded");

    companion object {
        fun fromPref(value: String?): GroupDefaultMode =
            entries.firstOrNull { it.pref == value } ?: LAST
    }
}

/**
 * Persistent fold state of the chat-list groups ("folders").
 *
 * Identity is the folder row id ([com.openminis.app.data.db.FolderEntity.id],
 * a UUID): it survives a rename, and names are not unique, so a name would
 * merge two same-named groups into one state. Ungrouped chats are not a
 * folder row and are never folded — nothing is stored for them.
 *
 * Two id sets, so "the user decided" and "what they decided" are both known:
 * a group in neither set has no state yet and takes [GroupDefaultMode].
 */
internal object GroupCollapseStore {
    const val PREFS = "lucia_ui"

    /** String: `last` | `collapsed` | `expanded`. */
    const val KEY_DEFAULT_MODE = "session.groups.defaultMode"

    /** StringSet of folder ids the user left collapsed. */
    const val KEY_COLLAPSED = "session.groups.collapsed"

    /** StringSet of folder ids the user left expanded. */
    const val KEY_EXPANDED = "session.groups.expanded"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun defaultMode(context: Context): GroupDefaultMode =
        GroupDefaultMode.fromPref(prefs(context).getString(KEY_DEFAULT_MODE, null))

    fun collapsedIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_COLLAPSED, emptySet()).orEmpty().toSet()

    fun expandedIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_EXPANDED, emptySet()).orEmpty().toSet()

    /** Record what the user chose for [folderId] (always written, in every mode). */
    fun setExpanded(context: Context, folderId: String, expanded: Boolean) {
        val p = prefs(context)
        val collapsed = collapsedIds(context) - folderId
        val open = expandedIds(context) - folderId
        p.edit()
            .putStringSet(KEY_COLLAPSED, if (expanded) collapsed else collapsed + folderId)
            .putStringSet(KEY_EXPANDED, if (expanded) open + folderId else open)
            .apply()
    }

    /** The group no longer exists (deleted / dissolved): drop its state. */
    fun forget(context: Context, folderId: String) {
        prefs(context).edit()
            .putStringSet(KEY_COLLAPSED, collapsedIds(context) - folderId)
            .putStringSet(KEY_EXPANDED, expandedIds(context) - folderId)
            .apply()
    }
}
