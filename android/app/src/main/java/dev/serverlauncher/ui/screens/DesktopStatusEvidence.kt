package dev.serverlauncher.ui.screens

internal enum class DesktopPackageEvidence { NotChecked, Unknown, InstalledDpkg }
internal enum class DesktopHandshake { NotTested, Checking, Matched, Unavailable }

/** A visible executable or managed unit is not evidence of package installation or ownership. */
internal fun desktopPackageEvidence(rdp: Boolean, scanned: Boolean, vncDpkg: Boolean?): DesktopPackageEvidence = when {
    !scanned -> DesktopPackageEvidence.NotChecked
    !rdp && vncDpkg == true -> DesktopPackageEvidence.InstalledDpkg
    else -> DesktopPackageEvidence.Unknown
}

/** A late callback from a superseded status visit cannot refresh the new visit. */
internal data class DesktopHandshakeVisit(
    val token: Any = Any(), val outcome: DesktopHandshake = DesktopHandshake.NotTested,
) {
    fun observed(expectedToken: Any, result: DesktopHandshake) =
        if (token === expectedToken) copy(outcome = result) else this
}
