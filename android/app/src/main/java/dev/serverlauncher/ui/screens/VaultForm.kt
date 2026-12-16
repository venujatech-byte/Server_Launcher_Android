package dev.serverlauncher.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.LocalAccess
import dev.serverlauncher.data.renderRecoveryRows
import dev.serverlauncher.ui.kit.*
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

/** Never use rememberSaveable for an authentication field or a recovery grant. */
internal class VaultForm(private val scope: CoroutineScope) {
    val current = TextFieldState()
    val password = TextFieldState()
    val repeated = TextFieldState()
    var busy by mutableStateOf(false)
        private set
    var notice by mutableIntStateOf(0)

    fun clear() {
        current.forgetSecret()
        password.forgetSecret()
        repeated.forgetSecret()
    }

    fun validNewPassword(confirm: Boolean = true): Boolean {
        notice = when {
            password.text.length < 12 -> R.string.archive_short
            confirm && !password.text.contentEquals(repeated.text) -> R.string.archive_mismatch
            else -> 0
        }
        return notice == 0
    }

    fun run(failure: Int, operation: suspend () -> Unit) {
        if (busy || !scope.isActive) return
        busy = true
        notice = 0
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: IllegalArgumentException) {
                notice = R.string.archive_short
            } catch (_: Exception) {
                notice = failure
            } finally {
                clear()
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberVaultForm(): VaultForm {
    val scope = rememberCoroutineScope()
    return remember(scope) { VaultForm(scope) }
}

@Composable
internal fun ProtectVaultScreen(clear: () -> Unit) {
    SecureWindow()
    val owner = LocalLifecycleOwner.current
    val access = LocalAccess.current
    val clearLatest by rememberUpdatedState(clear)
    DisposableEffect(owner, access) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && access?.challenge?.current != true) clearLatest()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            clearLatest()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun TextFieldState.forgetSecret() {
    clearText()
    undoState.clearHistory()
}

@Composable
internal fun VaultPasswordField(label: String, state: TextFieldState, enabled: Boolean, maxLength: Int = 512) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text(label, color = Dim, style = Small)
        BasicSecureTextField(
            state, Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(top = 10.dp)
                .semantics { contentDescription = label },
            enabled = enabled,
            inputTransformation = InputTransformation.maxLength(maxLength),
            textObfuscationMode = TextObfuscationMode.Hidden,
            textStyle = type(16).copy(color = Ink),
            cursorBrush = SolidColor(Accent)
        )
    }
}

@Composable
internal fun PassphrasePair(form: VaultForm) {
    VaultPasswordField(s(R.string.vault_new), form.password, !form.busy)
    VaultPasswordField(s(R.string.vault_repeat), form.repeated, !form.busy)
}

@Composable
internal fun VaultBusy(label: Int = R.string.vault_busy) {
    Text(s(label), Modifier.padding(10.dp), style = Body, color = Muted)
    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
}

@Composable
internal fun VaultNotice(notice: Int) {
    if (notice == 0) return
    val good = notice == R.string.vault_reset_done
    InfoBanner(if (good) Tone.Good else Tone.Warn,
        s(if (good) R.string.vault_changed else R.string.vault_notice), s(notice))
    Spacer(Modifier.height(12.dp))
}

/** Paint the offline key without selectable text, clipboard actions, semantic
 * values, a saved String or a state-restoration entry. */
@Composable
internal fun RecoveryGlyphs(code: ByteArray) {
    val foreground = Ink.toArgb()
    Canvas(Modifier.fillMaxWidth().height(96.dp).padding(horizontal = 14.dp)) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = foreground
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
            textSize = 21.sp.toPx()
        }
        paint.textSize *= minOf(1f, size.width / paint.measureText("0000 0000 0000 0000"))
        // The previous drawing node may run once after the user hid the key.
        if (code.any { it == 0.toByte() }) return@Canvas
        renderRecoveryRows(code) { line, row ->
            drawContext.canvas.nativeCanvas.drawText(row, 0, row.size, center.x,
                size.height * (.37f + line * .36f), paint)
        }
    }
}
