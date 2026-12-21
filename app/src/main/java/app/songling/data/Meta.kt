package app.songling.data

import android.content.Context
import app.songling.domain.Genre
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One album as the catalogue found it. */
data class Found(
    val title: String,
    val artist: String,
    val year: Int?,
    val genreName: String,
    val tracks: Int,
    val art: String?,
    val kind: Kind,
    val id: Long,
)

/** One song as the catalogue found it. */
data class FoundTrack(val title: String, val artist: String, val album: String, val number: Int, val length: Long, val year: Int?, val genreName: String, val art: String?, val albumTracks: Int)

/**
 * Fills in what players don't say: genre, year, number of tracks and cover (iTunes Search), and an
 * artist's country (MusicBrainz). Asks slowly, one thing at a time, and only for what's unknown.
 */
class Meta(private val ctx: Context, private val dao: MusicDao) {
    companion object {
        const val AGENT = "Songling/1.0 (https://github.com/bigdevwhale/songling)"
        private const val RETRY = 14 * DAY

        fun get(url: String): String? = runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", AGENT)
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode != 200) return null
            c.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        private fun art(o: JSONObject): String? = o.optString("artworkUrl100").ifBlank { null }?.replace("100x100bb", "600x600bb")

        private fun year(o: JSONObject): Int? = o.optString("releaseDate").take(4).toIntOrNull()

        private fun kindOf(title: String, tracks: Int): Kind = when {
            title.contains(" - Single", true) || tracks in 1..3 -> Kind.SINGLE
            title.contains(" - EP", true) || title.endsWith(" EP") || tracks in 4..6 -> Kind.EP
            else -> Kind.ALBUM
        }

        fun clean(title: String) = title.replace(Regex(""" - (Single|EP)$"""), "")

        /** Albums for a free search, for adding by hand. */
        fun searchAlbums(q: String, ru: Boolean): List<Found> = albumsOrNull(q, ru).orEmpty()

        /** The same, null when the store didn't answer (offline, or asked too often): not the same as nothing found. */
        private fun albumsOrNull(q: String, ru: Boolean): List<Found>? {
            val body = get("https://itunes.apple.com/search?media=music&entity=album&limit=20&term=${enc(q)}&country=${if (ru) "ru" else "us"}") ?: return null
            val arr = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: return null
            return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
                val title = o.optString("collectionName"); val n = o.optInt("trackCount")
                Found(clean(title), o.optString("artistName"), year(o), o.optString("primaryGenreName"), n, art(o), kindOf(title, n), o.optLong("collectionId"))
            }
        }

        /** Songs for a free search, for adding by hand. */
        fun searchTracks(q: String, ru: Boolean): List<FoundTrack> = tracksOrNull(q, ru).orEmpty()

        private fun tracksOrNull(q: String, ru: Boolean): List<FoundTrack>? {
            val body = get("https://itunes.apple.com/search?media=music&entity=song&limit=20&term=${enc(q)}&country=${if (ru) "ru" else "us"}") ?: return null
            val arr = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: return null
            return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
                FoundTrack(o.optString("trackName"), o.optString("artistName"), clean(o.optString("collectionName")), o.optInt("trackNumber"),
                    o.optLong("trackTimeMillis"), year(o), o.optString("primaryGenreName"), art(o), o.optInt("trackCount"))
            }
        }

        /**
         * When iTunes has nothing (#93 #95): whole labels are missing from Apple's store (Cannibal Corpse), and so were
         * their covers and genres. Yandex Music next – it answers in Russia, where most listeners are and where Deezer's
         * catalogue is cut short – then Deezer, which answers everywhere else.
         */
        private fun ymOrNull(path: String): JSONObject? = get("https://api.music.yandex.net/$path")?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONObject("result")

        private fun ymCover(uri: String?) = uri?.takeIf { it.isNotBlank() }?.let { "https://" + it.replace("%%", "600x600") }

        private fun ymArtist(o: JSONObject) = o.optJSONArray("artists")?.let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).optString("name") } }.orEmpty()

        private fun ymAlbum(id: Long): AltAlbum? {
            val a = ymOrNull("albums/$id/with-tracks") ?: return null
            val title = a.optString("title"); val n = a.optInt("trackCount")
            val vols = a.optJSONArray("volumes")
            val tracks = ArrayList<Triple<String, Long, Int>>()
            if (vols != null) for (v in 0 until vols.length()) { val vol = vols.getJSONArray(v); for (i in 0 until vol.length()) vol.getJSONObject(i).let { tracks += Triple(it.optString("title"), it.optLong("durationMs"), tracks.size + 1) } }
            val kind = when (a.optString("type")) { "single" -> Kind.SINGLE; else -> kindOf(title, n) }
            val genre = a.optString("genre")
            val found = Found(clean(title), ymArtist(a), a.optInt("year").takeIf { it > 0 }, genre, n, ymCover(a.optString("coverUri")), kind, id)
            return AltAlbum(found, genre, tracks.sumOf { it.second }, tracks)
        }

        /** The album on Yandex Music by its artist and title. */
        fun yandexAlbum(artist: String, title: String): AltAlbum? {
            val arr = ymOrNull("search?type=album&page=0&text=" + enc("$artist ${clean(title)}").replace("+", "%20"))?.optJSONObject("albums")?.optJSONArray("results") ?: return null
            val hits = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { close(it.optString("title"), title) && close(Keys.mainArtist(ymArtist(it)), Keys.mainArtist(artist)) }
            val hit = hits.firstOrNull { Keys.norm(it.optString("title")) == Keys.norm(clean(title)) } ?: hits.firstOrNull() ?: return null
            return ymAlbum(hit.optLong("id"))
        }

        /** A song on Yandex Music, with its album: (album, the song's number, its length). */
        fun yandexTrack(artist: String, title: String): Triple<AltAlbum, Int, Long>? {
            val arr = ymOrNull("search?type=track&page=0&text=" + enc("$artist $title").replace("+", "%20"))?.optJSONObject("tracks")?.optJSONArray("results") ?: return null
            val hit = (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { close(it.optString("title"), title) && close(Keys.mainArtist(ymArtist(it)), Keys.mainArtist(artist)) } ?: return null
            val al = hit.optJSONArray("albums")?.optJSONObject(0) ?: return null
            val n = al.optInt("trackCount"); val albumTitle = al.optString("title")
            val genre = al.optString("genre")
            val found = Found(clean(albumTitle), ymArtist(al).ifEmpty { artist }, al.optInt("year").takeIf { it > 0 }, genre, n, ymCover(al.optString("coverUri")),
                if (al.optString("type") == "single") Kind.SINGLE else kindOf(albumTitle, n), al.optLong("id"))
            val number = al.optJSONObject("trackPosition")?.optInt("index") ?: 0
            return Triple(AltAlbum(found, genre, 0, emptyList()), number, hit.optLong("durationMs"))
        }

        private fun dzOrNull(path: String): JSONObject? = get("https://api.deezer.com/$path")?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { !it.has("error") }

        private fun dzQ(vararg kv: Pair<String, String>) = enc(kv.joinToString(" ") { (k, v) -> "$k:\"${v.replace("\"", "")}\"" }).replace("+", "%20")  // Deezer reads «+» as a plus

        /** An album found on Deezer, with what its own page says. */
        class AltAlbum(val found: Found, val genreName: String, val length: Long, val tracks: List<Triple<String, Long, Int>>)

        private fun dzAlbum(id: Long): AltAlbum? {
            val a = dzOrNull("album/$id") ?: return null
            val title = a.optString("title"); val n = a.optInt("nb_tracks")
            val genres = a.optJSONObject("genres")?.optJSONArray("data")
            val genre = if (genres != null && genres.length() > 0) genres.getJSONObject(0).optString("name") else ""
            val list = a.optJSONObject("tracks")?.optJSONArray("data")
            val tracks = (0 until (list?.length() ?: 0)).map { i -> list!!.getJSONObject(i).let { Triple(it.optString("title"), it.optLong("duration") * 1000, i + 1) } }
            val kind = when (a.optString("record_type")) { "single" -> Kind.SINGLE; "ep" -> Kind.EP; else -> kindOf(title, n) }
            val found = Found(clean(title), a.optJSONObject("artist")?.optString("name").orEmpty(), a.optString("release_date").take(4).toIntOrNull(), genre, n,
                a.optString("cover_xl").ifBlank { a.optString("cover_big") }.ifBlank { null }, kind, id)
            return AltAlbum(found, genre, a.optLong("duration") * 1000, tracks)
        }

        /** The album on Deezer by its artist and title; null when it isn't there or Deezer didn't answer. */
        fun deezerAlbum(artist: String, title: String): AltAlbum? {
            val arr = dzOrNull("search/album?limit=10&q=" + dzQ("artist" to artist, "album" to clean(title)))?.optJSONArray("data") ?: return null
            val hits = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { close(it.optString("title"), title) && close(Keys.mainArtist(it.optJSONObject("artist")?.optString("name").orEmpty()), Keys.mainArtist(artist)) }
            // the album itself before its reissues and deluxe editions
            val hit = hits.firstOrNull { Keys.norm(it.optString("title")) == Keys.norm(clean(title)) } ?: hits.firstOrNull() ?: return null
            return dzAlbum(hit.optLong("id"))
        }

        /** A song on Deezer, with its album: (album, the song's number, its length). */
        fun deezerTrack(artist: String, title: String): Triple<AltAlbum, Int, Long>? {
            val arr = dzOrNull("search?limit=10&q=" + dzQ("artist" to artist, "track" to title))?.optJSONArray("data") ?: return null
            val hit = (0 until arr.length()).map { arr.getJSONObject(it) }
                .firstOrNull { close(it.optString("title"), title) && close(Keys.mainArtist(it.optJSONObject("artist")?.optString("name").orEmpty()), Keys.mainArtist(artist)) } ?: return null
            val album = dzAlbum(hit.optJSONObject("album")?.optLong("id") ?: return null) ?: return null
            val number = album.tracks.firstOrNull { close(it.first, title) }?.third ?: 0
            return Triple(album, number, hit.optLong("duration") * 1000)
        }

        private fun close(a: String, b: String): Boolean {
            val x = Keys.norm(a); val y = Keys.norm(b)
            return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
        }

        private val cyrillic = Regex("""\p{IsCyrillic}""")

        /**
         * The stores to ask, likeliest first. By the name's own letters, not the phone's language: the US store spells
         * «Король и Шут» as «Korol I Shut», which doesn't match, and a Russian song on an English phone went unfound.
         */
        fun stores(vararg names: String): List<Boolean> = if (names.any { cyrillic.containsMatchIn(it) }) listOf(true, false) else listOf(false, true)

        /** An artist's MusicBrainz tags that name a style of music (not «british» or «seen live»), with their votes, most first. */
        private fun musicTags(o: JSONObject?): List<Pair<String, Int>> {
            val tags = o?.optJSONArray("tags") ?: return emptyList()
            return (0 until tags.length()).mapNotNull { i ->
                val t = tags.optJSONObject(i) ?: return@mapNotNull null
                val name = t.optString("name").trim().lowercase()
                if (Genre.of(name).let { it == null || it == Genre.OTHER }) null else name to t.optInt("count", 1).coerceAtLeast(1)
            }.sortedByDescending { it.second }
        }

        /** The genre most of an artist's tags point to (weighted by votes), or null. */
        fun tagGenre(o: JSONObject?): Genre? =
            musicTags(o).groupBy({ Genre.of(it.first)!! }, { it.second }).maxByOrNull { it.value.sum() }?.key

        /** The artist's styles as the tags name them, the three most voted. */
        fun styles(o: JSONObject?): List<String> = musicTags(o).map { it.first }.distinct().take(3)

        /** Whether a MusicBrainz artist is the one called [name]: by its name, the name it sorts by, or an alias. */
        fun named(o: JSONObject, name: String): Boolean {
            if (close(o.optString("name"), name) || close(o.optString("sort-name"), name)) return true
            val aliases = o.optJSONArray("aliases") ?: return false
            return (0 until aliases.length()).any { i -> aliases.optJSONObject(i)?.let { close(it.optString("name"), name) } == true }
        }
    }

    private val lock = Mutex()

    /** Works through what's unknown, a few at a time. Safe to call often. */
    suspend fun drain(max: Int = 30) = withContext(Dispatchers.IO) {
        if (!lock.tryLock()) return@withContext
        try {
            var n = 0
            val before = System.currentTimeMillis() - RETRY
            for (t in dao.uncheckedTracks(max, before)) { track(t); n++; delay(1_500) }
            for (a in dao.uncheckedAlbums(max, before)) { album(a); n++; delay(1_500) }
            for (a in dao.uncheckedArtists(max, before)) { artist(a); n++; delay(1_500) }
        } finally { lock.unlock() }
    }

    /**
     * Asks the [stores] in turn for the first [pick] that fits, a pause between them. Null with [failed] set when a store
     * didn't answer, so the thing is asked again in an hour rather than in two weeks.
     */
    private class Asked<T>(val hit: T?, val failed: Boolean)
    private suspend fun <R, T> ask(stores: List<Boolean>, search: (Boolean) -> List<R>?, pick: (List<R>) -> T?): Asked<T> {
        var failed = false
        stores.forEachIndexed { i, ru ->
            if (i > 0) delay(1_500)
            val hits = runCatching { search(ru) }.getOrNull()
            if (hits == null) failed = true else pick(hits)?.let { return Asked(it, false) }
        }
        return Asked(null, failed)
    }
    private val later get() = System.currentTimeMillis() - RETRY + HOUR

    /** A song heard: its album (when the player didn't say), genre and year. */
    private suspend fun track(t: Track) {
        val asked = ask(stores(t.artistName, t.title), { ru -> tracksOrNull("${t.artistName} ${t.title}", ru) }) { hits ->
            hits.firstOrNull { close(it.title, t.title) && close(Keys.mainArtist(it.artist), Keys.mainArtist(t.artistName)) }
        }
        val hit = asked.hit ?: deezerTrack(t)
        if (hit == null) { dao.upsert(t.copy(checked = if (asked.failed) later else System.currentTimeMillis())); return }
        val albumKey = t.album.ifEmpty { Keys.album(t.artistName, hit.album) }
        dao.upsert(t.copy(checked = System.currentTimeMillis(), number = hit.number, length = if (t.length > 0) t.length else hit.length,
            year = t.year ?: hit.year, genre = t.genre?.takeIf { it != Genre.OTHER || t.pinned } ?: Genre.of(hit.genreName, hit.album), album = albumKey, albumName = t.albumName.ifEmpty { hit.album }))
        if (t.album.isEmpty()) dao.placeTrack(t.key, albumKey, hit.album)
        if (dao.album(albumKey) == null) dao.insertAlbum(Album(albumKey, hit.album, t.artistName, tracks = hit.albumTracks, year = hit.year,
            genre = Genre.of(hit.genreName, hit.album), genreName = hit.genreName, kind = kindOf(hit.album, hit.albumTracks)))
    }

    /** The song on Yandex Music, else Deezer, in the shape iTunes gives it (#95). */
    private suspend fun deezerTrack(t: Track): FoundTrack? {
        delay(1_000)
        val artist = Keys.mainArtist(t.artistName)
        val (al, number, length) = runCatching { yandexTrack(artist, t.title) }.getOrNull()
            ?: run { delay(1_000); runCatching { deezerTrack(artist, t.title) }.getOrNull() } ?: return null
        val f = al.found
        return FoundTrack(t.title, t.artistName, f.title, number, length, f.year, al.genreName, f.art, f.tracks)
    }

    private suspend fun album(a: Album) {
        val asked = ask(stores(a.artistName, a.title), { ru -> albumsOrNull("${Keys.mainArtist(a.artistName)} ${a.title}", ru) }) { hits ->
            hits.firstOrNull { close(it.title, a.title) && close(Keys.mainArtist(it.artist), Keys.mainArtist(a.artistName)) }
                ?: hits.firstOrNull { close(it.title, a.title) }
        }
        val hit = asked.hit
        if (hit == null) {
            // not in Apple's store at all: Yandex Music, then Deezer (#93)
            delay(1_000)
            val artist = Keys.mainArtist(a.artistName)
            val dz = runCatching { yandexAlbum(artist, a.title) }.getOrNull() ?: run { delay(1_000); runCatching { deezerAlbum(artist, a.title) }.getOrNull() }
            if (dz != null) { fromDeezer(a, dz); return }
            dao.upsert(a.copy(checked = if (asked.failed) later else System.currentTimeMillis())); return
        }
        val cover = a.cover ?: hit.art?.let { Covers.download(ctx, a.key, it) }
        // Its length, from the album's track list.
        val length = runCatching {
            val body = get("https://itunes.apple.com/lookup?id=${hit.id}&entity=song") ?: return@runCatching 0L
            val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching 0L
            var sum = 0L
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("wrapperType") != "track") continue
                val len = o.optLong("trackTimeMillis"); sum += len
                val title = o.optString("trackName").ifBlank { continue }
                val key = Keys.track(a.artistName, title)
                if (dao.track(key) == null) dao.insertTrack(Track(key, title, a.artistName, album = a.key, albumName = a.title, number = o.optInt("trackNumber"),
                    length = len, year = year(o), genre = Genre.of(o.optString("primaryGenreName"), a.title), checked = System.currentTimeMillis()))
            }
            sum
        }.getOrDefault(0L)
        val now = dao.album(a.key) ?: a
        dao.upsert(now.copy(
            checked = System.currentTimeMillis(),
            year = if (now.pinned) now.year else now.year ?: hit.year,
            // «Other» is no answer: a name read better now (#64) takes its place.
            genre = if (now.pinned) now.genre else now.genre?.takeIf { it != Genre.OTHER } ?: Genre.of(hit.genreName, a.title),
            genreName = hit.genreName, tracks = if (now.tracks > 0) now.tracks else hit.tracks, cover = cover,
            length = if (now.length > 0) now.length else length, kind = kindOf(hit.title + if (hit.kind == Kind.SINGLE) " - Single" else "", hit.tracks),
        ))
    }

    private suspend fun fromDeezer(a: Album, dz: AltAlbum) {
        val hit = dz.found
        val cover = a.cover ?: hit.art?.let { Covers.download(ctx, a.key, it) }
        for ((title, len, number) in dz.tracks) {
            if (title.isBlank()) continue
            val key = Keys.track(a.artistName, title)
            if (dao.track(key) == null) dao.insertTrack(Track(key, title, a.artistName, album = a.key, albumName = a.title, number = number,
                length = len, year = hit.year, genre = Genre.of(dz.genreName, a.title), checked = System.currentTimeMillis()))
        }
        val now = dao.album(a.key) ?: a
        dao.upsert(now.copy(
            checked = System.currentTimeMillis(),
            year = if (now.pinned) now.year else now.year ?: hit.year,
            genre = if (now.pinned) now.genre else now.genre?.takeIf { it != Genre.OTHER } ?: Genre.of(dz.genreName, a.title),
            genreName = dz.genreName.ifEmpty { now.genreName }, tracks = if (now.tracks > 0) now.tracks else hit.tracks, cover = cover,
            length = if (now.length > 0) now.length else dz.length, kind = hit.kind,
        ))
    }

    private suspend fun artist(a: Artist) {
        val q = a.name.replace("\"", "")
        val body = get("https://musicbrainz.org/ws/2/artist/?fmt=json&limit=5&query=${enc("artist:\"$q\" OR alias:\"$q\"")}")
        if (body == null) { dao.upsert(a.copy(checked = later)); return }  // offline or busy: again in an hour
        val arr = runCatching { JSONObject(body).optJSONArray("artists") }.getOrNull()
        val now0 = dao.artist(a.key) ?: a
        val hits = arr?.let { (0 until it.length()).map { i -> it.getJSONObject(i) }.filter { x -> x.optInt("score") >= 80 && named(x, a.name) } }.orEmpty()
        // Namesakes (#86): «Samson» the band and Samson a pianist. The one whose tags fit the genre we know wins; with
        // nothing to tell them apart the first is kept for the genre and the country, but its life-span isn't trusted.
        val fits = now0.genre?.let { g -> hits.firstOrNull { tagGenre(it) == g } }
        val o = fits ?: hits.firstOrNull()
        val unsure = fits == null && hits.size > 1
        val country = o?.optString("country")?.takeIf { it.length == 2 }
            ?: o?.optJSONObject("area")?.optJSONArray("iso-3166-1-codes")?.optString(0)?.takeIf { it.length == 2 }
            ?: o?.optJSONObject("begin-area")?.optJSONArray("iso-3166-1-codes")?.optString(0)?.takeIf { it.length == 2 }
            ?: ""
        // A person whose life-span has ended (MusicBrainz): the raven listens for them (#15). Bands that broke up don't count.
        val life = o?.optJSONObject("life-span")
        val type = o?.optString("type").orEmpty()
        val ended = when { o == null || unsure -> 0; life?.optBoolean("ended") == true -> life.optString("end").take(4).toIntOrNull() ?: 1; else -> -1 }
        val gone = if (type == "Person" && ended > 0) ended else -1
        val now = dao.artist(a.key) ?: a
        val checkedNow = now.copy(checked = System.currentTimeMillis(), country = now.country.ifBlank { country }, tagGenre = tagGenre(o) ?: now.tagGenre,
            styles = styles(o).joinToString(",").ifEmpty { now.styles })
        // a life-span set by hand stays as it was put (#86)
        dao.upsert(if (now.lifeSet) checkedNow else checkedNow.copy(gone = gone, type = if (unsure) "" else type,
            gender = if (type == "Person" && !unsure) o?.optString("gender").orEmpty() else "",
            born = if (unsure) 0 else life?.optString("begin")?.take(4)?.toIntOrNull() ?: 0, ended = ended))
    }

    /** Makes sure the catalogue rows exist for a new listen, so they get looked up. */
    suspend fun note(p: Play) {
        if (dao.artist(p.artist) == null) dao.insertArtist(Artist(p.artist, Keys.mainArtist(p.artistName)))
        if (dao.track(p.track) == null) dao.insertTrack(Track(p.track, p.title, p.artistName, album = p.album, albumName = p.albumName, length = p.length))
        if (p.album.isNotEmpty() && dao.album(p.album) == null) dao.insertAlbum(Album(p.album, p.albumName, p.artistName))
    }
}
