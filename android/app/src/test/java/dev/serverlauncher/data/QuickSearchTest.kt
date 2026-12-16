package dev.serverlauncher.data

import org.junit.Assert.*
import org.junit.Test

class QuickSearchTest {
    private val saved = Snippet("one", "Build", "Node tools", "apps/private", "npm run package")
    private val book = SnippetBook(null, listOf(saved, saved.copy(id = "two", group = "Web")))

    @Test fun findByLabelOrGroupWithoutIndexingSourceOrDirectory() {
        assertEquals(listOf(QuickHit("one", "Build", "Node tools")), quickHits(book, " NoDe "))
        assertEquals(listOf("one", "two"), quickHits(book, "build").map { it.id })
        for (query in listOf("npm", "package", "apps/private", " ", ".*", "a".repeat(121))) {
            assertTrue(quickHits(book, query).isEmpty())
        }
        assertTrue(quickHits(null, "Build").isEmpty())
    }

    @Test fun scriptHitsContainNoBodyOrFolder() {
        val item = saved.copy(source = "print(1)\nprint(2)", interpreter = Interpreter.Python)
        val scripts = SnippetBook(null, listOf(item))
        val hit = quickHits(scripts, "build").single()
        assertFalse(hit.toString().contains("print"))
        assertFalse(hit.toString().contains("private"))
        assertTrue(quickHits(scripts, "print").isEmpty())
    }
}
