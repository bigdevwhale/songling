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
        assertEquals(Item.BEANBAG, app.songling.ui.art.DenArt.itemAt(d, 166, 124))
        assertEquals(Item.PLANT, app.songling.ui.art.DenArt.itemAt(d, 183, 100))
        assertEquals(Item.TREE, app.songling.ui.art.DenArt.itemAt(d, 41, 100))
        // dragged far off, it stops at the room's edge
        assertEquals(-160 to 1, app.songling.ui.art.DenArt.clamp(d, Item.BEANBAG, -500, 50))
        // and moved, it is found where it went, no longer where it stood
        val moved = d.copy(moved = mapOf(Item.BEANBAG to (-100 to 0)))
        assertEquals(Item.BEANBAG, app.songling.ui.art.DenArt.itemAt(moved, 66, 124))
        assertEquals(Item.RUG, app.songling.ui.art.DenArt.itemAt(moved, 150, 124))
    }
}
