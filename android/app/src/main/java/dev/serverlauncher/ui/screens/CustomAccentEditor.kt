package dev.serverlauncher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
internal fun CustomAccentEditor(original: Int?, use: (Int?) -> Unit) {
    var draft by remember(original) { mutableStateOf(original?.accentHex().orEmpty()) }
    val color = parseAccent(draft)
    val preview = color?.let { rememberAccentRoles(it) }
    SectionHeader(s(R.string.opt_custom_accent))
    Card {
        FieldRow(s(R.string.opt_accent_hex),draft,last = true,onValue = { draft = it.take(8) })
        Column(Modifier.padding(start = 14.dp,end = 14.dp,bottom = 14.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(s(R.string.opt_accent_hint),style = Small,color = if (draft.isNotEmpty() && preview == null) Orange else Muted)
            if (preview != null) {
                Text(s(R.string.opt_accent_preview,preview.action.accentHex()),Modifier.clip(CircleShape)
                    .background(preview.action.rgb()).padding(horizontal = 12.dp,vertical = 6.dp),
                    style = Mono,color = preview.onAction.rgb())
                Text(s(R.string.opt_accent_link),style = Body,color = preview.link.rgb())
            }
            BottomActions(s(R.string.opt_accent_use),{ if (preview != null) use(preview.action) },
                if (original != null) s(R.string.opt_accent_restore) else null,{ use(null) },
                enabled = preview != null && color != original)
        }
    }
}
