package net.polarsystems.web

import net.polarsystems.web.platform.SecretNames
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeployFilesTest {
    // Gradle runs tests in kt/polarweb.
    private val repo = File(System.getProperty("user.dir")).parentFile.parentFile
    private fun file(path: String) = File(repo, path).also { assertTrue(it.isFile, "missing $path") }
    private fun lines(path: String) = file(path).readLines()

    /** The secrets Main.kt reads: `audit_key` is the one name Main spells out itself. */
    private val secrets = setOf(
        SecretNames.SESSION_KEY, SecretNames.DEVICE_KEY, "audit_key", SecretNames.PEPPER, SecretNames.TOTP_KEY,
        SecretNames.BOT_API_KEY, SecretNames.MANAGER_TOKEN, SecretNames.DISCORD_CLIENT_SECRET,
    )

    @Test
    fun unitsLoadExactlyTheSecretsMainReads() {
        for (unit in listOf("polarweb")) {
            val dir = unit
            val creds = lines("deploy/polarweb/$unit.service").filter { it.startsWith("LoadCredentialEncrypted=") }
            val names = creds.map { it.substringAfter("=").substringBefore(":") }
            assertEquals(secrets, names.toSet(), unit)
            assertEquals(secrets.size, names.size, "$unit lists a credential twice")
            creds.forEach { assertTrue(it.endsWith(":/etc/$dir/${it.substringAfter("=").substringBefore(":")}.cred"), it) }
        }
    }

    @Test
    fun unitsAreHardened() {
        for (unit in listOf("polarweb")) {
            val u = lines("deploy/polarweb/$unit.service")
            for (line in listOf(
                "NoNewPrivileges=yes", "ProtectSystem=strict", "ProtectHome=yes", "PrivateTmp=yes", "CapabilityBoundingSet=",
                "RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX", "SupplementaryGroups=polarweb-bot",
                "User=polarweb", "RestartPreventExitStatus=78",
            )) assertTrue(line in u, "$unit: $line")
            assertTrue(u.none { it.startsWith("DynamicUser=yes") || it.startsWith("MemoryDenyWriteExecute=yes") }, unit)
            assertEquals(1, u.count { it.startsWith("ExecStart=/usr/bin/java ") })
            assertTrue(u.any { it.startsWith("ExecStart=") && "-Djdk.lang.Process.launchMechanism=VFORK" in it }, unit)
        }
        assertTrue("StateDirectory=polarweb" in lines("deploy/polarweb/polarweb.service"))
    }

    @Test
    fun nginxConfigsProxyOnlyTheirPort() {
        for ((host, port) in listOf("account.example.org" to 8790, "dash.example.org" to 8790)) {
            val full = lines("deploy/nginx/sites/$host.conf")
            assertEquals(listOf("proxy_pass http://127.0.0.1:$port;"), full.map { it.trim() }.filter { it.startsWith("proxy_pass") }, host)
            assertTrue(full.any { it.trim() == "access_log off;" }, host)
            assertTrue(full.any { it.trim().startsWith("limit_req_zone \$binary_remote_addr zone=") && it.endsWith(":10m rate=10r/s;") }, host)
            assertTrue(lines("deploy/nginx/sites/$host.bootstrap.conf").none { it.contains("proxy_pass") }, host)
        }
    }

    @Test
    fun configTemplatesMatchTheUnits() {
        assertTrue(lines("deploy/polarweb/config.toml").contains("bind = \"127.0.0.1:8790\""))
        // It parses with the real loader (no secrets, no unknown keys).
        net.polarsystems.web.config.loadConfig(file("deploy/polarweb/config.toml").toPath())
    }

    @Test
    fun everyPageInSummaryExists() {
        val src = File(repo, "docs/site/src")
        val links = Regex("\\]\\(([^)]+\\.md)\\)").findAll(File(src, "SUMMARY.md").readText()).map { it.groupValues[1] }.toList()
        assertTrue(links.size > 20)
        for (l in links) assertTrue(File(src, l).isFile, "SUMMARY.md links to a missing page: $l")
    }
}
