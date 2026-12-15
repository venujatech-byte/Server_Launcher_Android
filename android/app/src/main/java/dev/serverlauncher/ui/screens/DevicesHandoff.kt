package dev.serverlauncher.ui.screens

import android.net.Uri

internal const val GALLERY_LIMIT = 9
internal enum class DevicePick { DOCUMENT, PHOTO, COPY }

internal class DeviceHandoff : PickerHandoff<String,DevicePick,Uri?>() {
    fun begin(workspace: String, kind: DevicePick, source: Uri?): String {
        require((kind == DevicePick.COPY) == (source != null))
        require(source == null || validGrantUri(source))
        return issue(workspace,kind,source,if (kind == DevicePick.PHOTO) GALLERY_LIMIT else 1)
    }
}
