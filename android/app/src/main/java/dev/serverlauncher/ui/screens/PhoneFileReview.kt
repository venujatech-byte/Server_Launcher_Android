package dev.serverlauncher.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.serverlauncher.R
import dev.serverlauncher.data.PhoneItem
import dev.serverlauncher.ui.kit.protectedDialogPolicy
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.Locale

private val exactMime = Regex("[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,63}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,63}")

private fun Context.readableGrant(uri: Uri): Boolean =
    checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
        PackageManager.PERMISSION_GRANTED

internal fun phoneDocumentChooser(uri: Uri, mime: String?): Intent? {
    if (!validGrantUri(uri) || !DocumentsContract.isTreeUri(uri)) return null
    val type = mime?.takeIf(exactMime::matches)?.lowercase(Locale.ROOT) ?: return null
    if (type == DocumentsContract.Document.MIME_TYPE_DIR || type == "application/octet-stream" ||
        type == "application/vnd.android.package-archive") return null
    return Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri,type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),null)
}

@Composable
internal fun PhoneFileReview(
    item: PhoneItem, uri: Uri, current: () -> Boolean, reviewUpload: (() -> Unit)?,
    dismiss: () -> Unit, fail: (Int) -> Unit,
) {
    val context = LocalContext.current
    val allowed by rememberUpdatedState(current)
    var chooser by remember(uri) { mutableStateOf<Intent?>(null) }
    var issue by remember(uri) { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
    LaunchedEffect(uri) {
        if (!allowed()) return@LaunchedEffect
        try {
            if (!context.readableGrant(uri)) {
                issue = R.string.file_phone_grant_lost
                return@LaunchedEffect
            }
            val mime = runInterruptible(Dispatchers.IO) { context.contentResolver.getType(uri) }
            if (!allowed()) return@LaunchedEffect
            // Android can report a provider denial as an unknown type.
            if (!context.readableGrant(uri)) issue = R.string.file_phone_grant_lost
            else {
                chooser = phoneDocumentChooser(uri,mime)
                if (chooser == null) issue = R.string.file_phone_view_type
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SecurityException) { if (allowed()) issue = R.string.file_phone_grant_lost }
        catch (_: Exception) { if (allowed()) issue = R.string.file_phone_view_type }
    }
    AlertDialog(onDismissRequest = dismiss, containerColor = SurfaceColor,
        properties = DialogProperties(securePolicy = protectedDialogPolicy),
        title = { Text(s(R.string.file_phone_review_open),color = Ink) },
        text = {
            val view = LocalView.current
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.label,color = Ink,style = Body)
                Text(fileSize(item.size),color = Muted,style = Small)
                Text(s(R.string.file_phone_open_notice),color = Muted,style = Body)
                if (issue != 0) Text(s(issue),color = Red,style = Body)
                reviewUpload?.let { upload ->
                    TextButton({ if (view.hasWindowFocus() && allowed()) upload() }) {
                        Text(s(R.string.file_phone_review_upload))
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text(s(R.string.cancel_run)) } },
        confirmButton = {
            val view = LocalView.current
            TextButton({
                val intent = chooser
                if (intent != null && view.hasWindowFocus() && allowed()) {
                    try {
                        if (!context.readableGrant(uri)) issue = R.string.file_phone_grant_lost
                        else { context.startActivity(intent); dismiss() }
                    } catch (_: ActivityNotFoundException) { dismiss(); fail(R.string.file_phone_view_unavailable) }
                    catch (_: SecurityException) { dismiss(); fail(R.string.file_phone_grant_lost) }
                }
            },enabled = chooser != null && issue == 0) { Text(s(R.string.file_phone_open_app)) }
        })
}
