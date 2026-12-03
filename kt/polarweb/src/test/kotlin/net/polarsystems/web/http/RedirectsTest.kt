package net.polarsystems.web.http

import net.polarsystems.webui.Site
import kotlin.test.Test
import kotlin.test.assertEquals

class RedirectsTest {
    @Test fun `unsafe targets become root`() {
        for (bad in listOf("//evil", "/\\evil", "https://evil", "/%2F%2Fevil", "javascript:alert(1)", "evil", "", "/security/../x", "/security\\x", "/security/\n", "/other")) {
            assertEquals("/", safeNext(bad, Site.ACCOUNT), bad)
        }
        assertEquals("/", safeNext(null, Site.ACCOUNT))
        assertEquals("/", safeNext("/security/devices", Site.WWW))
        assertEquals("/", safeNext("/securityx", Site.ACCOUNT))
    }

    @Test fun `sign-in and token routes are refused`() {
        for (p in listOf("/signin", "/reset", "/verify", "/step-up", "/handoff")) assertEquals("/", safeNext(p, Site.ACCOUNT), p)
        assertEquals("/", safeNext("/search", Site.DOCS))
        assertEquals("/", safeNext("/users", Site.DASH))
    }

    @Test fun `allowlisted paths are kept`() {
        assertEquals("/security/devices", safeNext("/security/devices", Site.ACCOUNT))
        assertEquals("/security", safeNext("/security", Site.ACCOUNT))
        assertEquals("/security/devices?x=1", safeNext("/security/devices?x=1", Site.ACCOUNT))
        assertEquals("/", safeNext("/", Site.ACCOUNT))
        assertEquals("/servers/1", safeNext("/servers/1", Site.DASH))
        for (p in listOf("/link", "/data", "/welcome")) assertEquals(p, safeNext(p, Site.ACCOUNT))
        for (p in listOf("/games", "/owner")) assertEquals(p, safeNext(p, Site.DASH))
    }
}
