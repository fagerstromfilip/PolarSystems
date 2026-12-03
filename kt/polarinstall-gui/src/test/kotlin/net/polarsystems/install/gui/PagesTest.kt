package net.polarsystems.install.gui

import net.polarsystems.install.Choice
import net.polarsystems.install.Component
import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.BeforeEach
import java.awt.GraphicsEnvironment
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Needs a display: run with `./gradlew :polarinstall-gui:guiTest`. */
@Tag("gui")
class PagesTest {
    @BeforeEach
    fun needsDisplay() = Assumptions.assumeFalse(GraphicsEnvironment.isHeadless())

    private val linux = Platform(Os.LINUX, "x64")

    @Test
    fun everyPageConstructs() {
        val model = WizardModel(Os.LINUX, tokenStored = false)
        WelcomePage(linux, "v1", {}, {})
        ChoosePage(model, {}, {})
        PlanPage("a\nb")
        TokenPage(model, {})
        RunningPage("Installing") {}
        DonePage(DoneContent.Installed(Os.LINUX, setOf(Component.POLARBOT, Component.POLARMANAGER)), {})
        DonePage(DoneContent.Uninstalled(true), {})
        DonePage(DoneContent.Problem("It did not finish.", "Step 2 of 3: x failed", "log"), {})
        DonePage(DoneContent.Cancelled, {})
        ErrorPage(NO_RELEASE_DATA) {}
    }

    @Test
    fun macShowsPolarManagerDisabledWithReason() {
        val model = WizardModel(Os.MAC, tokenStored = false)
        model.choice = Choice.CUSTOM
        val page = ChoosePage(model, {}, {})
        val box = page.checkboxes.getValue(Component.POLARMANAGER)
        assertFalse(box.isEnabled)
        assertEquals("Linux only for now", box.toolTipText)
        assertTrue(page.checkboxes.getValue(Component.POLARBOT).isEnabled)
    }

    @Test
    fun customLetsTheUserTickAndUpdatesTheModel() {
        val model = WizardModel(Os.LINUX, tokenStored = false)
        model.choice = Choice.CUSTOM
        val page = ChoosePage(model, {}, {})
        assertTrue(Component.TESSERACT in model.components)
        val tesseract = page.checkboxes.getValue(Component.TESSERACT)
        assertTrue(tesseract.isEnabled)
        tesseract.doClick()
        assertFalse(Component.TESSERACT in model.components)
        tesseract.doClick()
        assertTrue(Component.TESSERACT in model.components)
        assertTrue(page.checkboxes.getValue(Component.MINECRAFT).isEnabled)
        val mac = ChoosePage(WizardModel(Os.MAC, tokenStored = false).also { it.choice = Choice.CUSTOM }, {}, {})
        assertFalse(mac.checkboxes.getValue(Component.MINECRAFT).isEnabled)
    }

    @Test
    fun storedTokenIsOfferedForReplacement() {
        val stored = WizardModel(Os.LINUX, tokenStored = true)
        val choose = ChoosePage(stored, {}, {})
        assertEquals(REPLACE_TOKEN_QUESTION, choose.replaceBox.text)
        assertTrue(choose.replaceBox.isVisible)
        choose.replaceBox.doClick()
        assertTrue(stored.replaceToken)
        val token = TokenPage(stored, {})
        assertEquals(STORED_TOKEN_NOTE, token.note!!.text)
        assertNull(TokenPage(WizardModel(Os.LINUX, tokenStored = false), {}).note)
    }

    @Test
    fun typingATokenMakesNextPossibleAndTakeTokenEmptiesTheField() {
        val model = WizardModel(Os.LINUX, tokenStored = false)
        model.next()
        model.next()
        var changes = 0
        val page = TokenPage(model, { changes++ })
        page.field.text = "  abc  "
        assertTrue(model.tokenReady)
        assertEquals("abc", String(page.takeToken()))
        assertEquals(0, page.field.password.size)
        assertFalse(model.tokenReady)
        assertTrue(changes > 0)
    }

    @Test
    fun privilegedEventDisablesCancel() {
        val page = RunningPage("Installing") {}
        assertTrue(page.cancel.isEnabled)
        page.event(UiEvent.Log("hello"))
        page.event(UiEvent.StepStarted(1, 3, "Install"))
        page.event(UiEvent.Privileged)
        assertFalse(page.cancel.isEnabled)
        assertEquals("hello\n", page.logText())
        assertNotNull(page.stepLabel.text)
    }

    @Test
    fun windowWithoutReleaseDataShowsOnlyTheErrorAndClose() {
        val w = WizardWindow(linux, null) { false }
        try {
            val labels = generateSequence(listOf<java.awt.Component>(w.contentPane)) { l ->
                l.flatMap { (it as? java.awt.Container)?.components?.toList() ?: emptyList() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<javax.swing.text.JTextComponent>().map { it.text }.toList()
            assertTrue(labels.any { it == NO_RELEASE_DATA }, labels.toString())
            assertEquals("PolarInstall", w.title)
        } finally {
            w.dispose()
        }
    }

    @Test
    fun tokenIsGoneFromTheDocumentAfterTakeToken() {
        val page = TokenPage(WizardModel(Os.LINUX, tokenStored = false), {})
        page.field.text = "super-secret-token-value-0123456789"
        assertFalse(page.document.content.isWiped())
        assertEquals("super-secret-token-value-0123456789", String(page.takeToken()))
        assertTrue(page.document.content.isWiped())
    }

    private fun buttons(root: java.awt.Container): List<javax.swing.JButton> =
        root.components.flatMap { c ->
            (if (c is javax.swing.JButton) listOf(c) else emptyList()) + ((c as? java.awt.Container)?.let { buttons(it) } ?: emptyList())
        }

    private fun click(w: WizardWindow, text: String) = buttons(w.contentPane).first { it.text == text && it.isVisible }.doClick()

    @Test
    fun backFromTheTokenPageWipesTheField() {
        val data = ReleaseData("v1", net.polarsystems.install.Sums(mapOf("polarbot.jar" to "a".repeat(64))))
        val w = WizardWindow(linux, data) { false }
        try {
            click(w, "Install…")
            click(w, "Next")
            val token = w.currentPage as TokenPage
            token.field.text = "another-secret-token-9876543210"
            click(w, "Back")
            assertTrue(token.document.content.isWiped())
            assertEquals(0, token.field.password.size)
        } finally {
            w.dispose()
        }
    }

    @Test
    fun frameUsesOneNativeTitleBar() {
        val w = WizardWindow(linux, null) { false }
        try {
            assertEquals(javax.swing.JRootPane.NONE, w.rootPane.windowDecorationStyle)
            assertFalse(w.isUndecorated)
            assertEquals(java.awt.Dimension(720, 520), w.minimumSize)
        } finally {
            w.dispose()
        }
    }

    private fun texts(c: java.awt.Component): List<String> =
        ((c as? javax.swing.text.JTextComponent)?.text?.let { listOf(it) } ?: emptyList()) +
            ((c as? javax.swing.JLabel)?.text?.let { listOf(it) } ?: emptyList()) +
            ((c as? java.awt.Container)?.components?.flatMap { texts(it) } ?: emptyList())

    @Test
    fun welcomeDoesNotRepeatTheWindowTitle() {
        assertFalse(texts(WelcomePage(linux, "v1", {}, {})).any { it.trim() == "PolarInstall" })
    }

    @Test
    fun wineShowsNoteAndDisablesButtons() {
        val page = WelcomePage(Platform(Os.WINDOWS, "x64"), "v1", {}, {}, wine = true)
        assertTrue(texts(page).any { it == WINE_NOTE })
        assertFalse(page.installButton.isEnabled)
        assertFalse(page.uninstallButton.isEnabled)
        val normal = WelcomePage(Platform(Os.WINDOWS, "x64"), "v1", {}, {})
        assertTrue(normal.installButton.isEnabled)
        assertFalse(texts(normal).any { it == WINE_NOTE })
    }
}
