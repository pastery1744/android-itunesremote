package app.musicremote.net

import android.os.Build
import android.util.Log
import app.musicremote.data.PairingStore
import app.musicremote.protocol.Pairing
import app.musicremote.protocol.PairingServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One pairing attempt: advertise as a Remote and accept Music's `/pair` call. Exists only while the
 * pairing screen is open; [close] tears down both the advert and the server.
 */
class PairingSession(
    private val debuggable: Boolean,
    private val nsd: Nsd,
    private val store: PairingStore,
    private val connection: ConnectionManager,
) {
    sealed interface Status {
        data object Waiting : Status
        data object WrongCode : Status
        data object Paired : Status
        data class Failed(val message: String) : Status
    }

    val code: String = Pairing.newCode()
    val deviceName: String = Build.MODEL ?: "Android"
    private val pairId = Pairing.newPairId()
    private val guid = Pairing.newGuid()

    private val _status = MutableStateFlow<Status>(Status.Waiting)
    val status: StateFlow<Status> = _status

    private var server: PairingServer? = null
    private var advert: Nsd.Advert? = null

    fun open() {
        try {
            val srv = PairingServer(
                pairId = pairId,
                code = code,
                guid = guid,
                deviceName = deviceName,
                onPaired = { serviceName, _ ->
                    store.save(guid, serviceName)
                    _status.value = Status.Paired
                    connection.start()
                },
                onEvent = { e -> if (e.startsWith("wrong")) _status.value = Status.WrongCode },
            )
            val port = srv.start()
            server = srv
            advert = nsd.advertiseRemote(pairId, port, deviceName)
            // Debug builds only: the public Pair id and port (both already broadcast via Bonjour) so the
            // pairing flow can be bridged into an emulator. The secret GUID is never logged.
            if (debuggable) Log.d("Pairing", "advertising Pair=$pairId port=$port")
        } catch (e: Exception) {
            Log.w("Pairing", "could not start pairing: ${e.javaClass.simpleName}")
            _status.value = Status.Failed("Couldn't start pairing. Check that Wi-Fi is on.")
        }
    }

    fun close() {
        advert?.stop(); advert = null
        server?.stop(); server = null
    }
}
