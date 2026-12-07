package app.musicremote

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.musicremote.data.ArtworkRepository
import app.musicremote.data.LibraryDb
import app.musicremote.data.LibraryRepository
import app.musicremote.data.PairingStore
import app.musicremote.net.ConnectionManager
import app.musicremote.net.Nsd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-wired singletons; small enough not to need a DI framework. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val pairing = PairingStore(app)
    val nsd = Nsd(app)
    val db = LibraryDb.create(app)
    val connection = ConnectionManager(app, pairing, nsd, scope)
    val library = LibraryRepository(app, db, connection, scope)
    val artwork = ArtworkRepository(app, connection, scope)
}

class RemoteApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        instance = this
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = graph.connection.setUiVisible(true)
            override fun onStop(owner: LifecycleOwner) = graph.connection.setUiVisible(false)
        })
    }

    companion object {
        lateinit var instance: RemoteApp
            private set
        val graph: AppGraph get() = instance.graph
    }
}
