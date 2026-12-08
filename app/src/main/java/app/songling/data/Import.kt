package app.songling.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Brings a listening history over from elsewhere:
 * - Spotify «Extended streaming history» (Streaming_History_Audio_*.json, with albums),
 * - Spotify «Account data» (StreamingHistory_music_*.json),
 * - ListenBrainz export (JSON array or one listen per line),
 * - Last.fm as CSV (artist, album, track, date), as the usual exporters write it.
 * A zip of any of these works too.
 */
object Import {
    data class Result(val plays: List<Play>, val skipped: Int, val format: String)

    private const val MIN_MS = 30_000L
    private const val GUESS_MS = 210_000L

    /**
     * The imported listens that aren't there already: one of the same song that started about the same time as a
     * listen already written (heard here, or brought from another service) is the same listen, and is left out so
     * it doesn't count twice. Each listen already there stands for one imported listen only, so a song on repeat
     * keeps every play. «About the same time» is half the song, between one and three minutes.
     */
    fun fresh(incoming: List<Play>, existing: List<Play>): List<Play> = Fresh(existing).of(incoming)

    /** [fresh] batch after batch, for a history read a piece at a time: what one batch matched stays used. */
    class Fresh(existing: List<Play>) {
        private val taken = HashMap<String, MutableList<Long>>().also { m -> for (p in existing) m.getOrPut(p.track) { ArrayList() } += p.at }

        fun of(incoming: List<Play>): List<Play> {
            val out = ArrayList<Play>(incoming.size)
            for (p in incoming.sortedBy { it.at }) {
                val near = (maxOf(p.ms, p.length) / 2).coerceIn(60_000L, 180_000L)
                val times = taken[p.track]
                val i = times?.withIndex()?.filter { kotlin.math.abs(it.value - p.at) <= near }?.minByOrNull { kotlin.math.abs(it.value - p.at) }?.index
                if (i != null) { times.removeAt(i); continue }
                out += p
            }
            return out
        }
    }

    /** All of a file at once; for small files and tests. */
    fun read(name: String, input: InputStream): Result {
        val all = ArrayList<Play>()
        val r = read(name, input, Int.MAX_VALUE) { all += it }
        return Result(all, r.skipped, r.format)
    }

    /**
     * Reads a file (or a zip of them) a piece at a time and hands its listens to [sink] in batches of [batch], so a
     * history of tens of megabytes never sits in memory whole (#78). The result's list of plays is empty.
     */
    fun read(name: String, input: InputStream, batch: Int, sink: (List<Play>) -> Unit): Result {
        val out = Out(batch, sink)
        if (name.endsWith(".zip", true)) {
            ZipInputStream(input.buffered(1 shl 16)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val n = e.name.substringAfterLast('/')
                    if (!(n.endsWith(".json", true) || n.endsWith(".csv", true) || n.endsWith(".jsonl", true))) continue
                    if (n.contains("Video", true) || n.contains("podcast", true)) continue
                    stream(z, out)
                }
            }
        } else stream(input, out)
        out.flush()
        return Result(emptyList(), out.skipped, out.formats.joinToString(", "))
    }

    private class Out(val batch: Int, val sink: (List<Play>) -> Unit) {
        var buf = ArrayList<Play>(); var skipped = 0; val formats = LinkedHashSet<String>()
        fun add(p: Play?, format: String) {
            if (p == null) { skipped++; return }
            formats += format
            buf += p
            if (buf.size >= batch) flush()
        }
        fun flush() { if (buf.isNotEmpty()) { sink(buf); buf = ArrayList() } }
    }

    /** One file: a JSON array, JSON objects one after another (one listen per line), or CSV – told by its first sign. */
    private fun stream(input: InputStream, out: Out) {
        val b = if (input.markSupported()) input else BufferedInputStream(input, 1 shl 16)
        b.mark(4096)
        var first = -1; var lead = 0L
        for (i in 0 until 4096) {
            val c = b.read()
            if (c < 0) break
            if (c == 0xEF || c == 0xBB || c == 0xBF || c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) continue
            first = c; lead = i.toLong(); break
        }
        b.reset()
        // past a byte-order mark and blank lines, which lenient JSON would read as a stray word
        while (lead > 0) { val k = b.skip(lead); if (k <= 0) break; lead -= k }
        // not closed: closing would close the zip it may come from
        val reader = InputStreamReader(b, Charsets.UTF_8)
        when (first) {
            '['.code, '{'.code -> {
                val r = JsonReader(reader).apply { isLenient = true }
                while (r.peek() != JsonToken.END_DOCUMENT) when (r.peek()) {
                    JsonToken.BEGIN_ARRAY -> JsonStream.each(r) { o -> one(o, out) }
                    JsonToken.BEGIN_OBJECT -> top(r, out)?.let { one(it, out) }
                    else -> r.skipValue()
                }
            }
            -1 -> {}
            else -> csv(reader.buffered(1 shl 16), out)
        }
    }

    /**
     * An object at the top: a listen of its own (ListenBrainz, a line each), or one holding a list of listens –
     * which is read as it goes, not kept.
     */
    private fun top(r: JsonReader, out: Out): JSONObject? {
        val o = JSONObject()
        r.beginObject()
        while (r.hasNext()) {
            val n = r.nextName()
            when {
                n == "listens" && r.peek() == JsonToken.BEGIN_ARRAY -> JsonStream.each(r) { one(it, out) }
                n == "payload" && r.peek() == JsonToken.BEGIN_OBJECT -> top(r, out)
                else -> o.put(n, JsonStream.value(r))
            }
        }
        r.endObject()
        return o.takeIf { it.has("listened_at") }
    }

    private fun one(o: JSONObject, out: Out) = when {
        o.has("ts") && o.has("ms_played") -> out.add(spotifyExtended(o), "Spotify")
        o.has("endTime") && o.has("msPlayed") -> out.add(spotifyBasic(o), "Spotify")
        o.has("listened_at") -> out.add(listenBrainz(o), "ListenBrainz")
        else -> out.skipped++
    }

    fun parse(name: String, text: String): Result = read(name, text.byteInputStream())

    private fun spotifyExtended(o: JSONObject): Play? {
        val title = o.optString("master_metadata_track_name").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val artist = o.optString("master_metadata_album_artist_name").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val album = o.optString("master_metadata_album_album_name").takeIf { it != "null" }.orEmpty()
        val ms = o.optLong("ms_played")
        if (ms < MIN_MS) return null
        val end = runCatching { java.time.Instant.parse(o.getString("ts")).toEpochMilli() }.getOrNull() ?: return null
        val skipped = o.optBoolean("skipped") || o.optString("reason_end") == "fwdbtn"
        return Play(at = end - ms, ms = ms, title = title, artistName = artist, albumName = album, source = Source.IMPORT, app = "com.spotify.music",
            whole = o.optString("reason_end") == "trackdone", skipped = skipped, ref = "sp:${o.getString("ts")}:${title.take(40)}")
    }

    private val SPOTIFY_BASIC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private fun spotifyBasic(o: JSONObject): Play? {
        val title = o.optString("trackName").takeIf { it.isNotBlank() && it != "Unknown Track" } ?: return null
        val artist = o.optString("artistName").takeIf { it.isNotBlank() && it != "Unknown Artist" } ?: return null
        val ms = o.optLong("msPlayed")
        if (ms < MIN_MS) return null
        val end = runCatching { LocalDateTime.parse(o.getString("endTime"), SPOTIFY_BASIC).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() ?: return null
        return Play(at = end - ms, ms = ms, title = title, artistName = artist, source = Source.IMPORT, app = "com.spotify.music", ref = "sb:${o.getString("endTime")}:${title.take(40)}")
    }

    private fun listenBrainz(o: JSONObject): Play? {
        val at = o.optLong("listened_at") * 1000
        val m = o.optJSONObject("track_metadata") ?: return null
        val title = m.optString("track_name").ifBlank { return null }
        val artist = m.optString("artist_name").ifBlank { return null }
        val info = m.optJSONObject("additional_info")
        val ms = info?.optLong("duration_ms")?.takeIf { it > 0 } ?: info?.optLong("duration")?.takeIf { it > 0 }?.times(1000) ?: GUESS_MS
        return Play(at = at, ms = ms, title = title, artistName = artist, albumName = m.optString("release_name"), length = ms, source = Source.IMPORT,
            whole = true, ref = "lb:${o.optLong("listened_at")}:${title.take(40)}")
    }

    private val LASTFM = listOf(
        DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
    )

    private fun cells(line: String): List<String> {
        val out = ArrayList<String>(); val b = StringBuilder(); var q = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && q && i + 1 < line.length && line[i + 1] == '"' -> { b.append('"'); i++ }
                c == '"' -> q = !q
                c == ',' && !q -> { out += b.toString(); b.clear() }
                else -> b.append(c)
            }
            i++
        }
        out += b.toString()
        return out.map { it.trim() }
    }

    private fun csv(lines: java.io.BufferedReader, out: Out) {
        var head: List<String>? = null
        var ia = 0; var ib = 1; var it = 2; var iu = -1; var id = 3
        while (true) {
            val l = lines.readLine() ?: break
            if (l.isBlank()) continue
            if (head == null) {
                val h = cells(l.trimStart('\uFEFF')).map { it.lowercase() }
                head = h
                if (h.any { it in setOf("artist", "track", "album", "date", "uts", "utc_time") }) {
                    ia = h.indexOfFirst { it == "artist" || it == "artist_name" }
                    ib = h.indexOfFirst { it == "album" || it == "album_name" }
                    it = h.indexOfFirst { it == "track" || it == "track_name" || it == "title" }
                    iu = h.indexOf("uts")
                    id = h.indexOfFirst { it == "date" || it == "utc_time" || it == "time" }
                    continue
                }
            }
            val c = cells(l)
            val artist = c.getOrNull(ia).orEmpty(); val title = c.getOrNull(it).orEmpty()
            if (artist.isBlank() || title.isBlank()) { out.skipped++; continue }
            val at = c.getOrNull(iu)?.toLongOrNull()?.times(1000)
                ?: c.getOrNull(id)?.let { s -> LASTFM.firstNotNullOfOrNull { f -> runCatching { LocalDateTime.parse(s, f).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() } }
            if (at == null) { out.skipped++; continue }
            out.add(Play(at = at, ms = GUESS_MS, title = title, artistName = artist, albumName = c.getOrNull(ib).orEmpty(), source = Source.IMPORT, whole = true,
                ref = "lf:$at:${title.take(40)}"), "Last.fm")
        }
    }
}
