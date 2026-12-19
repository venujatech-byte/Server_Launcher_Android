package dev.serverlauncher.data

/** Without an inventory we cannot exclude a saved search match from either listener filter. */
internal fun projectFilterNeedsListenerReport(
    byListener: Boolean, hasSavedMatch: Boolean, ports: Set<Int>?,
): Boolean = byListener && hasSavedMatch && ports == null
