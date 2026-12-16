package dev.serverlauncher

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import dev.serverlauncher.ui.kit.rememberTextExport
import dev.serverlauncher.ui.kit.rememberTextImport
import dev.serverlauncher.ui.kit.rememberScopedTextExport
import dev.serverlauncher.ui.kit.TextExportType
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
@OptIn(ExperimentalTestApi::class)
class DocumentsRoboTest {
    @get:Rule val ui = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private class Picker(private val context: Context? = null) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        var launches = 0
        var code = -1
        var missing = true
        var intent: Intent? = null
        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
        ) {
            launches++
            code = requestCode
            if (missing) throw ActivityNotFoundException()
            intent = context?.let { contract.createIntent(it,input) }
        }
    }

    @Test fun pickerFailureRecoversAndDuplicateTapsKeepTheFirstSnapshot() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            val host = controller.get()
            val uri = Uri.parse("content://test.local/fixture")
            val resolver = shadowOf(host.contentResolver)
            val bytes = ByteArrayOutputStream()
            resolver.registerOutputStreamSupplier(uri) { bytes }
            resolver.registerInputStreamSupplier(uri) { "sample".byteInputStream() }
            val picker = Picker()
            lateinit var save: (String) -> Unit
            lateinit var read: () -> Unit
            var result: String? = null
            host.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    save = rememberTextExport("text/plain", "sample.txt")
                    read = rememberTextImport(128, arrayOf("text/plain")) { result = it }
                }
            }
            ui.runOnIdle {
                save("unavailable")
                read()
                picker.missing = false
                save("first")
                save("second")
                check(picker.launches == 3)
                check(picker.dispatchResult(picker.code, uri))
                read()
                check(picker.dispatchResult(picker.code, Activity.RESULT_CANCELED, null))
                read()
                read()
                check(picker.launches == 5)
                check(picker.dispatchResult(picker.code, uri))
            }
            ui.waitUntil(5000) { bytes.size() == 5 && result == "sample" }
            check(bytes.toString("UTF-8") == "first")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun scopedExportUsesTheChosenMimeAndRejectsAStaleResult() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        try {
            val host = controller.get()
            val stale = Uri.parse("content://test.local/stale")
            val current = Uri.parse("content://test.local/current")
            val discarded = ByteArrayOutputStream()
            val written = ByteArrayOutputStream()
            val resolver = shadowOf(host.contentResolver)
            resolver.registerOutputStreamSupplier(stale) { discarded }
            resolver.registerOutputStreamSupplier(current) { written }
            val picker = Picker(host).also { it.missing = false }
            lateinit var save: (TextExportType,String,() -> Boolean) -> Unit
            var revision = 0
            host.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    save = rememberScopedTextExport()
                }
            }
            ui.runOnIdle {
                val first = revision
                save(TextExportType("text/csv","events.csv"),"stale") { revision == first }
                val csv = checkNotNull(picker.intent)
                check(csv.action == Intent.ACTION_CREATE_DOCUMENT && csv.type == "text/csv")
                check(csv.getStringExtra(Intent.EXTRA_TITLE) == "events.csv")
                check(csv.extras?.keySet() == setOf(Intent.EXTRA_TITLE))
                revision++
                check(picker.dispatchResult(picker.code,Activity.RESULT_OK,Intent().setData(stale)))
                val second = revision
                save(TextExportType("application/json","events.json"),"[{}]") { revision == second }
                check(picker.intent?.type == "application/json")
                check(picker.intent?.getStringExtra(Intent.EXTRA_TITLE) == "events.json")
                save(TextExportType("text/plain","other.txt"),"other") { true }
                check(picker.launches == 2)
                check(picker.dispatchResult(picker.code,Activity.RESULT_OK,Intent().setData(current)))
            }
            ui.waitUntil(5000) { written.size() == 4 }
            check(written.toString("UTF-8") == "[{}]")
            check(discarded.size() == 0)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
