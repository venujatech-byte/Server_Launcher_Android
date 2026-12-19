package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class LocalDocumentVisitTest {
    @Test fun onlyAnAcceptedSessionSurvivesBackgroundForItsOwnPicker() {
        val visit = LocalDocumentVisit()
        assertFalse(visit.allows(visit.mark))
        visit.accepted()
        val mark = visit.mark
        assertTrue(visit.allows(mark))
        visit.retired(true)
        assertTrue(visit.allows(mark))
        visit.retired(false)
        assertFalse(visit.allows(mark))
    }

    @Test fun aReplacementEvenIfRetiredNeverRestoresOldPermission() {
        val visit = LocalDocumentVisit()
        visit.accepted()
        val old = visit.mark
        visit.retired(true)
        visit.accepted()
        val next = visit.mark
        assertNotSame(old,next)
        visit.retired(true)
        assertFalse(visit.allows(old))
        assertTrue(visit.allows(next))
        val another = LocalDocumentVisit().apply { accepted() }
        assertFalse(another.allows(next))
    }
}
