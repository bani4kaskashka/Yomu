package app.yomu.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * Sync between a person's own devices over the local network. No account and no server.
 * Plain Kotlin: the Android app and the PC app use the same file. What is exchanged and how it merges is in Sync.kt.
 *
 * Devices that sync share one secret key, the group key. A new device gets it by pairing: one device shows a
 * short code (also as a QR code), the other one enters or scans it. After that, devices find each other on
 * the network by themselves whenever the app is open on both, and everything they say is encrypted with that key.
 *
 * Every device both listens and calls, so it does not matter which of two devices notices the other first.
 */

/** What the engine needs from the app it runs in. */
interface SyncHost {
    /** How this device is called on the other devices. */
    val deviceName: String

    /** The engine's own small settings text, as last given to [saveConfig]. Empty if there is none. */
    fun loadConfig(): String

    fun saveConfig(text: String)

    /**
     * Merges [remote] into what this device has and returns the result. With null it only returns what this device has.
     * Reading and writing must happen in one step where the app's data may be touched, so no change made in between is lost.
     */
    suspend fun merge(remote: SyncState?): SyncState

    /** Called with true while the engine listens for other devices, for platforms that must ask the system to let broadcasts through. */
    fun listening(on: Boolean) {}
}

class SyncPeer(val id: String, val name: String, val address: String, val lastSync: Long)

/** A code other devices can join with for a short while. [qr] is the same code plus where to find this device. */
class SyncOffer(val code: String, val qr: String, val until: Long)

data class SyncStatus(
    val paired: Boolean = false,
    val peers: List<SyncPeer> = emptyList(),
    val busy: Boolean = false,
    val offer: SyncOffer? = null,
    /** False when this device cannot be found by others (they can still be found by it). */
    val findable: Boolean = true,
    /** True once the engine is up and can show a code or be called. */
    val listening: Boolean = false,
    /** How many devices have joined with a code shown here since the app started, and the name of the last one. */
    val joins: Int = 0,
    val joinedName: String = "",
)

private class SyncRefused(message: String) : IOException(message)
private class SyncBadKey : IOException("wrong key")

internal object SyncCrypto {
    private val random = SecureRandom()
    /** No 0, O, 1 or I, so a code can be read out and typed without mix-ups. */
    private const val LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    const val CODE_LENGTH = 8

    fun bytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = runCatching { Base64.getDecoder().decode(s) }.getOrDefault(ByteArray(0))
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    /** A short code is stretched into a key slowly, so trying every possible code takes far too long. */
    fun codeKey(code: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, 60_000, 256)).encoded

    fun newCode(): String = (1..CODE_LENGTH).map { LETTERS[random.nextInt(LETTERS.length)] }.joinToString("")

    /** What a person typed, without spaces, dashes or lower case. */
    fun cleanCode(text: String): String = text.uppercase().filter { it in LETTERS }

    fun seal(key: ByteArray, count: Long, data: ByteArray): ByteArray = crypt(Cipher.ENCRYPT_MODE, key, count, data)

    fun open(key: ByteArray, count: Long, data: ByteArray): ByteArray = crypt(Cipher.DECRYPT_MODE, key, count, data)

    private fun crypt(mode: Int, key: ByteArray, count: Long, data: ByteArray): ByteArray {
        val iv = ByteArray(12)
        for (i in 0 until 8) iv[11 - i] = (count ushr (8 * i)).toByte()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(data)
    }

    fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    fun gunzip(data: ByteArray, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(data)).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("message too large")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }
}

/** Messages over one connection: a length, then the message. Encrypted once both sides have the key. */
private class SyncWire(socket: Socket) {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
    private var sendKey: ByteArray? = null
    private var recvKey: ByteArray? = null
    private var sent = 0L
    private var received = 0L

    /** Each direction gets its own key, made from the shared secret and a random number from each side. */
    fun secure(secret: ByteArray, purpose: String, clientNonce: ByteArray, serverNonce: ByteArray, server: Boolean) {
        val key = SyncCrypto.hmac(secret, "yomu-$purpose".toByteArray(), clientNonce, serverNonce)
        val fromClient = SyncCrypto.hmac(key, "c".toByteArray())
        val fromServer = SyncCrypto.hmac(key, "s".toByteArray())
        sendKey = if (server) fromServer else fromClient
        recvKey = if (server) fromClient else fromServer
    }

    fun send(o: JSONObject) {
        var data = o.toString().toByteArray(Charsets.UTF_8)
        sendKey?.let { data = SyncCrypto.seal(it, sent++, SyncCrypto.gzip(data)) }
        output.writeInt(data.size)
        output.write(data)
        output.flush()
    }

    fun recv(): JSONObject {
        val n = input.readInt()
        if (n <= 0 || n > MAX) throw IOException("bad message length")
        var data = ByteArray(n)
        input.readFully(data)
        recvKey?.let {
            val plain = try {
                SyncCrypto.open(it, received++, data)
            } catch (e: GeneralSecurityException) {
                throw SyncBadKey()
            }
            data = SyncCrypto.gunzip(plain, MAX * 4)
        }
        return try {
            JSONObject(String(data, Charsets.UTF_8))
        } catch (e: Exception) {
            throw IOException("bad message")
        }
    }

    companion object {
        const val MAX = 16 * 1024 * 1024
    }
}

class SyncEngine(
    private val host: SyncHost,
    /** The port devices ask around on. Tests use their own so they do not disturb a running app. */
    private val udpPort: Int = PORT,
    /** Extra places to ask, besides the whole local network. Used by tests. */
    private val extraTargets: List<InetSocketAddress> = emptyList(),
    private val interval: Long = 45_000,
    /** The one address to listen on. Null means every network the device is on. Tests stay on the machine itself. */
    private val bind: InetAddress? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Offer(val code: String, val group: ByteArray, val until: Long, var fails: Int = 0)
    private class Found(val id: String, val name: String, val address: InetAddress, val port: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val round = Mutex()
    private val pokes = Channel<Unit>(Channel.CONFLATED)
    private val state = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = state

    private var id = ""
    @Volatile private var group = ByteArray(0)
    private val peers = LinkedHashMap<String, SyncPeer>()
    @Volatile private var offer: Offer? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var responder: DatagramSocket? = null
    @Volatile private var busy = false
    /** For checks: how many conversations with a found device failed, and why the last one did. */
    @Volatile internal var failures = 0
    @Volatile internal var lastError = ""
    @Volatile private var joins = 0
    @Volatile private var joinedName = ""
    private var running: Job? = null

    init {
        val o = runCatching { JSONObject(host.loadConfig()) }.getOrNull() ?: JSONObject()
        id = o.optString("id")
        group = SyncCrypto.unb64(o.optString("group")).takeIf { it.size == 32 } ?: ByteArray(0)
        val list = o.optJSONArray("peers") ?: JSONArray()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val pid = p.optString("id")
            if (pid.isNotEmpty()) peers[pid] = SyncPeer(pid, p.optString("name"), p.optString("addr"), p.optLong("at"))
        }
        if (id.length != 16) {
            id = SyncCrypto.hex(SyncCrypto.bytes(8))
            save()
        }
        publish()
    }

    val paired: Boolean get() = group.isNotEmpty()

    @Volatile private var front = false

    /**
     * Tell the engine when the app comes to the front and when it leaves. Sync only runs while the app is in front,
     * and the network is only opened at all once sync is in use: a person who never pairs never has a port open.
     */
    fun foreground(on: Boolean) {
        front = on
        if (!on) stop() else if (paired) start()
    }

    /** Starts listening and syncing. Safe to call twice. Apps call [foreground]; tests call this directly. */
    fun start() {
        synchronized(lock) {
            if (running?.isActive == true) return
            running = scope.launch { run() }
        }
    }

    /** Stops everything. Call when the app leaves the screen. */
    fun stop() {
        synchronized(lock) {
            running?.cancel()
            running = null
            quiet(server)
            quiet(responder)
            server = null
            responder = null
            offer = null
        }
        publish()
    }

    /** Tells the engine that something on this device changed, so it syncs soon. */
    fun poke() {
        pokes.trySend(Unit)
    }

    /** Looks for the other devices now and syncs with each one found. Returns how many answered. */
    suspend fun syncNow(): Int = withContext(Dispatchers.IO) { if (paired) syncRound() else 0 }

    /** Shows a code for a few minutes, opening the network first if needed. Returns null if that did not work. */
    suspend fun openPairing(): SyncOffer? = withContext(Dispatchers.IO) {
        start()
        var waited = 0
        while (server == null && waited < 3000) {
            delay(50)
            waited += 50
        }
        val port = server?.localPort ?: return@withContext null
        val code = SyncCrypto.newCode()
        val made = Offer(code, if (paired) group else SyncCrypto.bytes(32), now() + OFFER_MS)
        offer = made
        publish()
        SyncOffer(code, qrText(code, port), made.until)
    }

    /** Takes the code away. If nobody joined and this device syncs with no one, the network is closed again. */
    fun closePairing() {
        offer = null
        if (!paired) stop() else publish()
    }

    /**
     * Joins the device that shows [text]: a typed code or the text of a scanned QR code.
     * Returns null when it worked, otherwise a sentence for the person.
     */
    suspend fun join(text: String): String? = withContext(Dispatchers.IO) {
        val qr = parseQr(text)
        val code = SyncCrypto.cleanCode(qr?.first ?: text)
        if (code.length != SyncCrypto.CODE_LENGTH) return@withContext "A code has ${SyncCrypto.CODE_LENGTH} letters and numbers."
        var problem = "No device showing a code was found on this network. Both devices must be on the same Wi-Fi."
        val tried = HashSet<String>()
        var answered = false
        suspend fun attempt(address: InetAddress, port: Int): Boolean {
            if (!tried.add("${address.hostAddress}:$port")) return false
            try {
                round.withLock { talk(address, port, code) }
                return true
            } catch (e: SyncBadKey) {
                problem = "That code does not match. Check it and try again."
                answered = true
            } catch (e: SyncRefused) {
                problem = if (e.message == "both") "Both devices already sync with other devices. Choose Stop syncing on one of them, then try again."
                else "The other device is not showing a code any more."
                answered = true
            } catch (e: IOException) {
                if (problem.startsWith("No device")) problem = "Could not reach the other device. Both devices must be on the same Wi-Fi."
            }
            return false
        }
        var joined = false
        // A phone on Wi-Fi often misses the first knock: measured on a real one, about a quarter of all connections to it
        // failed. So not being heard is tried again a few times. A clear answer from the other device is never asked twice.
        for (pass in 1..3) {
            tried.clear()
            for (a in nearestFirst(qr?.second.orEmpty())) if (!joined && !answered && attempt(a, qr!!.third)) joined = true
            if (!joined && !answered) for (f in probe("pair")) if (!joined && !answered && attempt(f.address, f.port)) joined = true
            if (joined || answered) break
        }
        if (!joined) return@withContext problem
        if (front) start()
        publish()
        null
    }

    /** Stops syncing on this device. Its favourites, history and tags stay as they are. */
    fun leave() {
        synchronized(lock) {
            group = ByteArray(0)
            peers.clear()
            offer = null
            save()
        }
        stop()
    }

    private suspend fun run() {
        val tcp = try {
            ServerSocket(0, 50, bind)
        } catch (e: IOException) {
            return
        }
        // Without this port other devices cannot find this one, but this one can still find them.
        val udp = runCatching {
            val at = if (bind != null) InetSocketAddress(bind, udpPort) else InetSocketAddress(udpPort)
            DatagramSocket(null).apply { reuseAddress = true; bind(at) }
        }.getOrNull()
        synchronized(lock) {
            server = tcp
            responder = udp
        }
        try {
            runCatching { host.listening(true) }
            publish()
            scope.launch { acceptLoop(tcp) }
            if (udp != null) scope.launch { answerLoop(udp, tcp.localPort) }
            var soon = 0
            while (currentCoroutineContext().isActive && !tcp.isClosed) {
                val failedBefore = failures
                if (paired) {
                    try {
                        syncRound()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Tried again on the next round.
                    }
                }
                // A device that was found but dropped out half way (Wi-Fi blinks) is tried again soon, a few times,
                // instead of a whole round later.
                soon = if (failures != failedBefore && soon < 3) soon + 1 else 0
                val wait = if (soon > 0) minOf(5_000L, interval) else interval
                // Sleep until the next round or until something changes here. A burst of changes is given a moment to finish.
                if (withTimeoutOrNull(wait) { pokes.receive() } != null) delay(1500)
            }
        } finally {
            quiet(tcp)
            quiet(udp)
            runCatching { host.listening(false) }
        }
    }

    private suspend fun syncRound(): Int = round.withLock {
        busy = true
        publish()
        try {
            val found = probe("sync")
            var done = 0
            for (f in found) {
                // One more try straight away: a dropped connection should not leave two devices different until the next round.
                for (attempt in 1..2) {
                    try {
                        talk(f.address, f.port, null)
                        done++
                        break
                    } catch (e: IOException) {
                        lastError = "${e.javaClass.simpleName}: ${e.message}"
                        failures++
                    }
                }
            }
            // Only devices that were really synced with are counted, not ones that were merely found.
            done
        } finally {
            busy = false
            publish()
        }
    }

    // ---- calling another device ----

    /** Connects, proves the key and syncs. With [code] it pairs first and takes over the other device's group. */
    private suspend fun talk(address: InetAddress, port: Int, code: String?) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), 3000)
            socket.soTimeout = 20_000
            val wire = SyncWire(socket)
            val op = if (code != null) "pair" else "sync"
            val myNonce = SyncCrypto.bytes(16)
            val hello = JSONObject().put("y", 1).put("op", op).put("id", id).put("n", SyncCrypto.b64(myNonce))
            if (code == null) hello.put("g", groupTag())
            wire.send(hello)
            val reply = wire.recv()
            if (reply.has("err")) throw SyncRefused(reply.optString("err"))
            val peerId = reply.optString("id")
            val theirNonce = SyncCrypto.unb64(reply.optString("n"))
            if (peerId.isEmpty() || peerId == id || theirNonce.size != 16) throw IOException("bad reply")
            val secret = if (code != null) SyncCrypto.codeKey(code, SyncCrypto.unb64(reply.optString("s"))) else group
            wire.secure(secret, op, myNonce, theirNonce, server = false)
            if (code != null) {
                wire.send(JSONObject().put("name", name()).put("group", if (paired) SyncCrypto.b64(group) else ""))
                val welcome = try {
                    wire.recv()
                } catch (e: java.io.EOFException) {
                    // The other device hangs up at this point when it could not read what was sent: the code was wrong.
                    throw SyncBadKey()
                }
                if (welcome.has("err")) throw SyncRefused(welcome.optString("err"))
                val theirGroup = SyncCrypto.unb64(welcome.optString("group"))
                if (theirGroup.size != 32) throw IOException("bad reply")
                synchronized(lock) {
                    if (!theirGroup.contentEquals(group)) peers.clear()
                    group = theirGroup
                    save()
                }
            }
            val mine = host.merge(null)
            wire.send(JSONObject().put("digest", mine.digest()).put("name", name()))
            val answer = wire.recv()
            if (!answer.optBoolean("same")) {
                val theirs = SyncState.fromJson(answer.getJSONObject("state")).clamped(now())
                val merged = host.merge(theirs)
                // Send back only if this device knew something the other one did not.
                if (merged.digest() == theirs.digest()) wire.send(JSONObject().put("done", true))
                else wire.send(JSONObject().put("state", merged.toJson()))
                wire.recv()
            }
            seen(peerId, answer.optString("name"), address)
        } catch (e: IOException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("${e.javaClass.simpleName}: ${e.message}")
        } finally {
            quiet(socket)
        }
    }

    // ---- answering another device ----

    private fun acceptLoop(tcp: ServerSocket) {
        while (true) {
            val socket = try {
                tcp.accept()
            } catch (e: IOException) {
                return
            }
            scope.launch {
                try {
                    socket.soTimeout = 20_000
                    serve(socket)
                } catch (e: Exception) {
                    // A caller that hangs up, sends rubbish or has the wrong key is simply dropped.
                } finally {
                    quiet(socket)
                }
            }
        }
    }

    private suspend fun serve(socket: Socket) {
        val wire = SyncWire(socket)
        val hello = wire.recv()
        val peerId = hello.optString("id")
        val theirNonce = SyncCrypto.unb64(hello.optString("n"))
        if (hello.optInt("y") != 1 || peerId.isEmpty() || peerId == id || theirNonce.size != 16) return
        val myNonce = SyncCrypto.bytes(16)
        when (hello.optString("op")) {
            "pair" -> {
                val o = openOffer()
                if (o == null) {
                    wire.send(JSONObject().put("y", 1).put("err", "closed"))
                    return
                }
                val salt = SyncCrypto.bytes(16)
                wire.send(JSONObject().put("y", 1).put("id", id).put("n", SyncCrypto.b64(myNonce)).put("s", SyncCrypto.b64(salt)))
                wire.secure(SyncCrypto.codeKey(o.code, salt), "pair", theirNonce, myNonce, server = true)
                val first = try {
                    wire.recv()
                } catch (e: SyncBadKey) {
                    // A wrong code. A few of those and the code stops working, so it cannot be guessed by trying.
                    o.fails++
                    if (o.fails >= MAX_FAILS && offer === o) closePairing()
                    return
                }
                // Which group the two end up in: the one that already exists. If this device has none yet
                // it takes the caller's, and if neither has one a new group starts here.
                val theirs = SyncCrypto.unb64(first.optString("group")).takeIf { it.size == 32 }
                val shared = synchronized(lock) {
                    when {
                        paired && theirs != null && !theirs.contentEquals(group) -> null
                        paired -> group
                        else -> (theirs ?: o.group).also {
                            group = it
                            save()
                        }
                    }
                }
                if (shared == null) {
                    // Both already sync with other devices. Joining would cut one of them off from its own, so the person decides.
                    wire.send(JSONObject().put("err", "both"))
                    return
                }
                wire.send(JSONObject().put("name", name()).put("group", SyncCrypto.b64(shared)))
                if (offer === o) offer = null
                joinedName = first.optString("name").trim().take(40).ifEmpty { "Device" }
                joins++
                publish()
                answerSync(wire, peerId, first.optString("name"), socket.inetAddress)
            }
            "sync" -> {
                if (!paired || hello.optString("g") != groupTag()) {
                    wire.send(JSONObject().put("y", 1).put("err", "other"))
                    return
                }
                wire.send(JSONObject().put("y", 1).put("id", id).put("n", SyncCrypto.b64(myNonce)))
                wire.secure(group, "sync", theirNonce, myNonce, server = true)
                answerSync(wire, peerId, "", socket.inetAddress)
            }
        }
    }

    private suspend fun answerSync(wire: SyncWire, peerId: String, knownName: String, address: InetAddress) {
        val first = wire.recv()
        val theirName = first.optString("name").ifEmpty { knownName }
        val mine = host.merge(null)
        if (mine.digest() == first.optString("digest")) {
            seen(peerId, theirName, address)
            wire.send(JSONObject().put("same", true).put("name", name()))
        } else {
            wire.send(JSONObject().put("state", mine.toJson()).put("name", name()))
            val back = wire.recv()
            back.optJSONObject("state")?.let { host.merge(SyncState.fromJson(it).clamped(now())) }
            // Everything is done on this side before the caller is told so.
            seen(peerId, theirName, address)
            wire.send(JSONObject().put("ok", true))
        }
    }

    // ---- finding each other ----

    private fun answerLoop(udp: DatagramSocket, tcpPort: Int) {
        val buf = ByteArray(600)
        while (true) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                udp.receive(packet)
            } catch (e: IOException) {
                return
            }
            val q = runCatching { JSONObject(String(packet.data, 0, packet.length, Charsets.UTF_8)) }.getOrNull() ?: continue
            if (q.optInt("y") != 1 || q.optString("id") == id) continue
            val reply = when (q.optString("q")) {
                // Only devices of the same group get an answer. The tag gives nothing away about the key.
                "sync" -> if (paired && q.optString("g") == groupTag()) JSONObject().put("a", "sync") else null
                "pair" -> if (openOffer() != null) JSONObject().put("a", "pair").put("name", name()) else null
                else -> null
            } ?: continue
            val data = reply.put("y", 1).put("id", id).put("port", tcpPort).toString().toByteArray(Charsets.UTF_8)
            runCatching { udp.send(DatagramPacket(data, data.size, packet.socketAddress)) }
        }
    }

    /** Asks the local network who is there and collects the answers for a moment. */
    private fun probe(kind: String, waitMs: Long = 900): List<Found> {
        val found = LinkedHashMap<String, Found>()
        val socket = try {
            DatagramSocket()
        } catch (e: IOException) {
            return emptyList()
        }
        try {
            socket.broadcast = true
            val q = JSONObject().put("y", 1).put("q", kind).put("id", id)
            if (kind == "sync") q.put("g", groupTag())
            val data = q.toString().toByteArray(Charsets.UTF_8)
            val targets = probeTargets()
            // Sent twice: a single lost packet should not make a device look absent.
            repeat(2) { for (t in targets) runCatching { socket.send(DatagramPacket(data, data.size, t)) } }
            val end = System.nanoTime() + waitMs * 1_000_000
            val buf = ByteArray(600)
            while (true) {
                val left = ((end - System.nanoTime()) / 1_000_000).toInt()
                if (left <= 0) break
                socket.soTimeout = left
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (e: IOException) {
                    break
                }
                val a = runCatching { JSONObject(String(packet.data, 0, packet.length, Charsets.UTF_8)) }.getOrNull() ?: continue
                val pid = a.optString("id")
                val port = a.optInt("port")
                if (a.optInt("y") != 1 || a.optString("a") != kind || pid.isEmpty() || pid == id || port !in 1..65535) continue
                if (pid !in found) found[pid] = Found(pid, a.optString("name"), packet.address, port)
            }
        } finally {
            quiet(socket)
        }
        return found.values.toList()
    }

    private fun probeTargets(): List<SocketAddress> {
        val out = LinkedHashSet<SocketAddress>()
        runCatching { out += InetSocketAddress(InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)), udpPort) }
        runCatching {
            for (nic in NetworkInterface.getNetworkInterfaces()) {
                if (!nic.isUp || nic.isLoopback) continue
                for (a in nic.interfaceAddresses) a.broadcast?.let { out += InetSocketAddress(it, udpPort) }
            }
        }
        // Devices seen before are also asked directly, for networks that do not pass broadcasts on.
        val known = synchronized(lock) { peers.values.map { it.address } }
        for (a in known) ipv4(a)?.let { out += InetSocketAddress(it, udpPort) }
        out += extraTargets
        return out.toList()
    }

    // ---- small things ----

    private fun name(): String = host.deviceName.trim().take(40).ifEmpty { "Device" }

    private fun groupTag(): String = SyncCrypto.hex(SyncCrypto.hmac(group, "yomu-tag".toByteArray())).take(16)

    private fun openOffer(): Offer? {
        val o = offer ?: return null
        if (now() > o.until || o.fails >= MAX_FAILS) {
            if (offer === o) closePairing()
            return null
        }
        return o
    }

    private fun seen(peerId: String, name: String, address: InetAddress) {
        synchronized(lock) {
            val old = peers.remove(peerId)
            peers[peerId] = SyncPeer(peerId, name.trim().take(40).ifEmpty { old?.name ?: "Device" }, address.hostAddress.orEmpty(), now())
            while (peers.size > 20) peers.remove(peers.keys.first())
            save()
        }
        publish()
    }

    private fun save() {
        val list = JSONArray()
        for (p in peers.values) list.put(JSONObject().put("id", p.id).put("name", p.name).put("addr", p.address).put("at", p.lastSync))
        host.saveConfig(JSONObject().put("id", id).put("group", if (paired) SyncCrypto.b64(group) else "").put("peers", list).toString())
    }

    private fun publish() {
        val o = offer
        val port = server?.localPort
        state.value = SyncStatus(
            paired = paired,
            peers = synchronized(lock) { peers.values.sortedByDescending { it.lastSync } },
            busy = busy,
            offer = if (o != null && port != null) SyncOffer(o.code, qrText(o.code, port), o.until) else null,
            findable = server == null || responder != null,
            listening = port != null,
            joins = joins,
            joinedName = joinedName,
        )
    }

    private fun qrText(code: String, port: Int): String = "yomu:pair?c=$code&p=$port&a=" + localAddresses().joinToString(",")

    /** The code, the addresses and the port from a scanned QR code, or null if [text] is not one of ours. */
    private fun parseQr(text: String): Triple<String, List<InetAddress>, Int>? {
        val t = text.trim()
        if (!t.startsWith("yomu:pair?")) return null
        val parts = t.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val port = parts["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val addresses = parts["a"].orEmpty().split(',').mapNotNull { ipv4(it) }.take(8)
        return Triple(parts["c"].orEmpty(), addresses, port)
    }

    private fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nic -> nic.inetAddresses.toList() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct().take(8)
    }.getOrDefault(emptyList())

    /**
     * A phone can list several addresses in its QR code, such as its mobile data one. The ones on a network this device
     * is on itself are tried first, so an address that cannot be reached does not hold the pairing up.
     */
    private fun nearestFirst(addresses: List<InetAddress>): List<InetAddress> {
        val mine = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.filter { it.address is Inet4Address }
        }.getOrDefault(emptyList())
        fun near(a: InetAddress): Boolean = mine.any { m ->
            val bits = m.networkPrefixLength.toInt().coerceIn(1, 32)
            val x = a.address
            val y = m.address.address
            x.size == 4 && (0 until bits).all { i -> (x[i / 8].toInt() shr (7 - i % 8) and 1) == (y[i / 8].toInt() shr (7 - i % 8) and 1) }
        }
        return addresses.sortedByDescending { near(it) }
    }

    /** Only plain numbers are accepted as an address, so nothing is ever looked up by name. */
    private fun ipv4(text: String): InetAddress? {
        val parts = text.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) bytes[i] = (parts[i].toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toByte()
        return InetAddress.getByAddress(bytes)
    }

    private fun quiet(c: Closeable?) {
        runCatching { c?.close() }
    }

    companion object {
        const val PORT = 47823
        private const val OFFER_MS = 5 * 60 * 1000L
        private const val MAX_FAILS = 5
    }
}
