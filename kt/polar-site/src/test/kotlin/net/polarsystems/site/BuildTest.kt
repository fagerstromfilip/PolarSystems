package net.polarsystems.site

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.readText
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuildTest {
    private fun fixture(): Path = File(BuildTest::class.java.getResource("/fixture/docs")!!.toURI()).toPath()

    private fun copyFixture(): Path {
        val dst = Files.createTempDirectory("polar-site-src")
        fixture().toFile().copyRecursively(dst.toFile())
        return dst
    }

    private fun build(src: Path, site: String = "docs"): Pair<Path, List<String>> {
        val out = Files.createTempDirectory("polar-site-out")
        return out to buildSite(site, src, out, "https://docs.example.com")
    }

    @Test
    fun fixtureBuildsWithoutWarnings() {
        val (out, warnings) = build(fixture())
        assertEquals(emptyList(), warnings)
        for (p in listOf("index.html", "introduction.html", "guide/install.html", "guide/configure.html",
            "404.html", "static/polar.css", "search-index.json")) {
            assertTrue(out.resolve(p).exists(), "missing $p")
        }
        // The draft has no page.
        assertFalse(out.resolve("guide/planned.html").exists())
        val install = out.resolve("guide/install.html").readText()
        assertTrue(install.contains("""<details open="">"""), "ancestor of current page is open")
        assertTrue(install.contains("""aria-current="page""""))
        assertTrue(install.contains("""action="/search""""))
        assertTrue(install.contains("""name="q""""))
        assertTrue(install.contains("Previous") && install.contains("Next"))
        assertTrue(install.contains(">Planned<"), "draft shows as plain text")
        assertTrue(install.contains("""<table"""))
    }

    @Test
    fun brokenLinkFailsWithPath() {
        val src = copyFixture()
        src.resolve("guide/configure.md").toFile().appendText("\n[gone](nowhere.md) and [bad](install.md#nope)\n")
        val (_, warnings) = build(src)
        assertTrue(warnings.any { "guide/configure.html" in it && "nowhere.html" in it }, warnings.toString())
        assertTrue(warnings.any { "guide/configure.html" in it && "#nope" in it }, warnings.toString())
    }

    @Test
    fun missingSummaryFileIsAWarning() {
        val src = copyFixture()
        src.resolve("guide/configure.md").toFile().delete()
        val (_, warnings) = build(src)
        assertTrue(warnings.any { "guide/configure.md" in it }, warnings.toString())
    }

    @Test
    fun rawHtmlIsEscaped() {
        val (out, _) = build(fixture())
        val html = out.resolve("introduction.html").readText()
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(html.contains("<script"))
        assertFalse(html.contains("<b onclick"))
        assertEquals("<p>&lt;i&gt;</p>\n", renderMarkdown("<i>"))
        assertFalse(renderMarkdown("[x](javascript:alert(1))").contains("javascript:"))
    }

    @Test
    fun headingIdsAndLinks() {
        val html = renderMarkdown("## Hello World!\n\n[a](https://e.com/) [b](x.md#y) [c](/abs/z.md)")
        assertTrue(html.contains("""<h2 id="hello-world">"""), html)
        assertTrue(html.contains("""<a href="https://e.com/" rel="noopener noreferrer">"""), html)
        assertFalse(html.contains("nofollow"), html)
        assertTrue(html.contains("""href="x.html#y""""), html)
        assertTrue(html.contains("""href="/abs/z.html""""), html)
    }

    @Test
    fun errorPagesAreStyledSelfContainedAndPlain() {
        val out = Files.createTempDirectory("polar-site-errors")
        buildErrors(out, "https://account.example.com")
        for (code in ERROR_CODES) {
            val html = out.resolve("$code.html").readText()
            assertTrue(html.contains("""<link href="/_errors/polar.css" rel="stylesheet">"""), "$code css")
            assertTrue(html.contains("/theme?set=dark&amp;next="), "$code theme links")
            assertTrue(html.contains(">Source code<") && html.contains("<h1>"), "$code chrome")
            assertFalse(html.contains("<script") || html.contains("style=") || html.contains("/static/polar.css"), "$code")
        }
        assertTrue(out.resolve("polar.css").readText().contains("--accent"))
    }

    @Test
    fun noInlineScriptStyleOrHandlersInAnyFile() {
        val (out, _) = build(fixture())
        Files.walk(out).filter { it.toString().endsWith(".html") }.forEach { p ->
            val html = p.readText()
            assertFalse(html.contains("<script"), "$p script")
            assertFalse(html.contains("style="), "$p style=")
            assertFalse(Regex("<[^>]* on[a-z]+=").containsMatchIn(html), "$p handler")
            assertTrue(html.contains("https://github.com/fagerstromfilip/PolarSystems"), "$p footer")
        }
    }

    @Test
    fun searchIndexHasAnEntryPerPage() {
        val (out, _) = build(fixture())
        val json = out.resolve("search-index.json").readText()
        assertEquals(3, Regex(""""path":""").findAll(json).count(), json)
        assertTrue(json.contains(""""path":"guide/install.html""""))
        assertTrue(json.contains(""""title":"Install""""))
        assertTrue(json.contains(""""headings":["Install","Steps"]"""), json)
    }

    @Test
    fun searchIndexTextIsCapped() {
        val src = copyFixture()
        src.resolve("guide/configure.md").toFile().appendText("\n" + "word ".repeat(10_000) + "\n")
        val (out, _) = build(src)
        val json = out.resolve("search-index.json").readText()
        val text = Regex(""""path":"guide/configure.html".*?"text":"((?:[^"\\]++|\\.)*+)"""").find(json)!!.groupValues[1]
        assertEquals(20_000, text.replace("\\\"", "\"").length)
    }

    @Test
    fun summaryParsing() {
        val entries = parseSummary(fixture().resolve("SUMMARY.md").readText())
        assertEquals(listOf("Introduction", "Guide"), entries.map { it.title })
        val part = entries[1]
        assertTrue(part.isPart)
        assertEquals(listOf("Install", "Planned"), part.children.map { it.title })
        assertEquals("guide/configure.md", part.children[0].children.single().path)
        assertEquals(null, part.children[1].path)
    }

    @Test
    fun simpleSiteBuilds() {
        val src = Files.createTempDirectory("polar-site-www")
        src.resolve("index.md").toFile().writeText("# Home\n\nHello [more](about.md).\n")
        src.resolve("about.md").toFile().writeText("# About\n\n[home](index.md)\n")
        val (out, warnings) = build(src, "www")
        assertEquals(emptyList(), warnings)
        assertTrue(out.resolve("index.html").readText().contains("<title>Home</title>"))
        assertTrue(out.resolve("about.html").exists() && out.resolve("404.html").exists())
    }

    @Test
    fun searchTextNeverSplitsASurrogatePair() {
        val src = copyFixture()
        src.resolve("guide/configure.md").toFile().writeText("# Configure\n\n" + "a".repeat(19_990) + " \uD83D\uDE00\uD83D\uDE00\n")
        val (out, warnings) = build(src)
        assertEquals(emptyList(), warnings)
        val entry = searchIndexJson(listOf(SearchEntry("p", "t", emptyList(), "x".repeat(19_999) + "\uD83D\uDE00")))
        assertTrue(Json.parseToJsonElement(entry).jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.length == 19_999)
        assertTrue(out.resolve("search-index.json").exists())
    }

    @Test
    fun relativeNonNormalizedOutDirWorks() {
        Files.createDirectories(Path.of("build/tmp-rel"))
        val out = Path.of("build/tmp-rel/../tmp-rel-out")
        try {
            assertEquals(emptyList(), buildSite("docs", fixture(), out, null))
            assertEquals(emptyList(), checkLinks(out))
        } finally {
            out.toFile().deleteRecursively()
        }
    }

    @Test
    fun dangerousUrlSchemesAreBlanked() {
        for (u in listOf("data:text/html,hi", "vbscript:x", "javascript:x", "java\tscript:x", "file:///etc/passwd")) {
            val html = renderMarkdown("[d](<$u>)")
            assertTrue(html.contains("""href="""""), "$u: $html")
        }
        assertTrue(renderMarkdown("[m](mailto:a@b.c)").contains("mailto:a@b.c"))
        assertTrue(renderMarkdown("![i](data:image/png;base64,AAAA)").contains("""src="""""))
        assertTrue(renderMarkdown("![i](pic.png)").contains("""src="pic.png""""))
    }

    @Test
    fun searchIndexRoundTripsSpecialCharacters() {
        val text = "q\" b\\ n\n sep\u2028 end"
        val json = searchIndexJson(listOf(SearchEntry("a.html", text, listOf(text), text)))
        val o = Json.parseToJsonElement(json).jsonArray.single().jsonObject
        assertEquals(text, o["title"]!!.jsonPrimitive.content)
        assertEquals(text, o["text"]!!.jsonPrimitive.content)
        assertEquals(text, o["headings"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun imagesAreCopiedAndCheckedAndUnknownOptionsFail() {
        val src = copyFixture()
        src.resolve("guide/pic.png").toFile().writeBytes(byteArrayOf(1, 2, 3))
        src.resolve("guide/configure.md").toFile().appendText("\n![ok](pic.png) ![bad](missing.png)\n")
        val (out, warnings) = build(src)
        assertTrue(out.resolve("guide/pic.png").exists())
        assertEquals(1, warnings.size, warnings.toString())
        assertTrue("missing.png" in warnings.single())
        assertFalse(out.resolve("SUMMARY.md").exists())
    }

    @Test
    fun unknownOptionsAreRejected() {
        assertEquals("docs", parseArgs(arrayOf("build", "--site", "docs"))["site"])
        val e = assertFailsWith<IllegalArgumentException> { parseArgs(arrayOf("build", "--sitee", "docs")) }
        assertTrue("--sitee" in e.message!!)
    }

    @Test
    fun outDirInsideSrcDoesNotNestOnRebuild() {
        val src = copyFixture()
        src.resolve("guide/pic.png").toFile().writeBytes(byteArrayOf(1))
        val out = src.resolve("dist")
        assertEquals(emptyList(), buildSite("docs", src, out, null))
        assertEquals(emptyList(), buildSite("docs", src, out, null))
        assertTrue(out.resolve("guide/pic.png").exists())
        assertFalse(out.resolve("dist").exists(), "output nested inside itself")
    }

    @Test
    fun dataSrcAttributesAreNotChecked() {
        val src = copyFixture()
        src.resolve("introduction.md").toFile().appendText("\n")
        val out = Files.createTempDirectory("polar-site-out")
        assertEquals(emptyList(), buildSite("docs", src, out, null))
        out.resolve("extra.html").toFile().writeText("""<p><i data-src="nowhere.png" data-href="x.html">a</i></p>""")
        assertEquals(emptyList(), checkLinks(out))
    }

    @Test
    fun noLinkInsideSummary() {
        val (out, _) = build(fixture())
        val html = out.resolve("guide/install.html").readText()
        assertTrue(Regex("<summary>(?:(?!</summary>).)*<a[ >]").find(html) == null, "link inside summary")
        assertTrue(html.contains("""<summary>Install</summary><ul><li><a href="/guide/install.html" aria-current="page">Install</a>"""), html.take(2000))
    }
}
