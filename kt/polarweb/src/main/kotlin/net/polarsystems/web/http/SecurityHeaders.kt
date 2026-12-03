package net.polarsystems.web.http

import io.ktor.http.HttpHeaders
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.routing.Route
import io.ktor.util.AttributeKey

private const val CSP_BASE =
    "default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
private const val CSP_PASSKEY = "$CSP_BASE; script-src 'self'; connect-src 'self'; require-trusted-types-for 'script'"

private val PERMISSIONS_POLICY = listOf(
    "accelerometer=()", "autoplay=()", "camera=()", "display-capture=()", "geolocation=()",
    "gyroscope=()", "hid=()", "magnetometer=()", "microphone=()", "midi=()", "payment=()", "serial=()", "usb=()",
    "fullscreen=()", "clipboard-read=()", "clipboard-write=()", "encrypted-media=()", "picture-in-picture=()",
    "screen-wake-lock=()", "idle-detection=()", "xr-spatial-tracking=()", "browsing-topics=()",
    "publickey-credentials-get=(self)", "publickey-credentials-create=(self)",
).joinToString(", ")

private val STATIC_HEADERS = listOf(
    "Strict-Transport-Security" to "max-age=63072000; includeSubDomains",
    "Cross-Origin-Opener-Policy" to "same-origin",
    "Cross-Origin-Resource-Policy" to "same-origin",
    "Referrer-Policy" to "same-origin",
    "X-Content-Type-Options" to "nosniff",
    "Permissions-Policy" to PERMISSIONS_POLICY,
)

private val PasskeyPageKey = AttributeKey<Boolean>("polarweb.passkeyPage")

/**
 * Sets the global security headers on every response: pages, errors, 404s and 421s alike (the hook runs for whatever
 * is about to be sent). `Cache-Control: no-store` is the default for dynamic pages; a handler that sets its own
 * `Cache-Control` (static files) keeps it. Routes inside [passkeyPage] get the CSP that allows the one script.
 */
val SecurityHeaders = createApplicationPlugin("SecurityHeaders") {
    on(ResponseBodyReadyForSend) { call, _ ->
        val headers = call.response.headers
        for ((name, value) in STATIC_HEADERS) if (!headers.contains(name)) headers.append(name, value)
        if (!headers.contains("Content-Security-Policy")) {
            headers.append("Content-Security-Policy", if (call.attributes.getOrNull(PasskeyPageKey) == true) CSP_PASSKEY else CSP_BASE)
        }
        if (!headers.contains(HttpHeaders.CacheControl)) headers.append(HttpHeaders.CacheControl, "no-store")
    }
}

private val PasskeyPageMarker = createRouteScopedPlugin("PasskeyPage") {
    onCall { call -> call.attributes.put(PasskeyPageKey, true) }
}

/** Marks this route (and its children) as a passkey page: its CSP adds `script-src 'self'` for `/static/webauthn.js`. */
fun Route.passkeyPage() {
    install(PasskeyPageMarker)
}
