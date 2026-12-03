package net.polarsystems.polarbot

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeployFilesTest {
    private fun deployFile(name: String) = File(System.getProperty("polar.repo"), "deploy/$name").readLines()

    @Test
    fun jvmUnitIsHardenedAndStartsTheJar() {
        val jvm = deployFile("polarbot-jvm.service")
        // Hardening that must not be lost (the unit is no longer compared with a Rust twin).
        for (line in listOf(
            "DynamicUser=yes", "NoNewPrivileges=yes", "CapabilityBoundingSet=", "ProtectSystem=strict", "ProtectHome=yes",
            "PrivateTmp=yes", "PrivateDevices=yes", "RestrictSUIDSGID=yes", "LockPersonality=yes",
            "SystemCallFilter=@system-service", "SystemCallErrorNumber=EPERM",
        )) assertTrue(line in jvm, line)
        assertTrue(jvm.none { it.startsWith("MemoryDenyWriteExecute=") })
        assertEquals(1, jvm.count { it.startsWith("ExecStart=") })
        val exec = jvm.single { it.startsWith("ExecStart=") }
        assertTrue(exec.startsWith("ExecStart=/usr/bin/java "), exec)
        assertTrue(exec.contains("-XX:MaxRAMPercentage=50"), exec)
        assertTrue(exec.contains("-Djava.awt.headless=true"), exec)
        assertTrue(exec.contains("-Djdk.lang.Process.launchMechanism=VFORK"), exec)
        // install.sh rewrites these prefixes per instance; they must be present to be rewritten.
        assertTrue(exec.contains(" /opt/polarbot/polarbot.jar "), exec)
        assertTrue(exec.contains(" /etc/polarbot/config.toml"), exec)
        jvm.filter { it.startsWith("LoadCredentialEncrypted=") }.forEach { assertTrue(it.contains(":/etc/polarbot/"), it) }
        assertTrue(exec.endsWith(" -jar /opt/polarbot/polarbot.jar --config /etc/polarbot/config.toml"), exec)
    }

    @Test
    fun installScriptHintsAtTesseractWithoutFailingForIt() {
        val install = deployFile("install.sh")
        val at = install.indexOfFirst { it.contains("[[ ! -x /usr/bin/tesseract ]]") }
        assertTrue(at >= 0, "no tesseract check")
        // An optional feature: a hint (inside an `if`, so `set -e` cannot end the script), never `exit` or an error stream.
        val block = install.drop(at).joinToString("\n")
        assertTrue(block.contains("apt install tesseract-ocr"))
        assertTrue(block.lines().none { it.trim().startsWith("exit") || it.contains(">&2") })
        assertTrue(install[at].trimStart().startsWith("if "), install[at])
    }
}
