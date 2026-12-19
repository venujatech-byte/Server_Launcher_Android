package dev.serverlauncher.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.data.exportFrame
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.theme.*
import kotlinx.coroutines.*

/** Only the decoded remote framebuffer is eligible, never the phone screen, login or viewer UI. */
@Composable
internal fun ColumnScope.ViewerContent(
    run: ViewerRun, frame: ViewerFrame, label: String, account: String, sshPin: String,
    activeCanvas: () -> Boolean, expand: (() -> Unit)?,
) {
    val file = run.destination
    if (file == null) {
        val offer = rememberViewerImageOffer(run,frame)
        if (offer?.reviewing == true) ViewerImageOfferReview(offer,account,sshPin,run.port)
        else {
            if (offer != null) ViewerImageOfferControls(offer)
            ViewerDisplay(run,frame,label,account,activeCanvas = activeCanvas,expand = expand)
        }
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    var frozen by remember(run) { mutableStateOf<Bitmap?>(null) }
    var consumed by remember(run) { mutableStateOf(false) }
    var notice by remember(run) { mutableIntStateOf(0) }
    fun ready() = lifecycle.currentState == Lifecycle.State.RESUMED && scope.isActive && run.owns(frame)
    val image = frozen
    if (image == null) {
        if (notice != 0) Text(s(notice),style = Body,color = if (notice == R.string.png_done) Green else Orange)
        fun review() {
            if (frozen != null || consumed || !ready()) return
            // Same UI thread as paint(). One bounded, mutable snapshot for exact review and erasure.
            frozen = try { frame.image.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,true) }
                catch (_: OutOfMemoryError) { null }
            notice = if (frozen == null) R.string.png_unavailable else 0
        }
        ViewerDisplay(run,frame,label,account,if (consumed) null else ::review,activeCanvas)
        return
    }

    // Once submitted, only the writer may erase its source. Its finally block runs even on cancellation.
    DisposableEffect(image) { onDispose { if (!consumed) image.eraseColor(Color.BLACK) } }
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.vnc_path,account,run.port.toInt()),style = Mono,color = Ink)
        Image(remember(image) { image.asImageBitmap() },s(R.string.png_preview),
            Modifier.fillMaxWidth().heightIn(max = 280.dp))
        Text(s(R.string.png_target,file.displayName,file.uri.authority.orEmpty()),style = Mono,color = Ink)
        Text(s(R.string.png_warning),style = Body,color = Orange)
        if (consumed) Text(s(R.string.png_busy),style = Body,color = Muted)
        else BottomActions(s(R.string.png_save),{
            if (!consumed && frozen === image && ready()) {
                consumed = true
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        context.exportFrame(file,image,run::viewerAlive)
                        notice = R.string.png_done
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { notice = R.string.png_error }
                    finally {
                        image.eraseColor(Color.BLACK)
                        frozen = null
                    }
                }
            }
        },s(R.string.png_discard),{ if (!consumed) frozen = null })
    }
}
