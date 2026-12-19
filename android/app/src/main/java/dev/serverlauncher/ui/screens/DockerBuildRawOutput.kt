package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.serverlauncher.R
import dev.serverlauncher.data.EngineJob
import dev.serverlauncher.ui.kit.Card
import dev.serverlauncher.ui.kit.ToggleRow
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Dim
import kotlinx.coroutines.flow.first

/** Only the captured raw output scrolls. Build polling, the parser and exports are separate. */
@Composable
internal fun ColumnScope.DockerBuildRawOutput(
    list: LazyListState, shown: EngineJob, chunks: List<String>, following: Boolean,
    ownsFollow: () -> Boolean, pause: () -> Unit, toggle: (Boolean) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val canFollow by rememberUpdatedState(ownsFollow)
    val currentShown by rememberUpdatedState(shown)
    val pauseOnGesture by rememberUpdatedState(pause)
    val gesture = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f && canFollow()) pauseOnGesture()
                return Offset.Zero // Let the list consume its own drag; never intercept it.
            }
        }
    }
    if (following && chunks.isNotEmpty()) LaunchedEffect(lifecycle, list, shown) {
        val end = chunks.size
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == end + 1 }
            // Use a real end spacer: the last text block can be taller than the viewport.
            // A drag can pause between updates and the actual lazy-list measurement.
            if (currentShown === shown && canFollow()) list.scrollToItem(end)
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().nestedScroll(gesture), state = list,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (chunks.isEmpty()) item {
            Text(s(R.string.engine_waiting_output), color = Dim, style = Body)
        } else {
            outputBlocks(chunks, keyPrefix = "build-raw")
            item(key = "build-raw-end") { Spacer(Modifier.height(1.dp)) }
        }
    }
    Spacer(Modifier.height(8.dp))
    Card {
        ToggleRow(R.drawable.ic_chevron_down, s(R.string.engine_build_follow_latest),
            s(if (following) R.string.engine_build_follow_hint else R.string.engine_build_follow_paused),
            following, toggle)
    }
}
