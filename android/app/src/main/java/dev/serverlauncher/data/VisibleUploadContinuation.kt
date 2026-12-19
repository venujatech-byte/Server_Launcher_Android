package dev.serverlauncher.data

/**
 * Main-thread only, for one already-approved known-size upload. This is not a new SSH lease:
 * the original authenticated session, exact visit and unlocked vault remain required.
 */
internal class VisibleUploadContinuation(
    private val authorized: () -> Boolean,
    private val focused: () -> Boolean,
    private val visible: () -> Boolean,
) {
    private enum class Phase { Opening, Pumping, Retired }
    private var phase = Phase.Opening

    /** Do not begin sending file data merely because the underlying window is still visible. */
    fun confirmedOpen(): Boolean =
        if (phase == Phase.Opening && focused() && authorized()) {
            phase = Phase.Pumping
            true
        } else retire()

    fun current(): Boolean =
        if (phase != Phase.Retired && (focused() || phase == Phase.Pumping && visible()) && authorized()) true
        else retire()

    private fun retire(): Boolean {
        phase = Phase.Retired
        return false
    }
}
