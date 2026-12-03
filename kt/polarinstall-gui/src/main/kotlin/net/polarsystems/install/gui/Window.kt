package net.polarsystems.install.gui

import net.polarsystems.install.Choice
import net.polarsystems.install.Component
import net.polarsystems.install.ElevatedRunner
import net.polarsystems.install.InstallFlow
import net.polarsystems.install.Os
import net.polarsystems.install.Platform
import net.polarsystems.install.Sums
import net.polarsystems.install.bases
import net.polarsystems.install.tokenStored
import java.awt.BorderLayout
import java.awt.Component as AwtComponent
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JOptionPane
import javax.swing.JPanel

/** The wizard window: one frame, a page in the middle, Back and Next at the bottom. */
class WizardWindow(
    private val platform: Platform,
    private val data: ReleaseData?,
    private val wine: Boolean = platform.os == Os.WINDOWS && isWine(System::getenv, Theme::runCommand),
    private val storedToken: (Os) -> Boolean = ::tokenStored,
) : JFrame("PolarInstall") {
    private val os = platform.os
    private var model = newModel()
    private val back = JButton("Back")
    private val next = JButton("Next")
    private val nav = JPanel(FlowLayout(FlowLayout.RIGHT))
    private var current: AwtComponent? = null

    /** The page being shown (a test hook). */
    internal val currentPage: AwtComponent? get() = current
    private var worker: FlowWorker? = null
    private var running: RunningPage? = null
    private var closeWhenDone = false

    /** Where Back from the Plan page returns to. */
    private var beforePlan: Pair<Choice, Set<Component>>? = null
    private var lastRequest: Request? = null

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(720, 520)
        setSize(760, 560)
        nav.add(back)
        nav.add(next)
        add(nav, BorderLayout.SOUTH)
        back.addActionListener { (current as? TokenPage)?.wipe(); model.back(); if (model.page == Page.CHOOSE) restoreChoice(); showPage() }
        next.addActionListener { advance() }
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = onClosing()
        })
        setLocationRelativeTo(null)
        if (data == null) showError(NO_RELEASE_DATA) else showPage()
    }

    private fun newModel() = WizardModel(os, storedToken(os))

    fun showError(message: String) {
        nav.isVisible = false
        setContent(ErrorPage(message) { dispose() })
    }

    private fun setContent(page: AwtComponent) {
        (current as? TokenPage)?.wipe()
        current?.let { remove(it) }
        current = page
        add(page, BorderLayout.CENTER)
        revalidate()
        repaint()
    }

    private fun refreshNav() {
        back.isVisible = model.page in setOf(Page.CHOOSE, Page.TOKEN, Page.PLAN)
        next.isVisible = model.page in setOf(Page.CHOOSE, Page.TOKEN)
        next.isEnabled = model.canNext()
        nav.isVisible = back.isVisible || next.isVisible
        next.text = if (model.page == Page.TOKEN || (model.page == Page.CHOOSE && !needsTokenPage())) "Install" else "Next"
    }

    private fun needsTokenPage() = Component.POLARBOT in model.components && (!model.tokenStored || model.replaceToken)

    /** Builds the page the model is on and shows it. */
    private fun showPage() {
        // While work runs the window must not simply vanish; closing goes through onClosing().
        defaultCloseOperation = if (model.running) DO_NOTHING_ON_CLOSE else DISPOSE_ON_CLOSE
        running = null
        when (model.page) {
            Page.WELCOME -> setContent(WelcomePage(platform, data!!.release, ::startInstall, ::startUninstall, wine))
            Page.CHOOSE -> setContent(ChoosePage(model, ::refreshNav, ::showPlan))
            Page.PLAN -> setContent(PlanPage(planText()))
            Page.TOKEN -> setContent(TokenPage(model, ::refreshNav))
            Page.RUNNING -> Unit // built by startWork()
            Page.DONE -> Unit // built by finished()
        }
        refreshNav()
    }

    private fun startInstall() {
        model.uninstall = false
        model.next()
        showPage()
    }

    private fun startUninstall() {
        val purge = confirmUninstall(this) ?: return
        model.uninstall = true
        model.purge = purge
        model.next()
        startWork(Request.Uninstall(purge))
    }

    private fun restoreChoice() {
        beforePlan?.let { (choice, components) ->
            model.choice = choice
            model.components = components
        }
        beforePlan = null
    }

    private fun showPlan() {
        beforePlan = model.choice to model.components
        val comps = model.components
        model.choice = Choice.PLAN
        model.components = comps
        model.next()
        showPage()
    }

    private fun planText(): String = runCatching { flowForPlan().planText(model.components) }.getOrElse { "Could not prepare the plan: ${it.message}" }

    private fun flowForPlan() = InstallFlow(
        platform, data!!.release, Sums(emptyMap()), bases(data.release),
        object : net.polarsystems.install.FlowListener {},
        { _, _, _, _ -> 0 },
        isRoot = os != Os.WINDOWS,
    )

    private fun advance() {
        val from = model.page
        val token = (current as? TokenPage)?.takeIf { from == Page.TOKEN }
        val newToken = token?.takeToken()
        if (model.next() == Page.RUNNING) {
            val eula = Component.MINECRAFT in model.components && confirmMinecraftEula(this)
            startWork(Request.Install(model.components, newToken, eula))
        } else {
            newToken?.fill('\u0000')
            showPage()
        }
    }

    private fun startWork(request: Request) {
        lastRequest = request
        nav.isVisible = false
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        val page = RunningPage(if (request is Request.Uninstall) "Uninstalling PolarBot" else "Installing") {
            if (worker?.tryCancel() != true) running?.tooLateToCancel()
        }
        running = page
        setContent(page)
        val w = FlowWorker(platform, data!!, request, page::event, onFinished = { outcome -> finished(outcome, page.logText()) })
        worker = w
        w.execute()
    }

    private fun finished(outcome: Outcome, log: String) {
        model.finish()
        worker = null
        val request = lastRequest
        val content = when (outcome) {
            Outcome.Cancelled -> DoneContent.Cancelled
            is Outcome.Failed -> DoneContent.Problem("It did not work.", outcome.message, log)
            is Outcome.Finished -> when {
                outcome.code != 0 -> DoneContent.Problem(
                    "It did not finish.",
                    listOfNotNull(outcome.failedStep?.let { "$it failed (exit status ${outcome.code})." }, ROLLBACK_HINT).joinToString("\n"),
                    log,
                )
                request is Request.Uninstall -> DoneContent.Uninstalled(request.purge)
                request is Request.Install -> DoneContent.Installed(os, request.components)
                else -> DoneContent.Cancelled
            }
        }
        setContent(DonePage(content, ::startOver, if (outcome == Outcome.Cancelled && request is Request.Install) "Back to choices" else "Back to start"))
        defaultCloseOperation = DISPOSE_ON_CLOSE
        nav.isVisible = false
        if (closeWhenDone) dispose()
    }

    /** A new run from the start (the stored-token state may have changed). */
    private fun startOver() {
        val wasInstall = !model.uninstall
        model = newModel()
        if (wasInstall && lastRequest is Request.Install) model.next()
        showPage()
    }

    override fun dispose() {
        (current as? TokenPage)?.wipe()
        super.dispose()
    }

    private fun onClosing() {
        if (model.requestClose() == CloseDecision.Close) return
        val w = worker
        if (w != null && w.tryCancel()) {
            closeWhenDone = true
        } else {
            closeWhenDone = true
            JOptionPane.showMessageDialog(
                this,
                "PolarInstall is working as administrator and will finish the current step first. The window closes when it is done.",
                "PolarInstall",
                JOptionPane.INFORMATION_MESSAGE,
            )
        }
    }
}
