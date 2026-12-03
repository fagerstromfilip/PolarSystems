package net.polarsystems.web.http

import io.ktor.server.application.ApplicationCall
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

private val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
private val LOOPBACK_V6: InetAddress = InetAddress.getByAddress(ByteArray(15) + byteArrayOf(1))

/** An IP literal as an address, or null. Never resolves names: anything that is not a literal is rejected first. */
internal fun parseIpLiteral(raw: String): InetAddress? {
    val text = raw.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
    val ok = if (':' in text) {
        text.length in 2..45 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    } else {
        val parts = text.split('.')
        parts.size == 4 && parts.all { p -> p.length in 1..3 && p.all { it in '0'..'9' } && p.toInt() <= 255 }
    }
    if (!ok) return null
    return try {
        InetAddress.getByName(text)
    } catch (_: java.net.UnknownHostException) {
        null
    }
}

/**
 * The client address: `X-Real-IP` (set by nginx) only when the TCP peer is exactly 127.0.0.1 or ::1, otherwise the
 * peer itself. A malformed `X-Real-IP` from the proxy is ignored, so the loopback address is used.
 */
internal fun resolveClientIp(peer: String, xRealIp: String?): InetAddress {
    val peerIp = parseIpLiteral(peer) ?: throw IllegalStateException("peer address is not an IP literal")
    if (peerIp == LOOPBACK_V4 || peerIp == LOOPBACK_V6) {
        xRealIp?.let { parseIpLiteral(it) }?.let { return it }
    }
    return peerIp
}

fun ApplicationCall.clientIp(): InetAddress =
    resolveClientIp(request.local.remoteAddress, request.headers["X-Real-IP"])

private fun v6groups(ip: Inet6Address, count: Int): List<String> =
    (0 until count).map { i ->
        val b = ip.address
        (((b[2 * i].toInt() and 0xff) shl 8) or (b[2 * i + 1].toInt() and 0xff)).toString(16)
    }

/** What the rate limiter keys on: the IPv4 address, or the IPv6 /64 prefix such as `2001:db8:1:2::/64`. */
fun rateKey(ip: InetAddress): String = when (ip) {
    is Inet6Address -> v6groups(ip, 4).joinToString(":") + "::/64"
    else -> ip.hostAddress
}

/** What the audit log stores: the IPv4 /24 (`192.0.2.0/24`) or the IPv6 /48 (`2001:db8:1::/48`). */
fun displayIp(ip: InetAddress): String = when (ip) {
    is Inet6Address -> v6groups(ip, 3).joinToString(":") + "::/48"
    is Inet4Address -> ip.address.let { "${it[0].toInt() and 0xff}.${it[1].toInt() and 0xff}.${it[2].toInt() and 0xff}.0/24" }
    else -> ip.hostAddress
}
