package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class DockerBuildInputVisitTest {
    @Test fun onlyEligibleHomeRelativeFoldersAreOfferedWithoutRewritingTheDraft() {
        assertEquals("projects/Félin_日本", buildFilesFolder("projects/Félin_日本"))
        assertEquals("demo/.source", buildFilesFolder("demo/.source"))
        for (invalid in listOf("", ".", "..", "/work", "work/./site", "work/../site", "work//site",
            "work/", "-work", "work/-site", "~/work", "work;ls", "work\nsite", "work\\site",
            " demo", "demo ", "é".repeat(257), "p/\u202Eprivate"))
            assertNull(invalid, buildFilesFolder(invalid))
    }

    @Test fun matchingTextCannotTransferAReadToAnotherDraftVisitOrSession() {
        data class Draft(val folder: String, val tag: String)
        val draft = Draft("projects/site", "site:v1")
        val owner = Any()
        val visit = DockerBuildInputVisit(draft.folder,draft,"workspace",owner,42)
        assertEquals(draft.folder, visit.folder)
        assertEquals(42L, visit.lease)
        assertTrue(visit.owns(draft,"workspace",owner,true))
        assertFalse(visit.owns(draft.copy(),"workspace",owner,true))
        assertFalse(visit.owns(draft.copy(tag = "site:v2"),"workspace",owner,true))
        assertFalse(visit.owns(draft,"other-workspace",owner,true))
        assertFalse(visit.owns(draft,"workspace",Any(),true))
        assertFalse(visit.owns(draft,"workspace",null,true))
        assertFalse(visit.owns(draft,"workspace",owner,false))
    }
}
