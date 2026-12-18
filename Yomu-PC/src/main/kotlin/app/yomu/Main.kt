package app.yomu

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.yomu.data.Paths
import app.yomu.ui.App
import app.yomu.ui.AppState
import org.jetbrains.skia.Image
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import kotlin.system.exitProcess

/** Unexpected errors go to a small log file next to the settings, so a problem can be looked into later. */
private fun logCrashes() {
    Thread.setDefaultUncaughtExceptionHandler { _, e ->
        runCatching {
            val log = File(Paths.data, "yomu.log")
            log.parentFile?.mkdirs()
            if (log.length() > 512 * 1024) log.delete()
            val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }
            log.appendText("${LocalDateTime.now()}\n$trace\n")
        }
    }
}

fun main() {
    logCrashes()
    val vm = AppState()
    val iconBytes = object {}.javaClass.getResourceAsStream("/icon.png")?.use { it.readBytes() }
    application {
        // Window size from last time, as "width,height,maximized".
        val saved = remember { vm.store.window.split(',') }
        // The window must fit above the task bar. On a small screen its bottom, with the Full screen button, would hide behind it.
        val room = remember { runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull() }
        val width = (saved.getOrNull(0)?.toIntOrNull()?.coerceIn(860, 6000) ?: 1280).coerceAtMost(maxOf(860, room?.width ?: 6000))
        val height = (saved.getOrNull(1)?.toIntOrNull()?.coerceIn(600, 4000) ?: 860).coerceAtMost(maxOf(600, room?.height ?: 4000))
        val windowState = rememberWindowState(
            placement = if (saved.getOrNull(2) == "true") WindowPlacement.Maximized else WindowPlacement.Floating,
            position = WindowPosition(Alignment.Center),
            size = DpSize(width.dp, height.dp),
        )
        var floatingSize by remember { mutableStateOf(DpSize(width.dp, height.dp)) }
        var beforeFullscreen by remember { mutableStateOf(WindowPlacement.Floating) }
        val borderless = remember { BorderlessFullscreen().also { it.prepare() } }
        LaunchedEffect(windowState.size, windowState.placement) {
            // In full screen the window is as big as the screen. That is not the size to remember.
            if (!vm.fullscreen && !borderless.active && windowState.placement == WindowPlacement.Floating) floatingSize = windowState.size
        }

        fun close() {
            val placement = if (windowState.placement == WindowPlacement.Fullscreen) beforeFullscreen else windowState.placement
            vm.store.window = "${floatingSize.width.value.toInt()},${floatingSize.height.value.toInt()},${placement == WindowPlacement.Maximized}"
            vm.shutdown()
            exitApplication()
        }

        val icon = remember { iconBytes?.let { BitmapPainter(Image.makeFromEncoded(it).toComposeImageBitmap()) } }
        Window(onCloseRequest = ::close, state = windowState, title = "Yomu", icon = icon, onPreviewKeyEvent = { vm.onFirstKey(it) }, onKeyEvent = { vm.onKey(it) }) {
            LaunchedEffect(Unit) { window.minimumSize = Dimension(860, 600) }
            // Sync runs only while the app is open. Nothing listens on the network until the person connects a device.
            LaunchedEffect(Unit) { vm.sync.foreground(true) }
            LaunchedEffect(vm.fullscreen) {
                // The real thing first: no title bar, no borders, over the task bar.
                if (borderless.set(window.windowHandle, vm.fullscreen)) return@LaunchedEffect
                // Where that is not possible, the plain way: the window is stretched over the screen.
                if (vm.fullscreen) {
                    if (windowState.placement != WindowPlacement.Fullscreen) beforeFullscreen = windowState.placement
                    windowState.placement = WindowPlacement.Fullscreen
                } else if (windowState.placement == WindowPlacement.Fullscreen) windowState.placement = beforeFullscreen
            }
            App(vm, onLeave = ::close)
        }
    }
    exitProcess(0)
}
