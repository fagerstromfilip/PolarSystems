package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.manager.config.ConfigException
import net.polarsystems.manager.config.isGameUnit
import net.polarsystems.manager.platform.SecretException
import net.polarsystems.manager.platform.readSecret
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports of the tests in `config.rs`, `platform.rs` and `main.rs`. */
class ConfigTest {
    private val example: Path = Path.of(System.getProperty("polar.repo")).resolve("kt/polarmanager/config.example.toml")

    @TempDir
    lateinit var tmp: Path

    @Test
    fun exampleConfigIsValid() {
        val c = Config.load(example)
        assertEquals(3, c.clients.size)
        assertEquals(2, c.games.size)
        assertTrue(c.server.bind.address.isLoopbackAddress)
        assertEquals("polar-game@mc1.service", c.games[0].unitName)
    }

    @Test
    fun backupDirIsAnAbsolutePathAndTheNumbersAreChecked() {
        assertEquals(Path.of("/var/backups/polarsystems"), Config.fromToml("").backupDir)
        assertEquals(Path.of("/srv/polar-backups"), Config.fromToml("[backup]\ndir = \"/srv/polar-backups\"\nmax_total = 30\nreserve_gb = 8\n").backupDir)
        for (bad in listOf("dir = \"relative\"", "dir = \"/srv/../etc\"", "dir = \"/a b\"", "dir = 3", "max_total = 0", "max_total = 91", "reserve_gb = -1")) {
            assertFailsWith<ConfigException>(bad) { Config.fromToml("[backup]\n$bad\n") }
        }
    }

    @Test
    fun emptyConfigUsesDefaults() {
        val c = Config.fromToml("")
        assertEquals("/127.0.0.1:8080", c.server.bind.toString())
        assertEquals(70, c.scan.blockThreshold)
        assertTrue(c.clients.isEmpty())
    }

    private fun err(s: String) = assertFailsWith<ConfigException> { Config.fromToml(s) }.message!!

    @Test
    fun rejectsUnknownFieldsAndSecrets() {
        assertTrue("unknown field" in err("[server]\nbogus = 1"))
        val e = err("[[clients]]\nname = \"x\"\ntoken = \"supersecretvalue\"")
        assertTrue("secret-looking key" in e, e)
        assertFalse("supersecretvalue" in e)
        assertFalse("supersecretvalue" in err("[server]\nbind = \"supersecretvalue\""))
    }

    @Test
    fun rejectsPublicBindWithoutOptIn() {
        assertTrue("loopback" in err("[server]\nbind = \"0.0.0.0:8080\""))
        Config.fromToml("[server]\nbind = \"10.8.0.1:8080\"\nallow_non_loopback = true")
    }

    private val game = "[[games]]\nid = \"mc1\"\nkind = \"minecraft\"\n"

    @Test
    fun rejectsBadClients() {
        fun client(extra: String) = "$game[[clients]]\nname = \"pc\"\nkind = \"polarcraft\"\ntoken_credential = \"pc_token\"\n$extra"
        assertTrue("needs `game`" in err(client("capabilities = []")))
        assertTrue("not allowed" in err(client("capabilities = [\"server_control\"]\ngame = \"mc1\"")))
        assertTrue("unknown game" in err(client("capabilities = []\ngame = \"mc2\"")))
        Config.fromToml(client("capabilities = [\"chat\"]\ngame = \"mc1\""))
        val script = "$game[[clients]]\nname = \"ps\"\nkind = \"polarscript\"\ntoken_credential = \"ps_token\"\ncapabilities = []\ngame = \"mc1\""
        assertTrue("not a Stormworks server" in err(script))
        assertTrue("reserved" in err("[[clients]]\nname = \"polarmanager\"\nkind = \"bot\"\ntoken_credential = \"t\"\ncapabilities = []"))
        assertTrue("token_credential" in err("[[clients]]\nname = \"b\"\nkind = \"bot\"\ntoken_credential = \"../etc\"\ncapabilities = []"))
        assertTrue("not allowed" in err("[[clients]]\nname = \"b\"\nkind = \"admin\"\ntoken_credential = \"t\"\ncapabilities = [\"link_confirm\"]"))
    }

    @Test
    fun rejectsBadGames() {
        assertTrue("duplicate" in err("$game$game"))
        assertTrue("polar-game@" in err("${game}unit = \"sshd.service\""))
        assertTrue("polar-game@" in err("${game}unit = \"polar-game@../x.service\""))
        assertTrue("polkit" in err("${game}unit = \"polar-game@MC1.service\""))
        assertTrue("port" in err("$game[games.health]\nkind = \"tcp\""))
        assertTrue("stormworks" in err("${game}admin_ranks = [\"admin\"]"))
    }

    @Test
    fun gameUnitNames() {
        assertTrue(isGameUnit("polar-game@mc1.service"))
        assertFalse(isGameUnit("polar-game@.service"))
        assertFalse(isGameUnit("polar-game@a.b.service"))
        assertFalse(isGameUnit("polarbot.service"))
        // Exactly the polkit rule: lowercase, starts alphanumeric, at most 32 characters.
        assertTrue(isGameUnit("polar-game@" + "a".repeat(32) + ".service"))
        assertFalse(isGameUnit("polar-game@" + "a".repeat(33) + ".service"))
        assertFalse(isGameUnit("polar-game@MC1.service"))
        assertFalse(isGameUnit("polar-game@-mc1.service"))
        assertFalse(isGameUnit("polar-game@_mc1.service"))
        assertTrue(isGameUnit("polar-game@m_c-1.service"))
        assertFalse(isGameUnit("polar-game@mc1.service\n"))
    }

    // platform.rs

    @Test
    fun envFallbackAndMissing() {
        val env = { k: String -> if (k == "POLARMANAGER_BOT_TOKEN") "abc" else null }
        assertEquals("abc", readSecret("bot_token", null, env))
        val e = assertFailsWith<SecretException> { readSecret("other", null, env) }.message!!
        assertTrue("POLARMANAGER_OTHER" in e, e)
        for (bad in listOf("../x", "", "A", "a.b")) assertFailsWith<SecretException> { readSecret(bad, null) { "x" } }
    }

    @Test
    fun credentialsDirWinsAndStripsNewline() {
        Files.writeString(tmp.resolve("tok"), "fromfile\n")
        val env = { _: String -> "fromenv" }
        assertEquals("fromfile", readSecret("tok", tmp, env))
        assertEquals("fromenv", readSecret("nofile", tmp, env))
    }

    // main.rs

    @Test
    fun parsesConfigFlag() {
        assertEquals(Args(), parseArgs(emptyList()))
        assertEquals(Args(Path.of("a.toml")), parseArgs(listOf("--config", "a.toml")))
        assertEquals(Args(Path.of("b.toml"), true), parseArgs(listOf("--config=b.toml", "--list-clients")))
        assertEquals(Args(listClients = true, json = true), parseArgs(listOf("--list-clients", "--json")))
        assertEquals(Args(listClients = true, plain = true), parseArgs(listOf("--list-clients", "--plain")))
        assertFailsWith<UsageException> { parseArgs(listOf("--config")) }
        assertFailsWith<UsageException> { parseArgs(listOf("--token", "x")) }
    }

    @Test
    fun listsTheExampleConfigClients() {
        assertEquals(
            "polarbot\tbot\t-\tclient_polarbot\nmc1\tpolarcraft\tmc1\tclient_mc1\nstormworks\tpolarscript\tstormworks\tclient_stormworks\n",
            clientList(Config.load(example)),
        )
    }

    @Test
    fun clientTableAndJson() {
        val rows = clientRows(Config.load(example).copy(database = net.polarsystems.manager.config.DatabaseConfig(tmp.resolve("none.db"))))
        val lines = clientTable(rows).lines().filter { it.isNotEmpty() }
        assertTrue(lines[0].startsWith("NAME") && "KIND" in lines[0] && "GAME" in lines[0] && "CONNECTED / LAST SEEN" in lines[0] && lines[0].endsWith("CAPABILITIES"), lines[0])
        assertEquals(4, lines.size)
        val col = lines[0].indexOf("KIND")
        assertTrue(lines.drop(1).all { it.getOrNull(col - 1) == ' ' && it[col] != ' ' }, lines.joinToString("\n"))
        assertTrue("Discord bot" in lines[1] && "Minecraft server (PolarBridge)" in lines[2] && "Stormworks server" in lines[3] && "never connected" in lines[1], lines.joinToString("\n"))
        assertEquals("website", kindWords(net.polarsystems.proto.ClientKind.WEB))
        assertEquals("-", capabilitySummary(emptyList()))
        assertEquals("chat, console", capabilitySummary(listOf(net.polarsystems.proto.Capability.CONSOLE, net.polarsystems.proto.Capability.CHAT, net.polarsystems.proto.Capability.PRESENCE)))
        val json = clientJson(rows)
        assertTrue(json.startsWith("[\n  {\"name\":\"polarbot\",\"kind\":\"bot\",\"kind_label\":\"Discord bot\",\"game\":null,\"connected\":false,\"last_seen\":null,\"capabilities\":["), json)
        assertTrue(json.endsWith("}\n]\n") && "\"game\":\"mc1\"" in json, json)
        assertEquals("[]\n", clientJson(emptyList()))
        val db = tmp.resolve("seen.db")
        val st = net.polarsystems.manager.db.Store.open(db)
        st.audit("polarbot", net.polarsystems.proto.Origin.DISCORD, "client_connected", null, "x", 1_700_000_000)
        st.audit("mc1", net.polarsystems.proto.Origin.MINECRAFT, "client_connected", null, "x", 1_700_000_000)
        st.audit("mc1", net.polarsystems.proto.Origin.MINECRAFT, "client_disconnected", null, "x", 1_700_000_100)
        val seen = clientRows(Config.load(example).copy(database = net.polarsystems.manager.config.DatabaseConfig(db)))
        assertEquals(listOf(true, false, false), seen.map { it.connected })
        assertTrue("connected since 2023-11-14 22:13 UTC" in clientTable(seen) && "last seen 2023-11-14 22:15 UTC" in clientTable(seen) && "never connected" in clientTable(seen))
    }

    @Test
    fun exitCodeForConfigErrorsIs78() = assertEquals(78, EXIT_CONFIG)
}

class ManagerDbTest {
    @org.junit.jupiter.api.io.TempDir
    lateinit var tmp: java.nio.file.Path

    /** The manager's own migrations run through the shared migrator (R5-4) and are recorded like sqlx's. */
    @Test
    fun managerMigrationsApply() {
        val db = net.polarsystems.db.Db.open(tmp.resolve("m.db"), "PolarManager")
        val versions = db.read { c -> c.createStatement().use { s -> s.executeQuery("SELECT version FROM _sqlx_migrations").use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } } } }
        assertEquals(listOf(1L, 2L), versions)
        db.close()
    }
}

class ManagerUnitTest {
    private fun unit(name: String) =
        java.nio.file.Files.readAllLines(java.nio.file.Path.of(System.getProperty("polar.repo")).resolve("deploy/polarmanager/$name"))
            .filter { it.isNotBlank() && !it.startsWith("#") }

    /** The jar's unit keeps its hardening and starts the jar (no MemoryDenyWriteExecute: the JVM needs W+X pages). */
    @Test
    fun jvmUnitIsHardenedAndStartsTheJar() {
        // Hardening that must not be lost (the unit is no longer compared with a Rust twin).
        for (line in listOf(
            "User=polarmanager", "NoNewPrivileges=yes", "CapabilityBoundingSet=", "ProtectSystem=strict", "ProtectHome=yes",
            "PrivateTmp=yes", "PrivateDevices=yes", "RestrictSUIDSGID=yes", "LockPersonality=yes",
            "SystemCallFilter=@system-service", "SystemCallErrorNumber=EPERM",
        )) assertTrue(line in unit("polarmanager-jvm.service"), line)
        assertTrue(unit("polarmanager-jvm.service").none { it.startsWith("MemoryDenyWriteExecute=") })
        val exec = unit("polarmanager-jvm.service").single { it.startsWith("ExecStart=") }
        assertEquals(
            "ExecStart=/usr/bin/java -Djdk.lang.Process.launchMechanism=VFORK -XX:+UseSerialGC -Xss512k -XX:MaxRAMPercentage=50 -jar /opt/polarmanager/polarmanager.jar --config /etc/polarmanager/config.toml",
            exec,
        )
    }
}
