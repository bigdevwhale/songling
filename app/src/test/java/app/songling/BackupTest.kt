package app.songling

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.songling.data.Backup
import app.songling.data.Import
import app.songling.data.MIN
import app.songling.data.MusicDb
import app.songling.data.Pet
import app.songling.data.Play
import app.songling.data.SettingsStore
import app.songling.data.Source
import app.songling.domain.Species
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Backups and imported histories read a piece at a time (#71, #78). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, MusicDb::class.java).allowMainThreadQueries().build()
    private val dao = db.dao()
    private val store = SettingsStore(ctx)

    @After fun close() = db.close()

    private fun fill(n: Int) = runBlocking {
        dao.insertPlays((0 until n).map { Play(at = it * 300_000L, ms = 3 * MIN, title = "Song ${it % 50}", artistName = "Artist ${it % 7}", albumName = "Album ${it % 9}") })
        dao.insert(Pet(species = Species.RAVEN, name = "Карл", artist = "вася", tone = 0x3366CC))
    }

    private fun backup(): ByteArray = ByteArrayOutputStream().also { runBlocking { Backup.write(ctx, dao, store, it) } }.toByteArray()

    @Test fun roundTrip() = runBlocking {
        fill(500)
        val bytes = backup()
        dao.insertPlays(listOf(Play(at = 1, ms = MIN, title = "Extra", artistName = "Someone")))
        assertEquals(500, Backup.read(ctx, dao, store, bytes.inputStream()))
        assertEquals(500, dao.playList().size)
        assertEquals("Карл", dao.petList().single().name)
        assertEquals("вася" to 0x3366CC, dao.petList().single().let { it.artist to it.tone })
    }

    @Test fun aCopyCutShortStillGivesItsListens() = runBlocking {
        fill(300)
        // a cover after the listens, then the file broken off in the middle of it
        val full = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                val inner = java.util.zip.ZipInputStream(backup().inputStream())
                inner.nextEntry
                z.putNextEntry(ZipEntry("songling.json")); z.write(inner.readBytes()); z.closeEntry()
                z.putNextEntry(ZipEntry("covers/x.jpg")); z.write(kotlin.random.Random(3).nextBytes(200_000)); z.closeEntry()
            }
        }.toByteArray()
        val cut = full.copyOf(full.size - 120_000)
        assertEquals(300, Backup.read(ctx, dao, store, cut.inputStream()))
    }

    @Test fun aBrokenCopyLeavesEverythingAsItWas() = runBlocking {
        fill(400)
        val bytes = backup()
        // broken inside the listens themselves
        val cut = bytes.copyOf(bytes.size / 3)
        val r = runCatching { Backup.read(ctx, dao, store, cut.inputStream()) }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() !is Backup.NotBackup)
        assertEquals(400, dao.playList().size)
        assertEquals(1, dao.petList().size)
    }

    @Test fun notABackupAtAll() = runBlocking {
        fill(10)
        val r = runCatching { Backup.read(ctx, dao, store, "hello".byteInputStream()) }
        assertTrue(r.exceptionOrNull() is Backup.NotBackup)
        assertEquals(10, dao.playList().size)
    }

    @Test fun historyComesInBatches() {
        val lines = (0 until 2500).joinToString("\n") { """{"listened_at": ${1_700_000_000 + it * 240}, "track_metadata": {"artist_name": "A", "track_name": "T$it"}}""" }
        val batches = ArrayList<Int>()
        val r = Import.read("listens.jsonl", ("﻿" + lines).byteInputStream(), 1000) { batches += it.size }
        assertEquals(listOf(1000, 1000, 500), batches)
        assertEquals("ListenBrainz", r.format)
    }

    @Test fun everyShapeOfHistory() {
        val sp = """[{"ts":"2024-01-01T10:00:00Z","ms_played":200000,"master_metadata_track_name":"Song","master_metadata_album_artist_name":"Band","master_metadata_album_album_name":"LP","reason_end":"trackdone"},
            {"ts":"2024-01-01T10:05:00Z","ms_played":1000,"master_metadata_track_name":"Skip","master_metadata_album_artist_name":"Band"}]"""
        assertEquals(1, Import.parse("Streaming_History_Audio_2024.json", sp).plays.size)
        val wrapped = """{"payload": {"count": 2, "listens": [{"listened_at": 1700000000, "track_metadata": {"artist_name": "A", "track_name": "One"}},
            {"listened_at": 1700000300, "track_metadata": {"artist_name": "A", "track_name": "Two"}}]}}"""
        assertEquals(listOf("One", "Two"), Import.parse("x.json", wrapped).plays.map { it.title })
        val csv = "﻿uts,utc_time,artist,artist_mbid,album,album_mbid,track,track_mbid\n1700000000,\"14 Nov 2023, 22:13\",Band,,LP,,\"Song, with comma\",\n"
        assertEquals("Song, with comma", Import.parse("scrobbles.csv", csv).plays.single().title)
        val noHead = "Band,LP,Song,14 Nov 2023 22:13\n"
        assertEquals(Source.IMPORT, Import.parse("lastfm.csv", noHead).plays.single().source)
        // a zip of Spotify files
        val zip = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("Spotify/Streaming_History_Audio_2024.json")); z.write(sp.toByteArray()); z.closeEntry() } }.toByteArray()
        assertEquals(1, Import.read("my_spotify_data.zip", zip.inputStream()).plays.size)
    }
}
