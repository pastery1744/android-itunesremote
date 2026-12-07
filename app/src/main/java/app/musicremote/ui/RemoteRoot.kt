package app.musicremote.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.musicremote.RemoteApp
import app.musicremote.net.ConnState
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector) {
    NowPlaying("Playing", Icons.Filled.PlayCircle),
    Library("Library", Icons.Filled.LibraryMusic),
    Search("Search", Icons.Filled.Search),
}

@Composable
fun RemoteRoot() {
    val graph = RemoteApp.graph
    val pairing by graph.pairing.pairing.collectAsState()
    val state by graph.connection.state.collectAsState()
    var repairing by remember { mutableStateOf(false) }

    if (pairing == null || repairing) {
        PairingScreen(onCancel = if (pairing != null) ({ repairing = false }) else null, onPaired = { repairing = false })
    } else {
        MainScaffold(state, onRepair = { repairing = true })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(state: ConnState, onRepair: () -> Unit) {
    val graph = RemoteApp.graph
    var tab by rememberSaveable { mutableStateOf(Tab.NowPlaying) }
    // Library navigation stack (route keys, so it survives rotation). Empty = the category list.
    var libStack by rememberSaveable { mutableStateOf(listOf<String>()) }
    val libRoute = libStack.lastOrNull()?.let { LibRoute.decode(it) } ?: LibRoute.Home
    val openLib: (LibRoute) -> Unit = { libStack = libStack + it.key }
    val backLib: () -> Unit = { libStack = libStack.dropLast(1) }
    val config = LocalConfiguration.current
    // Tablet in landscape: Now Playing on one half, the library on the other.
    val twoPane = config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.smallestScreenWidthDp >= 600
    if (twoPane && tab == Tab.NowPlaying) tab = Tab.Library
    val tabs = if (twoPane) Tab.entries.filter { it != Tab.NowPlaying } else Tab.entries
    var menu by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val refreshing by graph.library.refreshing.collectAsState()
    val libraryName = graph.pairing.pairing.collectAsState().value?.libraryName

    LaunchedEffect(Unit) { graph.connection.messages.collect { snackbar.showSnackbar(it) } }
    val inLibrary = tab == Tab.Library && libStack.isNotEmpty()
    BackHandler(enabled = inLibrary) { backLib() }
    BackHandler(enabled = !inLibrary && tab != Tab.NowPlaying && !twoPane) { tab = Tab.NowPlaying }
    BackHandler(enabled = !inLibrary && tab == Tab.Search && twoPane) { tab = Tab.Library }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(libraryName ?: "Music Remote", style = MaterialTheme.typography.titleMedium)
                        Text(statusLine(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    if (refreshing) CircularProgressIndicator(Modifier.padding(end = 8.dp).width(20.dp).height(20.dp), strokeWidth = 2.dp)
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Refresh library") }, enabled = state is ConnState.Connected, onClick = { menu = false; graph.library.refreshNow() })
                        DropdownMenuItem(text = { Text("Pair again") }, onClick = { menu = false; onRepair() })
                        DropdownMenuItem(text = { Text("Forget this computer") }, onClick = { menu = false; confirmUnpair = true })
                    }
                },
            )
        },
        bottomBar = {
            if (!twoPane) TabBar(tabs, tab) { if (it == tab && it == Tab.Library) libStack = emptyList() else tab = it }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val library: @Composable () -> Unit = {
            when (tab) {
                Tab.NowPlaying -> NowPlayingScreen()
                Tab.Library -> LibraryBrowser(libRoute, openLib, backLib)
                Tab.Search -> SearchScreen()
            }
        }
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(state, onRepair)
            if (twoPane) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { NowPlayingScreen() }
                    VerticalDivider()
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Box(Modifier.weight(1f)) { library() }
                        // The Scaffold's padding already clears the system bars, so don't pad again.
                        TabBar(tabs, tab, insets = WindowInsets(0)) { if (it == tab && it == Tab.Library) libStack = emptyList() else tab = it }
                    }
                }
            } else {
                library()
            }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Forget this computer?") },
            text = { Text("The app deletes its pairing and cached library. To remove the remote on the computer too, use Forget All Remotes (Music: Settings > Advanced; iTunes: Edit > Preferences > Devices).") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    graph.scope.launch {
                        graph.connection.stop()
                        graph.db.dao().clearAll()
                        graph.pairing.clear()
                    }
                }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TabBar(tabs: List<Tab>, selected: Tab, insets: WindowInsets = NavigationBarDefaults.windowInsets, onSelect: (Tab) -> Unit) {
    NavigationBar(windowInsets = insets) {
        tabs.forEach { t ->
            NavigationBarItem(
                selected = selected == t,
                onClick = { onSelect(t) },
                icon = { Icon(t.icon, null) },
                label = { Text(t.label) },
            )
        }
    }
}

private fun statusLine(s: ConnState): String = when (s) {
    is ConnState.Connected -> "Connected"
    is ConnState.Connecting -> "Connecting…"
    ConnState.Searching -> "Looking for your computer…"
    ConnState.Idle -> "Paused to save battery"
    ConnState.NotPaired -> "Not paired"
    is ConnState.Unavailable -> "Offline"
}

@Composable
private fun ConnectionBanner(state: ConnState, onRepair: () -> Unit) {
    val graph = RemoteApp.graph
    val (title, body, actions) = when (state) {
        is ConnState.Unavailable -> when (state.reason) {
            ConnState.Reason.NO_LAN -> Triple("Not on Wi-Fi", "Connect to your home Wi-Fi to reach your computer.", listOf("Retry" to { graph.connection.retryNow() }))
            ConnState.Reason.VPN -> Triple("Can't reach your computer", "A VPN is on. Turn it off while at home, then retry.", listOf("Retry" to { graph.connection.retryNow() }))
            ConnState.Reason.NOT_FOUND -> Triple(
                "Your computer isn't answering",
                "It may be asleep or off, or Music/iTunes isn't open. Cached songs and playlists still work.",
                listOf("Wake" to { graph.connection.wakeComputer() }, "Retry" to { graph.connection.retryNow() }),
            )
            ConnState.Reason.LOST -> Triple("Connection lost", "Reconnecting automatically.", listOf("Retry now" to { graph.connection.retryNow() }))
            ConnState.Reason.UNPAIRED -> Triple("Music forgot this remote", "Pair again to keep controlling Music.", listOf("Pair again" to onRepair))
        }
        ConnState.Idle -> Triple("Disconnected to save battery", "Tap to reconnect.", listOf("Connect" to { graph.connection.retryNow() }))
        else -> return
    }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                actions.forEach { (label, action) -> TextButton(onClick = action) { Text(label) } }
            }
        }
    }
}
