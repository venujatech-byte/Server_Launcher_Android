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
