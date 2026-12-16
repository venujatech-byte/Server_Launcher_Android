package dev.serverlauncher.data

import uniffi.server_launcher_core.DockerView
import uniffi.server_launcher_core.PanelRow
import uniffi.server_launcher_core.RemotePanel
import uniffi.server_launcher_core.Session

/** Drill down by the immutable identifier, not a truncated name or the visible row index. */
internal enum class EnginePage(val panel: RemotePanel? = null, val view: DockerView? = null) {
    Overview(RemotePanel.ENGINE),
    Containers(RemotePanel.CONTAINERS),
    Images(RemotePanel.IMAGES),
    Networks(RemotePanel.NETWORKS),
    Volumes(RemotePanel.VOLUMES),
    Compose(RemotePanel.COMPOSE),
    Disk(RemotePanel.DISK_USAGE),
    Container(RemotePanel.CONTAINER_DETAIL),
    Statistics(RemotePanel.CONTAINER_STATS),
    Logs(RemotePanel.CONTAINER_LOGS),
    Image(view = DockerView.IMAGE_INFO),
    Layers(view = DockerView.IMAGE_LAYERS),
    History(RemotePanel.IMAGE_HISTORY),
    Network(view = DockerView.NETWORK_INFO),
    Volume(view = DockerView.VOLUME_INFO),
    Services(view = DockerView.COMPOSE_SERVICES),
    Dependencies(view = DockerView.COMPOSE_IMAGES),
    Mounts(view = DockerView.COMPOSE_VOLUMES)
}

internal val engineLists = listOf(EnginePage.Containers, EnginePage.Images, EnginePage.Networks,
    EnginePage.Volumes, EnginePage.Compose, EnginePage.Disk)

internal data class EngineLocation(
    val page: EnginePage = EnginePage.Overview,
    val id: String = "",
    val label: String = "",
    val project: String = "",
    val state: String = ""
) {
    fun child(row: PanelRow): EngineLocation? {
        val next = when (page) {
            EnginePage.Containers -> EnginePage.Container
            EnginePage.Images -> EnginePage.Image
            EnginePage.Networks -> EnginePage.Network
            EnginePage.Volumes -> EnginePage.Volume
            // Compose config paths can contain multiple remote files. Never run one from listing data.
            else -> return null
        }
        return EngineLocation(next, row.id, row.title, state = row.state)
    }

    suspend fun read(session: Session): List<PanelRow> {
        val panel = page.panel
        return if (panel != null) session.panel(panel, id)
        else session.dockerDetail(checkNotNull(page.view), id, project)
    }
}

internal fun matchingRows(rows: List<PanelRow>, query: String, errors: Boolean): List<PanelRow> {
    val text = query.trim()
    if (!errors && text.isEmpty()) return rows
    return rows.filter {
        (!errors || it.state == "stderr") && (it.title.contains(text, true) || it.subtitle.contains(text, true) ||
            it.detail.contains(text, true) || it.state.contains(text, true) || it.id.contains(text, true))
    }
}
