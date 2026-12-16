package dev.serverlauncher.data

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class ActivityFormat(val extension: String, val mime: String) {
    Text("txt","text/plain"), Csv("csv","text/csv"), Json("json","application/json")
}

@Serializable
private data class ReportRow(
    @SerialName("time_utc") val utc: String, val source: ActivityKind, val result: ActivityResultCode
)

internal fun List<ActivityEvent>.report(format: ActivityFormat): String = when (format) {
    ActivityFormat.Text -> report()
    ActivityFormat.Json -> Json.encodeToString(map { ReportRow(Instant.ofEpochMilli(it.time).toString(),it.kind,it.result) })
    ActivityFormat.Csv -> buildString {
        append("time_utc,source,result\r\n")
        for (event in this@report) {
            appendCsvCell(Instant.ofEpochMilli(event.time).toString())
            append(','); appendCsvCell(event.kind.name)
            append(','); appendCsvCell(event.result.name); append("\r\n")
        }
    }
}

/** Quote and neutralize formula prefixes even though today's cells contain only typed values. */
internal fun StringBuilder.appendCsvCell(value: String) {
    append('"')
    val prefix = value.firstOrNull { !it.isWhitespace() }
    if (value.firstOrNull()?.let { it in "\t\r\n" } == true ||
        prefix?.let { it in "=+-@" } == true) append('\'')
    for (ch in value) {
        if (ch == '"') append('"')
        append(ch)
    }
    append('"')
}
