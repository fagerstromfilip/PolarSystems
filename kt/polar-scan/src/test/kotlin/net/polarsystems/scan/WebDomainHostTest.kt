package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WebDomainHostTest {
    @Test
    fun domainHostOfAWebUrl() {
        assertEquals("example.com", webDomainHost("http://Example.COM:8080/x?y#z"))
        assertEquals("sub.example.com", webDomainHost("https://sub.example.com./"))
        assertEquals("xn--exmple-cua.com", webDomainHost("http://exämple.com"))
        assertNull(webDomainHost("http://1.2.3.4/"))
        assertNull(webDomainHost("http://[::1]/"))
        assertNull(webDomainHost("ftp://example.com"))
        assertNull(webDomainHost("example.com"))
    }
}
