package net.polarsystems.web.account

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import net.polarsystems.web.auth.Totp
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.support.accountApp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TotpPagesTest {
    @Test fun `first setup with the password shows the secret once and brings recovery codes`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val step = b.get("/security/totp/setup")
        assertEquals("/step-up?next=%2Fsecurity%2Ftotp%2Fsetup&kind=account", step.location())

        b.stepUp("/security/totp/setup", "password", "Vx8#kQ2!mZr7@bTn4")
        val setup = b.post("/security/totp/setup", from = "/security/totp/setup")
        assertEquals(HttpStatusCode.OK, setup.status)
        val page = setup.bodyAsText()
        val shown = SECRET_IN_PAGE.find(page)!!.groupValues[1]
        val secret = fromBase32(shown)
        assertEquals(20, secret.size)
        assertTrue("<svg" in page && "<path" in page && "style=" !in page)
        assertTrue(deps.factors.totp(id) == null, "nothing is active before a code is confirmed")

        val sealed = deps.factors.pending(id, now)!!
        assertFalse(sealed.toList().windowed(secret.size).any { it == secret.toList() }, "the secret is stored sealed")

        // A wrong code ends this setup, as the page says; even the right code for that secret no longer works.
        val bad = b.post("/security/totp/confirm", "totp" to "000000", from = "/security/totp/setup")
        assertEquals(HttpStatusCode.UnprocessableEntity, bad.status)
        assertFalse(shown.replace(" ", "") in bad.bodyAsText())
        assertNull(deps.factors.pending(id, now))
        assertEquals(HttpStatusCode.UnprocessableEntity, b.post("/security/totp/confirm", "totp" to codeFor(secret), from = "/security/totp/setup").status)
        assertNull(deps.factors.totp(id))

        val again = b.post("/security/totp/setup", from = "/security/totp/setup").bodyAsText()
        val secret2 = fromBase32(SECRET_IN_PAGE.find(again)!!.groupValues[1])
        val done = b.post("/security/totp/confirm", "totp" to codeFor(secret2), from = "/security/totp/setup").bodyAsText()
        assertEquals(10, RECOVERY_IN_PAGE.findAll(done).map { it.value }.toSet().size)
        assertTrue("shown only once" in done)
        assertNotNull(deps.factors.totp(id))
        assertEquals(10, deps.recovery.remaining(id))
        assertTrue(deps.audit.all(20).any { it.action == "TOTP_ADD" })
        assertTrue(MailKind.FACTOR_CHANGED in kinds())

        // Nothing returns the secret again.
        now += STEP
        b.stepUp("/security/totp/replace", "totp", codeFor(secret2))
        for (path in listOf("/security/totp/replace", "/security/recovery", "/")) {
            val text = b.get(path).bodyAsText()
            assertFalse(shown.replace(" ", "") in text.replace(" ", ""), path)
            assertFalse("<svg" in text, path)
        }
    }

    @Test fun `replace keeps the old secret until a new code is confirmed`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (old, _) = enableTotp(b)

        now += STEP
        b.stepUp("/security/totp/replace", "totp", codeFor(old))
        val page = b.post("/security/totp/replace", from = "/security/totp/replace").bodyAsText()
        val fresh = fromBase32(SECRET_IN_PAGE.find(page)!!.groupValues[1])
        assertFalse(fresh.contentEquals(old))

        // The old secret still signs in while the new one is pending.
        now += STEP
        val other = browser()
        other.signIn("ann@example.org")
        assertEquals("/", other.post("/signin/second-step", "totp" to codeFor(old), from = "/signin/second-step").location())

        now += STEP
        b.post("/security/totp/confirm", "totp" to codeFor(fresh), from = "/security/totp/replace")
        assertTrue(deps.audit.all(20).any { it.action == "TOTP_REPLACE" })

        now += STEP
        val third = browser()
        third.signIn("ann@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, third.post("/signin/second-step", "totp" to codeFor(old), from = "/signin/second-step").status)
        assertEquals("/", third.post("/signin/second-step", "totp" to codeFor(fresh), from = "/signin/second-step").location())
        assertEquals(10, deps.recovery.remaining(id), "replacing keeps the recovery codes")
    }

    @Test fun `two concurrent second steps with the same code let exactly one in`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, _) = enableTotp(b)
        now += STEP
        val code = codeFor(secret)
        val browsers = List(2) { browser().also { it.signIn("ann@example.org") } }
        val results = coroutineScope {
            browsers.map { br -> async { br.post("/signin/second-step", "totp" to code, from = "/signin/second-step") } }.awaitAll()
        }
        assertEquals(1, results.count { it.location() == "/" }, results.map { it.status }.toString())
        assertEquals(1, results.count { it.status == HttpStatusCode.UnprocessableEntity })
    }

    @Test fun `the step is claimed by exactly one of many threads`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        enableTotp(b)
        val step = now / STEP + 5
        val pool = Executors.newFixedThreadPool(8)
        val go = CountDownLatch(1)
        val wins = AtomicInteger()
        val fs = (1..8).map { pool.submit { go.await(); if (deps.factors.claimStep(id, step)) wins.incrementAndGet() } }
        go.countDown()
        fs.forEach { it.get() }
        pool.shutdown()
        assertEquals(1, wins.get())
    }

    @Test fun `a code from the step already used for setup is refused at sign-in`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, _) = enableTotp(b)
        val other = browser()
        other.signIn("ann@example.org")
        assertEquals(HttpStatusCode.UnprocessableEntity, other.post("/signin/second-step", "totp" to codeFor(secret), from = "/signin/second-step").status)
    }

    @Test fun `removing takes the secret and the recovery codes, and mails`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, _) = enableTotp(b)
        now += STEP
        b.stepUp("/security/totp/replace", "totp", codeFor(secret))
        val r = b.post("/security/totp/remove", from = "/security/totp/replace")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(null, deps.factors.totp(id))
        assertEquals(0, deps.recovery.remaining(id))
        assertTrue(deps.audit.all(20).any { it.action == "TOTP_REMOVE" && it.result == "OK" })
        assertEquals(2, kinds().count { it == MailKind.FACTOR_CHANGED })
    }

    @Test fun `removing is rate limited like the other step-up actions`() = accountApp {
        createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        b.stepUp("/security/totp/setup", "password", "Vx8#kQ2!mZr7@bTn4")
        val statuses = (0 until 12).map { b.post("/security/totp/remove", from = "/security/totp/setup").status }
        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
        assertTrue(statuses.first() != HttpStatusCode.TooManyRequests)
    }

    @Test fun `an owner cannot remove the last second factor`() = accountApp {
        val id = createAccount("ann@example.org")
        deps.db.tx { c -> c.prepareStatement("UPDATE accounts SET is_owner = 1 WHERE id = ?").use { it.setBytes(1, id); it.executeUpdate() } }
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, _) = enableTotp(b)
        now += STEP
        b.stepUp("/security/totp/replace", "totp", codeFor(secret))
        assertEquals(HttpStatusCode.Conflict, b.post("/security/totp/remove", from = "/security/totp/replace").status)
        assertNotNull(deps.factors.totp(id))
    }

    @Test fun `a game admin cannot remove it either, an ordinary account can`() = accountApp {
        val id = createAccount("ann@example.org")
        deps.db.tx { c ->
            c.prepareStatement("INSERT INTO role_grants (account_id, role, game, granted_at) VALUES (?, 'game_admin', NULL, 0)").use { it.setBytes(1, id); it.executeUpdate() }
        }
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, _) = enableTotp(b)
        now += STEP
        b.stepUp("/security/totp/replace", "totp", codeFor(secret))
        assertEquals(HttpStatusCode.Conflict, b.post("/security/totp/remove", from = "/security/totp/replace").status)
    }

    @Test fun `setup needs a step-up and a session`() = accountApp {
        createAccount("ann@example.org")
        assertEquals("/signin", browser().get("/security/totp/setup").location())
        val b = browser()
        b.signIn("ann@example.org")
        assertTrue(b.get("/security/totp/setup").location()!!.startsWith("/step-up"))
        assertTrue(b.get("/security/totp/confirm").status != HttpStatusCode.OK)
    }
}

class RecoveryStepTest {
    @Test fun `after the first authenticator app the codes page leads on, and the next pages open`() = accountApp {
        val id = createAccount("ann@example.org")
        val b = browser()
        b.signIn("ann@example.org")
        val (secret, done) = enableTotp(b)
        assertEquals(10, RECOVERY_IN_PAGE.findAll(done).map { it.value }.toSet().size)
        assertTrue("href=\"/security\"" in done && "Continue to your security settings" in done, "a way on from the one-time codes page")
        assertEquals(HttpStatusCode.OK, b.get("/security").status)
        assertEquals(HttpStatusCode.OK, b.get("/").status)
        // The recovery page and a regeneration (which now needs a strong step-up) also end with a way on.
        assertEquals(HttpStatusCode.OK, b.get("/security/recovery").status)
        now += STEP
        b.stepUp("/security/recovery", "totp", codeFor(secret))
        val regenerated = b.post("/security/recovery/regenerate", from = "/security/recovery").bodyAsText()
        assertEquals(10, RECOVERY_IN_PAGE.findAll(regenerated).map { it.value }.toSet().size)
        assertTrue("href=\"/security\"" in regenerated)
        assertEquals(10, deps.recovery.remaining(id))
    }
}
