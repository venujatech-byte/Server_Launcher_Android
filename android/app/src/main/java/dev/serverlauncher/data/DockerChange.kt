package dev.serverlauncher.data

import dev.serverlauncher.R
import uniffi.server_launcher_core.*

internal enum class EngineChange(
    val label: Int,
    val action: DockerAction? = null,
    val plan: DockerPlan? = null,
    val first: Int? = null,
    val second: Int? = null,
    val note: Int = R.string.engine_review_target
) {
    Start(R.string.engine_start, DockerAction.START),
    Stop(R.string.engine_stop, DockerAction.STOP),
    Restart(R.string.engine_restart, DockerAction.RESTART),
    Pause(R.string.engine_pause, DockerAction.PAUSE),
    Resume(R.string.engine_resume, DockerAction.UNPAUSE),
    Rename(R.string.engine_rename, second = R.string.engine_new_name, note = R.string.engine_rename_note),
    Pull(R.string.engine_pull, DockerAction.PULL, first = R.string.engine_image_name),
    NewNetwork(R.string.engine_create_network, plan = DockerPlan.CREATE_NETWORK, first = R.string.engine_name),
    NewVolume(R.string.engine_create_volume, plan = DockerPlan.CREATE_VOLUME, first = R.string.engine_name),
    NewContainer(R.string.engine_create_container, plan = DockerPlan.CREATE_CONTAINER, first = R.string.engine_image_name,
        second = R.string.engine_name, note = R.string.engine_container_note),
    NewContainerFromImage(R.string.engine_create_from_image, plan = DockerPlan.CREATE_CONTAINER_FROM_IMAGE,
        second = R.string.engine_name, note = R.string.engine_create_from_image_note),
    Tag(R.string.engine_tag, plan = DockerPlan.TAG, second = R.string.engine_tag_name),
    Build(R.string.engine_build, plan = DockerPlan.BUILD, first = R.string.engine_directory,
        second = R.string.engine_tag_name, note = R.string.engine_build_note),
    Push(R.string.engine_push, plan = DockerPlan.PUSH, first = R.string.engine_namespace, note = R.string.engine_push_note),
    Inspect(R.string.engine_compose_review, first = R.string.engine_yaml, second = R.string.engine_project, note = R.string.engine_compose_note),
    Up(R.string.engine_up, plan = DockerPlan.COMPOSE_UP, first = R.string.engine_yaml,
        second = R.string.engine_project, note = R.string.engine_compose_note),
    Down(R.string.engine_down, plan = DockerPlan.COMPOSE_DOWN, first = R.string.engine_yaml,
        second = R.string.engine_project, note = R.string.engine_compose_note),
    RestartProject(R.string.engine_restart_project, plan = DockerPlan.COMPOSE_RESTART, first = R.string.engine_yaml,
        second = R.string.engine_project, note = R.string.engine_compose_note),
    ProjectLogs(R.string.engine_project_logs, plan = DockerPlan.COMPOSE_LOGS, first = R.string.engine_yaml,
        second = R.string.engine_project, note = R.string.engine_compose_note),
    Save(R.string.engine_save, plan = DockerPlan.SAVE, second = R.string.engine_tar, note = R.string.engine_archive_note),
    Load(R.string.engine_load, plan = DockerPlan.LOAD, first = R.string.engine_tar, note = R.string.engine_archive_note),
    RemoveContainer(R.string.engine_rm_container, plan = DockerPlan.REMOVE_CONTAINER, note = R.string.engine_remove_note),
    RemoveImage(R.string.engine_rm_image, plan = DockerPlan.REMOVE_IMAGE, note = R.string.engine_remove_note),
    RemoveNetwork(R.string.engine_rm_network, plan = DockerPlan.REMOVE_NETWORK, note = R.string.engine_remove_note),
    RemoveVolume(R.string.engine_rm_volume, plan = DockerPlan.REMOVE_VOLUME, note = R.string.engine_remove_note),
    Shell(R.string.engine_exec, plan = DockerPlan.EXEC, second = R.string.engine_shell_script, note = R.string.engine_exec_note);

    val containerCreate get() = this == NewContainer || this == NewContainerFromImage
    val compose get() = first == R.string.engine_yaml
    val destructive get() = when (this) {
        RemoveContainer, RemoveImage, RemoveNetwork, RemoveVolume, Down -> true
        else -> false
    }
}

internal fun EnginePage.changes(): List<EngineChange> = run {
    when (this@changes) {
        EnginePage.Overview -> listOf(EngineChange.NewContainer, EngineChange.Pull, EngineChange.Build, EngineChange.Inspect)
        EnginePage.Images -> listOf(EngineChange.Pull, EngineChange.Build, EngineChange.Push, EngineChange.Load)
        EnginePage.Containers -> listOf(EngineChange.NewContainer)
        EnginePage.Networks -> listOf(EngineChange.NewNetwork)
        EnginePage.Volumes -> listOf(EngineChange.NewVolume)
        EnginePage.Compose -> listOf(EngineChange.Inspect, EngineChange.Up, EngineChange.RestartProject,
            EngineChange.ProjectLogs, EngineChange.Down)
        EnginePage.Container -> listOf(EngineChange.Start, EngineChange.Stop, EngineChange.Restart, EngineChange.Pause,
            EngineChange.Resume, EngineChange.Rename, EngineChange.Shell, EngineChange.RemoveContainer)
        EnginePage.Image -> listOf(EngineChange.NewContainerFromImage, EngineChange.Tag, EngineChange.Save, EngineChange.RemoveImage)
        EnginePage.Network -> listOf(EngineChange.RemoveNetwork)
        EnginePage.Volume -> listOf(EngineChange.RemoveVolume)
        else -> emptyList()
    }
}

private val containerName = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
private val containerId = Regex("[a-f0-9]{64}")
private val exactImageId = Regex("sha256:[a-f0-9]{64}")

internal fun EngineLocation.canCreateFromImage() = page == EnginePage.Image && id.matches(exactImageId)

// Only the canonical Docker CLI success line acknowledges this create. No
// silent repeat follows a missing acknowledgement or unrecognized response.
internal fun confirmedContainerCreate(stdout: String, stderr: String, exit: Long, truncated: Boolean): Boolean =
    exit == 0L && !truncated && stderr.isEmpty() && stdout.endsWith('\n') &&
        stdout.dropLast(1).matches(containerId)
private val renameStates = setOf("running", "paused", "created", "exited")

internal data class EngineInput(
    val operation: EngineChange, val location: EngineLocation,
    val first: String = "", val second: String = "", val ports: String = "",
    val resources: ContainerLimits = ContainerLimits()
) {
    private val creating get() = operation.containerCreate
    val target get() = if (operation.first == null) location.id else first
    private val validRename get() = operation != EngineChange.Rename || target.matches(containerId) &&
        location.state in renameStates && location.label.matches(containerName) &&
        second.matches(containerName) && second != location.label
    val ready get() = operation in location.page.changes() && target.isNotBlank() && validRename &&
        (operation != EngineChange.NewContainerFromImage || location.canCreateFromImage() && second.matches(containerName)) &&
        (operation.second == null || second.isNotBlank()) &&
        if (creating) resources.valid else ports.isEmpty() && resources == ContainerLimits()

    fun prepare(session: Session): ReviewedTask? {
        if (!ready) return null
        if (operation == EngineChange.Rename) return session.prepareDockerRename(target, location.label, location.state, second)
        operation.action?.let { return session.prepareDocker(it, target) }
        return operation.plan?.let { session.prepareDockerPlan(it, target, second, if (creating) resources.options(ports) else null) }
    }
}
