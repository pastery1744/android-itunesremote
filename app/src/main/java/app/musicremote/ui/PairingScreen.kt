package app.musicremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.musicremote.RemoteApp
import app.musicremote.net.PairingSession

/** Pairing requests are accepted only while this screen is on screen. */
@Composable
fun PairingScreen(onCancel: (() -> Unit)?, onPaired: () -> Unit) {
    val graph = RemoteApp.graph
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val session = remember {
        val debuggable = (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        PairingSession(debuggable, graph.nsd, graph.pairing, graph.connection)
    }
    DisposableEffect(session) {
        session.open()
        onDispose { session.close() }
    }
    val status by session.status.collectAsState()
    LaunchedEffect(status) { if (status == PairingSession.Status.Paired) onPaired() }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Pair with Music or iTunes", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Text(
                session.code.toList().joinToString(" "),
                fontSize = 56.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(24.dp))
            Text(
                "1. Open Music (Mac) or iTunes (Windows) on a computer on the same Wi-Fi as this phone.\n" +
                    "2. Mac: in Music's sidebar under Devices, click \"${session.deviceName}\".\n" +
                    "    Windows: in iTunes, click the remote icon for \"${session.deviceName}\" near the top left.\n" +
                    "3. Type the code above.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(24.dp))
            when (val s = status) {
                PairingSession.Status.Waiting -> CircularProgressIndicator()
                PairingSession.Status.WrongCode -> Text("That code didn't match. Try typing it again.", color = MaterialTheme.colorScheme.error)
                PairingSession.Status.Paired -> Text("Paired!")
                is PairingSession.Status.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
            }
            if (onCancel != null) {
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}
