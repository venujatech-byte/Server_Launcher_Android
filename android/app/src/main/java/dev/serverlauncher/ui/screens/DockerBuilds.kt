package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.DockerBuildOutcome
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.data.buildOutcome
import dev.serverlauncher.data.buildReceipts
import dev.serverlauncher.data.readableOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DockerBuilds(
    name: String, tracked: Boolean, jobs: List<EngineJob>,
    open: (EngineJob) -> Unit, allJobs: () -> Unit,
    newBuild: () -> Unit, dockerize: () -> Unit, projects: () -> Unit, back: () -> Unit,
) {
    BackHandler { back() }
    var filter by remember { mutableIntStateOf(0) }
    val outcomes = DockerBuildOutcome.entries
    val recent = remember(tracked, jobs) { buildReceipts(tracked, jobs) }
    val shown = remember(tracked, recent, filter) { buildReceipts(tracked, recent, outcomes.getOrNull(filter - 1)) }
    ScreenScaffold(s(R.string.engine_builds), name, back, trailing = {
        IconButton(newBuild, enabled = tracked) {
            Glyph(R.drawable.ic_plus, description = s(R.string.engine_build_new))
        }
    }, actions = {
        BottomActions(s(R.string.engine_build_new), newBuild, icon = R.drawable.ic_plus, enabled = tracked)
    }) {
        WorkspaceNotice(s(R.string.engine_builds), s(if (tracked) R.string.engine_builds_scope else R.string.engine_builds_offline))
        SectionHeader(s(R.string.engine_build_an_image))
        Rows {
            ListRow(R.drawable.ic_files_code, s(R.string.engine_build_from_file), s(R.string.engine_build_from_file_note),
                Tone.Info, onClick = newBuild.takeIf { tracked })
            ListRow(R.drawable.ic_box, s(R.string.recipe_title), s(R.string.engine_build_recipe_note), Tone.Good, dockerize)
            ListRow(R.drawable.ic_folder, s(R.string.engine_build_projects), s(R.string.engine_build_projects_note), Tone.Warn, projects)
        }
        Spacer(Modifier.height(14.dp))
        SectionHeader(s(R.string.engine_builds_recent), s(R.string.engine_all_jobs), allJobs)
        if (recent.isEmpty()) {
            Text(s(if (tracked) R.string.engine_builds_empty else R.string.engine_builds_offline_empty),
                color = Muted, style = Body)
        } else {
            SegmentedTabs(listOf(s(R.string.engine_all)) + outcomes.map { s(it.label) }, filter) { filter = it }
            Spacer(Modifier.height(8.dp))
            if (shown.isEmpty()) Text(s(R.string.engine_builds_no_match), color = Muted, style = Body)
            else Rows {
                for (receipt in shown) {
                    val outcome = receipt.buildOutcome ?: continue
                    val action = receipt.reviewedBuildTag?.takeIf { it.isNotBlank() }?.let(::readableOutput)
                        ?: s(R.string.engine_build)
                    val time = DateFormat.getDateTimeInstance().format(Date(receipt.finished))
                    val tone = when (outcome) {
                        DockerBuildOutcome.Succeeded -> Tone.Good
                        DockerBuildOutcome.Failed -> Tone.Danger
                        DockerBuildOutcome.Unknown -> Tone.Warn
                    }
                    ListRow(outcome.icon, action, time, tone, { open(receipt) }) {
                        StatusChip(s(outcome.label), tone, false)
                    }
                }
            }
        }
    }
}

private val DockerBuildOutcome.label: Int get() = when (this) {
    DockerBuildOutcome.Succeeded -> R.string.engine_build_succeeded
    DockerBuildOutcome.Failed -> R.string.engine_build_failed
    DockerBuildOutcome.Unknown -> R.string.engine_build_unknown
}

private val DockerBuildOutcome.icon: Int get() = when (this) {
    DockerBuildOutcome.Succeeded -> R.drawable.ic_check
    DockerBuildOutcome.Failed -> R.drawable.ic_x
    DockerBuildOutcome.Unknown -> R.drawable.ic_triangle_alert
}
