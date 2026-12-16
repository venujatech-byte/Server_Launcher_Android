package dev.serverlauncher.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.data.ActivityKind
import dev.serverlauncher.data.ActivityPeriod
import dev.serverlauncher.data.ActivityQuery

@Composable
internal fun ActivityFilters(query: ActivityQuery, names: Map<ActivityKind,String>, change: (ActivityQuery) -> Unit) {
    val all = s(R.string.activity_all_sources)
    val periods = mapOf(
        ActivityPeriod.AnyTime to s(R.string.activity_any_time),
        ActivityPeriod.Hour to s(R.string.activity_last_hour),
        ActivityPeriod.Day to s(R.string.activity_last_day),
        ActivityPeriod.Week to s(R.string.activity_last_week)
    )
    fun sourceName(kind: ActivityKind?) = kind?.let(names::getValue) ?: all
    Row(Modifier.fillMaxWidth()) {
        ActivityFilterMenu(Modifier.weight(1f), s(R.string.activity_source_menu,sourceName(query.source)),
            listOf<ActivityKind?>(null) + ActivityKind.entries, ::sourceName) { change(query.copy(source = it)) }
        ActivityFilterMenu(Modifier.weight(1f),s(R.string.activity_time_menu,periods.getValue(query.period)),
            ActivityPeriod.entries,periods::getValue) { change(query.copy(period = it)) }
    }
}

@Composable
private fun <T> ActivityFilterMenu(modifier: Modifier, label: String, choices: List<T>, name: (T) -> String,
                                   choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton({ open = true }) { Text(label) }
        DropdownMenu(expanded = open,onDismissRequest = { open = false }) {
            choices.forEach { item ->
                DropdownMenuItem(text = { Text(name(item)) },onClick = { open = false; choose(item) })
            }
        }
    }
}
