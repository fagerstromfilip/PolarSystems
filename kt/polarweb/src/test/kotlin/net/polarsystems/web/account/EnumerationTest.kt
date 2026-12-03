package net.polarsystems.web.account

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD
import net.polarsystems.web.support.accountApp
import net.polarsystems.web.support.withoutCsrf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An unknown email, a wrong password and a paused (locked) account must be indistinguishable: status, body and time. */
class EnumerationTest {
    private val runs = 20
    private val toleranceMs = 250L

    private class Sample(val status: HttpStatusCode, val body: String, val retryAfter: String?, val millis: Long)

    private suspend fun AccountEnv.attempt(b: Browser, token: String, email: String, password: String): Sample {
        val started = System.nanoTime()
        val r: HttpResponse = b.postWith("/signin", token, listOf("email" to email, "password" to password))
        val millis = (System.nanoTime() - started) / 1_000_000
        now += 2_000 // keeps the hashing and per-address limits from stepping in; the lock windows are longer
        return Sample(r.status, r.bodyAsText().withoutCsrf(), r.headers[HttpHeaders.RetryAfter], millis)
    }

    private fun median(s: List<Sample>) = s.map { it.millis }.sorted()[s.size / 2]

    @Test fun `unknown email, wrong password and a locked account answer alike and take about as long`() = accountApp {
        // Warm up the hasher and the JIT so the first sample is not slower.
        repeat(3) { browser().post("/signin", "email" to "warm@example.org", "password" to "x", from = "/signin"); now += 2_000 }

        val unknownBrowser = browser("192.0.2.1")
        val unknownToken = unknownBrowser.csrf("/signin")
        val unknown = (0 until runs).map { attempt(unknownBrowser, unknownToken, "nobody$it@example.org", "Wrong-password-1") }

        // Wrong passwords: 5 accounts, 4 tries each, so none reaches the lock (it starts at the 5th failure).
        val wrongBrowser = browser("192.0.2.2")
        val wrongToken = wrongBrowser.csrf("/signin")
        val wrong = (0 until runs).map { i ->
            val email = "known${i / 4}@example.org"
            if (i % 4 == 0) createAccount(email)
            attempt(wrongBrowser, wrongToken, email, "Wrong-password-1")
        }

        createAccount("locked@example.org")
        val locker = browser("192.0.2.3")
        val lockerToken = locker.csrf("/signin")
        repeat(5) { attempt(locker, lockerToken, "locked@example.org", "Wrong-password-1") }
        val lockedBrowser = browser("192.0.2.4") // another address: the per-address limit is not what is measured
        val lockedToken = lockedBrowser.csrf("/signin")
        val locked = (0 until runs).map { attempt(lockedBrowser, lockedToken, "locked@example.org", GOOD_PASSWORD) }

        for (group in listOf(unknown, wrong, locked)) {
            assertTrue(group.all { it.status == HttpStatusCode.OK }, "status ${group.map { it.status }.toSet()}")
            assertTrue(group.all { it.retryAfter == null }, "no Retry-After on the password path")
            assertTrue(group.all { it.body == unknown[0].body }, "bodies differ")
        }
        assertTrue("don't match an account, or sign-in is paused" in unknown[0].body)
        val m = listOf(median(unknown), median(wrong), median(locked))
        assertTrue(m.max() - m.min() <= toleranceMs, "medians (unknown, wrong, locked) in ms: $m")
    }

    @Test fun `an unverified account looks like an unknown one`() = accountApp {
        createAccount("new@example.org", verified = false)
        val b = browser()
        val token = b.csrf("/signin")
        val unverified = attempt(b, token, "new@example.org", GOOD_PASSWORD)
        val unknown = attempt(b, token, "none@example.org", GOOD_PASSWORD)
        assertEquals(unknown.body, unverified.body)
        assertEquals(unknown.status, unverified.status)
        assertNull(unverified.retryAfter)
    }
}
