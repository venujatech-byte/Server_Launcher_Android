package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class ProjectStaticReadingTest {
    private fun page(body: String, head: String = "") =
        "<!DOCTYPE html><html>$head<body>$body</body></html>"

    @Test fun projectsTheReviewedDocumentIntoInertNativeTextWithoutChangingItsSource() {
        val markup = page("<main><h1>Team <em>status</em></h1><p>HTTP &amp; queue</p>" +
            "<ul><li>Running</li></ul><pre><code>&lt;tag&gt;\n  second line</code></pre>" +
            "<p>https://fixture.invalid/plain-text</p></main>", "<head><title>Service</title></head>")
        val snapshot = ExecutionOutput(stdout = "$markup\nHTTP 200\n", exitCode = 0).projectPreview()
        assertEquals(listOf(
            ReadingBlock(ReadingStyle.Title, "Service"),
            ReadingBlock(ReadingStyle.Heading, "Team status"),
            ReadingBlock(ReadingStyle.Paragraph, "HTTP & queue"),
            ReadingBlock(ReadingStyle.ListItem, "Running"),
            ReadingBlock(ReadingStyle.Code, "<tag>\n  second line"),
            ReadingBlock(ReadingStyle.Paragraph, "https://fixture.invalid/plain-text"),
        ), snapshot.staticReading())
        assertEquals(markup, snapshot.body)
        assertEquals("&lt;p&gt;", ProjectSnapshot(200,page("<p>&amp;lt;p&amp;gt;</p>")).staticReading()?.first()?.text)
    }

    @Test fun unsupportedContentHasNoReadingModeAndRemainsRaw() {
        for (raw in listOf(
            "plain text",
            "<p>This is an HTML fragment, not the supported document dialect.</p>",
            page("<p>plain</p><script>not supported</script>"),
            page("<p>plain</p><style>not supported</style>"),
            page("<p class=\"title\">An attribute</p>"),
            page("<img src=\"https://fixture.invalid/image\">"),
            page("<p><a href=\"https://fixture.invalid/\">Link</a></p>"),
            page("<form><input></form>"),
            page("<p><b>Mismatched</p></b>"),
            page("<p>Unclosed"),
            page("<!-- comment --><p>Text</p>"),
            page("<p>Untrusted extension</p>", "<head><link rel=\"stylesheet\"></head>"),
            page("<ul><p>Incorrect list grammar</p></ul>"),
        )) {
            val snapshot = ProjectSnapshot(200,raw)
            assertNull(raw.take(120), snapshot.staticReading())
            assertEquals(raw,snapshot.body)
        }
    }

    @Test fun capsDepthTokensAndTextAndRequiresCompleteSuccessfulReply() {
        val okay = page("<p>Simple</p>")
        for (status in listOf(null, 101, 302, 404, 503))
            assertNull(ProjectSnapshot(status,okay).staticReading())
        assertNull(ProjectSnapshot(200,okay,ProjectPreviewIssue.Transfer).staticReading())
        assertNull(ProjectSnapshot(200,page("<p>" + "x".repeat(4097) + "</p>")).staticReading())
        assertNull(ProjectSnapshot(200,page("<p>row</p>".repeat(65))).staticReading())
        assertNull(ProjectSnapshot(200,page("<section>".repeat(25) + "<p>deep</p>" +
            "</section>".repeat(25))).staticReading())
        assertNull(ProjectSnapshot(200,page("<p>" + "<b>x</b>".repeat(600) + "</p>")).staticReading())
        assertNull(ProjectSnapshot(200,page("<p>bad\u0000</p>")).staticReading())
        val tooManyBytes = page(("<p>" + "é".repeat(1024) + "</p>").repeat(34))
        assertTrue(tooManyBytes.length < 65_536)
        assertTrue(tooManyBytes.toByteArray().size > 65_536)
        assertNull(ProjectSnapshot(200,tooManyBytes).staticReading())
    }
}
