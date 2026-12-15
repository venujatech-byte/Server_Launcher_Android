package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.hasVerifiedRoute
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.Session

// A missing SSH session never turns a server workspace into a local Termux target.
internal val Actions.deviceWorkspace: Boolean
    get() = workspace == "phone" || workspace == "termux"

internal val Actions.verifiedSession: Session?
    get() {
        val route = connection ?: return null
        val host = route.host
        val config = host.config ?: return null
        if (deviceWorkspace || host.id != workspace ||
            !hasVerifiedRoute(config.strict, config.address, host.info?.fingerprint)) return null
        // A native lease can retire while this Compose snapshot is still on screen.
        return try { route.session?.takeIf { it.connected() } } catch (_: IllegalStateException) { null }
    }
