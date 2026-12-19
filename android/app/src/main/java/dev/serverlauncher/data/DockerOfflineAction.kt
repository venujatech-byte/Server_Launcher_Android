package dev.serverlauncher.data

internal enum class DockerOfflineAction { None, Reconnect, SshSetup, ChooseWorkspace }

internal fun dockerOfflineAction(
    covered: Boolean, preview: Boolean, pending: Boolean, hasManagedRetry: Boolean,
    managed: Boolean, hasRemoteHost: Boolean,
): DockerOfflineAction = when {
    covered || preview || pending || hasManagedRetry -> DockerOfflineAction.None
    !hasRemoteHost -> DockerOfflineAction.ChooseWorkspace
    managed -> DockerOfflineAction.SshSetup
    else -> DockerOfflineAction.Reconnect
}
