package dev.serverlauncher.ui.screens

/** A containing-folder action is never eligible on a later SSH owner or Files visit. */
internal class UnitFolderGate(private val workspace: String, private val owner: Any) {
    fun allows(
        workspace: String, owner: Any?, sameVisit: Boolean,
        vaultCurrent: Boolean, foreground: Boolean, remote: Boolean,
    ) = this.workspace == workspace && this.owner === owner && sameVisit && vaultCurrent && foreground && remote
}
