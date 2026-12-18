package dev.serverlauncher.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.serverlauncher.R
import dev.serverlauncher.data.*
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.nav.Actions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.server_launcher_core.readNotebook
import uniffi.server_launcher_core.saveNotebook

@Composable
internal fun readSnippets(a: Actions, page: String, refresh: Int) = key(a.workspace, page, refresh, a.preview) {
    produceState<Result<SnippetBook>?>(null) {
        if (a.preview) return@produceState
        value = try {
            Result.success(withContext(Dispatchers.IO) {
                SnippetBook.decode(readNotebook(a.workspace, page), page == "scripts")
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { Result.failure(e) }
    }.value
}

@Composable
internal fun SnippetRow(item: Snippet, script: Boolean, available: Boolean, edit: () -> Unit, review: () -> Unit) {
    Card(radius = 16) {
        val detail = if (script) s(R.string.console_lines,
            if (item.interpreter == Interpreter.Python) "Python 3" else "sh",
            item.source.lineSequence().count()) else item.source
        ListRow(if (script) R.drawable.ic_scroll_text else R.drawable.ic_terminal,
            item.name, detail, if (item.favorite) Tone.Good else Tone.Info, edit) {
            IconButton(review, enabled = available) {
                Glyph(R.drawable.ic_play, if (available) Blue else Dim, 18, s(R.string.review_command))
            }
        }
    }
}

@Composable
internal fun SourceField(value: String, script: Boolean, copy: ((String) -> Unit)? = null,
                         copyEnabled: Boolean = true, set: (String) -> Unit) {
    val title = s(if (script) R.string.console_source else R.string.command)
    Column(Modifier.fillMaxWidth().background(Inset,RoundedCornerShape(18.dp))
        .padding(start = 16.dp,end = 16.dp,top = if (copy == null) 16.dp else 4.dp,bottom = 16.dp)) {
        if (copy == null) {
            Text(title,style = Small,color = Muted)
            Spacer(Modifier.height(10.dp))
        } else Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),style = Small,color = Muted)
            val latest by rememberUpdatedState(value)
            val enabled = copyEnabled && value.isNotEmpty()
            IconButton({ if (latest.isNotEmpty()) copy(latest) },Modifier.size(48.dp),enabled = enabled) {
                Glyph(R.drawable.ic_copy,if (enabled) Muted else Dim,17,s(R.string.console_copy_command))
            }
        }
        BasicTextField(value, set, Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { contentDescription = title }, textStyle = Mono.copy(color = Ink),
            cursorBrush = SolidColor(Accent), minLines = if (script) 8 else 1,
            maxLines = if (script) 24 else 1, singleLine = !script,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Text(s(if (script) R.string.console_script_hint else R.string.console_command_hint),
                        style = Mono, color = Dim)
                    field()
                }
            })
    }
}

@Composable
internal fun SnippetEditor(
    a: Actions, target: String, book: SnippetBook, key: String, script: Boolean, item: Snippet,
    error: Int, canRun: Boolean, update: (Snippet) -> Unit, close: (Boolean) -> Unit, review: (Snippet) -> Unit,
    fixedFolder: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val latest by rememberUpdatedState(a)
    val exists = book.entries.any { it.id == item.id }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf(false) }
    fun change(value: Snippet) {
        if (!busy) { issue = 0; update(value) }
    }
    fun save(remove: Boolean) {
        if (busy || a.preview) return
        val snapshot = item.copy(name = item.name.trim(), group = item.group.trim())
        if (!remove && !snapshot.valid(script, saving = true)) {
            issue = R.string.console_invalid
            return
        }
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val replacement = book.replacement(snapshot, script, remove)
                    saveNotebook(a.workspace, key, book.original, replacement)
                }
                close(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                issue = R.string.console_save_error
            } finally {
                busy = false
            }
        }
    }
    val back = { if (!busy) close(false) }
    BackHandler { back() }
    ScreenScaffold(s(if (script) R.string.console_edit_script else R.string.console_edit_command), target, back,
        actions = { BottomActions(s(R.string.console_save), { save(false) }, s(R.string.review_command),
            { if (item.valid(script, saving = false)) review(item) else issue = R.string.console_invalid },
            enabled = !busy, secondaryEnabled = !busy && canRun && item.source.isNotBlank()) }) {
        val problem = if (issue != 0) issue else error
        if (problem != 0) WorkspaceNotice(s(R.string.project_check_input), s(problem), true)
        Rows {
            FieldRow(s(R.string.display_name), item.name, onValue = { change(item.copy(name = it)) })
            FieldRow(s(R.string.console_group), item.group, onValue = { change(item.copy(group = it)) })
            FieldRow(s(R.string.console_folder), item.directory, last = true,
                onValue = if (fixedFolder) null else ({ change(item.copy(directory = it)) }))
        }
        Spacer(Modifier.height(14.dp))
        if (script) {
            SegmentedTabs(listOf(s(R.string.console_shell), "Python 3"), item.interpreter.ordinal) {
                change(item.copy(interpreter = Interpreter.entries[it]))
            }
            Spacer(Modifier.height(14.dp))
        }
        val copy: ((String) -> Unit)? = if (script) null else { draft ->
            if (!busy && !latest.covered && scope.isActive) {
                val copied = context.copySensitive(context.getString(R.string.console_copy_command),draft)
                Toast.makeText(context,if (copied) R.string.console_command_copied
                    else R.string.console_command_copy_failed,Toast.LENGTH_SHORT).show()
            }
        }
        SourceField(item.source,script,copy,copyEnabled = !busy && !a.covered) { change(item.copy(source = it)) }
        Spacer(Modifier.height(14.dp))
        Rows {
            ToggleRow(R.drawable.ic_arrow_up_right, s(R.string.console_favorite), s(R.string.console_favorite_hint), item.favorite) {
                change(item.copy(favorite = it))
            }
            if (exists) ListRow(R.drawable.ic_x, s(R.string.console_delete), item.name, Tone.Danger, { deleting = true })
        }
        Spacer(Modifier.height(14.dp))
        Text(s(R.string.console_private_hint), style = Body, color = Muted)
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, containerColor = SurfaceColor,
        title = { Text(s(R.string.console_delete)) }, text = { Text(s(R.string.console_delete_hint)) },
        dismissButton = { TextButton({ deleting = false }) { Text(s(R.string.cancel_run)) } },
        confirmButton = { TextButton({ deleting = false; save(true) }) { Text(s(R.string.console_delete), color = Red) } })
}
