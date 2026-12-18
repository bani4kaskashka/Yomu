package app.yomu

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.yomu.ui.App
import app.yomu.ui.AppState
import kotlinx.coroutines.delay
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.sqrt

/**
 * Runs the whole app off screen, on the same thread the real window uses, so it can be clicked through
 * and looked at without opening a window. Everything here must be called on the main (Swing) thread.
 */
class Stage(val vm: AppState, val width: Int = 1280, val height: Int = 860) {
    private val scene = ImageComposeScene(width, height, Density(1f)) { App(vm, onLeave = {}) }

    private fun frame(): Image = scene.render(System.nanoTime())

    /** Lets the app run for [ms] milliseconds, drawing frames as it goes. */
    suspend fun settle(ms: Int = 400) {
        repeat((ms / 16).coerceAtLeast(1)) {
            frame().close()
            delay(16)
        }
    }

    /** Waits until [condition] holds. Returns false when it did not within [seconds]. */
    suspend fun await(seconds: Int = 40, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (!condition()) {
            if (System.currentTimeMillis() > end) return false
            settle(100)
        }
        settle(300)
        return true
    }

    suspend fun click(x: Int, y: Int, button: PointerButton = PointerButton.Primary) {
        val at = Offset(x.toFloat(), y.toFloat())
        val down = if (button == PointerButton.Primary) PointerButtons(isPrimaryPressed = true) else PointerButtons(isSecondaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Move, at)
        settle(50)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = down, button = button)
        settle(50)
        scene.sendPointerEvent(PointerEventType.Release, at, buttons = PointerButtons(), button = button)
        settle(250)
    }

    suspend fun wheel(x: Int, y: Int, amount: Float) {
        scene.sendPointerEvent(PointerEventType.Scroll, Offset(x.toFloat(), y.toFloat()), scrollDelta = Offset(0f, amount))
        settle(250)
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    /** Presses a key the way the window does: first whatever has the keyboard, then the app's own shortcuts. */
    suspend fun key(key: Key, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false) {
        val down = KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift, isCtrlPressed = ctrl, isAltPressed = alt)
        if (!vm.onFirstKey(down) && !scene.sendKeyEvent(down)) vm.onKey(down)
        val up = KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift, isCtrlPressed = ctrl, isAltPressed = alt)
        if (!vm.onFirstKey(up)) scene.sendKeyEvent(up)
        settle(250)
    }

    /** Types text into whatever has the keyboard, the way a real keyboard delivers it. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    suspend fun type(text: String) {
        val from = java.awt.Canvas()
        for (c in text) {
            val typed = java.awt.event.KeyEvent(from, java.awt.event.KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, java.awt.event.KeyEvent.VK_UNDEFINED, c)
            scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = c.code, nativeEvent = typed))
            settle(40)
        }
    }

    /** What is on screen, as pixels. Only for screens that show made-up content or none. */
    fun picture(): java.awt.image.BufferedImage {
        val image = frame()
        val pixels = ImageIO.read(ByteArrayInputStream(image.encodeToData(EncodedImageFormat.PNG)!!.bytes))
        image.close()
        return pixels
    }

    /** Saves what is on screen as a PNG. Only for screens that show made-up content. */
    fun shot(file: File) {
        val image = frame()
        file.parentFile?.mkdirs()
        file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        image.close()
    }

    /** Numbers about an area of the screen, for telling "a picture was drawn here" without looking at it. */
    fun stats(x0: Int = 0, y0: Int = 0, x1: Int = width, y1: Int = height): Stats {
        val image = frame()
        val pixels = ImageIO.read(ByteArrayInputStream(image.encodeToData(EncodedImageFormat.PNG)!!.bytes))
        image.close()
        var n = 0
        var sum = 0.0
        var squares = 0.0
        val colours = HashSet<Int>()
        for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) {
            val rgb = pixels.getRGB(x, y)
            val luma = 0.299 * (rgb shr 16 and 255) + 0.587 * (rgb shr 8 and 255) + 0.114 * (rgb and 255)
            sum += luma
            squares += luma * luma
            // Colours rounded to 4 bits a channel, so noise does not count as variety.
            colours += rgb and 0xF0F0F0
            n++
        }
        val mean = sum / n
        return Stats(mean, sqrt((squares / n - mean * mean).coerceAtLeast(0.0)), colours.size)
    }

    fun close() = scene.close()
}

data class Stats(val brightness: Double, val contrast: Double, val colours: Int) {
    override fun toString() = "brightness %.0f, contrast %.0f, %d colours".format(brightness, contrast, colours)
}
