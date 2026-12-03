package net.polarsystems.web.dash

import io.ktor.client.statement.bodyAsText
import net.polarsystems.web.support.accountApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StaticTest {
    @Test fun `the dash host serves its static files and a favicon`() = accountApp {
        val dash = browser().on(DASH_HOST)
        assertEquals(200, dash.get("/static/polar.css").status.value)
        assertTrue(dash.get("/static/webauthn.js").bodyAsText().isNotEmpty())
        val icon = dash.get("/favicon.ico")
        assertEquals(204, icon.status.value)
        assertEquals("public, max-age=86400", icon.headers["Cache-Control"])
        assertEquals(404, dash.get("/static/../x").status.value)
        assertEquals(404, dash.get("/static/%2e%2e/x").status.value)
    }
}
