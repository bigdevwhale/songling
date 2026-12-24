package app.songling.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import app.songling.MainActivity
import app.songling.R
import app.songling.container
import app.songling.data.Covers
import app.songling.ru
import kotlinx.coroutines.launch

/**
 * A player on the home screen, drawn as a record or a tape (as chosen in settings): what plays in any player,
 * with previous, play/pause and next. The buttons go to the player through its media session.
 */
/** The player with the pet in place of the cover (#89); drawn by [PlayerWidget.refresh], its buttons go the same way. */
class PetPlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = PlayerWidget.refresh(context)
}

class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            PREV, TOGGLE, NEXT -> context.container.tracker.control(intent.action!!)
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        const val PREV = "app.songling.widget.PREV"
        const val TOGGLE = "app.songling.widget.TOGGLE"
        const val NEXT = "app.songling.widget.NEXT"

        private var last = ""
        private var picture: android.graphics.Bitmap? = null

        private var petKey = ""
        private var petPicture: android.graphics.Bitmap? = null

        /** The pet as a crisp bitmap, cropped to what's drawn (#89); null before an egg is chosen. */
        private suspend fun petBitmap(ctx: Context, playing: Boolean): Pair<String, android.graphics.Bitmap>? {
            val st = ctx.container.studio()
            val p = st.pet ?: return null
            val look = app.songling.ui.art.Look(p.species, p.stage, p.pet.shiny, p.form, sleeping = st.sleeping || !playing, windup = st.windup,
                hatch = if (p.egg) p.fed / app.songling.domain.Stage.BABY.from.toFloat() else 0f, tone = p.pet.tone)
            val key = "${p.pet.id}|${p.species}|${p.stage}|${p.form}|${p.pet.shiny}|${look.sleeping}"
            return key to PlayerArt.petOf(look)
        }

        fun refresh(context: Context) {
            val ctx = context.applicationContext
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, PlayerWidget::class.java))
            // the same player with the pet sitting where the cover was (#89)
            val petIds = manager.getAppWidgetIds(ComponentName(ctx, PetPlayerWidget::class.java))
            if (ids.isEmpty() && petIds.isEmpty()) return
            val tracker = ctx.container.tracker
            val np = tracker.now.value
            ctx.container.scope.launch {
                val s = ctx.container.settings.now()
                val ru = ctx.ru
                val tape = s.look == "TAPE"
                val accent = 0xFFC8743C.toInt()
                if (ids.isNotEmpty()) {
                    val art = tracker.art() ?: np?.cover?.let { Covers.bitmap(ctx, it) }
                    // Redrawing the picture only when the song or the look changes keeps the updates light.
                    val key = "${np?.title}|${np?.artist}|${art != null}|$tape"
                    if (key != last || picture == null) picture = if (tape) PlayerArt.tape(art, accent) else PlayerArt.record(art, accent)
                    last = key
                    manager.updateAppWidget(ids, views(ctx, picture!!))
                }
                if (petIds.isNotEmpty()) {
                    val pb = petBitmap(ctx, np?.playing == true)
                    val key = (pb?.first ?: "none") + "|$tape"
                    if (key != petKey || petPicture == null) petPicture = pb?.let { PlayerArt.withPet(it.second, accent, tape) } ?: if (tape) PlayerArt.tape(null, accent) else PlayerArt.record(null, accent)
                    petKey = key
                    manager.updateAppWidget(petIds, views(ctx, petPicture!!))
                }
            }
        }

        private fun views(ctx: Context, pic: android.graphics.Bitmap): RemoteViews {
                val ru = ctx.ru
                val tracker = ctx.container.tracker
                val np = tracker.now.value
                val views = RemoteViews(ctx.packageName, R.layout.widget_player)
                views.setImageViewBitmap(R.id.art, pic)
                if (np == null) {
                    views.setTextViewText(R.id.eyebrow, if (ru) "ТИШИНА" else "SILENCE")
                    views.setTextViewText(R.id.title, if (ru) "Ничего не играет" else "Nothing playing")
                    views.setTextViewText(R.id.artist, if (ru) "Включи музыку – питомец услышит" else "Play some music – your pet will hear")
                    views.setViewVisibility(R.id.progress, View.INVISIBLE)
                    views.setViewVisibility(R.id.times, View.INVISIBLE)
                    views.setImageViewResource(R.id.toggle, R.drawable.wp_play)
                } else {
                    views.setTextViewText(R.id.eyebrow, if (np.playing) (if (ru) "СЕЙЧАС ИГРАЕТ" else "NOW PLAYING") else (if (ru) "НА ПАУЗЕ" else "PAUSED"))
                    views.setTextViewText(R.id.title, np.title)
                    views.setTextViewText(R.id.artist, np.artist + if (np.album.isNotEmpty()) " · ${np.album}" else "")
                    views.setViewVisibility(R.id.progress, if (np.length > 0) View.VISIBLE else View.INVISIBLE)
                    val at = tracker.position().let { if (np.length > 0) it.coerceIn(0, np.length) else it.coerceAtLeast(0) }
                    if (np.length > 0) views.setProgressBar(R.id.progress, 1000, (at * 1000 / np.length).toInt(), false)
                    // Where the song is and how long it is; the launcher's chronometer runs on its own while it plays.
                    views.setViewVisibility(R.id.times, View.VISIBLE)
                    views.setChronometer(R.id.elapsed, android.os.SystemClock.elapsedRealtime() - at, null, np.playing)
                    views.setTextViewText(R.id.length, if (np.length > 0) clock(np.length) else "")
                    views.setImageViewResource(R.id.toggle, if (np.playing) R.drawable.wp_pause else R.drawable.wp_play)
                }
                views.setOnClickPendingIntent(R.id.prev, action(ctx, PREV, 1))
                views.setOnClickPendingIntent(R.id.toggle, action(ctx, TOGGLE, 2))
                views.setOnClickPendingIntent(R.id.next, action(ctx, NEXT, 3))
                // The picture opens the player itself; the words open Songling.
                val player = np?.app?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
                views.setOnClickPendingIntent(R.id.art, PendingIntent.getActivity(ctx, 4, player ?: Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                views.setOnClickPendingIntent(R.id.words, PendingIntent.getActivity(ctx, 5, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                return views
        }

        private fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

        private fun action(ctx: Context, what: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(ctx, code, Intent(ctx, PlayerWidget::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
