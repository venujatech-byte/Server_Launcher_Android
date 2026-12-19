package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ProjectPreviewTest {
    private fun output(body: String, code: Long? = 0, clipped: Boolean = false) =
        ExecutionOutput(stdout = body,stderr = "private transport diagnostic",exitCode = code,
            truncated = clipped).projectPreview()

    @Test fun aCompleteResponseStaysInertAndOnlyTheFinalStatusCounts() {
        val html = "<p>demo</p>\nHTTP 503\n"
        assertEquals(ProjectSnapshot(200,html),output("$html\nHTTP 200\n"))
        assertEquals(ProjectSnapshot(404,"missing"),output("missing\nHTTP 404\n",22))
        assertEquals(ProjectSnapshot(302,"moved",ProjectPreviewIssue.Redirect),output("moved\nHTTP 302\n"))
        val limit = "é".repeat(32768)
        assertEquals(ProjectSnapshot(200,limit),output(limit + "\nHTTP 200\n"))
        assertEquals(ProjectSnapshot(204),output("\nHTTP 204\n"))
    }

    @Test fun aStatusTrailerAloneCannotProveThatCurlCompletedTheTransfer() {
        for (code in listOf(18L,23L,56L,137L)) {
            assertEquals(ProjectSnapshot(issue = ProjectPreviewIssue.Transfer),output("incomplete\nHTTP 200\n",code))
        }
        assertEquals(ProjectSnapshot(issue = ProjectPreviewIssue.Unconfirmed),output("unconfirmed\nHTTP 200\n",null))
    }

    @Test fun errorsAndIncompleteBodiesCannotPopulateTheSnapshotBodyOrStatus() {
        for ((result, issue) in listOf(
            output("x",28) to ProjectPreviewIssue.Timeout,
            output("x",127) to ProjectPreviewIssue.HostTools,
            output("x\nHTTP 200\n",63) to ProjectPreviewIssue.Limit,
            output("x\nHTTP 200\n",clipped = true) to ProjectPreviewIssue.Limit,
            output("é".repeat(32769) + "\nHTTP 200\n") to ProjectPreviewIssue.Limit,
            output("missing trailer") to ProjectPreviewIssue.MissingStatus,
            output("x\u0000y\nHTTP 200\n") to ProjectPreviewIssue.NotText,
            output("x\ufffd\nHTTP 200\n") to ProjectPreviewIssue.NotText,
        )) assertEquals(ProjectSnapshot(issue = issue),result)
    }
}
