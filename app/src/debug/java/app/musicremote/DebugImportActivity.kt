package app.musicremote

import android.app.Activity
import android.os.Bundle
import app.musicremote.protocol.hexToBytes

/**
 * Debug-only: import a pairing and a fixed endpoint, for testing in an emulator where Bonjour can't
 * see the LAN. Usage: am start -n app.musicremote/.DebugImportActivity --es guid <hex> --es service <id>
 * --es host 10.0.2.2 --ei port <port>
 */
class DebugImportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val g = RemoteApp.graph
        val guid = intent.getStringExtra("guid")
        val service = intent.getStringExtra("service")
        val host = intent.getStringExtra("host")
        val port = intent.getIntExtra("port", 0)
        if (guid != null && service != null) g.pairing.save(guid.hexToBytes(), service)
        if (host != null && port > 0) g.pairing.lastEndpoint = host to port
        g.connection.retryNow()
        finish()
    }
}
