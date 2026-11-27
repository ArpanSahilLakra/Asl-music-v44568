package com.mochyy.mochymusic.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicDatabaseMigrationTest {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        InternalDatabase::class.java,
    )

    @Test
    fun migrate34To43_preservesExistingDataAndValidatesLatestSchema() {
        helper.createDatabase(TEST_DB, 34).apply {
            execSQL(
                """
                INSERT INTO song (
                    id, title, duration, liked, totalPlayTime, isLocal, romanizeLyrics, isDownloaded, isUploaded, isVideo
                ) VALUES (
                    'song_legacy_1', 'Midnight Echoes', 215, 1, 120000, 0, 1, 0, 0, 0
                )
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO playlist (
                    id, name, isEditable, isLocal
                ) VALUES (
                    'playlist_legacy_1', 'Late Night Drive', 1, 1
                )
                """.trimIndent()
            )
            close()
        }

        val migratedDb = helper.runMigrationsAndValidate(
            TEST_DB,
            MusicDatabaseVersion,
            true,
            *AllMigrations,
        )

        migratedDb.query("SELECT id, title, addedByLike, localUri FROM song WHERE id = 'song_legacy_1'").use { cursor ->
            assertTrue("Expected migrated song row to be preserved", cursor.moveToFirst())
            assertEquals("Midnight Echoes", cursor.getString(1))
            assertEquals(0, cursor.getInt(2))
        }

        migratedDb.query("SELECT id, name, description FROM playlist WHERE id = 'playlist_legacy_1'").use { cursor ->
            assertTrue("Expected migrated playlist row to be preserved", cursor.moveToFirst())
            assertEquals("Late Night Drive", cursor.getString(1))
        }

        migratedDb.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'music_alarm'").use { cursor ->
            assertTrue("Expected v43 music_alarm table to exist after migration", cursor.moveToFirst())
        }
        migratedDb.close()
    }

    companion object {
        private const val TEST_DB = "migration-test-mochy.db"
    }
}
