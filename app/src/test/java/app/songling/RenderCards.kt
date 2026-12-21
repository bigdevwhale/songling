package app.songling

import androidx.test.core.app.ApplicationProvider
import app.songling.data.DemoSeed
import app.songling.domain.Span
import app.songling.ui.cards.Postcard
import app.songling.ui.cards.Postcards
import app.songling.ui.cards.Shape
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The postcards over the demo's music, drawn to PNGs (run with `-Prender`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w393dp-h851dp-xxhdpi")
class RenderCards {
    private val out = File(System.getProperty("render.out") ?: "build/art", "cards").apply { mkdirs() }

    @Test fun render() {
        val app = ApplicationProvider.getApplicationContext<SonglingApp>()
        val c = app.container
        runBlocking { DemoSeed.seedIfEmpty(app, c) }
        val st = runBlocking { c.studio() }
        for (card in listOf(Postcard.PET, Postcard.ZOO)) for (shape in Shape.entries) {
            val b = Postcards.draw(app, st, card, Span.MONTH, shape, true)
            File(out, "${card.name.lowercase()}-${shape.name.lowercase()}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
