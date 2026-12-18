package app.yomu

import app.yomu.data.Gallery
import app.yomu.data.HistoryEntry
import app.yomu.data.SyncCodec
import app.yomu.data.SyncEngine
import app.yomu.data.SyncHost
import app.yomu.data.SyncItem
import app.yomu.data.SyncMerge
import app.yomu.data.SyncMeta
import app.yomu.data.SyncState
import app.yomu.data.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Sync between devices, tried out with several pretend devices on this one computer.
 * Nothing here talks to a site or to another machine.
 */
class SyncTest {
    /** A pretend device: the same lists the app keeps, changed the same way the app changes them. */
    private class Device(override val deviceName: String, private val time: () -> Long = { tick() }) : SyncHost {
        val favorites = ArrayList<Gallery>()
        val history = ArrayList<HistoryEntry>()
        val favTags = ArrayList<Tag>()
        val blockedTags = ArrayList<Tag>()
        val settings = HashMap<String, String>()
        val meta = SyncMeta()
        var config = ""
        var merges = 0

        override fun loadConfig() = config
        override fun saveConfig(text: String) {
            config = text
        }

        override suspend fun merge(remote: SyncState?): SyncState = mergeNow(remote)

        @Synchronized private fun mergeNow(remote: SyncState?): SyncState {
            val mine = SyncCodec.pack(favorites, history, favTags, blockedTags, settings, meta)
            if (remote == null) return mine
            val before = mine.digest()
            val merged = SyncMerge.merge(mine, remote, time())
            if (merged.digest() != before) {
                merges++
                val u = SyncCodec.unpack(merged)
                favorites.clear(); favorites += u.favorites
                history.clear(); history += u.history
                favTags.clear(); favTags += u.favTags
                blockedTags.clear(); blockedTags += u.blockedTags
                settings.putAll(u.settings)
                meta.times.clear(); meta.times.putAll(u.meta.times)
                meta.gone.clear(); meta.gone.putAll(u.meta.gone)
            }
            return merged
        }

        @Synchronized fun addFav(id: String) {
            favorites.add(0, gallery(id))
            meta.touch(SyncState.FAV, "t:$id", time())
        }

        @Synchronized fun removeFav(id: String) {
            favorites.removeAll { it.id == id }
            meta.remove(SyncState.FAV, "t:$id", time())
        }

        @Synchronized fun read(id: String, page: Int) {
            history.removeAll { it.gallery.id == id }
            history.add(0, HistoryEntry(gallery(id), page, time()))
            meta.gone.remove("${SyncState.HIST}|t:$id")
        }

        @Synchronized fun forget(id: String) {
            history.removeAll { it.gallery.id == id }
            meta.gone["${SyncState.HIST}|t:$id"] = time()
        }

        @Synchronized fun addTag(label: String, blocked: Boolean = false) {
            (if (blocked) blockedTags else favTags) += Tag.parse(label)
            meta.touch(if (blocked) SyncState.BLOCKED_TAGS else SyncState.FAV_TAGS, label, time())
        }

        @Synchronized fun set(key: String, value: String) {
            settings[key] = value
            meta.touch(SyncState.SETTINGS, key, time())
        }

        @Synchronized fun favIds() = favorites.map { it.id }
        @Synchronized fun histIds() = history.map { it.gallery.id }
    }

    private class Node(val device: Device, val udp: Int, others: List<Int>) {
        val engine = SyncEngine(device, udpPort = udp, extraTargets = others.map { InetSocketAddress(LOCAL, it) }, interval = 600_000, bind = LOCAL)

        suspend fun up(): Node {
            engine.start()
            repeat(100) {
                if (engine.status.value.listening) return this
                delay(50)
            }
            error("engine did not start")
        }

        /** The QR text this node shows, pointed at this computer so the test does not depend on a network. */
        suspend fun qr(): String {
            val offer = engine.openPairing()!!
            val port = offer.qr.substringAfter("p=").substringBefore("&")
            return "yomu:pair?c=${offer.code}&p=$port&a=127.0.0.1"
        }
    }

    private fun freePorts(n: Int): List<Int> {
        val sockets = (1..n).map { DatagramSocket(0) }
        return sockets.map { it.localPort }.also { sockets.forEach { s -> s.close() } }
    }

    // ---- merging, with no network ----

    @Test
    fun newerChangeWins() {
        val a = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(10, false, "old") }
        val b = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(20, false, "new") }
        assertEquals("new", SyncMerge.merge(a, b, NOW).section(SyncState.FAV)["k"]!!.value)
        assertEquals("new", SyncMerge.merge(b, a, NOW).section(SyncState.FAV)["k"]!!.value)
    }

    @Test
    fun removalBeatsOlderAddAndLosesToNewerAdd() {
        val added = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(NOW - 50, false, "x") }
        val removedLater = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(NOW - 10, true, "") }
        val removedEarlier = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(NOW - 90, true, "") }
        assertTrue(SyncMerge.merge(added, removedLater, NOW).section(SyncState.FAV)["k"]!!.gone)
        assertTrue(SyncMerge.merge(removedLater, added, NOW).section(SyncState.FAV)["k"]!!.gone)
        assertFalse(SyncMerge.merge(added, removedEarlier, NOW).section(SyncState.FAV)["k"]!!.gone)
        assertFalse(SyncMerge.merge(removedEarlier, added, NOW).section(SyncState.FAV)["k"]!!.gone)
        // Same instant: the removal stands, whichever side asks.
        val tieAdd = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(NOW - 10, false, "x") }
        assertTrue(SyncMerge.merge(tieAdd, removedLater, NOW).section(SyncState.FAV)["k"]!!.gone)
        assertTrue(SyncMerge.merge(removedLater, tieAdd, NOW).section(SyncState.FAV)["k"]!!.gone)
    }

    @Test
    fun mergeGivesTheSameResultOnBothSides() {
        val a = SyncState()
        val b = SyncState()
        for (i in 0 until 400) {
            a.section(SyncState.HIST)["a$i"] = SyncItem(NOW - 1000 + i, false, "v")
            b.section(SyncState.HIST)["b$i"] = SyncItem(NOW - 900 + i, i % 7 == 0, "v")
        }
        a.section(SyncState.FAV)["old"] = SyncItem(NOW - SyncMerge.KEEP_REMOVALS_MS - 5, true, "")
        val ab = SyncMerge.merge(a, b, NOW)
        val ba = SyncMerge.merge(b, a, NOW)
        assertEquals(ab.digest(), ba.digest())
        assertEquals(SyncMerge.HISTORY_LIMIT, ab.section(SyncState.HIST).values.count { !it.gone })
        assertNull("a removal that is too old is dropped", ab.section(SyncState.FAV)["old"])
        // Merging again changes nothing.
        assertEquals(ab.digest(), SyncMerge.merge(ab, b, NOW).digest())
        assertEquals(ab.digest(), SyncMerge.merge(ab, a, NOW).digest())
    }

    @Test
    fun aClockInTheFutureCannotWinForever() {
        val wild = SyncState().apply { section(SyncState.FAV)["k"] = SyncItem(NOW * 2, true, "") }
        val t = wild.clamped(NOW).section(SyncState.FAV)["k"]!!.time
        assertTrue(t <= NOW + 10 * 60 * 1000L)
    }

    @Test
    fun whatAnotherDeviceSendsIsReadCarefully() {
        val root = JSONObject()
            .put("fav", JSONObject().put("t:1", JSONObject().put("t", 5).put("d", "x")).put("bad", "not an object").put("neg", JSONObject().put("t", -4)))
            .put("made-up", JSONObject().put("k", JSONObject().put("t", 1)))
        val s = SyncState.fromJson(root)
        assertEquals(setOf("t:1"), s.section(SyncState.FAV).keys)
        assertFalse("made-up" in s.sections)
    }

    // ---- the app's lists, to the exchanged form and back ----

    @Test
    fun listsSurviveTheRoundTripInOrder() {
        val d = Device("x")
        for (i in 1..5) d.addFav("f$i")
        d.read("h1", 3); d.read("h2", 0); d.read("h1", 9)
        d.addTag("female:glasses"); d.addTag("artist:someone"); d.addTag("rough", blocked = true)
        d.set("defaultLanguage", "english")
        val u = SyncCodec.unpack(SyncCodec.pack(d.favorites, d.history, d.favTags, d.blockedTags, d.settings, d.meta))
        assertEquals(d.favorites, u.favorites)
        assertEquals(d.history, u.history)
        assertEquals(d.favTags, u.favTags)
        assertEquals(d.blockedTags, u.blockedTags)
        assertEquals(mapOf("defaultLanguage" to "english"), u.settings)
        assertEquals(d.meta.times, u.meta.times)
        assertEquals(listOf("f5", "f4", "f3", "f2", "f1"), u.favorites.map { it.id })
        assertEquals(9, u.history.first().page)
    }

    @Test
    fun thingsSavedBeforeSyncKeepTheirOrderAndLoseToAnyRealChange() {
        // The lists as an older version of the app left them: no change times at all.
        val old = Device("old")
        for (i in 5 downTo 1) old.favorites += gallery("f$i")
        old.favTags += listOf(Tag.parse("a:one"), Tag.parse("b:two"))
        assertTrue(SyncCodec.adopt(old.meta, old.favorites, old.favTags, old.blockedTags))
        assertFalse("times are given once", SyncCodec.adopt(old.meta, old.favorites, old.favTags, old.blockedTags))
        val state = SyncCodec.pack(old.favorites, old.history, old.favTags, old.blockedTags, old.settings, old.meta)
        val u = SyncCodec.unpack(state)
        assertEquals(old.favorites, u.favorites)
        assertEquals(old.favTags, u.favTags)
        assertTrue("an unset setting is not sent", state.section(SyncState.SETTINGS).isEmpty())
        // Another device removed one of them, long ago but for real. That removal stands.
        val other = SyncState().apply { section(SyncState.FAV)["t:f3"] = SyncItem(NOW - 1000, true, "") }
        val merged = SyncCodec.unpack(SyncMerge.merge(state, other, NOW))
        assertEquals(listOf("f5", "f4", "f2", "f1"), merged.favorites.map { it.id })
    }

    @Test
    fun contentThatDoesNotMatchItsKeyIsLeftOut() {
        val s = SyncState()
        s.section(SyncState.FAV)["t:real"] = SyncItem(5, false, SyncCodec.galleryToJson(gallery("real")).toString())
        s.section(SyncState.FAV)["t:fake"] = SyncItem(6, false, SyncCodec.galleryToJson(gallery("other")).toString())
        s.section(SyncState.FAV)["t:junk"] = SyncItem(7, false, "{{{")
        assertEquals(listOf("real"), SyncCodec.unpack(s).favorites.map { it.id })
    }

    // ---- real connections between pretend devices ----

    @Test
    fun pairByQrThenEverythingIsShared() = runBlocking {
        val (pa, pb) = freePorts(2)
        val a = Node(Device("Phone"), pa, listOf(pb)).up()
        val b = Node(Device("Computer"), pb, listOf(pa)).up()
        try {
            for (i in 1..3) a.device.addFav("a$i")
            a.device.read("a1", 12); a.device.addTag("female:glasses"); a.device.addTag("x:blocked", blocked = true)
            a.device.set("hiddenSources", "eh,nh")
            for (i in 1..2) b.device.addFav("b$i")
            b.device.read("b1", 4)

            assertFalse(a.engine.status.value.paired)
            assertNull(b.engine.join(a.qr()))
            assertTrue(a.engine.status.value.paired && b.engine.status.value.paired)
            assertNull("the code works once", a.engine.status.value.offer)

            assertEquals(setOf("a1", "a2", "a3", "b1", "b2"), a.device.favIds().toSet())
            assertEquals(a.device.favIds(), b.device.favIds())
            assertEquals(a.device.histIds(), b.device.histIds())
            assertEquals(listOf(Tag.parse("female:glasses")), b.device.favTags)
            assertEquals(listOf(Tag.parse("x:blocked")), b.device.blockedTags)
            assertEquals("eh,nh", b.device.settings["hiddenSources"])
            assertEquals("Phone", b.engine.status.value.peers.single().name)
            assertEquals("Computer", a.engine.status.value.peers.single().name)
            println("paired by QR: ${a.device.favIds().size} favourites and ${a.device.histIds().size} history entries on both")
        } finally {
            a.engine.stop(); b.engine.stop()
        }
    }

    @Test
    fun pairByTypedCodeFindsTheDeviceByItself() = runBlocking {
        val (pa, pb) = freePorts(2)
        val a = Node(Device("Phone"), pa, listOf(pb)).up()
        val b = Node(Device("Computer"), pb, listOf(pa)).up()
        try {
            a.device.addFav("one")
            val code = b.engine.openPairing()!!.code
            // Typed the way a person might: lower case, with a dash and a space.
            val typed = code.substring(0, 4).lowercase() + " - " + code.substring(4).lowercase()
            assertNull(a.engine.join(typed))
            assertEquals(listOf("one"), b.device.favIds())
            println("paired by typed code")
        } finally {
            a.engine.stop(); b.engine.stop()
        }
    }

    @Test
    fun wrongCodesAreRefusedAndTooManyCloseTheCode() = runBlocking {
        val (pa, pb) = freePorts(2)
        val a = Node(Device("Phone"), pa, listOf(pb)).up()
        val b = Node(Device("Computer"), pb, listOf(pa)).up()
        try {
            b.device.addFav("secret")
            val code = b.engine.openPairing()!!.code
            val wrong = if (code.startsWith("2222")) "3333" + code.substring(4) else "2222" + code.substring(4)
            assertEquals("A code has 8 letters and numbers.", a.engine.join("abc"))
            repeat(5) {
                val said = a.engine.join(wrong)
                assertNotNull(said)
                assertTrue(said, said!!.contains("does not match"))
            }
            assertTrue(a.device.favIds().isEmpty())
            assertFalse(a.engine.status.value.paired)
            // After five wrong tries even the right code no longer works: it has to be shown again.
            assertNotNull(a.engine.join(code))
            assertNull(b.engine.status.value.offer)
            assertTrue(a.device.favIds().isEmpty())
            assertNull(a.engine.join(b.engine.openPairing()!!.code))
            assertEquals(listOf("secret"), a.device.favIds())
            println("wrong codes refused, code closed after 5 tries")
        } finally {
            a.engine.stop(); b.engine.stop()
        }
    }

    @Test
    fun changesAndRemovalsTravelBothWays() = runBlocking {
        val (pa, pb) = freePorts(2)
        val a = Node(Device("Phone"), pa, listOf(pb)).up()
        val b = Node(Device("Computer"), pb, listOf(pa)).up()
        try {
            a.device.addFav("keep"); a.device.addFav("drop"); a.device.read("book", 2); a.device.read("gone", 1)
            assertNull(b.engine.join(a.qr()))
            assertEquals(1, a.engine.syncNow())

            b.device.removeFav("drop")
            b.device.read("book", 40)
            b.device.forget("gone")
            a.device.addFav("new")
            a.device.set("defaultLanguage", "english")
            assertEquals(1, a.engine.syncNow())

            for (d in listOf(a.device, b.device)) {
                assertEquals(listOf("new", "keep"), d.favIds())
                assertEquals(listOf("book"), d.histIds())
                assertEquals(40, d.history.single().page)
                assertEquals("english", d.settings["defaultLanguage"])
            }
            // Once equal, a round finds the other device but moves nothing.
            val before = a.device.merges to b.device.merges
            assertEquals(1, b.engine.syncNow())
            assertEquals(before, a.device.merges to b.device.merges)

            // Saved again after the removal: the newer change wins on both.
            a.device.addFav("drop")
            assertEquals(1, b.engine.syncNow())
            assertEquals(listOf("drop", "new", "keep"), b.device.favIds())
            println("changes and removals went both ways")
        } finally {
            a.engine.stop(); b.engine.stop()
        }
    }

    @Test
    fun aChangeIsSentByItselfSoonAfter() = runBlocking {
        val (pa, pb) = freePorts(2)
        val a = Node(Device("Phone"), pa, listOf(pb)).up()
        val b = Node(Device("Computer"), pb, listOf(pa)).up()
        try {
            assertNull(b.engine.join(a.qr()))
            a.device.addFav("auto")
            a.engine.poke()
            var waited = 0
            while (b.device.favIds().isEmpty() && waited < 8000) {
                delay(100); waited += 100
            }
            assertEquals(listOf("auto"), b.device.favIds())
            println("a change arrived by itself after about $waited ms")
        } finally {
            a.engine.stop(); b.engine.stop()
        }
    }

    @Test
    fun aThirdDeviceJoinsThroughAnyMember() = runBlocking {
        val (pa, pb, pc) = freePorts(3)
        val a = Node(Device("Phone"), pa, listOf(pb, pc)).up()
        val b = Node(Device("Computer"), pb, listOf(pa, pc)).up()
        val c = Node(Device("Laptop"), pc, listOf(pa, pb)).up()
        try {
            a.device.addFav("from-a"); b.device.addFav("from-b"); c.device.addFav("from-c")
            assertNull(b.engine.join(a.qr()))
            // The laptop joins through the computer, not through the phone that started the group.
            assertNull(c.engine.join(b.qr()))
            assertEquals(2, c.engine.syncNow())
            for (d in listOf(a.device, b.device, c.device)) assertEquals(setOf("from-a", "from-b", "from-c"), d.favIds().toSet())

            c.device.removeFav("from-a")
            assertEquals(2, c.engine.syncNow())
            assertEquals(setOf("from-b", "from-c"), a.device.favIds().toSet())
            assertEquals(setOf("from-b", "from-c"), b.device.favIds().toSet())
            assertEquals(2, a.engine.status.value.peers.size)
            println("three devices in one group")
        } finally {
            a.engine.stop(); b.engine.stop(); c.engine.stop()
        }
    }

    @Test
    fun theExistingGroupWinsWhicheverDeviceShowsTheCode() = runBlocking {
        val (pa, pb, pc, pd) = freePorts(4)
        val a = Node(Device("Phone"), pa, listOf(pb, pc, pd)).up()
        val b = Node(Device("Laptop"), pb, listOf(pa, pc, pd)).up()
        val c = Node(Device("Computer"), pc, listOf(pa, pb, pd))
        val d = Node(Device("Tablet"), pd, listOf(pa, pb, pc))
        try {
            a.device.addFav("from-a"); c.device.addFav("from-c"); d.device.addFav("from-d")
            assertNull(b.engine.join(a.qr()))
            // The phone, already syncing with the laptop, scans a code on a computer that syncs with nobody yet.
            // The computer joins the phone's group; the phone does not drop out of it.
            assertFalse("no port is open before sync is used", c.engine.status.value.listening)
            assertNull(a.engine.join(c.qr()))
            assertEquals(2, a.engine.syncNow())
            assertEquals(2, c.engine.syncNow())
            for (dev in listOf(a.device, b.device, c.device)) assertEquals(setOf("from-a", "from-c"), dev.favIds().toSet())

            // Two devices that each sync with others already are not merged behind the person's back.
            val e = Node(Device("Other phone"), freePorts(1)[0], listOf(pd)).up()
            assertNull(e.engine.join(d.qr()))
            val said = a.engine.join(d.qr())
            assertNotNull(said)
            assertTrue(said, said!!.contains("Both devices already sync"))
            assertEquals(2, a.engine.syncNow())
            assertFalse("from-d" in a.device.favIds())
            e.engine.stop()
            println("a fresh device joins the existing group; two existing groups are kept apart")
        } finally {
            a.engine.stop(); b.engine.stop(); c.engine.stop(); d.engine.stop()
        }
    }

    @Test
    fun strangersAndRestartsAndLeaving() = runBlocking {
        val (pa, pb, px, py) = freePorts(4)
        val a = Node(Device("Phone"), pa, listOf(pb, px, py)).up()
        val b = Node(Device("Computer"), pb, listOf(pa, px, py)).up()
        val x = Node(Device("Stranger"), px, listOf(pa, pb, py)).up()
        try {
            a.device.addFav("mine")
            assertNull(b.engine.join(a.qr()))
            // A device from another group asks around and is not answered.
            val y = Node(Device("Stranger 2"), py, listOf(pa, pb, px)).up()
            assertNull(y.engine.join(x.qr()))
            x.device.addFav("theirs")
            assertEquals(1, x.engine.syncNow())
            y.engine.stop()
            assertEquals(0, x.engine.syncNow())
            assertEquals(listOf("mine"), a.device.favIds())
            assertEquals(listOf("mine"), b.device.favIds())

            // The key and the known devices survive a restart of the app.
            b.engine.stop()
            val b2 = Node(b.device, pb, listOf(pa)).up()
            assertTrue(b2.engine.status.value.paired)
            a.device.addFav("later")
            assertEquals(1, b2.engine.syncNow())
            assertEquals(listOf("later", "mine"), b.device.favIds())

            // After leaving, a device keeps what it has but is no longer part of the group.
            b2.engine.leave()
            a.device.addFav("after")
            assertEquals(0, a.engine.syncNow())
            assertEquals(0, b2.engine.syncNow())
            assertEquals(listOf("later", "mine"), b.device.favIds())
            b2.engine.stop()
            println("strangers ignored, restart kept the pairing, leaving works")
        } finally {
            a.engine.stop(); b.engine.stop(); x.engine.stop()
        }
    }

    // ---- one real phone, when a code is given ----

    /**
     * This computer joins a real phone as one more device. Skipped unless YOMU_SYNC_CODE holds the code the phone shows,
     * or YOMU_SYNC_QR the path of a screenshot of the phone showing its QR code. YOMU_SYNC_ROUNDS adds repeat rounds.
     * It prints numbers only, keeps nothing on disk, and takes its one test entry off the phone again.
     * It stays on this computer's own address for listening, so it can call the phone but not be called.
     */
    @Test
    fun withARealPhoneWhenACodeIsGiven() = runBlocking {
        // Either the typed code, or a picture of the phone's screen while it shows the QR code. The picture is read here
        // the way a camera would read it, so this also proves the QR code says the right thing.
        val picture = System.getenv("YOMU_SYNC_QR")?.takeIf { it.isNotBlank() }
        val code = if (picture != null) {
            val text = readQr(java.io.File(picture))
            println("QR code read from the picture: starts as expected ${text.startsWith("yomu:pair?c=")}, addresses in it ${text.substringAfter("a=", "").split(',').count { it.isNotBlank() }}")
            text
        } else System.getenv("YOMU_SYNC_CODE")?.takeIf { it.isNotBlank() } ?: return@runBlocking
        val me = Device("Yomu test device") { System.currentTimeMillis() }
        val engine = SyncEngine(me, interval = 600_000, bind = LOCAL)
        // A sync that must get through. Wi-Fi drops out for a moment now and then, so it is given a few tries,
        // and how often that was needed is reported at the end.
        var repeats = 0
        suspend fun sure() {
            repeat(8) {
                if (engine.syncNow() == 1) return
                repeats++
                delay(2500)
            }
            fail("the phone could not be reached, last reason: ${engine.lastError.substringBefore(':')}")
        }
        try {
            val problem = engine.join(code)
            println("join: " + (problem ?: "ok"))
            assertNull(problem)
            val peer = engine.status.value.peers.single()
            println("phone gave a name: ${peer.name.isNotBlank()}, at a local address: ${peer.address.isNotBlank()}")
            println("received: ${me.favorites.size} favourites, ${me.history.size} history entries, ${me.favTags.size} saved tags, ${me.blockedTags.size} blocked tags, settings ${me.settings.keys.sorted()}")
            // A run that stopped half way may have left the test entry on the phone. It is then only taken off again.
            val leftOver = "sync-check" in me.favIds()
            if (leftOver) println("the test entry was still on the phone from an earlier run")
            val favourites = me.favorites.size - (if (leftOver) 1 else 0)
            val historyEntries = me.history.size
            val key = "${SyncState.FAV}|t:sync-check"

            // An entry made here must reach the phone. To see that it did, this side forgets everything and asks again.
            val addedAt = System.currentTimeMillis()
            if (!leftOver) me.addFav("sync-check")
            sure()
            me.favorites.clear(); me.history.clear(); me.favTags.clear(); me.blockedTags.clear(); me.meta.times.clear(); me.meta.gone.clear()
            sure()
            println("the test entry came back from the phone: ${"sync-check" in me.favIds()}")
            println("its time on the phone, compared with when it was made here: ${me.meta.times[key]?.minus(addedAt)} ms")
            assertTrue("sync-check" in me.favIds())
            assertEquals(favourites + 1, me.favorites.size)
            assertEquals(historyEntries, me.history.size)

            // And its removal must reach the phone too.
            val removedAt = System.currentTimeMillis()
            me.removeFav("sync-check")
            sure()
            println("after sending the removal, here: listed ${"sync-check" in me.favIds()}, kept at ${me.meta.times[key]?.minus(removedAt)} ms, removed at ${me.meta.gone[key]?.minus(removedAt)} ms, merges ${me.merges}")
            me.favorites.clear(); me.history.clear(); me.favTags.clear(); me.blockedTags.clear(); me.meta.times.clear(); me.meta.gone.clear()
            sure()
            println("the test entry is gone from the phone: ${"sync-check" !in me.favIds()}")
            assertFalse("sync-check" in me.favIds())
            assertEquals(favourites, me.favorites.size)
            assertEquals(historyEntries, me.history.size)
            println("phone still has: ${me.favorites.size} favourites, ${me.history.size} history entries")
            println("syncs that had to be tried again because the phone did not answer: $repeats")

            // More rounds when asked for, to catch a conversation that fails only now and then.
            val rounds = System.getenv("YOMU_SYNC_ROUNDS")?.toIntOrNull() ?: 0
            if (rounds > 0) {
                var short = 0
                repeat(rounds) {
                    me.addFav("sync-check")
                    val added = engine.syncNow()
                    me.removeFav("sync-check")
                    val removed = engine.syncNow()
                    if (added != 1 || removed != 1) {
                        short++
                        println("round ${it + 1}: synced with $added device(s) after adding, $removed after removing")
                    }
                }
                // The removal must have arrived before this side forgets it.
                sure()

                me.favorites.clear(); me.history.clear(); me.favTags.clear(); me.blockedTags.clear(); me.meta.times.clear(); me.meta.gone.clear()
                sure()
                // A reason can quote what was being read, so only the plain network ones are shown in full.
                val reason = engine.lastError.let { if (it.isEmpty()) "none" else if ("JSON" in it) it.substringBefore(':') else it.take(100) }
                println("$rounds more rounds: ${engine.failures} conversations failed and were tried again, $short rounds came up short, last reason: $reason")
                println("after them the test entry is gone from the phone: ${"sync-check" !in me.favIds()}, phone has ${me.favorites.size} favourites, ${me.history.size} history entries")
                assertFalse("sync-check" in me.favIds())
                assertEquals(favourites, me.favorites.size)
                assertEquals(historyEntries, me.history.size)
            }
        } finally {
            engine.stop()
        }
    }

    companion object {
        /** Well in the past, so nothing here looks like it comes from the future. */
        private const val NOW = 1_700_000_000_000L
        private val clock = java.util.concurrent.atomic.AtomicLong(NOW)

        /** One clock for all pretend devices, moving on with every change, as real clocks would agree. */
        private fun tick(): Long = clock.incrementAndGet()
        private val LOCAL: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        private fun readQr(file: java.io.File): String {
            // The picture classes are part of the computer's Java but not of Android's, so they are reached by name.
            val image = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.File::class.java).invoke(null, file)
            val type = image.javaClass
            val width = type.getMethod("getWidth").invoke(image) as Int
            val height = type.getMethod("getHeight").invoke(image) as Int
            val pixels = IntArray(width * height)
            val int = Int::class.javaPrimitiveType
            type.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int).invoke(image, 0, 0, width, height, pixels, 0, width)
            val bitmap = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(width, height, pixels)))
            return com.google.zxing.qrcode.QRCodeReader().decode(bitmap, mapOf(com.google.zxing.DecodeHintType.TRY_HARDER to true)).text
        }

        private fun gallery(id: String) = Gallery(sourceId = "t", id = id, title = "Entry $id", thumb = "https://example.invalid/$id.jpg", pages = 20, tags = listOf(Tag("", "tag")))
    }
}
