package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ProjectPreviewTest {
    private fun output(body: String, code: Long = 0, clipped: Boolean = false) =
        ExecutionOutput(stdout = body, exitCode = code, truncated = clipped).projectPreview()

    @Test fun aCompleteResponseStaysInertAndOnlyTheFinalStatusCounts() {
        val html = "<p>demo</p>\nHTTP 503\n"
        assertEquals("HTTP 200\n\n$html", output("$html\nHTTP 200\n").stdout)
        assertEquals("HTTP 404\n\nmissing", output("missing\nHTTP 404\n", 22).stdout)
        assertNotNull(output("moved\nHTTP 302\n").issue)
        assertNull(output("é".repeat(32768) + "\nHTTP 200\n").issue)
    }

    @Test fun aStatusTrailerAloneCannotProveThatCurlCompletedTheTransfer() {
        for (code in listOf(18L, 23L, 56L, 137L)) {
            val result = output("incomplete\nHTTP 200\n", code)
            assertEquals("", result.stdout)
            assertNotNull(result.issue)
            assertEquals(code, result.exitCode)
        }
    }

    @Test fun errorsAndIncompleteBodiesAreNotDisplayedAsACompletePage() {
        for (result in listOf(output("x", 28), output("x", 127), output("x", 23),
            output("x\nHTTP 200\n", 63), output("x\nHTTP 200\n", clipped = true),
            output("é".repeat(32769) + "\nHTTP 200\n"), output("missing trailer"),
            output("x\u0000y\nHTTP 200\n"), output("x\ufffd\nHTTP 200\n"))) {
            assertNotNull(result.issue)
            assertEquals("", result.stdout)
        }
        assertTrue(output("x\nHTTP 200\n", 63).truncated)
    }
}
