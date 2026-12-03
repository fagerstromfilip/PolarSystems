package net.polarsystems.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

class LayoutTest {
    companion object {
        @JvmStatic fun cases(): Stream<Arguments> = cases(listOf(240, 320, 375, 768, 1280, 2560, 7680))

        @JvmStatic fun footerCases(): Stream<Arguments> = cases(listOf(240, 375, 1280)).filter { (it.get()[2] as SitePage).name == "www-index" }.map { Arguments.of(it.get()[0], it.get()[1]) }

        /** Returns what is wrong with the page: sideways scrolling, anything past the right edge (except in tables and code), small targets. */
        private const val CHECK = """() => {
            const W = window.innerWidth, out = [];
            const desc = e => e.tagName.toLowerCase() + (e.id ? '#' + e.id : '') + (typeof e.className === 'string' && e.className ? '.' + e.className.trim().split(/\s+/).join('.') : '') + ' "' + (e.textContent || '').trim().slice(0, 30) + '"';
            const shown = e => { const r = e.getBoundingClientRect(), cs = getComputedStyle(e); return r.width > 0 && r.height > 0 && cs.visibility !== 'hidden' && cs.display !== 'none'; };
            const root = document.documentElement;
            if (root.scrollWidth > W) out.push('scrollWidth ' + root.scrollWidth + ' > innerWidth ' + W);
            // Inside a box that scrolls sideways (.table-wrap, a table, pre) content may reach past the edge; the box itself may not.
            const scrolls = e => { for (let a = e.parentElement; a && a !== document.body; a = a.parentElement) { const o = getComputedStyle(a).overflowX; if (o === 'auto' || o === 'scroll') return true; } return false; };
            for (const e of document.body.querySelectorAll('*')) {
                if (scrolls(e) || !shown(e)) continue;
                const r = e.getBoundingClientRect();
                if (r.right > W + 0.5) out.push('right edge ' + r.right.toFixed(1) + ' > ' + W + ': ' + desc(e));
            }
            for (const e of document.querySelectorAll('a[href], button, input:not([type=hidden]), select, textarea, summary, [tabindex]:not([tabindex="-1"])')) {
                if (!shown(e)) continue;
                const r = e.getBoundingClientRect();
                if (r.width < 23.5 || r.height < 23.5) out.push('target ' + r.width.toFixed(1) + 'x' + r.height.toFixed(1) + ': ' + desc(e));
            }
            return out;
        }"""
    }

    @ParameterizedTest(name = "{0} {1}px {2}")
    @MethodSource("cases")
    fun `no sideways scroll, nothing past the edge, targets of 24 px`(engine: String, width: Int, p: SitePage) {
        Env.context(engine, width, if (width < 768) 800 else 1024, state = if (p.signedIn) Session.state else null).use { ctx ->
            val page = ctx.newPage()
            val errors = Session.open(page, p)
            @Suppress("UNCHECKED_CAST")
            val problems = page.evaluate(CHECK) as List<String>
            assertEquals(emptyList<String>(), problems.distinct(), "${p.name} at $width px in $engine")
            assertEquals(emptyList<String>(), errors, "console errors (CSP violations among them)")
        }
    }

    @ParameterizedTest(name = "{0} {1}px footer baseline")
    @MethodSource("footerCases")
    fun `footer text and links share a baseline per line`(engine: String, width: Int) {
        Env.context(engine, width, 800).use { ctx ->
            val page = ctx.newPage()
            page.navigate(Env.staticUrl("www", "/"))
            // The bottom of each one-line text's range follows the font's baseline; the same font means equal bottoms on one line.
            @Suppress("UNCHECKED_CAST")
            val bottoms = (page.evaluate("""() => [...document.querySelectorAll('.footer-inner > p, .footer-inner nav:first-of-type a')].map(e => {
                const r = document.createRange(); r.selectNodeContents(e); return r.getBoundingClientRect().bottom; })""") as List<Number>).map { it.toDouble() }
            assertEquals(6, bottoms.size) // the licence line and five links
            for (a in bottoms) for (b in bottoms) {
                val d = Math.abs(a - b)
                assertTrue(d <= 1.5 || d >= 10, "footer baselines differ by $d px at $width px in $engine: $bottoms")
            }
        }
    }
}
