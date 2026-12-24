package app.songling.data

import android.content.Context
import app.songling.domain.Form
import app.songling.domain.Genre
import app.songling.domain.Nature
import app.songling.domain.Species
import app.songling.ui.Backdrops
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Everything in one zip: listens, shelf, pets, goals, settings, covers and the player's own backdrop picture. */
object Backup {
    private const val BACKDROP = "backdrop.jpg"

    suspend fun write(ctx: Context, dao: MusicDao, store: SettingsStore, out: OutputStream) {
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("songling.json"))
            // Written piece by piece, not as one string: a long history is tens of megabytes (#71, #78).
            val w = BufferedWriter(OutputStreamWriter(z, Charsets.UTF_8), 1 shl 16)
            fun list(name: String, items: List<JSONObject>) {
                w.write(",\"$name\":[")
                items.forEachIndexed { i, o -> if (i > 0) w.write(","); w.write(o.toString()) }
                w.write("]")
            }
            w.write("{\"version\":1")
            w.write(",\"plays\":[")
            dao.playList().forEachIndexed { i, p ->
                if (i > 0) w.write(",")
                w.write(JSONObject().put("at", p.at).put("ms", p.ms).put("title", p.title).put("artist", p.artistName).put("album", p.albumName).put("length", p.length)
                    .put("source", p.source.name).put("app", p.app).put("whole", p.whole).put("skipped", p.skipped).put("hp", p.headphones).put("ref", p.ref ?: "").toString())
            }
            w.write("]")
            list("albums", dao.albumList().map { a ->
                JSONObject().put("key", a.key).put("title", a.title).put("artist", a.artistName).put("kind", a.kind.name).put("year", a.year ?: 0).put("genre", a.genre?.name ?: "")
                    .put("genreName", a.genreName).put("cover", a.cover ?: "").put("tracks", a.tracks).put("length", a.length).put("checked", a.checked).put("stars", a.stars)
                    .put("wish", a.wish).put("added", a.added).put("pinned", a.pinned).put("note", a.note).put("own", a.own).put("aliases", a.aliases).put("more", a.more)
            })
            list("artists", dao.artists().first().map { a ->
                JSONObject().put("key", a.key).put("name", a.name).put("country", a.country).put("genre", a.genre?.name ?: "").put("checked", a.checked).put("stars", a.stars).put("wish", a.wish).put("added", a.added).put("own", a.own).put("gone", a.gone).put("type", a.type).put("gender", a.gender).put("born", a.born).put("ended", a.ended).put("lifeSet", a.lifeSet)
            })
            list("tracks", dao.tracks().first().map { t ->
                JSONObject().put("key", t.key).put("title", t.title).put("artist", t.artistName).put("album", t.album).put("albumName", t.albumName).put("number", t.number)
                    .put("length", t.length).put("year", t.year ?: 0).put("genre", t.genre?.name ?: "").put("checked", t.checked).put("stars", t.stars).put("wish", t.wish)
                    .put("added", t.added).put("loved", t.loved).put("own", t.own).put("pinned", t.pinned).put("more", t.more)
            })
            list("pets", dao.petList().map { p ->
                JSONObject().put("id", p.id).put("species", p.species.name).put("name", p.name).put("laid", p.laid).put("shiny", p.shiny).put("nature", p.nature.name)
                    .put("form", p.form?.name ?: "").put("spans", p.spans).put("extra", p.extra).put("artist", p.artist).put("tone", p.tone)
            })
            list("goals", dao.goals().first().map { g ->
                JSONObject().put("kind", g.kind.name).put("target", g.target).put("period", g.period.name).put("ref", g.ref).put("label", g.label).put("created", g.created).put("until", g.until).put("archived", g.archived)
            })
            w.write(",\"settings\":"); w.write(JSONObject.quote(store.now().json()))
            w.write("}")
            w.flush()
            z.closeEntry()
            Covers.dir(ctx).listFiles()?.filter { it.name.endsWith(".jpg") }?.forEach { f -> z.putNextEntry(ZipEntry("covers/${f.name}")); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            // the player's own backdrop picture, which the settings only name
            Backdrops.ownFile(ctx).takeIf { it.exists() }?.let { f -> z.putNextEntry(ZipEntry(BACKDROP)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
        }
    }

    /** The file has no songling.json in it: some other zip, or not a zip at all. */
    class NotBackup : Exception("no songling.json")

    /** What a backup holds, read before anything here is touched. */
    private class Parsed {
        val plays = ArrayList<Play>(); val albums = ArrayList<Album>(); val artists = ArrayList<Artist>(); val tracks = ArrayList<Track>()
        val pets = ArrayList<Pet>(); val petIds = ArrayList<Long>(); val goals = ArrayList<Goal>(); var settings = ""
    }

    private fun g(s: String) = Genre.entries.firstOrNull { it.name == s }

    /**
     * Replaces everything with the backup. Returns the number of listens restored. The file is read whole first and
     * only then put in place, all at once: a file that breaks halfway leaves what was here untouched (#71).
     * Throws [NotBackup] for a file that isn't a backup at all; anything else means a damaged or cut-short copy.
     */
    suspend fun read(ctx: Context, dao: MusicDao, store: SettingsStore, input: InputStream): Int {
        var parsed: Parsed? = null
        var picture = false
        // A file cut short on its way (a messenger, an unfinished save) loses only its tail: what came whole still counts.
        fun copy(z: ZipInputStream, to: java.io.File) {
            val part = java.io.File(to.path + ".part")
            try { part.outputStream().use { z.copyTo(it) } } catch (x: java.io.IOException) { part.delete(); throw x }
            if (!part.renameTo(to)) { to.delete(); part.renameTo(to) }
        }
        ZipInputStream(input.buffered(1 shl 16)).use { z ->
            try {
                while (true) {
                    val e = z.nextEntry ?: break
                    when {
                        e.name == "songling.json" -> parsed = parse(JsonReader(InputStreamReader(z, Charsets.UTF_8)))
                        e.name.startsWith("covers/") -> copy(z, Covers.file(ctx, e.name.substringAfterLast('/')))
                        e.name == BACKDROP -> { copy(z, Backdrops.ownFile(ctx)); picture = true }
                    }
                }
            } catch (x: java.io.IOException) {
                if (parsed == null) throw x
            }
        }
        val o = parsed ?: throw NotBackup()
        val newIds = dao.restore(o.plays, o.albums, o.artists, o.tracks, o.pets, o.goals)
        val ids = HashMap<Long, Long>()
        o.petIds.forEachIndexed { i, old -> ids[old] = newIds[i] }
        val s = Settings.of(o.settings)
        // Pets get new ids: their rooms follow them (#26); a backup from before rooms gives every pet the shared den.
        store.update {
            // a fresh stamp, so the screen draws the picture from the file and not the one it remembers
            s.copy(backdropStamp = if (picture) System.currentTimeMillis() else s.backdropStamp, pet = s.pet?.let { ids[it] }, rooms = s.rooms.mapNotNull { (k, r) -> k.toLongOrNull()?.let { ids[it] }?.let { it.toString() to r } }.toMap())
                .splitRooms(ids.values.toList())
        }
        return o.plays.size
    }

    private fun parse(r: JsonReader): Parsed {
        val o = Parsed()
        r.beginObject()
        while (r.hasNext()) when (r.nextName()) {
            "plays" -> JsonStream.each(r) { p ->
                o.plays += Play(at = p.getLong("at"), ms = p.getLong("ms"), title = p.getString("title"), artistName = p.getString("artist"), albumName = p.optString("album"), length = p.optLong("length"),
                    source = Source.entries.firstOrNull { it.name == p.optString("source") } ?: Source.PLAYER, app = p.optString("app"), whole = p.optBoolean("whole"),
                    skipped = p.optBoolean("skipped"), headphones = p.optBoolean("hp"), ref = p.optString("ref").ifBlank { null })
            }
            "albums" -> JsonStream.each(r) { a ->
                o.albums += Album(a.getString("key"), a.getString("title"), a.getString("artist"), kind = Kind.entries.firstOrNull { it.name == a.optString("kind") } ?: Kind.ALBUM,
                    year = a.optInt("year").takeIf { it > 0 }, genre = g(a.optString("genre")), genreName = a.optString("genreName"), cover = a.optString("cover").ifBlank { null },
                    tracks = a.optInt("tracks"), length = a.optLong("length"), checked = a.optLong("checked"), stars = a.optInt("stars"), wish = a.optBoolean("wish"),
                    added = a.optLong("added"), pinned = a.optBoolean("pinned"), note = a.optString("note"), own = a.optString("own"), aliases = a.optString("aliases"), more = a.optString("more"))
            }
            "artists" -> JsonStream.each(r) { a ->
                o.artists += Artist(a.getString("key"), a.getString("name"), a.optString("country"), g(a.optString("genre")), if (a.has("type")) a.optLong("checked") else 0L, a.optInt("stars"), a.optBoolean("wish"), a.optLong("added"), a.optString("own"), a.optInt("gone"),
                    type = a.optString("type"), gender = a.optString("gender"), born = a.optInt("born"), ended = a.optInt("ended"), lifeSet = a.optBoolean("lifeSet"))
            }
            "tracks" -> JsonStream.each(r) { t ->
                o.tracks += Track(t.getString("key"), t.getString("title"), t.getString("artist"), album = t.optString("album"), albumName = t.optString("albumName"),
                    number = t.optInt("number"), length = t.optLong("length"), year = t.optInt("year").takeIf { it > 0 }, genre = g(t.optString("genre")), checked = t.optLong("checked"),
                    stars = t.optInt("stars"), wish = t.optBoolean("wish"), added = t.optLong("added"), loved = t.optBoolean("loved"), own = t.optString("own"), pinned = t.optBoolean("pinned"), more = t.optString("more"))
            }
            "pets" -> JsonStream.each(r) { p ->
                o.petIds += p.getLong("id")
                o.pets += Pet(species = Species.entries.firstOrNull { it.name == p.getString("species") } ?: Species.LYREBIRD, name = p.optString("name"),
                    laid = p.getLong("laid"), shiny = p.optBoolean("shiny"), nature = Nature.entries.firstOrNull { it.name == p.optString("nature") } ?: Nature.CALM,
                    form = Form.entries.firstOrNull { it.name == p.optString("form") }, spans = p.getString("spans"), extra = p.optInt("extra"), artist = p.optString("artist"), tone = p.optInt("tone", -1))
            }
            "goals" -> JsonStream.each(r) { x ->
                o.goals += Goal(kind = GoalKind.entries.firstOrNull { it.name == x.getString("kind") } ?: GoalKind.MINUTES, target = x.getInt("target"),
                    period = Period.entries.firstOrNull { it.name == x.optString("period") } ?: Period.MONTH, ref = x.optString("ref"), label = x.optString("label"),
                    created = x.optLong("created"), until = x.optLong("until"), archived = x.optBoolean("archived"))
            }
            "settings" -> o.settings = if (r.peek() == JsonToken.STRING) r.nextString() else JsonStream.value(r).toString()
            else -> r.skipValue()
        }
        r.endObject()
        return o
    }
}
