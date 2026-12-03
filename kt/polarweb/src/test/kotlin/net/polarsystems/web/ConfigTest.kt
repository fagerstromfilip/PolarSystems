package net.polarsystems.web

import net.polarsystems.web.config.ConfigException
import net.polarsystems.web.config.loadConfig
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.platform.SecretException
import net.polarsystems.web.platform.readSecret
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {
    private val base = """
        [hosts]
        account = "account.example"
        dash = "dash.example"
        [mail]
        from_noreply = "a@example"
        from_security = "s@example"
        account_base_url = "https://account.example"
    """.trimIndent()

    @Test fun `example config parses`() {
        val c = loadConfig(Path.of(System.getProperty("polarweb.example")))
        assertEquals("account.polarsystems.net", c.hosts.account)
        assertNull(c.hosts.docs)
        assertNull(c.bot)
        assertTrue(c.bind.address.isLoopbackAddress)
    }

    @Test fun `minimal config uses defaults and keeps hosts`() {
        val c = parseConfig(base)
        assertEquals("account.example", c.hosts.account)
        assertEquals(25, c.mail.smtpPort)
        assertEquals(false, c.testing)
    }

    @Test fun `unknown key fails`() {
        assertFailsWith<ConfigException> { parseConfig("$base\n[server]\nbogus = 1") }
        assertFailsWith<ConfigException> { parseConfig("$base\nextra = 1") }
    }

    private fun assertSecretRefused(extra: String, leak: String? = null) {
        val e = assertFailsWith<ConfigException> { parseConfig("$base\n$extra") }
        assertTrue("secret-looking key" in e.message!!, e.message)
        if (leak != null) assertTrue(leak !in e.message!!)
    }

    @Test fun `secret-named key is refused anywhere without echoing the value`() {
        assertSecretRefused("[manager]\nclient_name = \"w\"\ncan_control = false\ntoken = \"hunter2\"", "hunter2")
        for (k in listOf("secret", "password", "api_key", "Token", "API_KEY")) assertSecretRefused("[server]\n$k = \"x\"")
        assertSecretRefused("[[x]]\nname = \"a\"\n[[x]]\nPassword = \"x\"")
    }

    @Test fun `bad host names fail`() {
        for (h in listOf("a.example:8443", "a.example.", "A.example", "a b", "-a.example", "")) {
            assertFailsWith<ConfigException> { parseConfig(base.replace("\"dash.example\"", "\"$h\"")) }
        }
    }

    @Test fun `non-loopback bind fails`() {
        assertFailsWith<ConfigException> { parseConfig("[server]\nbind = \"0.0.0.0:8090\"\n$base") }
    }

    @Test fun `missing hosts or mail fails and duplicate hosts fail`() {
        assertFailsWith<ConfigException> { parseConfig("") }
        assertFailsWith<ConfigException> { parseConfig(base.replace("dash.example", "account.example")) }
    }

    @Test fun `optional tables parse`() {
        val c = parseConfig(
            "$base\n[bot]\nsocket = \"/run/b.sock\"\n[manager]\nclient_name = \"polarweb\"\ncan_control = true\n" +
                "[discord]\nclient_id = \"1\"\nredirect_uri = \"https://x/cb\"",
        )
        assertEquals("/run/b.sock", c.bot!!.socket.toString())
        assertEquals("ws://127.0.0.1:8080/v1/ws", c.manager!!.url)
        assertEquals("https://discord.com/api/v10", c.discord!!.apiBase)
    }

    @Test fun `secrets read from credentials dir, env only in dev`() {
        val dir = Files.createTempDirectory("creds")
        Files.writeString(dir.resolve("pepper"), "abc\n")
        assertContentEquals("abc\n".toByteArray(), readSecret("pepper", dir, false) { null })
        Files.write(dir.resolve("big"), ByteArray(65 * 1024) { 'x'.code.toByte() })
        assertTrue("too large" in assertFailsWith<SecretException> { readSecret("big", dir, false) { null } }.message!!)
        assertContentEquals("e".toByteArray(), readSecret("session_key", dir, true) { if (it == "POLARWEB_SESSION_KEY") "e" else null })
        val e = assertFailsWith<SecretException> { readSecret("session_key", dir, false) { "leak" } }
        assertTrue("leak" !in e.message!!)
        assertFailsWith<SecretException> { readSecret("../x", dir, true) { "v" } }
    }

    @Test fun `a testing site cannot control game servers`() {
        assertFailsWith<ConfigException> { parseConfig("$base\n[server]\ntesting = true\n[manager]\nclient_name = \"w\"\ncan_control = true") }
        parseConfig("$base\n[server]\ntesting = true\n[manager]\nclient_name = \"w\"\ncan_control = false")
    }

    private fun managerWith(url: String) = parseConfig("$base\n[manager]\nurl = \"$url\"\nclient_name = \"w\"\ncan_control = false")

    @Test fun `manager url must be wss or plain ws to loopback`() {
        for (ok in listOf("ws://127.0.0.1:8080/v1/ws", "ws://localhost/x", "ws://[::1]:8080/x", "wss://manager.example/v1/ws")) managerWith(ok)
        for (bad in listOf("ws://evil.example/x", "ws://10.0.0.5:8080/x", "ws://127.0.0.1@evil.example/x", "wss://user:pw@manager.example/x",
            "ws://localhost.evil.example/x", "http://127.0.0.1/x", "ws:///x", "ws://127.0.0.1 evil/x", "file:///etc/passwd"))
            assertFailsWith<ConfigException>(bad) { managerWith(bad) }
    }
}
