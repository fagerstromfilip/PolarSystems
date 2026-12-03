package net.polarsystems.web.http

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class ClientIpTest {
    @Test fun `X-Real-IP from a non-loopback peer is ignored`() =
        assertEquals("10.0.0.5", resolveClientIp("10.0.0.5", "1.2.3.4").hostAddress)

    @Test fun `X-Real-IP from loopback peers is used`() {
        assertEquals("1.2.3.4", resolveClientIp("127.0.0.1", "1.2.3.4").hostAddress)
        assertEquals("1.2.3.4", resolveClientIp("::1", "1.2.3.4").hostAddress)
    }

    @Test fun `malformed or name X-Real-IP falls back to the peer`() {
        assertEquals("127.0.0.1", resolveClientIp("127.0.0.1", "evil.example").hostAddress)
        assertEquals("127.0.0.1", resolveClientIp("127.0.0.1", "1.2.3.4, 5.6.7.8").hostAddress)
    }

    @Test fun `rate key is the IPv4 address or the IPv6 slash 64`() {
        assertEquals("2001:db8:1:2::/64", rateKey(InetAddress.getByName("2001:db8:1:2:3:4:5:6")))
        assertEquals("192.0.2.9", rateKey(InetAddress.getByName("192.0.2.9")))
    }

    @Test fun `display ip is slash 24 or slash 48`() {
        assertEquals("192.0.2.0/24", displayIp(InetAddress.getByName("192.0.2.9")))
        assertEquals("2001:db8:1::/48", displayIp(InetAddress.getByName("2001:db8:1:2:3:4:5:6")))
    }
}
