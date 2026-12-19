package dev.serverlauncher.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemdJournalFormatTest {
    @Test fun groupsActualUtcDatesWithoutSortingOrInterpretingMessageWords() {
        val lines = checkNotNull(formatSystemdJournal(
            "2026-12-04T01:30:00+02:00 fixture.example systemd[1]: Stopping example.service...\n" +
            "2026-12-03T23:50:02Z fixture.example worker[42]: error: Example is still running.\n" +
            "2026-12-03T22:00:00-03:00 fixture.example worker: Started: ready\n"))
        assertEquals(listOf(LocalDate.of(2026,12,3),null,LocalDate.of(2026,12,4)),lines.map { it.date })
        assertEquals(listOf("23:30:00","23:50:02","01:00:00"),lines.map { it.time })
        assertEquals(listOf("systemd[1]","worker[42]","worker"),lines.map { it.source })
        assertEquals(listOf("Stopping example.service...","error: Example is still running.","Started: ready"),
            lines.map { it.text })
    }

    @Test fun leavesMalformedUnknownAndContinuationLinesUninterpreted() {
        val fallback = listOf("2026-02-30T00:23:00Z box proc: invalid date",
            "2026-02-01T00:23:00 box proc: missing offset", "2026-02-01T00:23:00Z box unknown source: huh",
            "    continued text: retain indentation", "-- No entries --")
        val valid = "2026-02-01T00:23:00+00:00 box proc: actual"
        val rows = checkNotNull(formatSystemdJournal((listOf(valid) + fallback + valid).joinToString("\n")))
        assertEquals(fallback,rows.subList(1,rows.lastIndex).map { it.text })
        assertEquals(fallback.map { null },rows.subList(1,rows.lastIndex).map { it.date })
        assertEquals(LocalDate.of(2026,2,1),rows.last().date)
    }

    @Test fun oversizedFormattingFallsBackRatherThanDroppingRecords() {
        assertNull(formatSystemdJournal("a".repeat(4097)))
        assertNull(formatSystemdJournal("a\n".repeat(1025)))
        assertNull(formatSystemdJournal("a".repeat(256 * 1024 + 1)))
        assertEquals(1024,checkNotNull(formatSystemdJournal("a\n".repeat(1024))).size)
    }
}
