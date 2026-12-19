package dev.serverlauncher.data

/** A display-only path. No listing, URI grant, credentials, transfer or SSH lease is retained. */
internal class RemoteFolderReturn<Route>(
    val path: String, private val route: Route, val ticket: Long,
) {
    fun matches(currentRoute: Route, unlockedTicket: Long?, protectedRoute: Boolean): Boolean =
        !protectedRoute && path.startsWith('/') && currentRoute == route && unlockedTicket == ticket

    override fun toString() = "RemoteFolderReturn"
}
