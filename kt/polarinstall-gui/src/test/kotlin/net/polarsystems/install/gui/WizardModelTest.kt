package net.polarsystems.install.gui

import net.polarsystems.install.Choice
import net.polarsystems.install.Component
import net.polarsystems.install.Os
import net.polarsystems.install.preset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WizardModelTest {
    @Test
    fun recommendedSkipsCustomList() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        assertEquals(Page.CHOOSE, m.next())
        assertEquals(Choice.RECOMMENDED, m.choice)
        assertEquals(preset(Choice.RECOMMENDED, Os.LINUX), m.components)
        assertTrue(m.canNext())
        assertEquals(Page.TOKEN, m.next())
    }

    @Test
    fun customRequiresOneComponent() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.next()
        m.choice = Choice.CUSTOM
        m.components = emptySet()
        assertFalse(m.canNext())
        assertEquals(Page.CHOOSE, m.next())
        m.components = setOf(Component.POLARBOT)
        assertTrue(m.canNext())
    }

    @Test
    fun storedTokenSkipsTokenPageUnlessReplace() {
        val keep = WizardModel(Os.LINUX, tokenStored = true)
        keep.next()
        assertEquals(Page.RUNNING, keep.next())

        val replace = WizardModel(Os.LINUX, tokenStored = true)
        replace.next()
        replace.replaceToken = true
        assertEquals(Page.TOKEN, replace.next())
        assertFalse(replace.canNext())
        replace.tokenReady = true
        assertEquals(Page.RUNNING, replace.next())
    }

    @Test
    fun uninstallGoesWelcomeToRunning() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.uninstall = true
        m.purge = true
        assertEquals(Page.RUNNING, m.next())
        assertTrue(m.running)
        assertEquals(Page.DONE, m.finish())
        assertFalse(m.running)
    }

    @Test
    fun planShowsPlanPageAndBackReturns() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.next()
        m.choice = Choice.PLAN
        assertEquals(Page.PLAN, m.next())
        assertFalse(m.running)
        assertEquals(Page.CHOOSE, m.back())
        assertEquals(Page.WELCOME, m.back())
    }

    @Test
    fun closeDuringRunAsksConfirm() {
        val m = WizardModel(Os.LINUX, tokenStored = true)
        assertEquals(CloseDecision.Close, m.requestClose())
        m.next()
        m.next()
        assertEquals(CloseDecision.ConfirmFinishStep, m.requestClose())
        m.finish()
        assertEquals(CloseDecision.Close, m.requestClose())
    }

    @Test
    fun choiceResetsComponentsToPreset() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.choice = Choice.EVERYTHING
        assertEquals(preset(Choice.EVERYTHING, Os.LINUX), m.components)
    }

    @Test
    fun backFromTokenResetsTokenReady() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.next()
        m.next()
        m.tokenReady = true
        assertEquals(Page.CHOOSE, m.back())
        assertFalse(m.tokenReady)
    }

    @Test
    fun finishIsANoOpWhileNotRunning() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        assertEquals(Page.WELCOME, m.finish())
        m.next()
        assertEquals(Page.CHOOSE, m.finish())
        assertFalse(m.running)
    }

    @Test
    fun noTokenPageWithoutPolarBot() {
        val m = WizardModel(Os.LINUX, tokenStored = false)
        m.next()
        m.choice = Choice.CUSTOM
        m.components = setOf(Component.TESSERACT)
        assertEquals(Page.RUNNING, m.next())
    }
}
