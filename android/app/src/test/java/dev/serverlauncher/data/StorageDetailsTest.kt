package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test
import uniffi.server_launcher_core.PanelRow

class StorageDetailsTest {
    private fun mount(name: String,usage: String,source: String = "/dev/demo") =
        PanelRow(name,name,usage,source,"")

    @Test fun exactMountBytesKeepReportedAvailableSeparateFromCapacityFraction() {
        val readings = storageMounts(listOf(
            mount("/","524288 1048576 393216","/dev/root"),
            mount("/a  dir","256 1024 512","tmpfs"),
        ))
        val root = readings[0]
        assertEquals("/",root.mount)
        assertEquals("/dev/root",root.source)
        assertEquals(524288uL,root.used)
        assertEquals(1048576uL,root.capacity)
        assertEquals(393216uL,root.available)
        assertEquals(.5f,root.fraction)
        assertEquals("/a  dir",readings[1].mount)
        assertEquals(.25f,readings[1].fraction)
    }

    @Test fun measuredZeroDoesNotMeanUnknownAndZeroCapacitySuppressesProgress() {
        val (full,empty,debt) = storageMounts(listOf(
            mount("/full","1024 1024 0"),
            mount("/empty","0 0 0"),
            mount("/debt","9216 10240 -"),
        ))
        assertEquals(0uL,full.available)
        assertEquals(1f,full.fraction)
        assertEquals(0uL,empty.used)
        assertEquals(0uL,empty.available)
        assertNull(empty.fraction)
        assertNull(debt.available)
        assertEquals(.9f,debt.fraction)
    }

    @Test fun incompleteOverflowingContradictoryOrDuplicateRowsDoNotBecomeUsage() {
        assertTrue(storageMounts(emptyList()).isEmpty())
        assertTrue(storageMounts(listOf(mount("/","0 0 0"),mount("/","1 1 0"))).isEmpty())
        val first = mount("/","1 2 0")
        val bad = listOf(first.copy(title = "other"),first.copy(detail = ""),
            first.copy(state = "50%"),mount("root","1 2 0"),mount("/","3 2 0"),
            mount("/","1 2 2"),mount("/","1 2 -1"),mount("/","1 2"),
            mount("/","1 2 0 extra"),mount("/","01 2 0"),mount("/","1 18446744073709551616 0"))
        for (row in bad) assertTrue(row.toString(),storageMounts(listOf(row)).isEmpty())
        assertEquals("/data",storageMounts(listOf(mount("/data","0 1 1"))).single().mount)
    }

    @Test fun phoneUsesTheAppVolumeAndDoesNotTreatReservedBlocksAsUsed() {
        val app = checkNotNull(appStorageVolume(total = 1024,free = 512,available = 384))
        assertEquals("",app.mount)
        assertEquals(512uL,app.used)
        assertEquals(384uL,app.available)
        assertEquals(.5f,app.fraction)
        assertNull(appStorageVolume(1024,1025,384))
        assertNull(appStorageVolume(-1,0,0))
        assertNull(appStorageVolume(1024,512,513)?.available)
        assertEquals(0uL,appStorageVolume(1024,512,0)?.available)
    }

    @Test fun byteLabelsUseBinaryUnitsInsteadOfPretendingKilobytesAreKiB() {
        assertEquals("0 B",formatStorageBytes(0uL))
        assertEquals("1023 B",formatStorageBytes(1023uL))
        assertEquals("1.0 KiB",formatStorageBytes(1024uL))
        assertEquals("1.0 MiB",formatStorageBytes(1048576uL))
        assertEquals("16.0 EiB",formatStorageBytes(ULong.MAX_VALUE))
    }
}
