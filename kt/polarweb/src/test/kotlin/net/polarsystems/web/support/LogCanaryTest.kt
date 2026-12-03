package net.polarsystems.web.support

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import net.polarsystems.web.http.Fixture
import net.polarsystems.web.http.asHost
import net.polarsystems.web.http.form
import net.polarsystems.web.http.HOST
import kotlin.test.Test
import kotlin.test.assertTrue

class LogCanaryTest {
    @Test fun `canary secrets in query, form and header never reach the log, even when the route fails`() {
        val captured = SecretCanary.capture {
            Fixture().run {
                val q = "?p=${SecretCanary.PASSWORD}&t=${SecretCanary.TOTP_SECRET}&c=${SecretCanary.EMAIL_CODE}"
                client.get("/boom$q") {
                    asHost()
                    header(HttpHeaders.Authorization, "Bearer ${SecretCanary.API_KEY}")
                    header(HttpHeaders.Cookie, "session=${SecretCanary.SESSION_TOKEN}")
                }
                client.form("/boom", SecretCanary.values.mapIndexed { i, v -> "f$i=$v" }.joinToString("&"))
                client.get("/healthz") { asHost() }
            }
        }
        assertTrue(captured.contains("event=request"), "one request line per request expected: $captured")
        assertTrue(captured.contains("event=incident"), captured)
        SecretCanary.assertNotLogged(captured)
    }

    @Test fun `canaries in a malformed cookie, a bad Content-Length and a bad form body are not logged`() {
        val c = SecretCanary.PASSWORD + SecretCanary.SESSION_TOKEN
        val captured = SecretCanary.capture {
            Fixture().run {
                client.get("/healthz") { asHost(); header(HttpHeaders.Cookie, "a=%zz$c; \"b=$c; =$c; ${SecretCanary.API_KEY}") }
                client.get("/healthz") { asHost(); header(HttpHeaders.Cookie, "__Host-ps_device=%%${SecretCanary.TOTP_SECRET}") }
                client.form("/submit", "email=%zz${SecretCanary.EMAIL_CODE}&name=%${SecretCanary.PASSWORD}&&=${SecretCanary.TOTP_SECRET}", extra = {
                    header(HttpHeaders.ContentLength, "x${SecretCanary.SESSION_TOKEN}")
                })
                client.form("/submit", "email=%zz${SecretCanary.EMAIL_CODE}&name=%${SecretCanary.PASSWORD}&&=${SecretCanary.TOTP_SECRET}")
                client.form("/api", SecretCanary.values.joinToString("&") + "%", extra = { header(HttpHeaders.ContentLength, "99999999") })
            }
        }
        assertTrue(captured.contains("event=request"), captured)
        SecretCanary.assertNotLogged(captured)
    }
}
