package dev.serverlauncher.ui.screens

/** Main-thread admission for callbacks captured by one ordinary viewer canvas. */
internal class ViewerBasicInputVisit {
    private var retired = false

    fun admits(foreground: () -> Boolean): Boolean = !retired && foreground()

    fun retire() { retired = true }
}
