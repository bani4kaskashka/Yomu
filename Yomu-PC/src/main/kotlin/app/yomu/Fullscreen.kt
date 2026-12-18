package app.yomu

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

/** The few Windows calls needed to take the frame off a window and put it back. */
@Suppress("FunctionName")
private interface User32 : StdCallLibrary {
    fun GetWindowLongPtrW(window: Pointer, index: Int): Long
    fun SetWindowLongPtrW(window: Pointer, index: Int, value: Long): Long
    fun GetWindowPlacement(window: Pointer, placement: Pointer): Boolean
    fun SetWindowPlacement(window: Pointer, placement: Pointer): Boolean
    fun MonitorFromWindow(window: Pointer, flags: Int): Pointer?
    fun GetMonitorInfoW(monitor: Pointer, info: Pointer): Boolean
    fun SetWindowPos(window: Pointer, after: Pointer?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean
}

/**
 * Real full screen on Windows: the window loses its title bar and borders and covers the whole screen,
 * task bar included. Asking Java for full screen only stretches the framed window and leaves the task bar on top.
 */
class BorderlessFullscreen {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")
    private val user32: User32? by lazy { runCatching { Native.load("user32", User32::class.java) }.getOrNull() }

    /** How the window looked before: its style bits and where it was. */
    private var style = 0L
    private var placement: Memory? = null

    val active: Boolean get() = placement != null

    /**
     * Loads the Windows calls ahead of time, off the main thread. The first load takes a moment,
     * and without this the first press of F11 would seem to do nothing.
     */
    fun prepare() {
        if (!windows) return
        Thread({ user32 }, "yomu-fullscreen").apply { isDaemon = true }.start()
    }

    /**
     * Switches the window with this handle. Returns false when it could not be done here,
     * so the caller can fall back to the plain way.
     */
    fun set(handle: Long, on: Boolean): Boolean {
        if (!windows || handle == 0L) return false
        if (on == active) return true
        val api = user32 ?: return false
        val window = Pointer(handle)
        return try {
            if (on) enter(api, window) else leave(api, window)
        } catch (_: Throwable) {
            false
        }
    }

    private fun enter(api: User32, window: Pointer): Boolean {
        // WINDOWPLACEMENT is 44 bytes and starts with its own size.
        val where = Memory(44).apply { clear(); setInt(0, 44) }
        if (!api.GetWindowPlacement(window, where)) return false
        // MONITORINFO is 40 bytes: its size, then the whole screen as left, top, right, bottom.
        val info = Memory(40).apply { clear(); setInt(0, 40) }
        val monitor = api.MonitorFromWindow(window, MONITOR_NEAREST) ?: return false
        if (!api.GetMonitorInfoW(monitor, info)) return false
        val left = info.getInt(4)
        val top = info.getInt(8)
        val right = info.getInt(12)
        val bottom = info.getInt(16)
        if (right <= left || bottom <= top) return false

        style = api.GetWindowLongPtrW(window, STYLE)
        placement = where
        api.SetWindowLongPtrW(window, STYLE, style and FRAME.inv())
        api.SetWindowPos(window, null, left, top, right - left, bottom - top, KEEP_OWNER_ORDER or FRAME_CHANGED)
        return true
    }

    private fun leave(api: User32, window: Pointer): Boolean {
        val where = placement ?: return true
        placement = null
        api.SetWindowLongPtrW(window, STYLE, style)
        api.SetWindowPlacement(window, where)
        api.SetWindowPos(window, null, 0, 0, 0, 0, NO_MOVE or NO_SIZE or NO_ORDER or KEEP_OWNER_ORDER or FRAME_CHANGED)
        return true
    }

    private companion object {
        const val STYLE = -16
        /** Title bar, borders you can drag, and the buttons in the title bar. */
        const val FRAME = 0x00CF0000L
        const val MONITOR_NEAREST = 2
        const val NO_SIZE = 0x0001
        const val NO_MOVE = 0x0002
        const val NO_ORDER = 0x0004
        const val FRAME_CHANGED = 0x0020
        const val KEEP_OWNER_ORDER = 0x0200
    }
}
