package dev.serverlauncher.data

import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal data class SystemdJournalLine(
    val date: LocalDate? = null,
    val time: String? = null,
    val source: String? = null,
    val text: String,
)

private val journalStamp = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(Z|[+-][0-9]{2}:[0-9]{2})""")
private val journalHost = Regex("""[A-Za-z0-9_.-]{1,253}""")
private val journalSource = Regex("""[A-Za-z0-9_.+@/-]{1,128}(\[[0-9]{1,10}])?""")
private val journalClock = DateTimeFormatter.ofPattern("HH:mm:ss")

/** Formatting limits only. An over-budget capture still has its complete Raw view. */
internal fun formatSystemdJournal(text: String): List<SystemdJournalLine>? {
    if (text.length > 256 * 1024) return null
    val rows = ArrayList<SystemdJournalLine>()
    var previous: LocalDate? = null
    for (line in text.lineSequence()) {
        if (line.isEmpty()) continue
        if (line.length > 4096 || rows.size >= 1_024) return null
        val stampEnd = line.indexOf(' ')
        val hostEnd = if (stampEnd in 20..25) line.indexOf(' ',stampEnd + 1) else -1
        val sourceEnd = if (hostEnd > 0) line.indexOf(": ",hostEnd + 1) else -1
        val stamp = if (sourceEnd > 0 && journalHost.matches(line.substring(stampEnd + 1,hostEnd)) &&
            journalSource.matches(line.substring(hostEnd + 1,sourceEnd))) {
            val prefix = line.substring(0,stampEnd)
            if (journalStamp.matches(prefix)) try {
                OffsetDateTime.parse(prefix).withOffsetSameInstant(ZoneOffset.UTC)
            } catch (_: DateTimeException) {
                null
            } else null
        } else null
        val date = stamp?.toLocalDate()
        if (stamp == null || date == null) rows.add(SystemdJournalLine(text = line))
        else rows.add(SystemdJournalLine(date.takeUnless { it == previous },journalClock.format(stamp),
            line.substring(hostEnd + 1,sourceEnd),line.substring(sourceEnd + 2)))
        // A malformed token has no trustworthy date; do not silently assign it to the preceding day.
        previous = date
    }
    return rows
}
