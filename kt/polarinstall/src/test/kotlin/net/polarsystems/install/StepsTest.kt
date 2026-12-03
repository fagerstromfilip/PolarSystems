package net.polarsystems.install

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StepsTest {
    private val stage = Paths.get("/stage")
    private val linux = Platform(Os.LINUX, "x64")
    private fun s(vararg p: String) = p.fold(stage) { a, b -> a.resolve(b) }.toString()

    @Test
    fun linuxRecommended() {
        val steps = installSteps(linux, setOf(Component.POLARBOT, Component.TESSERACT), stage, isRoot = false)
        assertEquals(
            listOf(
                listOf("sudo", "/bin/bash", s("deploy/linux/deps.sh"), "--java", "--tesseract", "--jre", s("jre")),
                listOf("sudo", "/bin/bash", s("deploy/install.sh"), "--no-oauth", "--token-file", "@TOKEN_FILE@"),
            ),
            steps.map { it.command },
        )
        assertEquals(listOf(false, true), steps.map { it.needsToken })
    }

    @Test
    fun gamesImplyManagerAndRunTheGameScripts() {
        val steps = installSteps(linux, setOf(Component.MINECRAFT, Component.STORMWORKS), stage, isRoot = false)
        assertEquals(
            listOf(
                "Install Java and system dependencies", "Install PolarManager", "Install the Minecraft server (Paper)",
                "Install PolarBridge", "Connect the Minecraft server to PolarManager", "Restart the Minecraft server if it is running", "Set up the Stormworks server and PolarScript",
            ),
            steps.map { it.description },
        )
        assertEquals(listOf("sudo", "/bin/bash", s("deploy/games/install-paper.sh"), "--no-start", "--jre", s("jre")), steps[2].command)
        assertEquals(s("polarbridge"), steps[3].command.last())
        assertTrue(steps.none { "--accept-eula" in it.command || it.needsToken })
    }

    @Test
    fun linuxRootOmitsSudoAndNoTesseractFlag() {
        val steps = installSteps(linux, setOf(Component.POLARBOT), stage, isRoot = true)
        assertEquals(listOf("/bin/bash", s("deploy/linux/deps.sh"), "--java", "--jre", s("jre")), steps[0].command)
    }

    @Test
    fun linuxManagerOnlyHasNoBotStep() {
        val steps = installSteps(linux, setOf(Component.POLARMANAGER), stage, isRoot = false)
        assertEquals(listOf("Install Java and system dependencies", "Install PolarManager"), steps.map { it.description })
        assertTrue(steps.none { it.needsToken })
        assertEquals(emptyList(), installSteps(Platform(Os.MAC, "aarch64"), emptySet(), stage, isRoot = false))
        assertEquals(emptyList(), installSteps(linux, emptySet(), stage, isRoot = false))
    }

    @Test
    fun linuxWithManager() {
        val steps = installSteps(linux, setOf(Component.POLARBOT, Component.POLARMANAGER), stage, isRoot = false)
        assertEquals(3, steps.size)
        assertEquals(
            listOf(
                "sudo", "/bin/bash", s("deploy/polarmanager/install.sh"),
                "--config-template", s("deploy/polarmanager/config-standalone.toml"),
            ),
            steps[2].command,
        )
    }

    @Test
    fun macos() {
        val steps = installSteps(Platform(Os.MAC, "aarch64"), setOf(Component.POLARBOT), stage, isRoot = false)
        assertEquals(
            listOf(listOf("sudo", "/bin/bash", s("deploy/macos/install.sh"), "--jre", s("jre"), "--token-file", "@TOKEN_FILE@")),
            steps.map { it.command },
        )
    }

    @Test
    fun windowsUsesBypass() {
        val steps = installSteps(Platform(Os.WINDOWS, "x64"), setOf(Component.POLARBOT), stage, isRoot = false)
        val c = steps.single().command
        assertEquals(listOf("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File"), c.take(5))
        assertEquals(listOf("-Jre", s("jre"), "-TokenFile", "@TOKEN_FILE@"), c.takeLast(4))
        assertFalse("sudo" in c)
    }

    @Test
    fun planHidesTokenPath() {
        val tmp = System.getProperty("java.io.tmpdir")
        val text = renderPlan(installSteps(linux, setOf(Component.POLARBOT), Paths.get(tmp, "stage"), isRoot = false))
            .replace(Paths.get(tmp, "stage").toString(), "<stage>")
        assertTrue(text.contains("<token file>"))
        assertFalse(text.contains(tmp))
        assertFalse(text.contains("@TOKEN_FILE@"))
        assertTrue(text.startsWith("# "))
    }

    @Test
    fun uninstallPurge() {
        val steps = uninstallSteps(linux, purge = true, stageDir = stage, isRoot = false, managerInstalled = true)
        // The removals (each followed by its entry in the list of instances).
        assertEquals(
            listOf(
                listOf("sudo", "/bin/bash", s("deploy/polarmanager/install.sh"), "--uninstall", "--purge"),
                listOf("sudo", "/bin/bash", s("deploy/install.sh"), "--uninstall", "--purge"),
            ),
            steps.map { it.command }.filter { "instances.sh" !in it.joinToString(" ") },
        )
        val noMgr = uninstallSteps(linux, purge = false, stageDir = stage, isRoot = true, managerInstalled = false)
        assertEquals(listOf(listOf("/bin/bash", s("deploy/install.sh"), "--uninstall")), noMgr.map { it.command }.filter { "instances.sh" !in it.joinToString(" ") })
        val win = uninstallSteps(Platform(Os.WINDOWS, "x64"), purge = true, stageDir = stage, isRoot = false)
        assertEquals(listOf("-Uninstall", "-Purge"), win.single().command.takeLast(2))
    }

    @Test
    fun purgeAfterPlainUninstallStillRemovesManager() {
        // A plain uninstall removed the unit but kept /etc/polarmanager.
        val leftConfig: (java.nio.file.Path) -> Boolean = { it.toString() != "/etc/polarmanager" }
        assertTrue(managerPresent(purge = true, notExists = leftConfig))
        assertFalse(managerPresent(purge = false, notExists = leftConfig))
        assertFalse(managerPresent(purge = true, notExists = { true }))
        assertTrue(managerPresent(purge = false, notExists = { false }))
    }
}
