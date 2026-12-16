package dev.serverlauncher.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as DeviceSettings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.ScreenshotReportActivity
import dev.serverlauncher.data.TermuxBinding
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION")
internal fun Context.appVersion(): String {
    val info = packageManager.getPackageInfo(packageName, 0)
    return "${info.versionName} (${info.versionCode})"
}

private fun Context.show(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: RuntimeException) {
        Toast.makeText(this, R.string.opt_no_app, Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun About(a: Actions) {
    val context = LocalContext.current
    var licences by remember { mutableStateOf(false) }
    if (licences) {
        BackHandler { licences = false }
        val notices by produceState("") {
            value = withContext(Dispatchers.IO) {
                listOf("Server-Launcher-LICENSE.txt", "Lucide-LICENSE.txt", "Inter-OFL.txt").joinToString("\n\n") {
                    context.assets.open(it).bufferedReader().use { reader -> reader.readText() }
                }
            }
        }
        return ScreenScaffold(s(R.string.opt_licenses), s(R.string.opt_licenses_hint), { licences = false }) {
            SelectionContainer { Text(notices, style = Body, color = Muted) }
        }
    }
    ScreenScaffold(s(R.string.opt_about), s(R.string.opt_device), a.back) {
        Card { ListRow(R.drawable.ic_server, s(R.string.app_name), s(R.string.opt_edition), large = true) }
        Spacer(Modifier.height(12.dp))
        KeyValueCard(s(R.string.opt_version) to remember(context) { context.appVersion() },
            s(R.string.opt_device) to s(R.string.opt_platform, Build.VERSION.RELEASE, Build.VERSION.SDK_INT))
        SectionHeader(s(R.string.opt_help))
        Rows {
            ListRow(R.drawable.ic_layout_grid, s(R.string.opt_help_start), s(R.string.choose), onClick = a.panel)
            ListRow(R.drawable.ic_shield, s(R.string.opt_permissions), s(R.string.opt_permissions_hint), Tone.Good, {
                context.show(Intent(DeviceSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            })
            ListRow(R.drawable.ic_file_text, s(R.string.opt_licenses), s(R.string.opt_licenses_hint), Tone.Violet, { licences = true })
            ListRow(R.drawable.ic_external_link, s(R.string.opt_notes), s(R.string.opt_notes_hint), onClick = {
                context.show(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/venujatech-byte/Server_Launcher_Android/releases")))
            })
            ListRow(R.drawable.ic_activity, s(R.string.opt_diagnostics), s(R.string.opt_diagnostics_detail), Tone.Warn, { a.go(Page.Diagnostics) })
        }
    }
}

/** The non-identifying part of Diagnostics is also safe to display in a capture-only window. */
@Composable
internal fun diagnosticVersionRows(): List<Pair<String,String>> {
    val context = LocalContext.current
    return listOf(
        s(R.string.opt_version) to remember(context) { context.appVersion() },
        s(R.string.opt_device) to s(R.string.opt_platform,Build.VERSION.RELEASE,Build.VERSION.SDK_INT)
    )
}

@Composable
fun Diagnostics(a: Actions) {
    val context = LocalContext.current
    val integration = a.integration
    val linked = s(when {
        integration?.serviceState == TermuxBinding.Disabled -> R.string.termux_disabled_short
        integration?.serviceState == TermuxBinding.Secondary -> R.string.termux_profile_short
        integration?.serviceState == TermuxBinding.Unsupported -> R.string.termux_unsupported_short
        integration?.installed != true -> R.string.opt_not_installed
        !integration.allowed -> R.string.opt_runtime_no
        !integration.linked -> R.string.opt_no_runtime
        else -> R.string.opt_runtime_yes
    })
    val ssh = s(if (a.verifiedSession != null) R.string.opt_connected else R.string.opt_disconnected)
    val rows = diagnosticVersionRows() + listOf(
        s(R.string.termux) to linked,
        s(R.string.opt_ssh) to ssh,
        s(R.string.opt_device_files) to s(R.string.opt_scoped)
    ) + if (a.preview) emptyList() else listOf(s(R.string.opt_keystore) to s(R.string.opt_keystore_ready))
    val export = rememberTextExport("text/plain", "server-launcher-diagnostics.txt")
    val content = rows.joinToString("\n") { (label, value) -> "$label: $value" }
    ScreenScaffold(s(R.string.opt_diagnostics), s(R.string.opt_device), a.back,
        actions = { BottomActions(s(R.string.opt_export), { export(content) }, enabled = !a.preview) }) {
        SectionHeader(s(R.string.opt_tools), s(R.string.opt_check_again)) { integration?.refresh() }
        KeyValueCard(*rows.toTypedArray())
        Spacer(Modifier.height(16.dp))
        if (!a.preview && !a.covered) {
            Rows {
                ListRow(R.drawable.ic_file_text,s(R.string.screenshot_report_open),
                    s(R.string.screenshot_report_open_detail),onClick = {
                        context.show(Intent(context,ScreenshotReportActivity::class.java))
                    })
            }
            Spacer(Modifier.height(16.dp))
        }
        InfoBanner(Tone.Info, s(R.string.opt_review), s(R.string.opt_private_report))
    }
}
