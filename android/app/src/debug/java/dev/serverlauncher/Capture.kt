package dev.serverlauncher

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.serverlauncher.ui.nav.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun Capture() {
    val pages = listOf(Page.Home, Page.Home, Page.Quick, Page.More, Page.Phone, Page.Termux, Page.Setup,
        Page.Proot, Page.Review, Page.Overview, Page.General, Page.Ssh, Page.Trust, Page.Power, Page.Listeners)
    var index by remember { mutableIntStateOf(0) }
    if (index == pages.size) return Fixtures()
    val dir = LocalContext.current.cacheDir
    key(index) {
        val layer = rememberGraphicsLayer()
        CompositionLocalProvider(LocalDensity provides Density(3f,1f)) {
            Box(Modifier.requiredSize(412.dp,892.dp).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }) { Fixtures(pages[index],index == 1) }
        }
        LaunchedEffect(index) {
            delay(900)
            withFrameNanos { }
            val bitmap = layer.toImageBitmap().asAndroidBitmap()
            check(bitmap.width == 1236 && bitmap.height == 2676)
            withContext(Dispatchers.IO) {
                dir.resolve("screen-$index.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            index++
            android.util.Log.i("LauncherCapture", "Rendered $index")
        }
    }
}
