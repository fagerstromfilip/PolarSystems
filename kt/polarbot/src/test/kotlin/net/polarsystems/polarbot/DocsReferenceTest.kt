package net.polarsystems.polarbot

import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.polarbot.config.CONFIG_SECTIONS
import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.config.ConfigException
import net.polarsystems.polarbot.config.THREAT_SOURCE_KEYS
import net.polarsystems.polarbot.db.DEFAULT_LOG_LEVEL
import net.polarsystems.polarbot.db.PUNISHMENT_RETENTION_SECS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of the Rust `docs_reference` tests (R4-3): the Kotlin definitions reproduce the checked-in pages byte for byte. */
class DocsReferenceTest {
    @TempDir
    lateinit var tmp: Path

    /**
     * Writes the pages with `POLAR_UPDATE_DOCS=1`, otherwise fails if any checked-in page differs from what the code
     * says (the generated version is left under `build/docs-reference/` for a diff). Linux only, as in Rust.
     */
    @Test
    fun referencePagesMatchTheCode() {
        if (!System.getProperty("os.name").lowercase().contains("linux")) return
        val dir = repoRoot.resolve(REFERENCE_DIR)
        val update = System.getenv(UPDATE_ENV) == "1"
        val stale = mutableListOf<String>()
        val scratch = repoRoot.resolve("kt/polarbot/build/docs-reference").also(Files::createDirectories)
        for ((file, content) in pages(tmp)) {
            val path = dir.resolve(file)
            if (update) {
                Files.createDirectories(dir)
                path.writeText(content)
                continue
            }
            val existing = runCatching { path.readText() }.getOrNull()
            if (existing != content) {
                stale += file
                scratch.resolve(file).writeText(content)
            }
        }
        assertTrue(
            stale.isEmpty(),
            "reference pages out of date: $stale in $REFERENCE_DIR (Kotlin output in kt/polarbot/build/docs-reference). " +
                "A difference is a parity bug in the Kotlin bot unless ruled otherwise.",
        )
    }

    @Test
    fun configKeysAreComplete() {
        val documented = configKeys().map { it.key }.toSortedSet()
        val actual = CONFIG_SECTIONS.flatMap { (section, keys) -> keys.map { "$section.$it" } }.toSortedSet()
        assertEquals(actual, documented, "configKeys() must cover every config field")
        assertEquals(listOf("discord", "database", "log", "scanner", "web", "internal_api", "manager", "links", "dns_health"), CONFIG_SECTIONS.keys.toList())
        assertEquals(listOf("name", "url"), THREAT_SOURCE_KEYS, "update the threatlists/adultlists descriptions")
        // Every key is mentioned in the example file.
        for (k in configKeys()) assertTrue(k.key.substringAfter('.') in EXAMPLE_CONFIG, "${k.key} missing in config.example.toml")
    }

    @Test
    fun documentedConfigRulesHold() {
        fun ok(s: String) = runCatching { Config.fromToml(s) }.isSuccess
        assertTrue(ok("[scanner]\nrefresh_hours = 1") && ok("[scanner]\nrefresh_hours = 720"))
        assertTrue(!ok("[scanner]\nrefresh_hours = 0") && !ok("[scanner]\nrefresh_hours = 721"))
        assertTrue(ok("[scanner]\nmax_list_bytes = 1073741824"))
        assertFalse(ok("[scanner]\nmax_list_bytes = 1073741825"))
        val long = "x".repeat(65)
        assertFalse(ok("[[scanner.threatlists]]\nname = \"$long\"\nurl = \"https://e.com/l\""))
        for (key in listOf("token", "secret", "password", "api_key", "TOKEN")) {
            assertFailsWith<ConfigException>(key) { Config.fromToml("[x]\n$key = 1") }
        }
        assertEquals(64L * 1024 * 1024, Config().scanner.maxListBytes.toLong())
        assertEquals(2, DEFAULT_LOG_LEVEL)
    }

    @Test
    fun credentialsMatchTheUnitAndTheCode() {
        val documented = credentials().map { it.name }.toSortedSet()
        val unit = unitCredentials().map { it.first }.toSortedSet()
        // `polarmanager_token` comes from the drop-in `deploy/polarmanager/install.sh` writes, not from the unit.
        assertEquals(documented - "polarmanager_token", unit, "credentials() vs deploy/polarbot-jvm.service")
        assertEquals(documented, secretsReadInCode().toSortedSet(), "credentials() vs the secrets the Kotlin bot reads")
        for ((name, path) in unitCredentials()) {
            assertEquals("/etc/polarbot/$name.cred", path)
            assertTrue("--name=$name" in INSTALL_SH, name)
        }
    }

    @Test
    fun filesMatchInstallScriptAndUnit() {
        // install.sh names every path after the instance; the default instance is `polarbot`.
        assertTrue("\nN=polarbot\n" in INSTALL_SH)
        val install = INSTALL_SH.replace("\$ETC", "/etc/polarbot").replace("\$OPT", "/opt/polarbot").replace("\$N", "polarbot")
        for (needle in listOf(
            "/var/lib/private/polarbot/polarbot.db", "/var/backups/polarbot", "/opt/polarbot/polarbot.jar.prev",
            "tail -n +11", "/etc/polarbot/config.toml", "/etc/systemd/system/polarbot.service",
        )) {
            assertTrue(needle in install, "install.sh: $needle")
        }
        for (needle in listOf(
            "-jar /opt/polarbot/polarbot.jar --config /etc/polarbot/config.toml", "StateDirectory=polarbot",
            "DynamicUser=yes", "StateDirectoryMode=0700",
        )) {
            assertTrue(needle in UNIT, "polarbot-jvm.service: $needle")
        }
        assertEquals(Path.of("/var/lib/polarbot/polarbot.db"), Config().database.path)
    }

    @Test
    fun everyTableIsDocumented() {
        val docs = tableDocs().map { it.name }.toSortedSet()
        val actual = schema(tmp).map { it.first }.toSortedSet()
        assertEquals(actual, docs, "tableDocs() must cover every table")
        assertEquals(180L * 86_400, PUNISHMENT_RETENTION_SECS)
    }

    @Test
    fun exitCodesMatch() {
        assertEquals(78, EXIT_CONFIG)
        assertTrue("RestartPreventExitStatus=78" in UNIT)
        assertTrue("Restart=on-failure" in UNIT)
        assertTrue("RestartSec=5" in UNIT)
        assertTrue("StartLimitBurst=5" in UNIT && "StartLimitIntervalSec=600" in UNIT)
        assertTrue("exitProcess(2)" in repoRoot.resolve("kt/polarbot/src/main/kotlin/net/polarsystems/polarbot/Main.kt").readText())
        for (bit in PRIVILEGED_BITS) assertTrue(bit in kotlinIntentBits(), "privileged intent $bit")
    }

    @Test
    fun everyCommandIsOnThePage() {
        val page = commandsPage()
        for (c in registered()) {
            val heading = if (c.type == Command.Type.SLASH) "\n## /${c.name}\n" else "\n## Message command: ${c.name}\n"
            assertTrue(heading in page, c.name)
            if (c is SlashCommandData) {
                for ((sub, _, _) in subcommandsOf(Opt(c.toData()).options)) assertTrue("\n### /${c.name} $sub\n" in page, "${c.name} $sub")
            }
        }
        assertFalse("help-" in page, "untranslated help key")
    }

    @Test
    fun markdownHelpersEscape() {
        assertEquals("a\\|b<br>&lt;c&gt;", cell("a|b\n<c>"))
        assertEquals("x `<a>` &lt;b&gt;", cell("x `<a>` <b>"))
        assertEquals("`` a`b ``", code("a`b"))
        assertEquals("analyze-with-polarbot", slug("Analyze with PolarBot"))
        assertEquals("guild_oauth", slug("guild_oauth"))
    }
}
