package net.polarsystems.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/** axe-core (a test resource, never served) reports no WCAG 2.2 AA violation, in light and dark, on a phone and a desktop. */
class A11yTest {
    companion object {
        private val AXE = A11yTest::class.java.getResourceAsStream("/axe.min.js")!!.use { it.readBytes().decodeToString() }

        /**
         * Violations in markup that comes from outside the design system and is reported, not fixed, here: the docs navigation
         * puts a link inside `<summary>` (`navEntry` in polar-site's Build.kt). Delete the entry when that is fixed.
         */
        private val KNOWN = mapOf("docs-commands" to setOf("nested-interactive"))

        @JvmStatic fun cases(): Stream<Arguments> =
            ENGINES.flatMap { e -> listOf(375, 1280).flatMap { w -> listOf(false, true).flatMap { dark -> PAGES.map { p -> Arguments.of(e, w, dark, p) } } } }.stream()

        private const val RUN = """() => axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'] } })
            .then(r => r.violations.map(v => v.id + ': ' + v.help + ' (' + v.nodes.length + ') ' + v.nodes.slice(0, 4).map(n => n.target.join(' ') + ' [' + (n.any.concat(n.all, n.none).map(c => c.message).join('; ')) + ']').join(' | ')))"""
    }

    @ParameterizedTest(name = "{0} {1}px dark={2} {3}")
    @MethodSource("cases")
    fun `axe finds no violation`(engine: String, width: Int, dark: Boolean, p: SitePage) {
        Env.context(engine, width, 900, dark, state = if (p.signedIn) Session.state else null).use { ctx ->
            val page = ctx.newPage()
            Session.open(page, p)
            // `evaluate` is not subject to the page's CSP, which has no script-src and stays as it is.
            page.evaluate(AXE)
            @Suppress("UNCHECKED_CAST")
            val all = page.evaluate(RUN) as List<String>
            val violations = all.filterNot { v -> KNOWN[p.name].orEmpty().any { v.startsWith("$it:") } }
            if (violations.size != all.size) System.err.println("KNOWN, not fixed here: ${p.name}: ${all - violations.toSet()}".take(300))
            assertEquals(emptyList<String>(), violations, "${p.name} in $engine, ${if (dark) "dark" else "light"}, $width px")
        }
    }
}
