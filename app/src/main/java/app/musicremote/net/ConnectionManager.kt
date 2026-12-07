package app.musicremote.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import app.musicremote.data.PairingStore
import app.musicremote.protocol.Container
import app.musicremote.protocol.DacpClient
import app.musicremote.protocol.Database
import app.musicremote.protocol.PlayState
import app.musicremote.protocol.PlayStatus
import app.musicremote.protocol.RepeatMode
import app.musicremote.protocol.SessionInvalidException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** The paired library as seen in this session. */
data class LibraryInfo(val name: String, val db: Database, val base: Container)

sealed interface ConnState {
    data object NotPaired : ConnState
    /** Stopped on purpose (idle or app in background) to save battery. */
    data object Idle : ConnState
    data object Searching : ConnState
    data class Connecting(val host: String) : ConnState
    data class Connected(val library: LibraryInfo) : ConnState
    data class Unavailable(val reason: Reason, val retryAtMs: Long?) : ConnState

    enum class Reason {
        /** No Wi-Fi/Ethernet: the phone is not on a LAN. */
        NO_LAN,
        /** VPN is up and the computer can't be reached; likely the work VPN capturing traffic. */
        VPN,
        /** Bonjour doesn't see the library: computer asleep or off, or Music/iTunes not running. */
        NOT_FOUND,
        /** Found, but connecting or the session failed. */
        LOST,
        /** Music refused our GUID: the remote was forgotten in Music. Pair again. */
        UNPAIRED,
    }
}

/**
 * Owns the one DACP session. Keeps a long poll on playstatusupdate while anything needs it (UI visible,
 * or the computer is playing so the notification stays in sync), and shuts down when idle to save battery.
 */
class ConnectionManager(
    context: Context,
    private val pairingStore: PairingStore,
    private val nsd: Nsd,
    private val scope: CoroutineScope,
) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    /**
     * The computer is identified only by its Bonjour service name; release builds never store or reuse an IP
     * (connecting to a remembered address on another network could hand the pairing GUID to a stranger).
     * Debug builds keep a last-endpoint fallback so an emulator, which can't see LAN Bonjour, can connect.
     */
    private val endpointFallback =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val _state = MutableStateFlow<ConnState>(if (pairingStore.pairing.value == null) ConnState.NotPaired else ConnState.Idle)
    val state: StateFlow<ConnState> = _state

    private val _status = MutableStateFlow<PlayStatus?>(null)
    val status: StateFlow<PlayStatus?> = _status

    private val _volume = MutableStateFlow(0)
    val volume: StateFlow<Int> = _volume

    /** Bumps every time a fresh session is established (library refresh hook). */
    private val _sessions = MutableSharedFlow<LibraryInfo>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val sessions: SharedFlow<LibraryInfo> = _sessions

    /** Short user-facing messages (command failed, etc.). */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<String> = _messages

    /** Fires when the manager stops itself for idleness, so the media service can stop too. */
    private val _stopped = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val stopped: SharedFlow<Unit> = _stopped

    @Volatile var client: DacpClient? = null
        private set

    private var loopJob: Job? = null
    private val lifecycle = Mutex()
    @Volatile private var uiVisible = false
    @Volatile private var established = false
    @Volatile private var lastActiveMs = SystemClock.elapsedRealtime()
    private val networkChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { networkChanged.tryEmit(Unit) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { networkChanged.tryEmit(Unit) }
        })
        scope.launch { pairingStore.pairing.collect { if (it == null) { stop(); _state.value = ConnState.NotPaired } } }
        scope.launch { idleWatchdog() }
    }

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        lastActiveMs = SystemClock.elapsedRealtime()
        if (visible) start()
    }

    /** Start (or restart after an error) if paired. Safe to call repeatedly. */
    fun start() {
        if (pairingStore.pairing.value == null) return
        scope.launch {
            lifecycle.withLock {
                if (loopJob?.isActive == true) {
                    // Wake a sleeping retry immediately.
                    networkChanged.tryEmit(Unit)
                    return@withLock
                }
                loopJob = scope.launch { runLoop() }
            }
        }
    }

    fun stop() {
        scope.launch {
            lifecycle.withLock {
                loopJob?.cancelAndJoin()
                loopJob = null
                client?.let { c -> runCatching { withTimeoutOrNull(1500) { c.logout() } } }
                client = null
                _status.value = null
                if (pairingStore.pairing.value != null) _state.value = ConnState.Idle
            }
        }
    }

    fun retryNow() = start()

    // ------------------------------------------------------------------ main loop

    private suspend fun runLoop() {
        var backoffMs = 2_000L
        var failingSinceMs: Long? = null
        while (scope.isActive) {
            val pairing = pairingStore.pairing.value ?: run { _state.value = ConnState.NotPaired; return }
            val reason: ConnState.Reason = try {
                if (!onLan()) {
                    ConnState.Reason.NO_LAN
                } else {
                    _state.value = ConnState.Searching
                    val ep = nsd.findLibrary(pairing.serviceName)?.let { it.host to it.port }
                        ?: pairingStore.lastEndpoint?.takeIf { endpointFallback && quickProbe(it) }
                    if (ep == null) {
                        if (vpnActive()) ConnState.Reason.VPN else ConnState.Reason.NOT_FOUND
                    } else {
                        session(ep.first, ep.second, pairing.guidHex)
                        ConnState.Reason.LOST
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SessionInvalidException) {
                Log.w(TAG, "login rejected")
                _status.value = null
                _state.value = ConnState.Unavailable(ConnState.Reason.UNPAIRED, null)
                return
            } catch (e: Exception) {
                Log.w(TAG, "connection failed: ${e.javaClass.simpleName}")
                if (vpnActive()) ConnState.Reason.VPN else ConnState.Reason.LOST
            }
            if (established) {
                // We had a working session that dropped: retry quickly and restart the give-up window.
                established = false
                backoffMs = 2_000L
                failingSinceMs = null
            }

            client = null
            _status.value = null
            val now = SystemClock.elapsedRealtime()
            val since = failingSinceMs ?: now.also { failingSinceMs = it }
            // In the background, give up after a couple of minutes instead of draining the battery.
            if (!uiVisible && now - since > BACKGROUND_RETRY_WINDOW_MS) {
                _state.value = ConnState.Unavailable(reason, null)
                _stopped.tryEmit(Unit)
                return
            }
            _state.value = ConnState.Unavailable(reason, now + backoffMs)
            withTimeoutOrNull(backoffMs) { networkChanged.first() }
            backoffMs = (backoffMs * 2).coerceAtMost(if (uiVisible) 30_000L else 60_000L)
        }
    }

    /** Log in and long-poll until the connection drops. Throws SessionInvalidException on a refused login. */
    private suspend fun session(host: String, port: Int, guidHex: String) {
        _state.value = ConnState.Connecting(host)
        val c = DacpClient(host, port, clock = { SystemClock.elapsedRealtime() })
        val info = c.serverInfo()
        c.login(guidHex)
        if (endpointFallback) pairingStore.lastEndpoint = host to port
        if (info.macAddresses.isNotEmpty()) pairingStore.macAddresses = info.macAddresses
        val db = c.databases().first()
        val base = c.containers(db.id).first { it.isBase }
        val lib = LibraryInfo(info.name ?: db.name, db, base)
        pairingStore.setLibraryName(lib.name)
        client = c
        var st = c.playStatus(1)
        publish(st)
        _volume.value = runCatching { c.volume() }.getOrDefault(_volume.value)
        _state.value = ConnState.Connected(lib)
        established = true
        _sessions.tryEmit(lib)
        Log.i(TAG, "connected")

        while (true) {
            st = try {
                c.playStatus(st.revision)
            } catch (e: SocketTimeoutException) {
                continue // long poll timed out with no change; poll again
            } catch (e: SessionInvalidException) {
                // Session expired (Music reports a 30 min timeout); log in again once.
                c.login(guidHex)
                c.playStatus(1)
            }
            publish(st)
            runCatching { c.volume() }.onSuccess { _volume.value = it }
        }
    }

    private fun publish(st: PlayStatus) {
        _status.value = st
        if (st.state == PlayState.PLAYING) lastActiveMs = SystemClock.elapsedRealtime()
    }

    private suspend fun quickProbe(ep: Pair<String, Int>): Boolean = runCatching {
        withTimeout(2500) { DacpClient(ep.first, ep.second).serverInfo() }; true
    }.getOrDefault(false)

    private fun onLan(): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            // With a VPN up the active network is the VPN; check the underlying networks.
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && cm.allNetworks.any { n ->
                cm.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true
            })
    }

    private fun vpnActive(): Boolean =
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private suspend fun idleWatchdog() {
        while (true) {
            delay(30_000)
            val playing = _status.value?.state == PlayState.PLAYING
            val idleFor = SystemClock.elapsedRealtime() - lastActiveMs
            if (!uiVisible && !playing && loopJob?.isActive == true && idleFor > IDLE_TIMEOUT_MS) {
                Log.i(TAG, "idle; disconnecting")
                stop()
                _stopped.tryEmit(Unit)
            }
        }
    }

    // ------------------------------------------------------------------ commands

    private fun command(name: String, block: suspend (DacpClient) -> Unit): Job? {
        val c = client ?: run { _messages.tryEmit("Not connected to your computer"); start(); return null }
        lastActiveMs = SystemClock.elapsedRealtime()
        return scope.launch {
            try {
                block(c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "$name failed: ${e.message}")
                _messages.tryEmit("Couldn't $name")
            }
        }
    }

    fun playPause() {
        _status.value?.let { s ->
            // Optimistic toggle; the long poll confirms within a moment.
            val next = if (s.state == PlayState.PLAYING) PlayState.PAUSED else PlayState.PLAYING
            _status.value = s.copy(state = next, remainingMs = currentRemaining(s), receivedAtMs = SystemClock.elapsedRealtime())
        }
        command("play/pause") { it.playPause() }
    }

    fun next() = command("skip") { it.next() }
    fun previous() = command("go back") { it.previous() }
    fun seek(positionMs: Long) {
        _status.value?.let { s -> s.totalMs?.let { t -> _status.value = s.copy(remainingMs = t - positionMs, receivedAtMs = SystemClock.elapsedRealtime()) } }
        command("seek") { it.seek(positionMs) }
    }

    fun setVolume(percent: Int) {
        _volume.value = percent.coerceIn(0, 100)
        command("change volume") { it.setVolume(percent) }
    }

    fun setShuffle(on: Boolean) = command("change shuffle") {
        it.setShuffle(on)
        verifyLater { s -> s.shuffle == on }
    }

    fun setRepeat(mode: RepeatMode) = command("change repeat") {
        it.setRepeat(mode)
        verifyLater { s -> s.repeat == mode }
    }

    /**
     * Play library song [index] with the rest of the library queued. If Music lands on another song
     * (cache out of date, or shuffle), play just the tapped song instead and call [onMismatch].
     */
    fun playLibrarySong(index: Int, itemId: Int, dbPid: Long, basePid: Long, containerItemId: Int, onMismatch: () -> Unit) =
        play { c, _ ->
            // A superseded playlist tap may have left shuffle held off; give it back first.
            if (shuffleHeldOff) { c.setShuffle(true); shuffleHeldOff = false }
            if (index >= 0) c.playLibrarySong(index)
            if (index < 0 || !landedOn(c, itemId)) {
                c.playSpec(dbPid, basePid, containerItemId)
                if (_status.value?.shuffle != true) onMismatch()
            }
        }

    /**
     * Play row [index] of an album with the rest of it queued; falls back to just that song.
     * [shuffle] sets Music's shuffle first (Play / Shuffle buttons); null leaves it as it is.
     */
    fun playAlbum(albumId: Long, index: Int, itemId: Int, dbPid: Long, basePid: Long, containerItemId: Int, shuffle: Boolean? = null) =
        play { c, _ ->
            if (shuffle != null) { c.setShuffle(shuffle); shuffleHeldOff = false }
            else if (shuffleHeldOff) { c.setShuffle(true); shuffleHeldOff = false }
            c.playAlbum(albumId, index)
            if (!landedOn(c, itemId)) c.playSpec(dbPid, basePid, containerItemId)
        }

    /**
     * Play a whole playlist from the top (Play) or shuffled (Shuffle). Music keeps whatever song is
     * playing at the head of a new shuffle order, so Shuffle picks the first song itself: it starts the
     * playlist unshuffled, jumps to a random row among the first [DacpClient.MAX_JUMP] + 1 (one jump,
     * no waypoint songs), then turns shuffle on, which shuffles the rest.
     */
    fun playWholeContainer(dbPid: Long, containerPid: Long, size: Int, shuffle: Boolean) =
        play { c, isCurrent ->
            shuffleHeldOff = false
            c.setShuffle(false)
            if (!shuffle) { c.playContainer(dbPid, containerPid); return@play }
            shuffleHeldOff = true
            try {
                c.playContainer(dbPid, containerPid)
                val row = (0 until size.coerceIn(1, DacpClient.MAX_JUMP + 1)).random()
                if (row > 0) { awaitStarted(c); delay(JUMP_GAP_MS); c.jumpAhead(row) }
            } finally {
                if (isCurrent()) {
                    shuffleHeldOff = false
                    // Music drops commands while a stream is stuck loading, so check and resend.
                    withContext(NonCancellable) {
                        repeat(4) {
                            runCatching { c.setShuffle(true) }
                            delay(1000)
                            if (runCatching { c.playStatus(1).shuffle }.getOrDefault(false)) return@withContext
                        }
                    }
                }
            }
        }

    /**
     * Play row [index] of a container with the rest of it queued: start the container, then jump ahead
     * in steps Music accepts. Long jumps briefly play each waypoint song. Falls back like
     * [playLibrarySong].
     */
    fun playInContainer(dbPid: Long, containerPid: Long, index: Int, itemId: Int, containerItemId: Int, onMismatch: () -> Unit) =
        play { c, isCurrent ->
            // Jumps count rows of the queue, so they need it unshuffled; shuffle the rest again after,
            // even if a jump fails. If a newer tap supersedes this one, it inherits the held-off
            // shuffle instead (re-reading Music mid-restore can see a stale value).
            val shuffled = shuffleHeldOff || runCatching { c.playStatus(1).shuffle }.getOrElse { _status.value?.shuffle == true }
            if (shuffled && !shuffleHeldOff) { c.setShuffle(false); shuffleHeldOff = true }
            val landed = try {
                c.playContainer(dbPid, containerPid)
                if (index > 0) awaitStarted(c)
                var pos = 0
                while (pos < index) {
                    delay(JUMP_GAP_MS) // with no gap Music ignores the jump
                    val step = minOf(DacpClient.MAX_JUMP, index - pos)
                    c.jumpAhead(step)
                    pos += step
                }
                landedOn(c, itemId)
            } finally {
                if (shuffled && isCurrent()) {
                    shuffleHeldOff = false
                    withContext(NonCancellable) { runCatching { c.setShuffle(true) } }
                }
            }
            if (!landed) {
                c.playSpec(dbPid, containerPid, containerItemId)
                onMismatch()
            }
        }

    private var playJob: Job? = null
    private val playGeneration = java.util.concurrent.atomic.AtomicInteger()
    /** A playlist tap turned Music's shuffle off and still owes turning it back on. */
    @Volatile private var shuffleHeldOff = false

    /**
     * One tap-to-play at a time: a new tap cancels the previous one and waits for it to stop.
     * [block] gets `isCurrent()`, false once a newer tap has started.
     */
    private fun play(block: suspend (DacpClient, isCurrent: () -> Boolean) -> Unit) {
        val previous = playJob
        val gen = playGeneration.incrementAndGet()
        val isCurrent = { playGeneration.get() == gen }
        playJob = command("play that") { c ->
            previous?.cancelAndJoin()
            try {
                block(c, isCurrent)
            } catch (e: IOException) {
                if (isCurrent()) throw e // a superseded tap's socket error isn't worth reporting
            }
        }
    }

    /** True once Music reports [itemId] as playing; gives it about 2 s. Item id 0 can't be checked. */
    /**
     * Wait (up to [START_TIMEOUT_MS]) until Music's current song is actually playing. While a streamed
     * song is still loading, Music ignores `playqueue-edit` jumps, and loading can take seconds.
     */
    private suspend fun awaitStarted(c: DacpClient) {
        val until = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < until) {
            val s = runCatching { c.playStatus(1) }.getOrNull()
            val total = s?.totalMs; val left = s?.remainingMs
            if (s?.state == PlayState.PLAYING && total != null && left != null && total - left > 0) return
            delay(250)
        }
    }

    private suspend fun landedOn(c: DacpClient, itemId: Int): Boolean {
        if (itemId == 0) return true
        repeat(5) {
            delay(400)
            val s = runCatching { c.playStatus(1) }.getOrNull()
            if (s?.itemId == itemId) return true
        }
        return false
    }

    /** Music ignores shuffle/repeat in some contexts (e.g. Apple-curated playlists): say so. */
    private suspend fun verifyLater(ok: (PlayStatus) -> Boolean) {
        delay(1500)
        val c = client ?: return
        val s = runCatching { c.playStatus(1) }.getOrNull() ?: return
        if (!ok(s)) _messages.tryEmit("Music didn't apply that for what's playing now")
    }

    fun currentRemaining(s: PlayStatus): Long? {
        val r = s.remainingMs ?: return null
        return if (s.state == PlayState.PLAYING) (r - (SystemClock.elapsedRealtime() - s.receivedAtMs)).coerceAtLeast(0) else r
    }

    /** Send Wake-on-LAN magic packets to the computer's known interfaces. Needs "Wake for network access". */
    fun wakeComputer() {
        val macs = pairingStore.macAddresses
        if (macs.isEmpty()) { _messages.tryEmit("Connect once first so the app learns your computer's address"); return }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    val bcast = InetAddress.getByName("255.255.255.255")
                    for (mac in macs) {
                        val m = ByteArray(6) { i -> (mac ushr (8 * (5 - i))).toByte() }
                        val payload = ByteArray(6) { 0xff.toByte() } + ByteArray(16 * 6) { m[it % 6] }
                        sock.send(DatagramPacket(payload, payload.size, bcast, 9))
                    }
                }
            }
            _messages.tryEmit("Sent wake request to your computer")
            delay(4000)
            start()
        }
    }

    private companion object {
        const val TAG = "Connection"
        const val IDLE_TIMEOUT_MS = 10 * 60_000L
        const val BACKGROUND_RETRY_WINDOW_MS = 2 * 60_000L
        const val JUMP_GAP_MS = 400L
        private const val START_TIMEOUT_MS = 10_000L
    }
}
