package dev.serverlauncher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityQueryTest {
    private val now = 1_800_000_000_000L
    private val boundary = now - 3_600_000
    private val old = ActivityEvent(boundary - 1,ActivityKind.Docker,ActivityResultCode.Failed)
    private val first = old.copy(time = boundary)
    private val success = first.copy(time = now - 10,result = ActivityResultCode.Success)
    private val last = first.copy(time = now)
    private val other = last.copy(kind = ActivityKind.Security)
    private val future = last.copy(time = now + 1)
    private val events = listOf(old,first,success,last,other,future)

    private fun ActivityQuery.visible(items: List<ActivityEvent> = events, time: Long = now) =
        select(items,time,{ if (it == ActivityKind.Docker) "Containers" else it.name },{ it.name })

    @Test fun eachFilterAndTheirIntersectionPreserveTheRecordedOrder() {
        assertEquals(events.reversed(),ActivityQuery().visible())
        assertEquals(listOf(future,last,success,first,old),ActivityQuery(text = " containers ").visible())
        assertEquals(listOf(future,other,last,first,old),ActivityQuery(result = ActivityResultCode.Failed).visible())
        assertEquals(listOf(other),ActivityQuery(source = ActivityKind.Security).visible())
        assertEquals(listOf(other,last,success,first),ActivityQuery(period = ActivityPeriod.Hour).visible())
        val query = ActivityQuery("FAIL",ActivityResultCode.Failed,ActivityKind.Docker,ActivityPeriod.Hour)
        assertEquals(listOf(last,first),query.visible())
        assertEquals(emptyList<ActivityEvent>(),query.copy(text = "success").visible())
    }

    @Test fun allTypedResultsCanBeSelectedWithoutChangingSourceTimeOrOrder() {
        val rows = ActivityResultCode.entries.flatMapIndexed { index,result ->
            val selected = ActivityEvent(now - 100 + index,ActivityKind.Service,result)
            listOf(selected.copy(time = boundary - 1),selected,selected.copy(kind = ActivityKind.Security),
                selected.copy(time = now + 1),selected.copy(time = now - 10 + index))
        }
        val base = ActivityQuery(text = "service",source = ActivityKind.Service,period = ActivityPeriod.Hour)
        for ((index,result) in ActivityResultCode.entries.withIndex()) {
            val i = index * 5
            assertEquals(listOf(rows[i + 4],rows[i + 1]),base.copy(result = result).visible(rows))
        }
        assertEquals(2 * ActivityResultCode.entries.size,base.visible(rows).size)
    }

    private fun ActivityQuery.next(items: List<ActivityEvent>, time: Long = now) =
        nextChangeInMillis(items,time,{ it.name },{ it.name })

    @Test fun onlyMatchingFiniteRowsScheduleTheNearestEntryOrExpiry() {
        val query = ActivityQuery("docker",ActivityResultCode.Failed,ActivityKind.Docker,ActivityPeriod.Hour)
        val later = future.copy(time = now + 4)
        val excluded = future.copy(kind = ActivityKind.Security)
        assertEquals(1L,query.next(listOf(first,later,excluded)))
        assertEquals(3L,query.next(listOf(first,later,excluded),now + 1))
        assertEquals(3_600_001L,query.next(listOf(later),now + 4))
        assertEquals(null,query.next(listOf(old,excluded,success)))
        assertEquals(null,query.next(emptyList()))
        assertEquals(null,query.copy(period = ActivityPeriod.AnyTime).next(listOf(first,later)))
    }

    @Test fun lastRepresentableTransitionAndOverflowStayWellDefined() {
        val query = ActivityQuery(period = ActivityPeriod.Hour)
        val end = Long.MAX_VALUE
        val minimum = first.copy(time = Long.MIN_VALUE)
        val lastExpiring = first.copy(time = end - 3_600_001L)
        val notExpiring = first.copy(time = lastExpiring.time + 1)
        assertEquals(1L,query.next(listOf(lastExpiring,notExpiring),end - 1))
        assertEquals(null,query.next(listOf(lastExpiring,notExpiring),end))
        assertEquals(listOf(notExpiring),query.visible(listOf(lastExpiring,notExpiring),end))
        assertEquals(3_600_001L,query.next(listOf(minimum),Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE,query.next(listOf(first.copy(time = end)),Long.MIN_VALUE))
    }

    @Test fun freshExportSnapshotCanDropExpiredRowsButCannotAddUnseenNewlyEligibleRows() {
        val query = ActivityQuery(source = ActivityKind.Docker,period = ActivityPeriod.Hour)
        val shown = query.visible()
        assertEquals(listOf(last,success,first),shown)
        val export = query.visible(shown.asReversed(),now + 1)
        assertEquals(listOf(last,success),export)
        assertEquals(listOf(future,last,success),query.visible(time = now + 1))
        // The report uses an immutable approved list; later expiry cannot change it.
        assertEquals(emptyList<ActivityEvent>(),query.visible(export.asReversed(),now + 3_600_001L))
        assertEquals(listOf(last,success),export)
    }

    @Test fun rollingWindowsIncludeTheirFirstMillisecondAndExcludeFutureRecords() {
        for (period in ActivityPeriod.entries.filter { it != ActivityPeriod.AnyTime }) {
            val earliest = now - requireNotNull(period.millis)
            val start = first.copy(time = earliest)
            assertEquals(listOf(last,start),ActivityQuery(period = period)
                .visible(listOf(first.copy(time = earliest - 1),start,last,future)))
        }
        val minimum = first.copy(time = Long.MIN_VALUE)
        assertEquals(listOf(minimum),ActivityQuery(period = ActivityPeriod.Day).visible(listOf(minimum),Long.MIN_VALUE))
    }
}
