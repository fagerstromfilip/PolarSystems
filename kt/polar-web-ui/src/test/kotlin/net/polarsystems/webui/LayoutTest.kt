package net.polarsystems.webui

import kotlinx.html.InputType
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LayoutTest {
    private val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)
    private fun page(meta: PageMeta = PageMeta(Site.WWW, "Home"), body: kotlinx.html.FlowContent.() -> Unit = {}) =
        renderPage(meta, tr, body)

    @Test
    fun noScriptUnlessPasskeyPage() {
        assertFalse(page().contains("<script"))
        val html = page(PageMeta(Site.ACCOUNT, "Sign in", passkeyScript = true))
        assertEquals(1, Regex("<script").findAll(html).count())
        assertTrue(html.contains("""<script src="/static/webauthn.js" defer>"""))
    }

    @Test
    fun noInlineStyleOrEventHandlers() {
        val html = page(PageMeta(Site.DASH, "Servers", nav = listOf(NavItem("Servers", "/servers", true)),
            banner = Banner(AlertKind.INFO, "Hello"))) {
            alert(AlertKind.ERROR, "x")
            dataTable("Things", listOf("A"), listOf(listOf("b")))
            codeBlock("x")
            badge("ok", BadgeKind.OK)
            formCard("/go", "tok") { field("n", "Name", InputType.text, "off", true, 10, "bad"); primaryButton("Go") }
        }
        assertFalse(html.contains("style="))
        assertFalse(Regex(" on[a-z]+=").containsMatchIn(html))
    }

    @Test
    fun structureAndFooter() {
        val html = page()
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("""<html lang="en">"""))
        assertTrue(html.contains("""href="#main""""))
        assertTrue(html.contains("""<main id="main">"""))
        assertTrue(html.contains("""<a href="https://github.com/fagerstromfilip/PolarSystems">Source code</a>"""))
        assertTrue(html.contains(">Privacy<") && html.contains(">Security<"))
        assertTrue(html.contains("""href="$CSS_PATH""""))
    }

    @Test
    fun titleIsEscaped() {
        val html = page(PageMeta(Site.WWW, "<b>\"x\""))
        assertFalse(html.contains("<b>"))
        assertTrue(html.contains("&lt;b&gt;"))
    }

    @Test
    fun navMarksCurrentPage() {
        val html = page(PageMeta(Site.DOCS, "Docs", nav = listOf(NavItem("A", "/a", true), NavItem("B", "/b"))))
        assertTrue(html.contains("""<a href="/a" aria-current="page">A</a>"""))
        assertFalse(html.contains("""<a href="/b" aria-current"""))
    }

    @Test
    fun fieldAttributesAndError() {
        val html = page {
            formCard("/x", "tok123") {
                field("email", "Email", InputType.email, "email", true, 254, "Enter a valid email.")
                field("code", "Code", InputType.text, "one-time-code", false, 8)
            }
        }
        assertTrue(html.contains("""maxlength="254""""))
        assertTrue(html.contains("""autocomplete="email""""))
        assertTrue(html.contains("""aria-describedby="f-email-error""""))
        assertTrue(html.contains("""id="f-email-error""""))
        assertTrue(html.contains("""name="_csrf""""))
        assertTrue(html.contains("""value="tok123""""))
        val second = html.substringAfter("""for="f-code"""")
        assertFalse(second.contains("aria-describedby"))
    }

    @Test
    fun noCsrfFieldWhenNull() {
        assertFalse(page { formCard("/x", null) { primaryButton("Go") } }.contains("_csrf"))
    }

    @Test
    fun componentsEscapeAndWrap() {
        val html = page {
            alert(AlertKind.ERROR, "<i>x</i>")
            dataTable("Rows", listOf("H"), listOf(listOf("<td>")))
        }
        assertFalse(html.contains("<i>x"))
        assertTrue(html.contains("""class="table-wrap""""))
        assertTrue(html.contains("""role="alert""""))
        assertTrue(html.contains("""role="region"""") && html.contains("""aria-label="Rows""""))
    }

    private fun css(): File {
        val url = LayoutTest::class.java.getResource("/static/polar.css")
        assertNotNull(url, "polar.css must be a classpath resource")
        return File(url.toURI())
    }

    @Test
    fun cssIsSmallAndSelfContained() {
        val f = css()
        assertTrue(f.length() < 30_720, "polar.css is ${f.length()} bytes")
        val text = f.readText()
        assertFalse(text.contains("@import"))
        assertFalse(text.contains("url(http"))
    }

    private fun lum(hex: String): Double {
        val c = (0..2).map { hex.removePrefix("#").substring(it * 2, it * 2 + 2).toInt(16) / 255.0 }
            .map { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
    }

    private fun ratio(a: String, b: String): Double {
        val (x, y) = listOf(lum(a), lum(b)).sortedDescending()
        return (x + 0.05) / (y + 0.05)
    }

    private fun tokens(block: String) =
        Regex("""--([\w-]+):\s*(#[0-9a-fA-F]{6});""").findAll(block).associate { it.groupValues[1] to it.groupValues[2] }

    private fun check(name: String, t: Map<String, String>) {
        fun ok(fg: String, bg: String, min: Double) =
            assertTrue(ratio(t.getValue(fg), t.getValue(bg)) >= min, "$name $fg on $bg is ${ratio(t.getValue(fg), t.getValue(bg))}")
        for (bg in listOf("surface", "bg")) {
            ok("field-border", bg, 3.0)
            for (fg in listOf("text", "muted", "accent", "ok-fg", "danger")) ok(fg, bg, 4.5)
        }
        ok("bg", "text", 4.5) // primary button: bg text on text fill
        ok("on-accent", "accent", 4.5)
        for (k in listOf("info", "ok", "warn", "err")) ok("$k-fg", "$k-bg", 4.5)
        ok("code-fg", "code-bg", 4.5)
    }

    @Test
    fun colourTokensMeetContrast() {
        val text = css().readText()
        val light = tokens(text.substringBefore("@media (prefers-color-scheme: dark)"))
        val auto = tokens(text.substringAfter("@media (prefers-color-scheme: dark)").substringBefore(":root[data-theme=\"dark\"]"))
        val forced = tokens(text.substringAfter(":root[data-theme=\"dark\"]").substringBefore("*, *::before"))
        assertEquals(auto, forced, "system-dark and forced-dark tokens must match")
        check("light", light)
        check("dark", light + forced)
    }

    @Test
    fun themeAttributeAndLinks() {
        assertTrue(page().contains("""<html lang="en">"""))
        assertFalse(page().contains("/theme?"))
        val meta = PageMeta(Site.WWW, "Home", theme = "dark", accountBase = "https://account.example", pageUrl = "https://www.example/a b?x")
        val html = page(meta)
        assertTrue(html.contains("""<html lang="en" data-theme="dark">"""))
        assertTrue(html.contains("""href="https://account.example/theme?set=light&amp;next=https%3A%2F%2Fwww.example%2Fa+b%3Fx""""))
        assertTrue(html.contains("""aria-current="true">Dark<"""))
        assertTrue(html.contains(">Light<") && html.contains(">System<"))
    }
}
