package net.polarsystems.web.http

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext
import io.ktor.util.AttributeKey
import net.polarsystems.web.config.Hosts
import net.polarsystems.webui.Site

private val MISDIRECTED_REQUEST = HttpStatusCode(421, "Misdirected Request")

internal val HostsKey = AttributeKey<Hosts>("polarweb.hosts")

/**
 * `Host` header lowercased with a numeric port stripped (IPv6 literals in brackets are kept whole); null when the header
 * is missing or malformed, so the caller answers 421.
 */
fun requestHost(call: ApplicationCall): String? {
    val raw = call.request.headers[HttpHeaders.Host]?.trim()?.lowercase() ?: return null
    val host: String
    val port: String?
    if (raw.startsWith("[")) {
        val close = raw.indexOf(']')
        if (close < 0) return null
        host = raw.substring(0, close + 1)
        val rest = raw.substring(close + 1)
        if (rest.isEmpty()) port = null else if (rest.startsWith(":")) port = rest.substring(1) else return null
    } else {
        host = raw.substringBefore(':')
        port = if (':' in raw) raw.substringAfter(':') else null
    }
    if (host.isEmpty()) return null
    if (port != null && (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' })) return null
    return host
}

/** The configured host for [site], or null for a site polarweb does not serve. */
fun Hosts.hostFor(site: Site): String? = when (site) {
    Site.ACCOUNT -> account
    Site.DASH -> dash
    Site.DOCS -> docs
    else -> null
}

fun Hosts.all(): Set<String> = listOfNotNull(account, dash, docs).toSet()

private class HostSelector(val host: String?) : RouteSelector() {
    override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int): RouteSelectorEvaluation {
        return if (host != null && requestHost(context.call) == host) RouteSelectorEvaluation.Constant else RouteSelectorEvaluation.Failed
    }

    override fun toString() = "(host ${host ?: "-"})"
}

/** Routes inside [build] are reachable only with the `Host` configured for [site]; otherwise they do not match (404). */
fun Route.hostRoute(site: Site, build: Route.() -> Unit): Route {
    val hosts = application.attributes.getOrNull(HostsKey)
        ?: error("hostRoute used before polarweb(deps) installed host routing")
    return createChild(HostSelector(hosts.hostFor(site))).also(build)
}

/** Answers 421 with a plain body for any `Host` that is not one of the configured hosts. */
internal val HostGuard = createApplicationPlugin("HostGuard") {
    onCall { call ->
        val hosts = call.application.attributes[HostsKey]
        if (requestHost(call) !in hosts.all()) {
            call.respondText("Misdirected request", ContentType.Text.Plain, MISDIRECTED_REQUEST)
        }
    }
}

internal fun Application.installHostRouting(hosts: Hosts) {
    attributes.put(HostsKey, hosts)
    install(HostGuard)
}
