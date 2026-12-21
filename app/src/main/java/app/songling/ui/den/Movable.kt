package app.songling.ui.den

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import app.songling.container
import app.songling.domain.Item
import app.songling.domain.Studio
import app.songling.ui.art.DenArt
import app.songling.ui.art.DenLook
import app.songling.ui.art.PetArt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The things of the room out now that were moved by hand (#81), by their place. */
val Studio.movedThings: Map<Item, Pair<Int, Int>>
    get() = s.moved.mapNotNull { (k, v) -> Item.entries.firstOrNull { it.name == k }?.let { it to v } }.toMap()

/** The band's frame, when moved on its own (#94). */
val Studio.movedBand: Pair<Int, Int>? get() = s.moved[DenArt.BAND]

/** [d] with the thing [part] (a place's name or the band's frame) at [o]. */
private fun DenLook.with(part: String, o: Pair<Int, Int>): DenLook =
    if (part == DenArt.BAND) copy(band = o) else Item.entries.firstOrNull { it.name == part }?.let { copy(moved = moved + (it to o)) } ?: this

/**
 * The den, with its things moved by hand (#81): hold one and drag it; it stays where it's dropped, in this pet's
 * room. A tap goes to [onTap]; a long press on the pet, or on bare wall and floor, to [onHold]; a quick swipe
 * sideways to [onSwipe] with 1 (to the left: the next one) or -1 (#77).
 */
@Composable
fun MovableDen(den: DenLook, movable: Boolean = true, onTap: () -> Unit = {}, onHold: (() -> Unit)? = null, onSwipe: ((Int) -> Unit)? = null) {
    val co = LocalContext.current.container
    val scope = rememberCoroutineScope()
    var drag by remember { mutableStateOf<Pair<String, Pair<Int, Int>>?>(null) }
    // the band's frame kept where it hangs while the album's one moves away from it (#94)
    var keepBand by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val now by rememberUpdatedState(den)
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val swipe by rememberUpdatedState(onSwipe)
    // a long press in this touch: then sideways is moving a thing (or nothing), not swiping to another pet
    var held by remember { mutableStateOf(false) }
    val look = drag?.let { (i, o) -> (keepBand?.let { den.copy(band = it) } ?: den).with(i, o) } ?: den
    fun onPet(d: DenLook, x: Int, y: Int) = d.pet != null && x in DenArt.PET_X until DenArt.PET_X + PetArt.W && y in DenArt.PET_Y until DenArt.PET_Y + PetArt.H
    Box(Modifier.fillMaxWidth()
        .pointerInput(Unit) {
            var start = 0 to 0; var acc = Offset.Zero; var slot: String? = null
            detectDragGesturesAfterLongPress(
                onDragStart = { o ->
                    val k = size.width / DenArt.W.toFloat(); val x = (o.x / k).toInt(); val y = (o.y / k).toInt(); val d = now
                    // the pet keeps its long press (its card); a thing under it stays put. One detector for both: a
                    // second one's long press would take the finger's moves for itself.
                    slot = if (!movable || onPet(d, x, y)) null else DenArt.partAt(d, x, y)
                    slot?.let { s ->
                        start = (if (s == DenArt.BAND) d.bandAt else d.moved[Item.valueOf(s)]) ?: (0 to 0); acc = Offset.Zero; drag = s to start
                        keepBand = if (s == Item.POSTER.name && d.band == null) d.bandAt ?: (0 to 0) else null
                        // a light buzz: it's in hand now and can be dragged (#94)
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    } ?: hold?.invoke()
                    held = true
                },
                onDrag = { ch, delta ->
                    val s = slot ?: return@detectDragGesturesAfterLongPress
                    ch.consume(); acc += delta
                    val k = size.width / DenArt.W.toFloat()
                    drag = s to DenArt.clamp(now, s, start.first + (acc.x / k).roundToInt(), start.second + (acc.y / k).roundToInt())
                },
                onDragEnd = {
                    val d = drag
                    val kb = keepBand
                    if (d != null) co.write { settings.update {
                        val m = if (d.second == (0 to 0) && d.first != DenArt.BAND) it.moved - d.first else it.moved + (d.first to d.second)
                        it.copy(moved = if (kb != null) m + (DenArt.BAND to kb) else m)
                    } }
                    slot = null
                    // held until the saved place comes back, so the thing doesn't jump home for a frame
                    scope.launch { delay(200); drag = null; keepBand = null }
                },
                onDragCancel = { drag = null; slot = null; keepBand = null },
            )
        }
        .pointerInput(Unit) {
            // A swipe is told only when the finger is lifted, and nothing is taken from the others on the way: a drag
            // detector that took the first move would cancel the moving of a thing.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                held = false
                while (true) {
                    val c = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
                    if (c.pressed) continue
                    val dx = c.position.x - down.position.x; val dy = c.position.y - down.position.y
                    val quick = c.uptimeMillis - down.uptimeMillis < 700
                    if (!held && quick && kotlin.math.abs(dx) > size.width / 6f && kotlin.math.abs(dx) > 2 * kotlin.math.abs(dy)) swipe?.invoke(if (dx < 0) 1 else -1)
                    break
                }
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(onTap = { tap() })
        }) {
        app.songling.ui.components.DenView(look)
    }
}
