package net.polarsystems.install.gui

import net.polarsystems.install.Availability
import net.polarsystems.install.Choice
import net.polarsystems.install.Component
import net.polarsystems.install.DOCS_URL
import net.polarsystems.install.INVITE_URL
import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import net.polarsystems.install.availability
import net.polarsystems.install.installedPaths
import java.awt.BorderLayout
import java.awt.Component as AwtComponent
import java.awt.Cursor
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.datatransfer.StringSelection
import java.awt.Toolkit
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JProgressBar
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.GapContent
import javax.swing.text.PlainDocument

const val TOKEN_GUIDE_URL = "https://docs.polarsystems.net/polarbot/install.html"
const val REPLACE_TOKEN_QUESTION = "A token is already stored. Replace it?"
const val STORED_TOKEN_NOTE = "The stored token will be replaced by the one you enter here."

private fun pagePanel(): JPanel = JPanel().apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    border = BorderFactory.createEmptyBorder(16, 20, 8, 20)
}

private fun JPanel.addLeft(c: AwtComponent, gap: Int = 8) {
    (c as? javax.swing.JComponent)?.alignmentX = AwtComponent.LEFT_ALIGNMENT
    add(c)
    add(Box.createVerticalStrut(gap))
}

private fun title(text: String) = JLabel(text).apply { font = font.deriveFont(Font.BOLD, font.size2D + 4f) }

private fun wrapped(text: String) = JTextArea(text).apply {
    isEditable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    border = null
    maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height * 4)
}

private fun mono(text: String, rows: Int = 8) = JTextArea(text, rows, 40).apply {
    isEditable = false
    font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
    lineWrap = true
}

internal fun browse(url: String) {
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(URI(url))
    }
}

/** A button that looks like a link and opens [url] in the browser; the address stays readable in the label. */
fun linkButton(url: String, label: String = url) = JButton("<html><a href=\"\">$label</a></html>").apply {
    isBorderPainted = false
    isContentAreaFilled = false
    isFocusPainted = false
    horizontalAlignment = JButton.LEFT
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    toolTipText = url
    addActionListener { browse(url) }
}

fun copyButton(text: () -> String) = JButton("Copy").apply {
    addActionListener { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text()), null) }
}

/** "Ubuntu 24.04 LTS" style name for Linux (from `os-release`), else the OS name, plus the CPU. */
fun describePlatform(platform: Platform, osRelease: Path = Paths.get("/etc/os-release")): String {
    val name = when (platform.os) {
        Os.LINUX -> runCatching {
            Files.readAllLines(osRelease).firstOrNull { it.startsWith("PRETTY_NAME=") }
                ?.substringAfter('=')?.trim()?.trim('"', '\'')
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "Linux"
        Os.MAC -> "macOS"
        Os.WINDOWS -> "Windows"
    }
    return "$name (${platform.arch})"
}

/** A token with surrounding whitespace dropped; [chars] is wiped. */
internal fun trimToken(chars: CharArray): CharArray {
    try {
        var start = 0
        var end = chars.size
        while (start < end && chars[start].isWhitespace()) start++
        while (end > start && chars[end - 1].isWhitespace()) end--
        return chars.copyOfRange(start, end)
    } finally {
        chars.fill('\u0000')
    }
}

const val WINE_NOTE = "You're running the Windows version under Wine \u2014 download PolarInstall-linux-x64.tar.gz instead"
const val WINE_DOWNLOAD_URL = "https://docs.polarsystems.net/polarinstall/app.html"

class WelcomePage(
    platform: Platform, release: String, onInstall: () -> Unit, onUninstall: () -> Unit, wine: Boolean = false,
) : JPanel(BorderLayout()) {
    /** The Install and Uninstall buttons (a test hook). */
    internal val installButton = JButton("Install\u2026").apply { addActionListener { onInstall() } }
    internal val uninstallButton = JButton("Uninstall\u2026").apply { addActionListener { onUninstall() } }

    init {
        val body = pagePanel()
        // No "PolarInstall" heading: the window's title bar already says it.
        body.addLeft(title("Install or remove PolarBot"), 12)
        if (wine) {
            body.addLeft(wrapped(WINE_NOTE), 2)
            body.addLeft(linkButton(WINE_DOWNLOAD_URL), 12)
        }
        body.addLeft(wrapped("This installs PolarBot as a system service on this computer and can remove it again."))
        body.addLeft(wrapped("Detected: ${describePlatform(platform)}"))
        body.addLeft(wrapped("Release: $release"), 20)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        buttons.add(installButton)
        buttons.add(Box.createHorizontalStrut(8))
        buttons.add(uninstallButton)
        if (wine) {
            installButton.isEnabled = false
            uninstallButton.isEnabled = false
        }
        body.addLeft(buttons)
        add(body, BorderLayout.NORTH)
    }
}

class ChoosePage(private val model: WizardModel, private val onChange: () -> Unit, onPlan: () -> Unit) : JPanel(BorderLayout()) {
    val radios: Map<Choice, JRadioButton>
    val checkboxes: Map<Component, JCheckBox>
    val replaceBox: JCheckBox = JCheckBox(REPLACE_TOKEN_QUESTION)

    init {
        val body = pagePanel()
        body.addLeft(title("What should be installed?"), 12)
        val shown = listOf(
            Choice.RECOMMENDED to "Recommended",
            Choice.EVERYTHING to "Everything available (not the game servers: choose Custom for those)",
            Choice.CUSTOM to "Custom: choose the components",
            Choice.EXPRESS to "Express: Recommended, asks only for the token",
        )
        val group = ButtonGroup()
        radios = shown.associate { (choice, text) ->
            choice to JRadioButton(text, model.choice == choice).also { r ->
                group.add(r)
                r.addActionListener { model.choice = choice; syncChecks(); onChange() }
                body.addLeft(r, 2)
            }
        }
        body.add(Box.createVerticalStrut(8))
        checkboxes = Component.entries.associateWith { c ->
            JCheckBox(c.title).also { box ->
                (availability(c, model.os) as? Availability.Unavailable)?.let {
                    box.toolTipText = it.reason
                    box.text = "${c.title} (${it.reason})"
                }
                box.addActionListener {
                    model.components = if (box.isSelected) model.components + c else model.components - c
                    onChange()
                }
                box.border = BorderFactory.createEmptyBorder(0, 24, 0, 0)
                body.addLeft(box, 0)
            }
        }
        body.add(Box.createVerticalStrut(12))
        if (model.tokenStored) {
            replaceBox.isSelected = model.replaceToken
            replaceBox.addActionListener { model.replaceToken = replaceBox.isSelected; onChange() }
            body.addLeft(replaceBox)
        }
        body.addLeft(JButton("Show the commands only").apply {
            addActionListener { onPlan() }
            toolTipText = "Shows what would run and changes nothing"
        })
        syncChecks()
        add(body, BorderLayout.NORTH)
    }

    /** Ticks follow the model; only Custom lets the user change them, and never the unavailable ones. */
    private fun syncChecks() {
        for ((c, box) in checkboxes) {
            box.isSelected = c in model.components
            box.isEnabled = model.choice == Choice.CUSTOM && availability(c, model.os) == Availability.Available
        }
        replaceBox.isVisible = model.tokenStored && Component.POLARBOT in model.components
    }

    fun refresh() = syncChecks()
}

class PlanPage(val text: String) : JPanel(BorderLayout()) {
    init {
        border = BorderFactory.createEmptyBorder(16, 20, 8, 20)
        add(title("The commands, nothing is run"), BorderLayout.NORTH)
        add(JScrollPane(mono(text, 14)), BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(copyButton { text }) }, BorderLayout.SOUTH)
    }
}

/**
 * Text storage that can be zero-filled. A password field's Document keeps typed characters in a gap buffer
 * that removal does not clear, so the token would linger there; [wipe] overwrites the whole buffer.
 */
class WipeableContent : GapContent() {
    // No initialiser: the superclass constructor already allocates the first buffer.
    private lateinit var buffers: MutableList<CharArray>

    /** Every buffer handed out, so ones the gap buffer outgrew are wiped too. */
    override fun allocateArray(len: Int): Any {
        if (!::buffers.isInitialized) buffers = mutableListOf()
        return CharArray(len).also { buffers += it }
    }

    fun wipe() = buffers.forEach { it.fill('\u0000') }

    /** True when no character is left in any buffer (a test hook). */
    fun isWiped(): Boolean = buffers.all { b -> b.all { it == '\u0000' } }
}

class WipeableDocument(val content: WipeableContent = WipeableContent()) : PlainDocument(content)

class TokenPage(private val model: WizardModel, private val onChange: () -> Unit) : JPanel(BorderLayout()) {
    val document = WipeableDocument()
    val field = JPasswordField(document, null, 36)
    val note: JLabel? = if (model.tokenStored) JLabel(STORED_TOKEN_NOTE) else null

    init {
        val body = pagePanel()
        body.addLeft(title("Discord bot token"), 12)
        note?.let { body.addLeft(it) }
        body.addLeft(wrapped("Paste the bot token from the Discord Developer Portal. It is stored for the service only and never shown in the log."))
        body.addLeft(linkButton(TOKEN_GUIDE_URL))
        val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        row.add(field)
        val echo = field.echoChar
        row.add(JCheckBox("show").apply {
            addActionListener { field.echoChar = if (isSelected) 0.toChar() else echo }
        })
        body.addLeft(row)
        field.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = changed()
            override fun removeUpdate(e: DocumentEvent) = changed()
            override fun changedUpdate(e: DocumentEvent) = changed()
        })
        add(body, BorderLayout.NORTH)
    }

    private fun changed() {
        val chars = field.password
        model.tokenReady = chars.any { !it.isWhitespace() }
        chars.fill('\u0000')
        onChange()
    }

    /** The typed token, trimmed; the field is emptied. The caller owns (and must wipe) the result. */
    fun takeToken(): CharArray {
        val chars = trimToken(field.password)
        wipe()
        return chars
    }

    /** Empties the field and zero-fills the document's buffer. */
    fun wipe() {
        field.text = ""
        document.content.wipe()
    }
}

class RunningPage(private val title: String, onCancel: () -> Unit) : JPanel(BorderLayout()) {
    val bar = JProgressBar().apply { isIndeterminate = true }
    val stepLabel = JLabel(title)
    val log = JTextArea(10, 40).apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
    }
    val note = JLabel(" ")
    val cancel = JButton("Cancel").apply { addActionListener { onCancel() } }
    private val logScroll = JScrollPane(log).apply { isVisible = false }
    private var stepBase = 0

    init {
        border = BorderFactory.createEmptyBorder(16, 20, 8, 20)
        val top = pagePanel().apply { border = null }
        top.addLeft(title(title), 12)
        top.addLeft(stepLabel)
        top.addLeft(bar)
        top.addLeft(note, 4)
        val toggle = JToggleButton("Show details")
        toggle.addActionListener {
            logScroll.isVisible = toggle.isSelected
            toggle.text = if (toggle.isSelected) "Hide details" else "Show details"
            revalidate()
        }
        top.addLeft(toggle)
        add(top, BorderLayout.NORTH)
        add(logScroll, BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(cancel) }, BorderLayout.SOUTH)
    }

    fun event(e: UiEvent) {
        when (e) {
            is UiEvent.Phase -> stepLabel.text = e.text
            is UiEvent.Download -> {
                stepLabel.text = "Downloading ${e.name}" + e.total?.let { " (${e.done / 1024} of ${it / 1024} KiB)" }.orEmpty()
                val total = e.total
                if (total != null && total > 0) {
                    bar.isIndeterminate = false
                    bar.maximum = 100
                    bar.value = (e.done * 100 / total).toInt().coerceIn(0, 100)
                } else bar.isIndeterminate = true
            }
            is UiEvent.StepStarted -> {
                stepLabel.text = "Step ${e.index} of ${e.count}: ${e.description}"
                bar.isIndeterminate = false
                bar.maximum = e.count
                bar.value = e.index - 1
            }
            is UiEvent.Log -> log.append(e.line + "\n")
            UiEvent.Privileged -> cancel.isEnabled = false
        }
    }

    /** Cancel came too late: the administrator step has begun. */
    fun tooLateToCancel() {
        note.text = TOO_LATE_TO_CANCEL
        cancel.isEnabled = false
    }

    fun logText(): String = log.text
}

/** What the Done page shows. */
sealed interface DoneContent {
    data class Installed(val os: Os, val components: Set<Component>) : DoneContent
    data class Uninstalled(val purge: Boolean) : DoneContent
    data class Problem(val headline: String, val detail: String, val log: String) : DoneContent
    data object Cancelled : DoneContent
}

const val TOO_LATE_TO_CANCEL = "Administrator rights were already given; the current step will finish."
const val CANCELLED_TEXT = "Cancelled, nothing was changed."
const val ROLLBACK_HINT =
    "Nothing after this step ran. Fix the cause and install again; Uninstall removes what was set up so far."

class DonePage(content: DoneContent, onBack: (() -> Unit)?, backLabel: String = "Back to choices") : JPanel(BorderLayout()) {
    init {
        val body = pagePanel()
        when (content) {
            DoneContent.Cancelled -> body.addLeft(title(CANCELLED_TEXT))
            is DoneContent.Uninstalled -> {
                body.addLeft(title("PolarBot was removed."), 12)
                body.addLeft(wrapped(if (content.purge) "Configuration and data were deleted too." else "Configuration and data were kept."))
            }
            is DoneContent.Problem -> {
                body.addLeft(title(content.headline), 12)
                body.addLeft(wrapped(content.detail))
                if (content.log.isNotBlank()) body.addLeft(JScrollPane(mono(content.log, 8)))
            }
            is DoneContent.Installed -> {
                body.addLeft(title("Installed."), 12)
                val paths = installedPaths(content.os, content.components)
                if (paths.isNotEmpty()) body.addLeft(JScrollPane(mono(paths.joinToString("\n") { (k, v) -> "${"$k:".padEnd(9)}$v" }, 6)))
                if (Component.POLARBOT in content.components) {
                    body.addLeft(wrapped("Invite the bot to your server (put your application ID from the Discord Developer Portal in):"))
                    body.addLeft(mono(INVITE_URL, 3), 4)
                    body.addLeft(copyButton { INVITE_URL })
                }
                body.addLeft(wrapped("Configure and uninstall:"), 2)
                body.addLeft(linkButton(DOCS_URL))
            }
        }
        onBack?.let { body.addLeft(JButton(backLabel).apply { addActionListener { it() } }) }
        add(JScrollPane(body).apply { border = null }, BorderLayout.CENTER)
    }
}

class ErrorPage(message: String, onClose: () -> Unit) : JPanel(BorderLayout()) {
    init {
        val body = pagePanel()
        body.addLeft(title("Cannot start"), 12)
        body.addLeft(wrapped(message))
        body.addLeft(JButton("Close").apply { addActionListener { onClose() } })
        add(body, BorderLayout.NORTH)
    }
}

/** The Uninstall confirmation; returns whether to also delete configuration and data, or null when cancelled. */
fun confirmUninstall(parent: AwtComponent?): Boolean? {
    val purge = JCheckBox("Also delete configuration and data (cannot be undone)")
    val answer = JOptionPane.showConfirmDialog(
        parent,
        arrayOf<Any>("Remove PolarBot from this computer?", purge),
        "Uninstall",
        JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.WARNING_MESSAGE,
    )
    return if (answer == JOptionPane.OK_OPTION) purge.isSelected else null
}

/** The Minecraft EULA question: only an explicit Yes accepts it (the server then starts without further steps). */
fun confirmMinecraftEula(parent: AwtComponent?): Boolean = JOptionPane.showConfirmDialog(
    parent,
    "Running a Minecraft server means accepting the Minecraft EULA:\nhttps://aka.ms/MinecraftEULA\n\nDo you accept the Minecraft EULA?",
    "Minecraft EULA",
    JOptionPane.YES_NO_OPTION,
    JOptionPane.QUESTION_MESSAGE,
    null,
) == JOptionPane.YES_OPTION
