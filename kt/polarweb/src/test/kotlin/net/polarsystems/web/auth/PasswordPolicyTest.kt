package net.polarsystems.web.auth

import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import java.util.Random
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PasswordPolicyTest {
    private val never = object : PwnedCheck { override suspend fun isPwned(password: String) = false }
    private val policy = PasswordPolicy(never)
    private val email = "filipfagerstrom@example.org"

    private fun eval(pw: String, e: String = email, name: String = "Filip") = runBlocking { policy.evaluate(pw, e, name) }
    private fun reasons(r: PolicyResult) = (r as PolicyResult.Refused).reasons

    private val alnum = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!#%&"
    private fun random(n: Int) = Random(42).let { r -> String(CharArray(n) { alnum[r.nextInt(alnum.length)] }) }

    @Test fun `11 code points is too short`() {
        val pw = "åäöåäöåäöåä"
        assertEquals(11, pw.codePointCount(0, pw.length))
        assertTrue("pw-too-short" in reasons(eval(pw)))
    }

    @Test fun `short length counts NFC code points`() {
        val decomposed = "é".repeat(11) // 22 code points, 11 after NFC
        assertTrue("pw-too-short" in reasons(eval(decomposed)))
    }

    @Test fun `8192 ASCII bytes pass`() {
        val pw = random(8192)
        assertEquals(8192, pw.toByteArray().size)
        assertEquals(PolicyResult.Ok, eval(pw, "zq@xj.invalid", "Zed"))
    }

    @Test fun `8193 bytes get the exact comic message`() {
        val pw = "a".repeat(8191) + "é"
        assertEquals(8193, pw.toByteArray().size)
        assertEquals(listOf("pw-too-long"), reasons(eval(pw)))
        val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)
        assertEquals(
            "That password is longer than 65,536 bits (8,192 bytes). We admire the commitment, but please keep it under that.",
            tr.t(Locale.EN, "pw-too-long"),
        )
    }

    @Test fun `every reason has a message`() {
        val tr = Translator(Resources.NAMES + Resources.WEB_NAMES)
        for (k in listOf("pw-too-short", "pw-too-long", "pw-weak", "pw-contains-identity", "pw-breached")) assertTrue(tr.has(k), k)
    }

    @Test fun `a famous passphrase is weak or breached`() {
        // The estimator may rate it 4; HIBP (here a fake that knows it) lists it.
        val hibp = object : PwnedCheck { override suspend fun isPwned(password: String) = password == "correcthorsebatterystaple" }
        val r = reasons(runBlocking { PasswordPolicy(hibp).evaluate("correcthorsebatterystaple", email, "Filip") })
        assertTrue("pw-weak" in r || "pw-breached" in r)
    }

    @Test fun `identity parts are refused case-insensitively`() {
        assertTrue("pw-contains-identity" in reasons(eval("Xq7!FILIPFAGERSTROM-kz9#Lm2")))
        assertTrue("pw-contains-identity" in reasons(eval("Xq7!eXaMpLe-kz9#Lm2Pw")))
        assertTrue("pw-contains-identity" in reasons(eval("Xq7!anna-lindqvist-kz9#Lm2", "a@b.c", "Anna Lindqvist")))
    }

    @Test fun `a strong unrelated password is ok and the breach check runs last`() {
        assertEquals(PolicyResult.Ok, eval(random(40), "zq@xj.invalid", "Zed"))
        val breached = PasswordPolicy(object : PwnedCheck { override suspend fun isPwned(password: String) = true })
        assertEquals(listOf("pw-breached"), reasons(runBlocking { breached.evaluate(random(40), "zq@xj.invalid", "Zed") }))
    }

    @Test fun `8192 bytes are evaluated in under 500 ms`() {
        val pw = random(8192)
        eval(pw, "zq@xj.invalid", "Zed") // loads the estimator's dictionaries
        val ms = measureTimeMillis { eval(pw, "zq@xj.invalid", "Zed") }
        assertTrue(ms < 500, "took $ms ms")
    }
}
