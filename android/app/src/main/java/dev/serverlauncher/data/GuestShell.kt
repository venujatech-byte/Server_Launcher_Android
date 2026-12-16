package dev.serverlauncher.data

import uniffi.server_launcher_core.CommandSpec
import uniffi.server_launcher_core.SavedServer
import uniffi.server_launcher_core.distroShell
import uniffi.server_launcher_core.distroSpec

internal fun guestPath(folder: String) = if (folder.isEmpty()) null else "/root/$folder"

// Folder overrides, unlike a typed console path, must still be on the project list.
internal fun List<SavedServer>.savedProjectIn(folder: String) = firstOrNull { it.cwd == folder }

internal fun guestShell(alias: String, folder: String, projects: List<SavedServer>): CommandSpec? {
    val home = distroShell(alias) ?: return null
    val path = guestPath(folder) ?: return home
    val project = projects.savedProjectIn(folder) ?: return null
    // Ask Rust to validate the current saved project. Do not run its start command.
    if (distroSpec(project, alias) == null) return null
    val shell = guestCommand(path, "/bin/sh") + "-i"
    return home.copy(arguments = home.arguments + shell)
}
