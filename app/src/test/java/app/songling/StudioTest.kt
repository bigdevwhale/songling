package app.songling

import app.songling.data.Album
import app.songling.data.Artist
import app.songling.data.Keys
import app.songling.data.MIN
import app.songling.data.Play
import app.songling.data.Settings
import app.songling.data.Track
import app.songling.domain.Genre
import app.songling.domain.Studio
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioTest {
    private val t0 = 1_760_000_000_000L
    private fun play(title: String, at: Long, artist: String = "A", album: String = "Duo", ms: Long = 4 * MIN) =
        Play(at = at, ms = ms, title = title, artistName = artist, albumName = album, length = 4 * MIN)

    private fun studio(plays: List<Play>, albums: List<Album> = emptyList(), artists: List<Artist> = emptyList(), tracks: List<Track> = emptyList()) =
        Studio(plays, albums, artists, tracks, emptyList(), emptyList(), Settings(), t0 + 10 * 3_600_000L)

    private val duo = Album(Keys.album("A", "Duo"), "Duo", "A", tracks = 2, length = 8 * MIN)

    @Test fun twoSongAlbumHeardWholeInAnyOrderWithOthersBetween() {
        val st = studio(listOf(play("Two", t0), play("Other", t0 + 5 * MIN, album = "Else"), play("One", t0 + 10 * MIN)), listOf(duo))
        assertEquals(listOf(duo.key to t0), st.wholeRuns)
    }

    /** An album on repeat counts once per time round (#57), and a partial last round doesn't count. */
    @Test fun albumOnRepeatCountsEveryTimeRound() {
        val ten = Album(Keys.album("A", "Ten"), "Ten", "A", tracks = 10, length = 40 * MIN)
        // Three and a half times round without a break, 4 minutes a song.
        val plays = (0 until 35).map { i -> play("S${i % 10}", t0 + i * 4 * MIN, album = "Ten") }
        assertEquals(3, studio(plays, listOf(ten)).wholeRuns.size)
        // Shuffled: one song over and over doesn't make another time round.
        val shuffled = (0 until 10).map { i -> play("S$i", t0 + i * 4 * MIN, album = "Ten") } +
            (10 until 30).map { i -> play("S0", t0 + i * 4 * MIN, album = "Ten") }
        assertEquals(1, studio(shuffled, listOf(ten)).wholeRuns.size)
    }

    /** One's own «Эмбиент» left «closest to other» still counts as ambient for the whale (#62). */
    @Test fun ownGenreLeftAtOtherGoesByItsName() {
        val p = play("Drone", t0)
        val own = listOf(app.songling.data.OwnGenre("g1", "Эмбиент", 0xFF5AA8A0, "OTHER"), app.songling.data.OwnGenre("g2", "Для работы", 0xFF4C8AD8, "OTHER"))
        fun st(id: String) = Studio(listOf(p), emptyList(), emptyList(), listOf(Track(p.track, "Drone", "A", own = id)), emptyList(), emptyList(), Settings(own = own), t0 + 3_600_000L)
        assertEquals(Genre.AMBIENT, st("g1").genreOf(p))
        assertEquals(Genre.OTHER, st("g2").genreOf(p))
    }

    @Test fun oneSongIsNotTheWholeAlbum() {
        val big = Album(Keys.album("A", "Big"), "Big", "A", tracks = 10, length = 40 * MIN)
        val st = studio(listOf(play("One", t0, album = "Big", ms = 35 * MIN)), listOf(big))
        assertEquals(emptyList<Pair<String, Long>>(), st.wholeRuns)
    }

    @Test fun genreSetByHandOutranksTheCatalogue() {
        val p = play("One", t0)
        val song = Track(p.track, "One", "A", album = duo.key, genre = Genre.OTHER)
        assertEquals(Genre.JAZZ, studio(listOf(p), listOf(duo.copy(genre = Genre.JAZZ, pinned = true)), tracks = listOf(song)).genreOf(p))
        assertEquals(Genre.ROCK, studio(listOf(p), listOf(duo), listOf(Artist(p.artist, "A", genre = Genre.ROCK)), listOf(song)).genreOf(p))
        assertEquals(Genre.FOLK, studio(listOf(p), listOf(duo.copy(genre = Genre.JAZZ, pinned = true)), tracks = listOf(song.copy(genre = Genre.FOLK, pinned = true))).genreOf(p))
    }
    /** Styles sit inside the genre their listens counted for, the most listened first. */
    @Test fun stylesInsideGenres() {
        val plays = listOf(play("One", t0, ms = 3 * MIN), play("Two", t0 + MIN, artist = "B", album = "", ms = 2 * MIN))
        val st = studio(plays, artists = listOf(Artist(Keys.artist("A"), "A", genre = Genre.METAL, styles = "electronicore,metalcore"),
            Artist(Keys.artist("B"), "B", genre = Genre.METAL, styles = "metalcore")))
        val s = app.songling.domain.Stats(st, app.songling.domain.Filter(span = app.songling.domain.Span.ALL))
        assertEquals(mapOf(Genre.METAL to listOf("metalcore", "electronicore")), s.stylesIn)
    }

    /** A song by two artists counts for both (#20); names with «ft» or a slash inside stay whole. */
    @Test fun everyBilledArtistGetsTheListen() {
        assertEquals(listOf("Баста", "Скриптонит"), Keys.allArtists("Баста, Скриптонит"))
        assertEquals(listOf("Daft Punk", "Pharrell Williams"), Keys.allArtists("Daft Punk feat. Pharrell Williams"))
        assertEquals(listOf("AC/DC"), Keys.allArtists("AC/DC"))
        assertEquals(listOf("Король и Шут"), Keys.allArtists("Король и Шут"))
        assertEquals(listOf("Егор и Опизденевшие"), Keys.allArtists("Егор и Опизденевшие"))
        assertEquals(listOf("Simon & Garfunkel"), Keys.allArtists("Simon & Garfunkel"))
        assertEquals("Король и Шут", Keys.mainArtist("Король и Шут"))
        val p = Play(at = t0, ms = 3 * MIN, title = "Song", artistName = "Баста, Скриптонит")
        val st = studio(listOf(p))
        assertEquals(3 * MIN, st.byArtist[Keys.norm("Баста")]?.ms)
        assertEquals(3 * MIN, st.byArtist[Keys.norm("Скриптонит")]?.ms)
        assertEquals("Скриптонит", st.artistName(Keys.norm("Скриптонит")))
    }

    /** Several genres at once (#23): the listen counts in full for each, the song's list outranks the album's. */
    @Test fun aListenCountsForEveryGenre() {
        val p = play("One", t0)
        val album = duo.copy(genre = Genre.ROCK, pinned = true, more = "POP")
        val st = studio(listOf(p), listOf(album))
        assertEquals(listOf(Genre.ROCK, Genre.POP), st.genresOf(p))
        assertEquals(4 * MIN, st.byGenre[Genre.ROCK])
        assertEquals(4 * MIN, st.byGenre[Genre.POP])
        val song = Track(p.track, "One", "A", album = duo.key, genre = Genre.JAZZ, pinned = true, more = "FOLK")
        assertEquals(listOf(Genre.JAZZ, Genre.FOLK), studio(listOf(p), listOf(album), tracks = listOf(song)).genresOf(p))
        // A song told by hand with one genre doesn't take the album's extra ones.
        assertEquals(listOf(Genre.JAZZ), studio(listOf(p), listOf(album), tracks = listOf(song.copy(more = ""))).genresOf(p))
    }

    /** A pet's genre as the main one is a whole favourite; as an extra one, half (#23). */
    @Test fun anExtraGenreIsHalfAFavourite() {
        val p = play("One", t0)
        val sp = app.songling.domain.Species.BASILISK
        val st = studio(listOf(p), listOf(duo.copy(genre = Genre.ROCK, pinned = true, more = "POP")))
        assertEquals(1.0, st.favourite(sp, p, st.genresOf(p)), 0.0)
        val st2 = studio(listOf(p), listOf(duo.copy(genre = Genre.POP, pinned = true, more = "ROCK")))
        assertEquals(0.5, st2.favourite(sp, p, st2.genresOf(p)), 0.0)
        assertEquals(0.0, st2.favourite(app.songling.domain.Species.WHALE, p, st2.genresOf(p)), 0.0)
    }

    /** A listen's length to the nearest half minute (#24). */
    @Test fun historyRoundsToHalfMinutes() {
        fun d(m: Int, s: Int) = app.songling.domain.Words.songDur((m * 60L + s) * 1000, true)
        assertEquals("1 мин", d(1, 15))
        assertEquals("1,5 мин", d(1, 16))
        assertEquals("1,5 мин", d(1, 44))
        assertEquals("2 мин", d(1, 50))
        assertEquals("2 мин", d(2, 15))
        assertEquals("0,5 мин", d(0, 5))
    }

    /** An imported history feeds no pet, and doesn't make an artist the lyrebird already ate as new «not new» (#import). */
    @Test fun importsDontFeedPets() {
        val pet = app.songling.data.Pet(1, app.songling.domain.Species.LYREBIRD, laid = t0 - 1000)
        val live = play("One", t0, artist = "Fresh")
        val old = play("Old", t0 - 400 * 24 * 3_600_000L, artist = "Fresh").copy(source = app.songling.data.Source.IMPORT)
        val recent = play("Two", t0 + 5 * MIN, artist = "Other").copy(source = app.songling.data.Source.IMPORT)
        val st = Studio(listOf(old, live, recent), emptyList(), emptyList(), emptyList(), listOf(pet), emptyList(), Settings(), t0 + 10 * 3_600_000L)
        val ps = st.pets.single()
        assertEquals(4 * MIN, ps.ms)
        assertEquals(4 * MIN, ps.favMs)
        assertEquals(1, ps.found)
    }

    /** A fan (#38) is raised on one artist: their songs feed it twice over, as a guest too; its egg takes fifty listens of anyone. */
    @Test fun aFanEatsItsOwnArtistTwice() {
        val pet = app.songling.data.Pet(1, app.songling.domain.Species.FAN, laid = t0 - 1000, artist = Keys.artist("Вася"))
        val plays = listOf(play("One", t0, artist = "Вася"), play("Two", t0 + 5 * MIN, artist = "Другой"), play("Three", t0 + 10 * MIN, artist = "Другой feat. Вася"))
        val st = Studio(plays, emptyList(), emptyList(), emptyList(), listOf(pet), emptyList(), Settings(), t0 + 10 * 3_600_000L)
        val ps = st.pets.single()
        assertEquals(12 * MIN, ps.ms)
        assertEquals(8 * MIN, ps.favMs)
        assertEquals(20, ps.fed)
        if (!BuildConfig.DEMO) {
            fun egg(n: Int) = studio((0 until n).map { play("S$it", t0 + it * 5 * MIN, artist = "Вася") })
            assertEquals(false, egg(49).open(app.songling.domain.Species.FAN))
            assertEquals(emptyList<String>(), egg(49).fanArtists)
            assertEquals(true, egg(50).open(app.songling.domain.Species.FAN))
            assertEquals(listOf(Keys.artist("Вася")), egg(50).fanArtists)
        }
    }

    /** The frog (#80) knows water by whole words. */
    @Test fun theFrogHearsWater() {
        for (s in listOf("Purple Rain", "Рекой", "Дождь", "Под дождём", "Чёрное море", "The River", "Волны", "Riders on the Storm", "Капли")) assertEquals(s, true, app.songling.domain.Feats.isWater(s))
        for (s in listOf("Rainbow", "Рекорд", "Морена", "Season", "Водка", "Train", "Волнуюсь", "Brain", "Гром")) assertEquals(s, false, app.songling.domain.Feats.isWater(s))
        val st = studio(listOf(play("Purple Rain", t0), play("Rainbow", t0 + 5 * MIN), play("Purple Rain", t0 + 10 * MIN)))
        assertEquals(1, st.waterSongs)
    }

    /** An imported listen of a song already written about the same time is the same listen; a song on repeat keeps every play. */
    @Test fun importSkipsListensAlreadyThere() {
        val heard = play("One", t0)
        val dup = play("One", t0 + 40_000).copy(source = app.songling.data.Source.IMPORT, ref = "lf:1")
        val again = play("One", t0 + 4 * MIN).copy(source = app.songling.data.Source.IMPORT, ref = "lf:2")
        val other = play("Two", t0 + 30_000).copy(source = app.songling.data.Source.IMPORT, ref = "lf:3")
        assertEquals(listOf(other, again), app.songling.data.Import.fresh(listOf(dup, again, other), listOf(heard)))
        assertEquals(listOf(dup, again), app.songling.data.Import.fresh(listOf(again, dup), emptyList()))
    }

    /** Each pet has its own room (#26): bringing out another puts this one away; a new pet starts empty; the shared den of before goes to every pet. */
    @Test fun eachPetHasItsOwnRoom() {
        val shared = Settings(pet = 1, bought = setOf("RUG", "wall:ROSE"), wall = "ROSE")
        val split = shared.splitRooms(listOf(1, 2))
        assertEquals(setOf("RUG", "wall:ROSE"), split.rooms["2"]?.bought)
        assertEquals(split, split.splitRooms(listOf(1, 2, 3)))
        val two = split.switchRoom(2).copy(bought = setOf("RUG", "wall:ROSE", "DISCO"))
        assertEquals(2L, two.pet)
        val back = two.switchRoom(1)
        assertEquals(setOf("RUG", "wall:ROSE"), back.bought)
        assertEquals("ROSE", back.wall)
        assertEquals(setOf("RUG", "wall:ROSE", "DISCO"), back.rooms["2"]?.bought)
        val fresh = back.switchRoom(3)
        assertEquals(emptySet<String>(), fresh.bought)
        assertEquals("PLUM", fresh.wall)
        assertEquals(setOf("1", "2"), fresh.rooms.keys)
    }
}
