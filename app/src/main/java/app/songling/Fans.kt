package app.songling

import android.content.Context
import app.songling.data.Covers
import app.songling.domain.Studio
import app.songling.ui.den.Posters

/** The colour of a fan's fur (#38). */
object Fans {
    /**
     * The most vivid colour of the artist's most played cover, else of their picture – only what's on the phone
     * already, nothing is fetched. With neither, a colour of its own by the name, the same every time. Off the main thread.
     */
    fun tone(ctx: Context, st: Studio, artist: String): Int {
        val covers = st.byArtist[artist]?.albums.orEmpty().sortedByDescending { st.byAlbum[it]?.ms ?: 0L }.asSequence().mapNotNull { st.albums[it]?.cover?.ifBlank { null } }
        val from = (covers + Covers.nameFor(Posters.artistName(artist))).firstNotNullOfOrNull { runCatching { Covers.palette(ctx, it) }.getOrNull() }?.first
            ?: android.graphics.Color.HSVToColor(floatArrayOf((artist.hashCode() and 0x7FFFFFFF) % 360f, .55f, .8f))
        return from and 0xFFFFFF
    }
}
