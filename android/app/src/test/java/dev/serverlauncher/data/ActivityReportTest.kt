package dev.serverlauncher.data

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityReportTest {
    private val event = ActivityEvent(1_000,ActivityKind.Connection,ActivityResultCode.Success)

    @Test fun formatsContainOnlyTheSameThreeTypedFieldsInTheSameOrder() {
        val rows = listOf(event,event.copy(time = 2_000,result = ActivityResultCode.Started))
        assertEquals(rows.report(),rows.report(ActivityFormat.Text))
        assertEquals("time_utc,source,result\r\n" +
            "\"1970-01-01T00:00:01Z\",\"Connection\",\"Success\"\r\n" +
            "\"1970-01-01T00:00:02Z\",\"Connection\",\"Started\"\r\n",rows.report(ActivityFormat.Csv))
        val json = Json.parseToJsonElement(rows.report(ActivityFormat.Json)).jsonArray
        assertEquals(listOf("1970-01-01T00:00:01Z","1970-01-01T00:00:02Z"),
            json.map { it.jsonObject.getValue("time_utc").jsonPrimitive.content })
        assertEquals(listOf("Connection","Connection"),json.map { it.jsonObject.getValue("source").jsonPrimitive.content })
        assertEquals(listOf("Success","Started"),json.map { it.jsonObject.getValue("result").jsonPrimitive.content })
        assertTrue(json.all { it.jsonObject.keys == setOf("time_utc","source","result") })
    }

    @Test fun newlyExposedResultChoicesExportOnlyTheMatchingTypedRows() {
        val rows = ActivityResultCode.entries.mapIndexed { index,result ->
            event.copy(time = 1_000L + index,kind = ActivityKind.Service,result = result)
        }
        for (result in listOf(ActivityResultCode.Success,ActivityResultCode.Started,ActivityResultCode.Cancelled)) {
            val picked = rows.single { it.result == result }
            val visible = ActivityQuery(result = result,source = ActivityKind.Service).select(
                rows + picked.copy(kind = ActivityKind.Security),10_000,{ it.name },{ it.name })
            assertEquals(listOf(picked),visible)
            val utc = Instant.ofEpochMilli(picked.time).toString()
            assertEquals("Time (UTC)\tSource\tResult\n$utc\tService\t${result.name}\n",
                visible.report(ActivityFormat.Text))
            assertEquals("time_utc,source,result\r\n\"$utc\",\"Service\",\"${result.name}\"\r\n",
                visible.report(ActivityFormat.Csv))
            val json = Json.parseToJsonElement(visible.report(ActivityFormat.Json)).jsonArray.single().jsonObject
            assertEquals(setOf("time_utc","source","result"),json.keys)
            assertEquals(listOf(utc,"Service",result.name),
                listOf("time_utc","source","result").map { json.getValue(it).jsonPrimitive.content })
        }
    }

    @Test fun csvEscapesQuotesAndDisablesFormulaPrefixesIncludingNegativeYears() {
        fun cell(value: String) = buildString { appendCsvCell(value) }
        assertEquals("\"dose,\"\"quoted\"\"\"",cell("dose,\"quoted\""))
        for (input in listOf("=1","+1","-1","@name","  =1","\tword","\rword","\nword")) {
            assertTrue(cell(input).startsWith("\"'"))
        }
        val past = listOf(event.copy(time = Long.MIN_VALUE)).report(ActivityFormat.Csv)
        assertTrue(past.lineSequence().drop(1).first().startsWith("\"'-"))
    }

    @Test fun maximumJournalSizeStillProducesBoundedDocuments() {
        val rows = List(1500) { event.copy(time = Long.MAX_VALUE,kind = ActivityKind.Connection) }
        for (format in ActivityFormat.entries) assertTrue(rows.report(format).toByteArray().size < 256 * 1024)
    }
}
