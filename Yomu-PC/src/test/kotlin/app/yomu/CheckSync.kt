package app.yomu

import androidx.compose.ui.input.key.Key
import app.yomu.data.Gallery
import app.yomu.data.Store
import app.yomu.data.SyncEngine
import app.yomu.data.Tag
import app.yomu.ui.AppState
import app.yomu.ui.SourceGroup
import app.yomu.ui.allSourceGroups
import app.yomu.ui.newImageLoader
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Sync in the real app, off screen: the Settings screen of one app is clicked through, and a second app
 * (same code, no window) is the other device. Both stay on this computer's own address, on ports of their own,
 * so nothing reaches the network and no firewall question comes up. Everything in it is made up.
 * Run: gradlew checkSync, or gradlew checkSync -Pout=some/folder to also save pictures of the Sync block.
 */
fun main(args: Array<String>) {
    val out = args.firstOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
    val tmp = Files.createTempDirectory("yomu-sync-check").toFile()
    var failed = 0
    fun say(what: String, ok: Boolean, detail: String = "") {
        if (!ok) failed++
        println("${if (ok) "ok    " else "FAILED"}  $what${if (detail.isEmpty()) "" else "  ($detail)"}")
    }
    val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    val ports = (1..2).map { DatagramSocket(0) }.let { s -> s.map { it.localPort }.also { s.forEach { it.close() } } }
    fun gallery(id: String) = Gallery(sourceId = "demo", id = id, title = "Entry $id", thumb = "https://example.invalid/$id.jpg", pages = 20, tags = listOf(Tag("", "tag")))

    runBlocking(Dispatchers.Main) {
        val demo = DemoSource(File(tmp, "pictures"))
        val groups = listOf(SourceGroup("Made up", listOf(demo))) + allSourceGroups()
        fun app(name: String, mine: Int, other: Int): AppState {
            val store = Store(File(tmp, "data-$name"))
            store.defaultSource = "demo"
            store.ageConfirmed = true
            return AppState(store, groups, newImageLoader(File(tmp, "cache-$name"))) {
                SyncEngine(it, udpPort = mine, extraTargets = listOf(InetSocketAddress(local, other)), interval = 600_000, bind = local)
            }
        }
        var a = app("a", ports[0], ports[1])
        val b = app("b", ports[1], ports[0])
        var stage = Stage(a)
        var n = 0
        fun shot(name: String) {
            if (out != null) stage.shot(File(out, "%02d-%s.png".format(++n, name)))
        }
        val background = CoroutineScope(Dispatchers.IO)

        // What each one has before they meet.
        a.store.toggleFavorite(gallery("a1"))
        a.store.toggleFavorite(gallery("a2"))
        a.store.toggleFavTag(Tag.parse("female:glasses"))
        b.store.toggleFavorite(gallery("b1"))
        b.store.toggleBlockedTag(Tag.parse("male:hat"))
        b.store.recordHistory(gallery("b1"), 7, persist = true)

        a.sync.foreground(true)
        b.sync.foreground(true)
        stage.settle(800)
        say("nothing listens on the network before sync is used", !a.sync.status.value.listening && !b.sync.status.value.listening)

        stage.click(40, 160)
        stage.settle(600)
        shot("settings-not-paired")

        // Show a code on the app with the screen, and let the other one join with the QR picture.
        stage.click(SHOW_CODE_X, BUTTONS_Y)
        say("Show a code opens a code", stage.await(10) { a.sync.status.value.offer != null })
        stage.settle(600)
        shot("show-a-code")
        val offer = a.sync.status.value.offer
        val read = runCatching { readQr(stage) }.getOrNull()
        say("the QR picture on screen reads back as the code and address", offer != null && read == offer.qr, "read ${read != null}")
        say("the code has 8 characters", offer?.code?.length == 8)
        val white = stage.stats(540, 300, 740, 500).brightness
        if (offer != null) {
            val port = offer.qr.substringAfter("p=").substringBefore("&")
            var problem: String? = "not done"
            var done = false
            background.launch {
                problem = b.sync.join("yomu:pair?c=${offer.code}&p=$port&a=127.0.0.1")
                done = true
            }
            say("the other device joins with the code", stage.await(30) { done } && problem == null, problem ?: "")
            say("both are in a group now", stage.await(10) { a.sync.paired && b.sync.paired })
            stage.settle(800)
            val after = stage.stats(540, 300, 740, 500).brightness
            say("the code dialog closed itself when the device joined", after < white - 60, "brightness %.0f, then %.0f".format(white, after))
            shot("settings-paired")
            say("the device list has the other device", a.sync.status.value.peers.size == 1)
        }

        // Everything flows both ways.
        say(
            "favourites, tags and history are the same on both",
            stage.await(20) {
                a.store.favorites.size == 3 && b.store.favorites.size == 3 && a.store.blockedTags.size == 1 && b.store.favTags.size == 1 &&
                    a.store.history.size == 1 && a.store.history.firstOrNull()?.page == 7
            },
            "favourites ${a.store.favorites.size} and ${b.store.favorites.size}, history ${a.store.history.size}",
        )
        say("the order of favourites is the same on both", a.store.favorites.map { it.id } == b.store.favorites.map { it.id })

        a.store.toggleFavorite(gallery("a3"))
        say("a new favourite reaches the other device by itself", stage.await(20) { b.store.favorites.any { it.id == "a3" } })
        b.store.toggleFavorite(gallery("a1"))
        say("a removal on the other device arrives here", stage.await(20) { a.store.favorites.none { it.id == "a1" } })
        b.store.removeHistory(gallery("b1"))
        say("a history entry removed there is removed here", stage.await(20) { a.store.history.isEmpty() })
        a.store.defaultLanguage = "english"
        b.store.setSourceHidden("nh", true)
        say("the two shared settings travel", stage.await(20) { b.store.defaultLanguage == "english" && a.store.isSourceHidden("nh") })
        a.store.readerMode = "rtl"
        stage.settle(4000)
        say("a setting that belongs to one device stays there", b.store.readerMode == "vertical")

        // Sync now.
        val before = a.sync.status.value.peers.firstOrNull()?.lastSync ?: 0
        stage.settle(1100)
        stage.click(SYNC_NOW_X, PAIRED_BUTTONS_Y)
        say("Sync now syncs with the other device", stage.await(15) { (a.sync.status.value.peers.firstOrNull()?.lastSync ?: 0) > before })
        stage.settle(500)
        shot("after-sync-now")

        // Close the app and start it again.
        stage.close()
        a.shutdown()
        say("closing the app stops listening", !a.sync.status.value.listening)
        b.store.toggleFavorite(gallery("b2"))
        a = app("a", ports[0], ports[1])
        stage = Stage(a)
        say("after a restart it still knows its group and what it had", a.sync.paired && a.store.favorites.size == 3 && a.store.isSourceHidden("nh"), "favourites ${a.store.favorites.size}")
        a.sync.foreground(true)
        say("after a restart it listens again and catches up", stage.await(20) { a.sync.status.value.listening && a.store.favorites.any { it.id == "b2" } })

        // Stop syncing, with its question.
        stage.click(40, 160)
        stage.settle(600)
        stage.click(STOP_X, PAIRED_BUTTONS_Y)
        stage.settle(500)
        shot("stop-question")
        say("Stop syncing asks first", a.sync.paired)
        stage.click(STOP_CONFIRM_X, STOP_CONFIRM_Y)
        say("Stop syncing leaves the group and closes the network", stage.await(10) { !a.sync.paired && !a.sync.status.value.listening })
        say("everything saved stays after Stop syncing", a.store.favorites.size == 4, "favourites ${a.store.favorites.size}")
        stage.settle(400)
        shot("settings-after-stop")

        // Enter a code: the other device shows one, this one types it.
        val theirs = b.sync.openPairing()
        say("the other device shows a code", theirs != null)
        stage.click(ENTER_CODE_X, BUTTONS_Y)
        stage.settle(600)
        stage.type("zzzz")
        stage.settle(300)
        shot("enter-a-code")
        stage.key(Key.Enter)
        stage.settle(1500)
        say("a code that is too short is refused and the dialog stays", !a.sync.paired)
        if (theirs != null) {
            repeat(4) { stage.key(Key.Backspace) }
            stage.type(theirs.code.substring(0, 4).lowercase() + "-" + theirs.code.substring(4))
            stage.settle(300)
            stage.key(Key.Enter)
            say("typing the other device's code joins its group", stage.await(30) { a.sync.paired })
            stage.settle(800)
            shot("settings-joined-by-code")
            b.store.toggleFavorite(gallery("b3"))
            say("and they sync again", stage.await(20) { a.store.favorites.any { it.id == "b3" } })
        }

        stage.close()
        a.shutdown()
        b.shutdown()
    }
    tmp.deleteRecursively()
    println(if (failed == 0) "Everything passed." else "$failed checks failed.")
    exitProcess(if (failed == 0) 0 else 1)
}

// Where things are in the Sync block of a 1280 x 860 window.
private const val BUTTONS_Y = 454
private const val SHOW_CODE_X = 168
private const val ENTER_CODE_X = 306
private const val PAIRED_BUTTONS_Y = 460
private const val SYNC_NOW_X = 158
private const val STOP_X = 286
private const val STOP_CONFIRM_X = 842
private const val STOP_CONFIRM_Y = 487

/** Reads a QR code off the screen the way a camera would. */
private fun readQr(stage: Stage): String {
    val image = stage.picture()
    val pixels = IntArray(image.width * image.height)
    image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
    val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels)))
    return QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true)).text
}
