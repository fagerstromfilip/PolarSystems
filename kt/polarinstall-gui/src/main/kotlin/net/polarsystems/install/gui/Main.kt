package net.polarsystems.install.gui

import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import net.polarsystems.install.detect
import com.formdev.flatlaf.FlatDarkLaf
import com.formdev.flatlaf.FlatLaf
import com.formdev.flatlaf.FlatSystemProperties
import com.formdev.flatlaf.FlatLightLaf
import java.awt.GraphicsEnvironment
import java.io.PrintStream
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.UIManager
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

internal fun headlessHint(os: Os): String {
    val cmd = if (os == Os.WINDOWS) "irm https://get.polarsystems.net/install.ps1 | iex"
    else "curl -fsSL https://get.polarsystems.net/install.sh | sh"
    return "No display found: use $cmd"
}

/** Returns 2 after printing the one-liner hint when there is no display, else 0 (the window opens separately). */
fun start(headless: Boolean, os: Os, out: PrintStream): Int {
    if (headless) {
        out.println(headlessHint(os))
        return 2
    }
    return 0
}

fun main(args: Array<String>) {
    val platform = Platform.detect()
    val os = platform?.os ?: Os.LINUX
    // Before any AWT/Swing call: the scale is read once when the toolkit starts.
    if (os == Os.LINUX) applyUiScale()
    if (os == Os.MAC) System.setProperty("apple.awt.application.appearance", "system")
    val code = start(GraphicsEnvironment.isHeadless(), os, System.out)
    if (code != 0) exitProcess(code)
    // One native title bar: no FlatLaf-drawn decorations and no Swing look-and-feel decorated frames.
    System.setProperty(FlatSystemProperties.USE_WINDOW_DECORATIONS, "false")
    JFrame.setDefaultLookAndFeelDecorated(false)
    JDialog.setDefaultLookAndFeelDecorated(false)
    if (Theme.dark(os)) FlatDarkLaf.setup() else FlatLightLaf.setup()
    enlargeDefaultFont()
    SwingUtilities.invokeLater {
        val data = if (platform == null) null else loadReleaseData()
        val window = WizardWindow(platform ?: Platform(os, System.getProperty("os.arch")), data)
        if (platform == null) window.showError("PolarInstall does not support this operating system or CPU.")
        window.isVisible = true
        // Only over the normal Welcome page, never over an error page.
        if (data != null) offerMenuEntry(window, os)
    }
}

const val FONT_FACTOR = 1.15f
const val MIN_FONT = 15f // Windows/Wine default is only 11-12 px

/** The platform default font at 115 % (at least 15), so text is comfortable at 100 % scale. */
internal fun enlargeDefaultFont() {
    val base = UIManager.getFont("defaultFont") ?: UIManager.getFont("Label.font") ?: return
    UIManager.put("defaultFont", base.deriveFont(maxOf(base.size2D * FONT_FACTOR, MIN_FONT)))
    FlatLaf.updateUI()
}

private fun offerMenuEntry(parent: JFrame, os: Os) {
    val appDir = MenuEntry.appDir()
    if (!MenuEntry.shouldOffer(os, appDir)) return
    val answer = JOptionPane.showConfirmDialog(
        parent, "Add PolarInstall to the applications menu?", "PolarInstall", JOptionPane.YES_NO_OPTION,
    )
    runCatching {
        when (answer) {
            JOptionPane.YES_OPTION -> MenuEntry.write(appDir!!)
            JOptionPane.NO_OPTION -> MenuEntry.decline()
        }
    }
}
