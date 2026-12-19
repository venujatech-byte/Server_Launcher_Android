package dev.serverlauncher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ExecutionOutput
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import uniffi.server_launcher_core.DockerRecipe
import uniffi.server_launcher_core.dockerRecipe

@Composable
internal fun Dockerize(a: Actions, name: String, project: ProjectRecipeDraft? = null, back: () -> Unit) {
    var image by remember { mutableStateOf("web:local") }
    var port by remember { mutableStateOf(project?.port?.toString() ?: "8080") }
    var development by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    var recipe by remember { mutableStateOf<DockerRecipe?>(null) }
    var review by remember { mutableStateOf<WorkRequest?>(null) }
    var result by remember { mutableStateOf<ExecutionOutput?>(null) }
    result?.let { return ExecutionResult(name, it, back) }
    review?.let { task ->
        return WorkReview(a, name, task) { result = it; review = null }
    }
    val close = { if (recipe != null) recipe = null else back() }
    BackHandler { close() }
    val files = recipe
    if (files == null) {
        ScreenScaffold(s(R.string.recipe_title), name, close, actions = {
            BottomActions(s(R.string.recipe_preview), {
                if (project?.foreground?.invoke() != false) {
                    recipe = port.toUShortOrNull()?.let { dockerRecipe(image, it, development) }
                    invalid = recipe == null
                }
            })
        }) {
            if (invalid) WorkspaceNotice(s(R.string.project_check_input), s(R.string.recipe_invalid), true)
            SegmentedTabs(listOf(s(R.string.recipe_production), s(R.string.recipe_development)),
                if (development) 1 else 0) { development = it == 1 }
            Spacer(Modifier.height(14.dp))
            Card {
                FieldRow(s(R.string.engine_tag_name), image, onValue = { if (it.length <= 384) image = it })
                FieldRow(s(R.string.recipe_port), port, last = true,
                    onValue = { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) port = it })
            }
            Spacer(Modifier.height(14.dp))
            InfoBanner(Tone.Info, s(R.string.recipe_stack),
                s(if (development) R.string.recipe_dev_detail else R.string.recipe_prod_detail))
            Text(s(R.string.recipe_scope), Modifier.padding(vertical = 14.dp), style = Body, color = Dim)
        }
        return
    }
    var tab by remember { mutableIntStateOf(0) }
    val labels = listOf("Dockerfile", ".dockerignore", "compose.yaml")
    val content = when (tab) { 0 -> files.dockerfile; 1 -> files.ignore; else -> files.compose }
    val filename = labels[tab]
    val export = if (project == null) rememberTextExport("text/plain",filename) else null
    val online = project == null && !a.preview && a.verifiedSession != null
    ScreenScaffold(s(R.string.recipe_preview), name, close, actions = {
        if (project != null) BottomActions(s(R.string.recipe_save),{
            project.save(TextExportType("text/plain",filename),content)
        }) else BottomActions(s(R.string.recipe_write), {
            val destination = folder
            review = remoteRequest(a, ActivityKind.Docker, R.string.recipe_publish) { session ->
                session.prepareDockerRecipe(destination, image, port.toUShort(), development)
            }
        }, s(R.string.recipe_save), { export?.invoke(content) }, enabled = online && folder.isNotBlank(),
            secondaryEnabled = !a.preview)
    }) {
        if (project != null) {
            Text(s(R.string.recipe_project_local),Modifier.padding(vertical = 12.dp),style = Body,color = Muted)
        } else {
            if (online) Card {
                FieldRow(s(R.string.engine_directory), folder, last = true, onValue = { if (it.length <= 512) folder = it })
            } else Text(s(R.string.recipe_offline),color = Muted,style = Body)
            Text(s(R.string.recipe_publish),Modifier.padding(vertical = 12.dp),style = Small,color = Orange)
        }
        SegmentedTabs(labels, tab) { tab = it }
        SelectionContainer {
            Text(content, Modifier.fillMaxWidth().padding(vertical = 14.dp), style = Mono, color = Ink)
        }
    }
}
