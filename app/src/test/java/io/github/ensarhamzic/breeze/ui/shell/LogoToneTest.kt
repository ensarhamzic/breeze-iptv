package io.github.ensarhamzic.breeze.ui.shell

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import coil3.EventListener
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import io.github.ensarhamzic.breeze.ui.theme.DarkTile
import io.github.ensarhamzic.breeze.ui.theme.LightTile
import java.util.concurrent.atomic.AtomicInteger
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SIZE = 76
private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLACK = 0xFF000000.toInt()

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class LogoToneTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun paint(color: Int) = Paint().apply { this.color = color }

    private fun picture(draw: Canvas.() -> Unit) =
        Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

    /** Thick letters that leave most of the picture free. */
    private fun Canvas.letters(color: Int, from: Int = 0, to: Int = 4) {
        for (i in from until to) {
            drawRect(i * 19f + 2, 20f, i * 19f + 8, 56f, paint(color))
            drawRect(i * 19f + 8, 35f, i * 19f + 16, 41f, paint(color))
        }
    }

    private val white = picture { letters(WHITE) }
    private val black = picture { letters(BLACK) }

    @Test fun light_and_dark_logos_are_told_apart() {
        assertEquals(LogoTone.LIGHT, toneOf(white))
        assertEquals("yellow", LogoTone.LIGHT, toneOf(picture { letters(0xFFFFE000.toInt()) }))
        assertEquals(LogoTone.DARK, toneOf(black))
        assertEquals("navy", LogoTone.DARK, toneOf(picture { letters(0xFF0A1A60.toInt()) }))
    }

    @Test fun a_logo_that_is_visible_on_both_tiles_is_left_alone() {
        assertEquals("orange", LogoTone.ANY, toneOf(picture { letters(0xFFE06010.toInt()) }))
        assertEquals("half and half", LogoTone.ANY, toneOf(picture { letters(WHITE, 0, 2); letters(BLACK, 2, 4) }))
    }

    @Test fun a_white_name_with_some_color_is_light() {
        assertEquals(LogoTone.LIGHT, toneOf(picture { letters(WHITE, 0, 2); letters(0xFFE06010.toInt(), 2, 4) }))
        assertEquals(LogoTone.DARK, toneOf(picture { letters(BLACK, 0, 2); letters(0xFFE06010.toInt(), 2, 4) }))
    }

    @Test fun transparent_parts_do_not_count() {
        // Black that nobody sees, and a soft shadow.
        val shadow = picture {
            drawRect(0f, 0f, 76f, 76f, paint(0x30000000))
            letters(WHITE)
        }
        assertEquals(LogoTone.LIGHT, toneOf(shadow))
        assertEquals("nothing in it", LogoTone.ANY, toneOf(picture {}))
        assertEquals("hardly anything", LogoTone.ANY, toneOf(picture { drawRect(0f, 0f, 76f, 76f, paint(0x20FFFFFF)) }))
    }

    @Test fun a_logo_with_its_own_background_is_left_alone() {
        for ((background, text) in listOf(WHITE to BLACK, BLACK to WHITE)) {
            assertEquals(LogoTone.ANY, toneOf(picture { drawColor(background); letters(text) }))
            // It is often not square, and then there is free space above and below.
            assertEquals(LogoTone.ANY, toneOf(picture { drawRect(0f, 15f, 76f, 61f, paint(background)); letters(text) }))
        }
    }

    // On the screen

    /** The logos on the server, by address. */
    private val logos = HashMap<String, Bitmap>()

    private fun png(address: String) = Buffer().also { logos.getValue(address).compress(Bitmap.CompressFormat.PNG, 100, it.outputStream()) }

    private val decoded = AtomicInteger()

    private fun pictures() = Pictures(
        ImageLoader.Builder(rule.activity).components {
            add(Fetcher.Factory<Uri> { data, options, _ ->
                Fetcher { SourceFetchResult(ImageSource(png("$data"), options.fileSystem), "image/png", DataSource.NETWORK) }
            })
        }.eventListenerFactory {
            object : EventListener() {
                override fun transformEnd(request: ImageRequest, output: Bitmap) {
                    decoded.incrementAndGet()
                }

                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    shown.incrementAndGet()
                }
            }
        }.build(),
    )

    private val shown = AtomicInteger()

    /** The color of the tile, taken from its edge where the logo never is. */
    private fun tile(): Int {
        rule.waitForIdle()
        val view = rule.activity.findViewById<View>(android.R.id.content)
        val screen = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(screen)) }
        // 46 dp wide, with 2 pixels each, and 4 dp free around the logo.
        return screen.getPixel(46, 3)
    }

    @Test fun each_logo_gets_a_tile_it_is_visible_on_in_both_themes() {
        val red = picture { letters(0xFFE06010.toInt()) }
        val addresses = listOf("white", "black", "red").associateWith { "http://example.test:8080/$it.png" }
        logos += addresses.values.zip(listOf(white, black, red))
        val pictures = pictures()
        var dark by mutableStateOf(false)
        var address by mutableStateOf<String?>(null)
        rule.setContent { BreezeTheme(dark) { Box { Logo("Name", address, pictures) } } }

        val expected = mapOf(
            (false to "white") to DarkTile, (false to "black") to LightTile, (false to "red") to LightTile,
            (true to "white") to DarkTile, (true to "black") to LightTile, (true to "red") to DarkTile,
        )
        for ((case, color) in expected) {
            val before = shown.get()
            dark = case.first
            address = addresses.getValue(case.second)
            rule.waitUntil("$case", 10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                shown.get() > before
            }
            assertEquals("$case", color, Color(tile()))
        }
        assertEquals("Once for each, whatever the theme", 3, decoded.get())

        // A letter has the tile of the theme, also after a logo that had another one.
        address = addresses.getValue("black")
        rule.waitForIdle()
        address = null
        assertEquals(DarkTile, Color(tile()))
        assertTrue(DarkTile.toArgb() != LightTile.toArgb())
    }
}
