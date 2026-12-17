package dev.serverlauncher.ui.screens

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.serverlauncher.data.imageSample
import dev.serverlauncher.ui.kit.protectedDialogPolicy
import dev.serverlauncher.ui.theme.*
import java.nio.ByteBuffer

/** Decode one bounded in-memory item, never a whole gallery, animation or original-size stream. */
internal fun photoPreview(bytes: ByteArray, length: Int = bytes.size): Pair<ImageBitmap, String> {
    var dimensions = ""
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes, 0, length))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = info.size
            decoder.setTargetSampleSize(imageSample(size.width, size.height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            dimensions = size.width.toString() + " × " + size.height
        }
    } else {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, length, opts)
        opts.inSampleSize = imageSample(opts.outWidth, opts.outHeight)
        dimensions = opts.outWidth.toString() + " × " + opts.outHeight
        opts.inJustDecodeBounds = false
        requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, length, opts))
    }
    return bitmap.asImageBitmap() to dimensions
}

@Composable
internal fun SelectedPhoto(image: ImageBitmap, name: String) {
    var enlarged by remember(image) { mutableStateOf(false) }
    Image(image, name, Modifier.fillMaxWidth().heightIn(max = 260.dp)
        .clickable(onClickLabel = "Enlarge photo") { enlarged = true }, contentScale = ContentScale.Fit)
    if (enlarged) Dialog({ enlarged = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = protectedDialogPolicy)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var x by remember { mutableFloatStateOf(0f) }
        var y by remember { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Image(image, name, Modifier.fillMaxSize().pointerInput(image) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 4f)
                    val dx = size.width * (scale - 1f) / 2f
                    val dy = size.height * (scale - 1f) / 2f
                    x = (x + pan.x).coerceIn(-dx, dx)
                    y = (y + pan.y).coerceIn(-dy, dy)
                }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = x; translationY = y },
                contentScale = ContentScale.Fit)
            Row(Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = .72f))) {
                TextButton({ scale = 1f; x = 0f; y = 0f }) { Text("Reset zoom", color = Color.White) }
                TextButton({ enlarged = false }) { Text("Close", color = Color.White) }
            }
        }
    }
}

@Composable
internal fun PhotoPager(index: Int, total: Int, busy: Boolean, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton({ select(index - 1) }, enabled = !busy && index > 0) { Text("Previous") }
        Text((index + 1).toString() + " / " + total, style = Mono, color = Muted)
        TextButton({ select(index + 1) }, enabled = !busy && index + 1 < total) { Text("Next") }
    }
}
