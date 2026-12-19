package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class PhoneTrailTest {
    @Test fun goingBackUsesTheRecordedOpaqueParentRatherThanSplittingProviderIds() {
        val treeRoot = "documents:entry/1"
        val recordedParent = "virtual:reports/has/slashes"
        val child = "elsewhere:does/not/share/a/path/prefix"
        val first = PhoneTrail.root(treeRoot).enter(PhoneItem(recordedParent,"Folder",true))!!
        val second = first.enter(PhoneItem(child,"Child",true))!!
        val after = second.parent!!
        assertEquals(recordedParent,after.current.id)
        assertEquals(treeRoot,after.parent?.current?.id)
        assertNull(after.parent?.parent)
        assertEquals(child,second.current.id)
        val otherProviderTrail = PhoneTrail.root(child)
        assertNull(otherProviderTrail.parent)
    }

    @Test fun cannotGoAboveGrantedRootOrFollowAProviderCycle() {
        val root = PhoneTrail.root("primary:Documents/one")
        assertNull(root.parent)
        val next = root.enter(PhoneItem("opaque:42/path", "docs", true))!!
        assertEquals("opaque:42/path",next.current.id)
        assertEquals("primary:Documents/one",next.parent?.current?.id)
        assertNull(next.enter(PhoneItem("primary:Documents/one","cycle",true)))
        assertNull(next.enter(PhoneItem("file","not a folder",false)))
        assertNull(next.enter(PhoneItem("folder","../spoof",true)))
    }

    @Test fun capsResponsesAndSkipsUnsafeVirtualOrDuplicateEntries() {
        val listing = PhoneListing(PhoneTrail.root("root"))
        listing.append("doc","note.txt",false,false,44L)
        listing.append("doc","renamed",false,false,10L)
        listing.append("folder","Work",true,false,null)
        listing.append("root","cycle",true,false,null)
        listing.append("virtual","virtual",false,true,null)
        listing.append("bad","not\u202eok",false,false,1L)
        assertEquals(listOf("Work","note.txt"),listing.items().map { it.label })
        assertEquals(44uL,listing.items().last().size)
        assertTrue(listing.partial)
        val bounded = PhoneListing(PhoneTrail.root("root"))
        repeat(512) { assertTrue(bounded.append("id"+it,"item"+it,false,false,-1L)) }
        assertFalse(bounded.append("extra","item",false,false,0))
        assertTrue(bounded.partial)
        assertEquals(512,bounded.items().size)
        assertNull(bounded.items().first().size)
    }
}
