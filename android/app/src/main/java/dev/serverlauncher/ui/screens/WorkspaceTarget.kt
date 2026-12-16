package dev.serverlauncher.ui.screens

import dev.serverlauncher.data.Connection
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
        return route.liveSession
    }

// Native liveness only. Callers must first verify the route and keep its exact identity.
internal val Connection.liveSession: Session?
    get() = try { session?.takeIf { it.connected() } } catch (_: IllegalStateException) { null }
