package net.polarsystems.site

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Builds the real www, docs and get sources. Terminology is checked by `:polar-web-ui:checkTerms`. */
class RealSitesTest {
    private val root: Path = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }.toPath()

    private fun build(site: String, src: Path): Pair<Path, List<String>> {
        val out = Files.createTempDirectory("polar-site-real-$site")
        return out to buildSite(site, src, out, "https://$site.example.com")
    }

    @Test
    fun wwwBuildsWithoutWarnings() {
        val (out, warnings) = build("www", root.resolve("site/www"))
        assertEquals(emptyList(), warnings)
        for (p in listOf("index.html", "polarbot.html", "game-servers.html", "polarinstall.html",
            "privacy.html", "security.html", "contact.html")) {
            assertTrue(out.resolve(p).exists(), "missing $p")
        }
        assertTrue(out.resolve("index.html").readText().contains("https://github.com/fagerstromfilip/PolarSystems"))
    }

    @Test
    fun getBuildsWithoutWarnings() {
        val (out, warnings) = build("get", root.resolve("site/get"))
        assertEquals(emptyList(), warnings)
        assertTrue(out.resolve("index.html").readText().contains("install.sh"))
    }

    @Test
    fun docsBuildsWithoutWarnings() {
        // Staged like the docs build: the changelog page is the repository's CHANGELOG.md.
        val src = Files.createTempDirectory("polar-site-real-docs-src")
        root.resolve("docs/site/src").toFile().copyRecursively(src.toFile())
        root.resolve("CHANGELOG.md").toFile().copyTo(src.resolve("changelog.md").toFile(), overwrite = true)
        val (out, warnings) = build("docs", src)
        assertEquals(emptyList(), warnings)
        assertTrue(out.resolve("changelog.html").readText().contains("Unreleased"))
        assertTrue(!src.resolve("changelog.md").readText().contains("{{#"))
    }
}
