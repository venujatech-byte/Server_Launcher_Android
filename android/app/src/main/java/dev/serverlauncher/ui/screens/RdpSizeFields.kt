package dev.serverlauncher.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.data.RdpCustomSize
import dev.serverlauncher.data.RdpSize
import dev.serverlauncher.ui.kit.FieldRow
import dev.serverlauncher.ui.kit.Rows
import dev.serverlauncher.ui.kit.SectionHeader
import dev.serverlauncher.ui.kit.SegmentedTabs
import dev.serverlauncher.ui.theme.Body
import dev.serverlauncher.ui.theme.Muted
import dev.serverlauncher.ui.theme.Orange

internal class RdpSizeDraft(preset: RdpSize, fixed: RdpCustomSize? = null) {
    var preset by mutableStateOf(preset)
        private set
    var custom by mutableStateOf(fixed != null)
        private set
    var width by mutableStateOf(fixed?.width?.toString().orEmpty())
        private set
    var height by mutableStateOf(fixed?.height?.toString().orEmpty())
        private set

    val requested get() = if (custom) RdpCustomSize.parse(width,height) else null
    val valid get() = !custom || requested != null

    fun load(next: RdpSize, fixed: RdpCustomSize? = null) {
        preset = next
        custom = fixed != null
        width = fixed?.width?.toString().orEmpty()
        height = fixed?.height?.toString().orEmpty()
    }

    fun select(index: Int, allowCustom: Boolean) {
        val selected = RdpSize.entries.getOrNull(index)
        if (selected != null) load(selected)
        else if (allowCustom && index == RdpSize.entries.size && !custom) {
            width = preset.width.toString()
            height = preset.height.toString()
            custom = true
        }
    }

    fun changeWidth(value: String) { if (sizeInput(value)) width = value }
    fun changeHeight(value: String) { if (sizeInput(value)) height = value }
    private fun sizeInput(value: String) = value.length <= 4 && value.all { it in '0'..'9' }
}

@Composable
internal fun RdpSizeFields(draft: RdpSizeDraft, allowCustom: Boolean, editable: Boolean = true) {
    val labels = remember { RdpSize.entries.map { it.width.toString() + "×" + it.height } }
    val custom = allowCustom && draft.custom
    SectionHeader(s(R.string.rdp_size))
    SegmentedTabs(if (allowCustom) labels + s(R.string.rdp_custom_size) else labels,
        if (custom) labels.size else draft.preset.ordinal,
        if (editable) { choice -> draft.select(choice,allowCustom) } else null)
    if (custom) {
        Rows {
            FieldRow(s(R.string.rdp_custom_width),draft.width,onValue = if (editable) draft::changeWidth else null)
            FieldRow(s(R.string.rdp_custom_height),draft.height,last = true,
                onValue = if (editable) draft::changeHeight else null)
        }
        Text(s(R.string.rdp_custom_size_hint),style = Body,color = if (draft.valid) Muted else Orange)
    }
}
