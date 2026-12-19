package dev.serverlauncher.ui.screens

/** A different read is a different preview, even when its displayed text did not change. */
internal class DisplayedUnitPreview(val text: String)

internal class UnitPreviewCopyReview(private val displayed: DisplayedUnitPreview) {
    private var spent = false

    /** Only the displayed, already-sanitized string can be written, once and in the same visit. */
    fun confirm(
        current: DisplayedUnitPreview?, inScope: Boolean, copy: (String) -> Boolean,
    ): Boolean? {
        if (spent || !inScope || current !== displayed || displayed.text.isEmpty()) return null
        spent = true
        return copy(displayed.text)
    }
}
