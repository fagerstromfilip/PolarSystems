package net.polarsystems.web.account

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import net.polarsystems.web.auth.Totp
import net.polarsystems.web.support.AccountEnv
import net.polarsystems.web.support.Browser
import net.polarsystems.web.support.GOOD_PASSWORD

internal const val STEP = Totp.STEP_MS

internal fun fromBase32(s: String): ByteArray {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    var buffer = 0
    var bits = 0
    val out = ArrayList<Byte>()
    for (ch in s.filter { it != ' ' }) {
        buffer = (buffer shl 5) or alphabet.indexOf(ch)
        bits += 5
        if (bits >= 8) { out += (buffer shr (bits - 8)).toByte(); bits -= 8; buffer = buffer and ((1 shl bits) - 1) }
    }
    return out.toByteArray()
}

internal val SECRET_IN_PAGE = Regex("""<code>([A-Z2-7 ]{20,})</code>""")
internal val RECOVERY_IN_PAGE = Regex("""[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z]{5}""")

internal fun AccountEnv.codeFor(secret: ByteArray) = Totp.code(secret, now / STEP)

internal suspend fun Browser.signIn(email: String) {
    post("/signin", "email" to email, "password" to GOOD_PASSWORD, from = "/signin")
}

/** A step-up with the password (an account without a second factor) or with a TOTP code. */
internal suspend fun Browser.stepUp(next: String, field: String, value: String) {
    post("/step-up", field to value, "next" to next, from = "/step-up")
}

/** Sets TOTP up for a password-only account that is signed in on [b]; returns the secret and the page of the confirm response. */
internal suspend fun AccountEnv.enableTotp(b: Browser): Pair<ByteArray, String> {
    b.stepUp("/security/totp/setup", "password", GOOD_PASSWORD)
    val page = b.post("/security/totp/setup", from = "/security/totp/setup").bodyAsText()
    val secret = fromBase32(SECRET_IN_PAGE.find(page)!!.groupValues[1])
    val done = b.post("/security/totp/confirm", "totp" to codeFor(secret), from = "/security/totp/setup")
    return secret to done.bodyAsText()
}

internal fun HttpResponse.location(): String? = headers[HttpHeaders.Location]

/** Marks the sign-in of [b] as having just passed a strong step-up (a stand-in for a passkey or authenticator check). */
internal fun AccountEnv.strongStepUp(b: Browser) {
    deps.sessions.resolve(b.cookies[net.polarsystems.web.auth.ACCOUNT_COOKIE], net.polarsystems.webui.Site.ACCOUNT)!!
        .let { deps.sessions.markStepUp(it, true) }
}
