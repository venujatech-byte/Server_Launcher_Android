package dev.serverlauncher.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.serverlauncher.R
import dev.serverlauncher.ui.kit.BottomActions
import dev.serverlauncher.ui.theme.*

@Composable
internal fun rememberViewerImages(run: ViewerRun, frame: ViewerFrame): ViewerImagePreview? {
    if (!run.imagePreviewApproved) return null
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var images by remember(run,frame,view,lifecycle) { mutableStateOf<ViewerImagePreview?>(null) }
    DisposableEffect(run,frame,view,lifecycle) {
        val owned = run.images(frame) { view.hasWindowFocus() && lifecycle.currentState == Lifecycle.State.RESUMED }
        images = owned
        onDispose { run.detachImages(owned) }
    }
    return images
}

@Composable
internal fun ViewerImageReview(images: ViewerImagePreview, account: String, port: UShort) {
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s(R.string.vnc_path,account,port.toInt()),style = Mono,color = Ink)
        Text(s(R.string.rdp_image_scope),style = Body,color = Muted)
        val bitmap = images.bitmap
        if (bitmap == null) {
            Text(s(R.string.rdp_image_review),style = Body,color = Ink)
            BottomActions(s(R.string.rdp_image_request),images::request,s(R.string.back),images::discard)
        } else {
            Text(s(R.string.rdp_image_preview_size,bitmap.width,bitmap.height),style = Section,color = Ink)
            Image(remember(bitmap) { bitmap.asImageBitmap() },s(R.string.rdp_image_preview),
                Modifier.fillMaxWidth().heightIn(max = 340.dp))
            Text(s(R.string.rdp_image_privacy),style = Body,color = Muted)
            TextButton(images::discard) { Text(s(R.string.rdp_image_close)) }
        }
    }
}

/** Numeric wire-response progress belongs to the preview, not the Android clipboard. */
@Composable
internal fun ViewerImageReceiving(images: ViewerImagePreview) {
    val count = images.progress
    val label = if (count == null) s(images.message)
        else s(R.string.rdp_image_response_bytes,count.received,count.total)
    Text(label,style = Body,color = Ink) // No live region for changing counts.
    val bar = Modifier.fillMaxWidth()
    if (count == null) LinearProgressIndicator(bar,color = Blue)
    else LinearProgressIndicator(progress = { count.received.toFloat() / count.total },modifier = bar,color = Blue)
}
