package dev.serverlauncher.ui.screens

import org.junit.Assert.*
import org.junit.Test

class UnitPreviewCopyReviewTest {
    @Test fun reviewPublishesExactlyTheDisplayedTextAtMostOnce() {
        val shown = DisplayedUnitPreview("[Service]\n# visible escape \\u001b\n")
        val writes = mutableListOf<String>()
        val review = UnitPreviewCopyReview(shown)
        assertTrue(writes.isEmpty())
        val write: (String) -> Boolean = { writes.add(it) }
        assertEquals(true,review.confirm(shown,true,write))
        assertNull(review.confirm(shown,true,write))
        assertEquals(listOf(shown.text),writes)
    }

    @Test fun coveredDifferentAndClearedSnapshotsDoNotPublish() {
        val shown = DisplayedUnitPreview("synthetic")
        val review = UnitPreviewCopyReview(shown)
        val never: (String) -> Boolean = { throw AssertionError("stale preview must not publish") }
        assertNull(review.confirm(shown,false,never))
        assertNull(review.confirm(DisplayedUnitPreview(shown.text),true,never))
        assertNull(review.confirm(null,true,never))
        val empty = DisplayedUnitPreview("")
        assertNull(UnitPreviewCopyReview(empty).confirm(empty,true,never))
    }

    @Test fun deniedClipboardReportsFailureAndNeverAutomaticallyRetries() {
        val shown = DisplayedUnitPreview("synthetic")
        val review = UnitPreviewCopyReview(shown)
        assertEquals(false,review.confirm(shown,true) { false })
        assertNull(review.confirm(shown,true) { throw AssertionError("must not retry") })
    }
}
