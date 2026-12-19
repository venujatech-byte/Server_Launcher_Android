package dev.serverlauncher.data

/** A display-only path. No listing, URI grant, credentials, transfer or SSH lease is retained. */
internal class RemoteFolderReturn<Route>(
    val path: String, private val route: Route, val ticket: Long,
) {
    fun matches(currentRoute: Route, unlockedTicket: Long?, protectedRoute: Boolean): Boolean =
        !protectedRoute && path.startsWith('/') && currentRoute == route && unlockedTicket == ticket

    override fun toString() = "RemoteFolderReturn"
}

/** A second stop may have no listing, even though the first stop left a proven display hint. */
internal fun <Route> folderHintAfterStop(
    previous: RemoteFolderReturn<Route>?, displayedPath: String?, listingTicket: Long?,
    route: Route, unlockedTicket: Long?, mayRemember: Boolean,
): RemoteFolderReturn<Route>? {
    if (!mayRemember || unlockedTicket == null) return null
    if (displayedPath == null) {
        return previous?.takeIf { it.matches(route,unlockedTicket,protectedRoute = false) }
    }
    // A visible listing without this vault ticket is not proof, and must not revive an older hint.
    if (listingTicket != unlockedTicket || !displayedPath.startsWith('/')) return null
    return RemoteFolderReturn(displayedPath,route,unlockedTicket)
}
