package net.polarsystems.web.docs

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.support.DOCS_HOST
import net.polarsystems.web.support.accountApp
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchTest {
    private val index = """
        [
          {"path":"polarbot/install.html","title":"Install PolarBot","headings":["Requirements","Uninstall"],"text":"Run the installer. To remove it again see the end."},
          {"path":"polarbot/uninstall.html","title":"Uninstall PolarBot","headings":["Remove the service"],"text":"Stop the service first. <b>Then</b> remove the files."},
          {"path":"polarbot/commands.html","title":"Commands","headings":["Moderation"],"text":"Commands for moderators. You can uninstall at any time, nothing else is needed."},
          {"path":"security/policy.html","title":"Security policy","headings":[],"text":"Report a problem privately."}
        ]
    """.trimIndent()

    private fun write(text: String = index): Path = Files.createTempDirectory("polarweb-docs").resolve("search-index.json").also { Files.writeString(it, text) }

    @Test fun `titles outrank headings outrank text, and every term is needed`() {
        val s = DocsSearch(write())
        assertEquals(listOf("polarbot/uninstall.html", "polarbot/install.html", "polarbot/commands.html"), s.search("uninstall").map { it.path })
        assertEquals(listOf("polarbot/uninstall.html"), s.search("Uninstall remove files").map { it.path })
        assertEquals(emptyList(), s.search("uninstall zebra"))
        assertEquals(emptyList(), s.search("   "))
        assertEquals(emptyList(), s.search("!!!"))
        assertEquals(1, s.search("uninstall", limit = 1).size)
    }

    @Test fun `terms split on anything that is not a letter or digit and ignore case`() {
        val s = DocsSearch(write())
        assertEquals("polarbot/uninstall.html", s.search("UNINSTALL,polarbot!").first().path)
    }

    @Test fun `the query is cut to 100 characters`() {
        val s = DocsSearch(write())
        assertEquals(emptyList(), s.search("x".repeat(10_000)))
        // The 101st character is not part of the query.
        assertEquals(3, s.search("uninstall " + " ".repeat(100) + "zebra").size)
    }

    @Test fun `the index is reloaded when it changes, checked at most once a minute`() {
        val path = write()
        var now = 1_000_000L
        val s = DocsSearch(path, { now })
        assertEquals(emptyList(), s.search("zebra"))
        Files.writeString(path, """[{"path":"z.html","title":"Zebra","headings":[],"text":""}]""")
        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis() + 5_000))
        now += 30_000
        assertEquals(emptyList(), s.search("zebra"), "not looked at yet")
        now += 31_000
        assertEquals(listOf("z.html"), s.search("zebra").map { it.path })
        Files.writeString(path, "this is not json")
        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis() + 9_000))
        now += 61_000
        assertEquals(listOf("z.html"), s.search("zebra").map { it.path }, "a broken file keeps the old index")
    }

    @Test fun `a missing file is an empty index and a path that is no path is skipped`() {
        assertEquals(emptyList(), DocsSearch(Path.of("/nonexistent/search-index.json")).search("anything"))
        val s = DocsSearch(write("""[{"path":"javascript:alert(1)","title":"Evil","headings":[],"text":""},{"path":"//evil.example/x","title":"Evil","headings":[],"text":""}]"""))
        // `//evil.example/x` has only safe characters but would become a protocol-relative link: it is served as `/` + path.
        assertTrue(s.search("evil").all { !it.path.contains(":") })
    }

    @Test fun `the search page lists hits, escapes the snippet and shows an empty form for no query`() = accountApp(docsIndex = write()) {
        val docs = browser().on(DOCS_HOST)
        val page = docs.get("/search?q=uninstall").bodyAsText()
        assertTrue(page.indexOf("polarbot/uninstall.html") < page.indexOf("polarbot/install.html"), page)
        assertContains(page, "&lt;b&gt;Then&lt;/b&gt;")
        assertFalse(page.contains("<b>Then"), page)
        assertContains(page, "Docs") // the docs site chrome
        assertContains(page, "Source code")

        val empty = docs.get("/search")
        assertEquals(HttpStatusCode.OK, empty.status)
        assertContains(empty.bodyAsText(), "Type a word to search for")
        assertContains(empty.bodyAsText(), "name=\"q\"")
        assertContains(docs.get("/search?q=zebra").bodyAsText(), "Nothing found")
    }

    @Test fun `a 10000 character query is cut without an error and the echo is escaped`() = accountApp(docsIndex = write()) {
        val docs = browser().on(DOCS_HOST)
        val r = docs.get("/search?q=" + "a".repeat(10_000))
        assertEquals(HttpStatusCode.OK, r.status)
        assertFalse(r.bodyAsText().contains("a".repeat(101)))
        val html = docs.get("/search?q=%22%3E%3Cscript%3Ealert(1)%3C/script%3E").bodyAsText()
        assertFalse(html.contains("<script>alert"), html)
    }

    @Test fun `the account host has no search`() = accountApp(docsIndex = write()) {
        assertEquals(HttpStatusCode.NotFound, browser().get("/search?q=uninstall").status)
    }

    @Test fun `search is rate limited per address`() = accountApp(docsIndex = write()) {
        val docs = browser().on(DOCS_HOST)
        var limited = false
        repeat(400) { if (docs.get("/search?q=uninstall").status == HttpStatusCode.TooManyRequests) limited = true }
        assertTrue(limited)
    }

    @Test fun `without a docs host the docs host name is not served`() = accountApp {
        assertEquals(421, browser().on(DOCS_HOST).get("/search?q=a").status.value)
    }

    @Test fun `a lowercase that changes the text length does not break the snippet`() {
        val text = "\u0130".repeat(300) + " needle at the end"
        val s = DocsSearch(write("""[{"path":"a.html","title":"A","headings":[],"text":"$text"}]"""))
        assertEquals("a.html", s.search("needle").single().path)
    }
}
