package dev.serverlauncher

import androidx.compose.runtime.Composable
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.screens.*
import dev.serverlauncher.ui.theme.Tone
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import uniffi.server_launcher_core.fingerprint
import uniffi.server_launcher_core.reviewHost

@Composable
fun Launcher() {
    val status by produceState(R.string.app_name) {
        val key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAINdamAGCsQq31Uv+08lkBzoO4XLz2qYjJa8CGmj3B1Ea"
        check(fingerprint(key) == "SHA256:bbXpuKG6zhzdmnxq256TlqzFBzRl2f6OOg722cYNbU8")
        check(fingerprint("") == null)
        check(reviewHost("", 0u) == null)
        value = R.string.check_passed
        android.util.Log.i("LauncherSpike", "Offline key checks passed")
    }
    if (LocalActivity.current?.intent?.getBooleanExtra("gallery", false) == true) {
        Box(Modifier.safeDrawingPadding()) { Gallery(status) }
     } else if (LocalActivity.current?.intent?.getBooleanExtra("capture", false) == true) {
        Capture()
    } else if (LocalActivity.current?.intent?.getBooleanExtra("preview", false) == true) Fixtures()
    else LiveLauncher()
}

@Composable
fun Fixtures(page: Page? = null, panel: Boolean = false) {
    Shell(listOf(
        Host("atlas", "Atlas", "Ubuntu 24.04", "18 ms", true, Remote("atlas.example.net",22,"deploy","/srv/storefront","4d 2h","14",true,"Last verified today at 09:39","SHA256:Q2g9ZUEV7efbUzcw1f3Kz7wqO/5ru8V3EbQ9Z7p1G2s")),
        Host("harbor", "Harbor", "Debian 12", "36 ms", true),
        Host("studio", "Studio", "Windows 11", "Last seen 15m", false)
    ), linked = true, samples = Samples(
        listOf(16f, 22f, 21f, 26f, 12f, 27f, 18f, 26f, 21f, 28f, 22f, 26f, 15f, 24f),
        listOf(5f, 6f, 5f, 7f, 6f, 8f, 6f, 8f, 5f, 6f, 7f, 5f, 6.2f), listOf(
            Server("Storefront", "Vite", 5173, true, R.drawable.ic_globe, "npm run dev", "/home/dev/storefront"),
            Server("Orders API", "Node.js", 3000, true, R.drawable.ic_box, "npm start", "/home/dev/orders"),
            Server("Inventory", "PostgreSQL", 5432, false, R.drawable.ic_database, "postgres", "/home/dev/inventory")
        ), sessions = 2, jobs = 1, ports = listOf(
            Listener("Storefront","127.0.0.1",5173,false,R.drawable.ic_globe,Tone.Good),
            Listener("Orders API","127.0.0.1",3000,false,R.drawable.ic_box,Tone.Good),
            Listener("nginx","0.0.0.0",443,false,R.drawable.ic_server,Tone.Info),
            Listener("PostgreSQL","127.0.0.1",5432,false,R.drawable.ic_database,Tone.Violet),
            Listener("DNS resolver","127.0.0.53",53,true,R.drawable.ic_network,Tone.Aqua)
        ), devices = listOf("Pixel 8" to "Paired through Atlas"),
        tcpCount = 12, udpCount = 4, managedPorts = setOf(5173,3000)
    ), start = page, panel = panel)
}
