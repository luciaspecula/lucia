package com.openminis.app.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [t19-session-notifications] 14 → 15 adds `notifications_muted` to `sessions`
 * with DEFAULT 0 (notifications ON); 15 → 14 is a no-op that keeps the column
 * and its values. Mirrors ChildSessionMigrationTest.
 * NOTE: connectedAndroidTest UNINSTALLS the app under test — run only on a
 * device whose data is disposable.
 */
@RunWith(AndroidJUnit4::class)
class NotificationsMutedMigrationTest {
    private val dbName = "notifications-muted-migration-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun upgrade14to15_existingRowDefaultsToNotificationsOn() {
        helper.createDatabase(dbName, 14).use { db ->
            db.execSQL(
                "INSERT INTO sessions (id, title, model_id, created_at, updated_at, memory_enabled) " +
                    "VALUES ('s1', 'old chat', 'm', 1, 1, 1)",
            )
        }
        helper.runMigrationsAndValidate(dbName, 15, true, AppDatabase.MIGRATION_14_15).use { db ->
            db.query("SELECT notifications_muted FROM sessions WHERE id='s1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun downgrade15to14_keepsTheMuteChoice() {
        helper.createDatabase(dbName, 15).use { db ->
            db.execSQL(
                "INSERT INTO sessions (id, title, model_id, created_at, updated_at, memory_enabled, notifications_muted) " +
                    "VALUES ('m1', 'muted chat', 'm', 1, 1, 1, 1)",
            )
        }
        helper.runMigrationsAndValidate(dbName, 14, true, AppDatabase.MIGRATION_15_14).use { db ->
            db.query("SELECT notifications_muted FROM sessions WHERE id='m1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            db.query("PRAGMA integrity_check").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("ok", c.getString(0))
            }
        }
    }
}
