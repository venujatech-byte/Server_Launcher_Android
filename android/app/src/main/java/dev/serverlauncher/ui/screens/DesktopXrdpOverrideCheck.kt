package dev.serverlauncher.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as s
import dev.serverlauncher.R
import dev.serverlauncher.ui.nav.Actions
import uniffi.server_launcher_core.UnitView

private const val xrdpUnit = "xrdp.service"

internal enum class XrdpUnitOverrides(val label: Int) {
    Reported(R.string.manager_xrdp_override_reported),
    NoneReported(R.string.manager_xrdp_override_none_reported),
    Unknown(R.string.manager_xrdp_override_unknown),
}

/** Display-only metadata for one unit; this does not authorize service actions. */
internal fun xrdpUnitOverrides(output: String): XrdpUnitOverrides {
    val unknown = XrdpUnitOverrides.Unknown
    if (output.length > 4096 || !output.endsWith('\n')) return unknown
    val fields = HashMap<String, String>(3)
    for (line in output.dropLast(1).splitToSequence('\n')) {
        val separator = line.indexOf('=')
        if (separator <= 0 || line.any { it !in ' '..'~' }) return unknown
        val key = line.substring(0,separator)
        if (key != "FragmentPath" && key != "SourcePath" && key != "DropInPaths") return unknown
        val value = line.substring(separator + 1)
        if (value != value.trim() || value.isNotEmpty() && !value.startsWith('/') ||
            fields.put(key,value) != null) return unknown
    }
    val fragment = fields["FragmentPath"]?.takeIf { it.isNotEmpty() } ?: return unknown
    val source = fields["SourcePath"] ?: return unknown
    val dropIns = fields["DropInPaths"] ?: return unknown
    return if (source.isNotEmpty() || dropIns.isNotEmpty() ||
        (fragment != "/lib/systemd/system/$xrdpUnit" && fragment != "/usr/lib/systemd/system/$xrdpUnit"))
        XrdpUnitOverrides.Reported else XrdpUnitOverrides.NoneReported
}

@Composable
internal fun XrdpUnitOverrideCheck(a: Actions, currentScope: () -> Boolean) {
    ForegroundStatusCheck(a,xrdpUnit,s(R.string.manager_xrdp_override_check),
        failed = R.string.manager_xrdp_override_unknown,currentScope = currentScope) { owner ->
        xrdpUnitOverrides(owner.unitDetails(false,xrdpUnit,UnitView.FILES)).label
    }
}
