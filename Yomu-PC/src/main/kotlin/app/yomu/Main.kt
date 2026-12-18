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
        val width = saved.getOrNull(0)?.toIntOrNull()?.coerceIn(860, 6000) ?: 1280
        val height = saved.getOrNull(1)?.toIntOrNull()?.coerceIn(600, 4000) ?: 860
        val windowState = rememberWindowState(
            placement = if (saved.getOrNull(2) == "true") WindowPlacement.Maximized else WindowPlacement.Floating,
            position = WindowPosition(Alignment.Center),
            size = DpSize(width.dp, height.dp),
        )
        var floatingSize by remember { mutableStateOf(DpSize(width.dp, height.dp)) }
        var beforeFullscreen by remember { mutableStateOf(WindowPlacement.Floating) }
        LaunchedEffect(windowState.size, windowState.placement) {
            if (windowState.placement == WindowPlacement.Floating) floatingSize = windowState.size
        }
        LaunchedEffect(vm.fullscreen) {
            if (vm.fullscreen) {
                if (windowState.placement != WindowPlacement.Fullscreen) beforeFullscreen = windowState.placement
                windowState.placement = WindowPlacement.Fullscreen
            } else if (windowState.placement == WindowPlacement.Fullscreen) windowState.placement = beforeFullscreen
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
            App(vm, onLeave = ::close)
        }
    }
    exitProcess(0)
}
