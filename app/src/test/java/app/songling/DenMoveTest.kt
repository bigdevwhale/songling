package app.songling

import app.songling.domain.Item
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Things in the den held and moved (#81): found under a finger by their painted pixels, and kept inside the room. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DenMoveTest {
    @Test fun thingsMoveAndStayInTheRoom() {
        val d = app.songling.ui.art.DenLook(items = setOf(Item.RUG, Item.BEANBAG, Item.PLANT, Item.TREE))
        // the bean bag is found under a finger, the monstera over it
        assertEquals(Item.BEANBAG.name, app.songling.ui.art.DenArt.partAt(d, 166, 124))
        assertEquals(Item.PLANT.name, app.songling.ui.art.DenArt.partAt(d, 183, 100))
        assertEquals(Item.TREE.name, app.songling.ui.art.DenArt.partAt(d, 41, 100))
        // dragged far off, it stops at the room's edge
        assertEquals(-160 to 1, app.songling.ui.art.DenArt.clamp(d, Item.BEANBAG.name, -500, 50))
        // and moved, it is found where it went, no longer where it stood
        val moved = d.copy(moved = mapOf(Item.BEANBAG to (-100 to 0)))
        assertEquals(Item.BEANBAG.name, app.songling.ui.art.DenArt.partAt(moved, 66, 124))
        assertEquals(Item.RUG.name, app.songling.ui.art.DenArt.partAt(moved, 150, 124))
    }

    /** The two posters move each on its own, and a frame is taken by the middle of its picture too (#94). */
    @Test fun postersMoveApart() {
        val A = app.songling.ui.art.DenArt
        val d = app.songling.ui.art.DenLook(items = setOf(Item.POSTER))
        val (p, q) = A.posterRects(d)
        assertEquals(Item.POSTER.name, A.partAt(d, p[0] + p[2] / 2, p[1] + p[3] / 2))
        assertEquals(A.BAND, A.partAt(d, q[0] + q[2] / 2, q[1] + q[3] / 2))
        // the album's frame moved before the band's ever was: the band's went along (as it used to)
        val old = d.copy(moved = mapOf(Item.POSTER to (0 to 30)))
        assertEquals(q[1] + 30, A.posterRects(old)[1][1])
        // the band's moved on its own: the album's stays
        val apart = old.copy(band = (-20 to 0))
        assertEquals(p[1] + 30, A.posterRects(apart)[0][1])
        assertEquals(q[0] - 20, A.posterRects(apart)[1][0])
        assertEquals(q[1], A.posterRects(apart)[1][1])
        assertEquals(A.BAND, A.partAt(apart, q[0] - 20 + q[2] / 2, q[1] + q[3] / 2))
    }
}
