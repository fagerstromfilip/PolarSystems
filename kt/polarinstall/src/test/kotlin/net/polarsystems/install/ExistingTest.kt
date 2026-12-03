package net.polarsystems.install

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExistingTest {
    private val handDeployed = SystemState(
        mapOf(Component.POLARBOT to "/etc/systemd/system/polarbot.service", Component.POLARMANAGER to "/etc/systemd/system/polarmanager.service"),
        emptySet(),
    )

    @Test
    fun handDeployedComponentsAreLeftAloneByDefault() {
        val r = reconcile(setOf(Component.POLARBOT, Component.POLARMANAGER, Component.TESSERACT), handDeployed, adopt = false)
        assertEquals(setOf(Component.TESSERACT), r.install)
        assertEquals(setOf(Component.POLARBOT, Component.POLARMANAGER), r.skipped.keys)
        assertTrue(r.policy.backup.isEmpty())
    }

    @Test
    fun adoptUpdatesInPlaceWithABackup() {
        val r = reconcile(setOf(Component.POLARBOT), handDeployed, adopt = true)
        assertEquals(setOf(Component.POLARBOT), r.install)
        assertEquals(setOf(Component.POLARBOT), r.policy.backup)
        val steps = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy)
        assertTrue(steps.first().description.startsWith("Back up"))
        assertFalse(steps.first { it.description == "Install PolarBot" }.command.contains("--token-file"))
    }

    @Test
    fun whatPolarInstallInstalledIsUpdatedWithoutAdopt() {
        val s = SystemState(handDeployed.found, setOf(Component.POLARBOT))
        assertEquals(setOf(Component.POLARBOT), reconcile(setOf(Component.POLARBOT), s, false).install)
    }

    @Test
    fun aGameIsNotRegisteredInSomebodyElsesManager() {
        val r = reconcile(setOf(Component.MINECRAFT), handDeployed, adopt = false)
        assertEquals(setOf(Component.MINECRAFT), r.install) // the manager is not installed or touched
        assertFalse(r.policy.registerGames)
        val steps = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy)
        assertFalse(steps.any { it.description.startsWith("Connect the Minecraft") || it.description.contains("PolarManager\"") })
        assertFalse(steps.any { it.description == "Install PolarManager" })
    }

    @Test
    fun uninstallOnlyRemovesWhatPolarInstallInstalled() {
        val linux = Platform(Os.LINUX, "x64")
        val none = uninstallSteps(linux, false, Paths.get("/s"), true, managerInstalled = true, ours = emptySet())
        assertEquals(emptyList(), none)
        val bot = uninstallSteps(linux, false, Paths.get("/s"), true, managerInstalled = true, ours = setOf(Component.POLARBOT))
        assertEquals(listOf("Remove PolarBot", "Update the list of instances (PolarBot)"), bot.map { it.description })
        val purged = uninstallSteps(linux, true, Paths.get("/s"), true, managerInstalled = true, ours = setOf(Component.POLARBOT))
        assertEquals(listOf("Remove PolarBot", "Update the list of instances (PolarBot)", "Update the record of what PolarInstall installed"), purged.map { it.description })
    }

    @Test
    fun adoptedComponentsAreNotRecordedAndAForeignGameBlocksTheOther() {
        val r = reconcile(setOf(Component.POLARBOT), handDeployed, adopt = true)
        val steps = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy)
        assertFalse(steps.any { it.description.startsWith("Record") })
        val mc = SystemState(mapOf(Component.MINECRAFT to "/etc/polar-games/mc1.env"), emptySet())
        val g = reconcile(setOf(Component.STORMWORKS), mc, adopt = false)
        assertEquals(setOf(Component.STORMWORKS), g.skipped.keys)
    }

    @Test
    fun updatingAGameKeepsOurExistingManager() {
        val s = SystemState(mapOf(Component.POLARMANAGER to "/etc/systemd/system/polarmanager.service"), setOf(Component.POLARMANAGER))
        val r = reconcile(setOf(Component.MINECRAFT), s, adopt = false)
        assertEquals(setOf(Component.MINECRAFT), r.install)
        assertTrue(r.policy.registerGames)
    }

    @Test
    fun theRecordComesBeforeTheInstallSteps() {
        val r = reconcile(setOf(Component.POLARBOT), SystemState.EMPTY, adopt = false)
        val d = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy).map { it.description }
        assertTrue(d.indexOf("Record what PolarInstall installs") < d.indexOf("Install PolarBot"), d.toString())
    }

    @Test
    fun anExistingServerGetsOnlyTheMatchingJar() {
        val r = reconcile(setOf(Component.MINECRAFT), handDeployed, adopt = false, minecraftDir = "/srv/my server")
        assertEquals(setOf(Component.MINECRAFT), r.install) // no PolarManager implied, nothing skipped
        val steps = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy)
        val d = steps.map { it.description }
        assertTrue(d.single { it.startsWith("Add PolarBridge") }.contains("/srv/my server"), d.toString())
        assertFalse(d.any { it.startsWith("Install the Minecraft server") || it.startsWith("Connect") || it.startsWith("Record") }, d.toString())
        assertEquals(listOf("/srv/my server", "/s/polarbridge"), steps.single { it.description.startsWith("Add PolarBridge") }.command.takeLast(2))
    }

    @Test
    fun findsServersByUnitWorkingDirectoryAndSkipsPolarGames() {
        val root = Files.createTempDirectory("fs")
        val mine = Files.createDirectories(root.resolve("home/me/mc")).also { Files.createFile(it.resolve("server.properties")) }
        val ours = Files.createDirectories(root.resolve("srv/polar-games/mc1")).also { Files.createFile(it.resolve("server.properties")) }
        Files.createDirectories(root.resolve("etc/systemd/system"))
        Files.writeString(root.resolve("etc/systemd/system/mc.service"), "[Service]\nWorkingDirectory=$mine\n")
        Files.writeString(root.resolve("etc/systemd/system/ours.service"), "[Service]\nWorkingDirectory=$ours\n")
        assertEquals(listOf(mine.toString()), findMinecraftServers(root, null))
    }

    @Test
    fun detectReadsUnitsAndTheMarker() {
        val root = Files.createTempDirectory("fs")
        Files.createDirectories(root.resolve("etc/systemd/system"))
        Files.createFile(root.resolve("etc/systemd/system/polarbot.service"))
        Files.createDirectories(root.resolve("var/lib/polarinstall"))
        Files.writeString(root.resolve(OWNED_MARKER), "polarmanager\n")
        val s = SystemState.detect(Os.LINUX, root)
        assertEquals(setOf(Component.POLARBOT), s.found.keys)
        assertEquals(setOf(Component.POLARMANAGER), s.ours)
        assertEquals(SystemState.EMPTY, SystemState.detect(Os.MAC, root))
    }

    @Test
    fun anInstanceIsItsOwnBotAndGameAndNeverUpdatesTheSharedManager() {
        val root = Files.createTempDirectory("fs")
        Files.createDirectories(root.resolve("etc/systemd/system"))
        Files.createFile(root.resolve("etc/systemd/system/polarbot.service"))          // the default bot: not this instance
        Files.createFile(root.resolve("etc/systemd/system/polarmanager.service"))
        Files.createDirectories(root.resolve("var/lib/polarinstall"))
        Files.writeString(root.resolve(OWNED_MARKER), "polarbot\npolarmanager\npolarbot@staging\n")
        val st = SystemState.detect(Os.LINUX, root, instance = "staging")
        assertEquals(setOf(Component.POLARMANAGER), st.found.keys)          // polarbot-staging is not there yet
        assertEquals(setOf(Component.POLARBOT, Component.POLARMANAGER), st.ours)
        val r = reconcile(setOf(Component.POLARBOT, Component.MINECRAFT), st, adopt = false, instance = "staging")
        assertEquals(setOf(Component.POLARBOT, Component.MINECRAFT), r.install) // the manager (ours, shared) is left as it is
        assertTrue(Component.POLARMANAGER in r.skipped)
        assertTrue(r.policy.registerGames) // ...and the instance is registered in it
        val d = installSteps(Platform(Os.LINUX, "x64"), r.install, Paths.get("/s"), true, r.policy.copy(channel = "staging", release = "v0.8.0-rc.1", site = "https://x"))
        val cmds = d.map { it.command.joinToString(" ") }
        assertTrue(cmds.any { "deploy/install.sh --no-oauth --token-file @TOKEN_FILE@ --instance staging" in it }, cmds.toString())
        assertTrue(cmds.any { "install-paper.sh --no-start" in it && "--id mc-staging --port auto" in it }, cmds.toString())
        assertTrue(cmds.any { "register-game.sh bot polarbot-staging" in it }, cmds.toString())
        assertTrue(cmds.any { "register-game.sh minecraft --id mc-staging" in it }, cmds.toString())
        assertTrue(cmds.any { "record.sh add polarbot@staging minecraft@staging" in it }, cmds.toString())
        assertTrue(cmds.any { "instances.sh add polarbot-staging bot staging staging v0.8.0-rc.1 https://x" in it }, cmds.toString())
        assertFalse(cmds.any { "polarmanager/install.sh" in it && "--tokens-only" !in it }, cmds.toString())
    }
}
