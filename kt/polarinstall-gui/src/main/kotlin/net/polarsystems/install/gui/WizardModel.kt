package net.polarsystems.install.gui

import net.polarsystems.install.Choice
import net.polarsystems.install.Component
import net.polarsystems.install.Os
import net.polarsystems.install.preset

enum class Page { WELCOME, CHOOSE, TOKEN, RUNNING, DONE, PLAN }

enum class CloseDecision { Close, ConfirmFinishStep }

/** The wizard's navigation and selection state; no Swing, so it is fully unit-tested. */
class WizardModel(val os: Os, val tokenStored: Boolean) {
    var page: Page = Page.WELCOME
        private set

    /** Picking a choice resets [components] to its preset; CUSTOM keeps the current ticks. */
    var choice: Choice = Choice.RECOMMENDED
        set(value) {
            field = value
            if (value != Choice.CUSTOM) components = preset(value, os)
        }

    var components: Set<Component> = preset(Choice.RECOMMENDED, os)
    var uninstall: Boolean = false
    var purge: Boolean = false

    /** True when a stored token exists and the user chose to enter a new one. */
    var replaceToken: Boolean = false

    /** Set by the token page once a plausible token is typed. */
    var tokenReady: Boolean = false

    var running: Boolean = false
        private set

    private val needsToken: Boolean get() = Component.POLARBOT in components && (!tokenStored || replaceToken)

    fun canNext(): Boolean = when (page) {
        Page.WELCOME -> true
        Page.CHOOSE -> choice != Choice.CUSTOM || components.isNotEmpty()
        Page.TOKEN -> tokenReady
        Page.RUNNING, Page.DONE, Page.PLAN -> false
    }

    fun next(): Page {
        if (!canNext()) return page
        page = when (page) {
            Page.WELCOME -> if (uninstall) Page.RUNNING else Page.CHOOSE
            Page.CHOOSE -> when {
                choice == Choice.PLAN -> Page.PLAN
                needsToken -> Page.TOKEN
                else -> Page.RUNNING
            }
            Page.TOKEN -> Page.RUNNING
            else -> page
        }
        running = page == Page.RUNNING
        return page
    }

    fun back(): Page {
        if (page == Page.TOKEN) tokenReady = false
        page = when (page) {
            Page.CHOOSE -> Page.WELCOME
            Page.TOKEN, Page.PLAN -> Page.CHOOSE
            else -> page
        }
        return page
    }

    /** The install or uninstall has ended (successfully or not): show the Done page. A no-op unless [running]. */
    fun finish(): Page {
        if (!running) return page
        running = false
        page = Page.DONE
        return page
    }

    fun requestClose(): CloseDecision = if (running) CloseDecision.ConfirmFinishStep else CloseDecision.Close
}
