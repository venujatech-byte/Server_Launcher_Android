package dev.serverlauncher.data

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.*

/** Never queue readers behind a provider that ignores cancellation. */
private val readingDocument = AtomicBoolean()
private val cancelingDocument = AtomicBoolean()

internal suspend fun Context.readRdpDocument(uri: Uri, session: Any): RdpDocument? {
    val document = RdpDocument(session, SystemClock.elapsedRealtime())
    var ready = false
    try {
        ready = withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine<Boolean> { answer ->
                if (cancelingDocument.get() || !readingDocument.compareAndSet(false, true)) {
                    answer.resume(false)
                    return@suspendCancellableCoroutine
                }
                val signal = CancellationSignal()
                val descriptor = AtomicReference<ParcelFileDescriptor?>()
                answer.invokeOnCancellation {
                    document.close()
                    if (cancelingDocument.compareAndSet(false, true)) Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                        try {
                            try { descriptor.getAndSet(null)?.close() } finally { signal.cancel() }
                        } catch (_: Exception) { /* Broken provider. */ }
                        finally { cancelingDocument.set(false) }
                    }
                }
                Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                    var ok = false
                    try {
                        check(answer.isActive && uri.scheme == "content" && !DocumentsContract.isTreeUri(uri))
                        check(DocumentsContract.isDocumentUri(this@readRdpDocument, uri))
                        check(answer.isActive)
                        val file = checkNotNull(contentResolver.openFileDescriptor(uri, "r", signal))
                        descriptor.set(file)
                        ParcelFileDescriptor.AutoCloseInputStream(file).use {
                            check(answer.isActive)
                            document.read(it)
                        }
                        ok = true
                    } catch (_: Exception) {
                        // No provider exception, document name or URI goes to the UI or logs.
                    } finally {
                        descriptor.set(null)
                        readingDocument.set(false)
                        answer.resume(ok)
                    }
                }
            }
        } == true
        return if (ready) document else null
    } finally { if (!ready) document.close() }
}
