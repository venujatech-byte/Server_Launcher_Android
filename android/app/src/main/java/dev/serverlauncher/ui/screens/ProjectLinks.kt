package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.ProjectLink
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*

@Composable
internal fun LocalPreview(port: Int) {
    Rows { BrowserRow(s(R.string.project_local_browser), "http://127.0.0.1:$port/", true) }
    Spacer(Modifier.height(12.dp))
}

@Composable
internal fun SavedProjectLinks(links: List<ProjectLink>, edit: (() -> Unit)? = null) {
    if (links.isNotEmpty() || edit != null) {
        SectionHeader(s(R.string.project_links), edit?.let { s(R.string.project_links_edit) }, edit)
        if (links.isEmpty()) Text(s(R.string.project_links_empty), style = Body, color = Muted)
        else Rows { links.forEach { link -> BrowserRow(link.label, link.url, false) } }
    }
}

// Only a verified saved HTTPS link or the selected local project's exact loopback port.
// Confirmation shows the full, unshortened destination; no connection is probed in advance.
@Composable
private fun BrowserRow(title: String, url: String, local: Boolean) {
    val context = LocalContext.current
    var review by remember(url) { mutableStateOf(false) }
    ListRow(R.drawable.ic_external_link, title, url, Tone.Good, { review = true })
    if (review) AlertDialog(onDismissRequest = { review = false }, containerColor = SurfaceColor,
        title = { Text(s(R.string.project_open_link)) }, text = {
            Text(s(if (local) R.string.project_local_notice else R.string.project_browser_notice, url),
                Modifier.verticalScroll(rememberScrollState()))
        },
        dismissButton = { TextButton({ review = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({
            if (!review) return@TextButton
            review = false
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            try {
                context.startActivity(Intent.createChooser(intent, null))
            } catch (e: RuntimeException) {
                if (e !is ActivityNotFoundException && e !is SecurityException) throw e
                Toast.makeText(context, R.string.project_no_browser, Toast.LENGTH_LONG).show()
            }
        }) { Text(s(R.string.open)) } })
}
