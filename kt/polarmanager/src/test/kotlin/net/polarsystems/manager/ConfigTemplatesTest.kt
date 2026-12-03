package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The config templates shipped under deploy/ must load with the real config loader. */
class ConfigTemplatesTest {
    private val repo: Path = Path.of(System.getProperty("polar.repo"))

    @Test
    fun standaloneTemplateHasOnlyPolarbotAndNoGames() {
        val c = Config.load(repo.resolve("deploy/polarmanager/config-standalone.toml"))
        assertEquals(listOf("polarbot"), c.clients.map { it.name.toString() })
        assertEquals("bot", c.clients[0].kind.wire)
        assertTrue(c.games.isEmpty())
    }

    @Test
    fun exampleWebClientsLoadWhenUncommented() {
        // `##` lines are prose, single-`#` lines are the commented-out clients.
        var inWeb = false
        val text = Files.readAllLines(repo.resolve("kt/polarmanager/config.example.toml")).joinToString("\n") {
            if (it.startsWith("## PolarWeb")) inWeb = true else if (it.isEmpty()) inWeb = false
            if (inWeb && it.startsWith("#") && !it.startsWith("##")) it.removePrefix("#") else it
        }
        val c = Config.fromToml(text)
        val web = c.clients.filter { it.kind == ClientKind.WEB }.associateBy { it.name.value }
        assertEquals(setOf("web", "web-testing"), web.keys)
        assertEquals(setOf(Capability.SERVER_READ, Capability.SERVER_CONTROL, Capability.LINK_CONFIRM, Capability.LINK_REMOVE), web.getValue("web").capabilities.toSet())
        assertEquals(setOf(Capability.SERVER_READ, Capability.LINK_CONFIRM, Capability.LINK_REMOVE), web.getValue("web-testing").capabilities.toSet())
        // `--list-clients` (what install.sh loops over) prints them with kind `web` and no game.
        val listing = clientList(c)
        assertTrue("web\tweb\t-\tclient_web\n" in listing && "web-testing\tweb\t-\tclient_web_testing\n" in listing, listing)
    }
}
