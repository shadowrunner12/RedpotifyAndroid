package io.redpotify.app

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.redpotify.app.data.local.RedpotifyDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {

    private val testDbName = "migration_test_redpotify.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        RedpotifyDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate1To3PreservesManualMatchesAndPlayHistoryAndAddsCacheTables() {
        helper.createDatabase(testDbName, 1).apply {
            execSQL(
                """
                INSERT INTO track_source_matches
                (spotifyId, provider, videoId, title, uploader, durationSecs, isManualOverride, updatedAtMs)
                VALUES ('sp_track_1', 'ytmusic', 'dQw4w9WgXcQ', 'Official Song', 'Artist - Topic', 213, 1, 1700000000000)
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO play_history
                (spotifyId, payloadJson, primaryArtist, playedAtMs, playCount, totalListenMs)
                VALUES ('sp_track_1', '{"id":"sp_track_1","name":"Official Song","artists":["Artist"]}', 'Artist', 1700000000000, 4, 852000)
                """.trimIndent()
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDbName,
            3,
            true,
            RedpotifyDatabase.MIGRATION_1_2,
            RedpotifyDatabase.MIGRATION_2_3
        )

        migrated.query("SELECT videoId, isManualOverride FROM track_source_matches WHERE spotifyId = 'sp_track_1'").use { c ->
            assertEquals(true, c.moveToFirst())
            assertEquals("dQw4w9WgXcQ", c.getString(0))
            assertEquals(1, c.getInt(1))
        }
        migrated.query("SELECT playCount FROM play_history WHERE spotifyId = 'sp_track_1'").use { c ->
            assertEquals(true, c.moveToFirst())
            assertEquals(4, c.getInt(0))
        }
        migrated.execSQL(
            """
            INSERT INTO cached_playlists
            (playlistId, name, description, owner, ownerId, trackCount, coverUrl, isOwnedByMe, sortOrder, updatedAtMs)
            VALUES ('pl_1', 'My Mix', 'Desc', 'Me', 'u1', 12, NULL, 1, 0, 1700000000000)
            """.trimIndent()
        )
        migrated.query("SELECT name FROM cached_playlists WHERE playlistId = 'pl_1'").use { c ->
            assertEquals(true, c.moveToFirst())
            assertEquals("My Mix", c.getString(0))
        }
        migrated.close()
    }
}
