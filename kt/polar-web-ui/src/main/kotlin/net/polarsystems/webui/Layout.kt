package net.polarsystems.webui

import kotlinx.html.FlowContent
import kotlinx.html.HEAD
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.div
import kotlinx.html.footer
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.html
import kotlinx.html.lang
import kotlinx.html.li
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.small
import kotlinx.html.stream.createHTML
import kotlinx.html.title
import kotlinx.html.ul
import kotlinx.html.unsafe
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import java.net.URLEncoder

const val CSS_PATH = "/static/polar.css"
const val SOURCE_URL = "https://github.com/fagerstromfilip/PolarSystems"
const val PRIVACY_URL = "https://polarsystems.net/privacy"
const val TERMS_URL = "https://polarsystems.net/terms"
const val COOKIES_URL = "https://polarsystems.net/cookies"
const val SECURITY_URL = "https://polarsystems.net/security"

enum class Site(internal val key: String) {
    WWW("www"), DOCS("docs"), GET("get"), ACCOUNT("account"), DASH("dash"), BOT("bot"),
}

data class NavItem(val label: String, val href: String, val current: Boolean = false)

data class Banner(val kind: AlertKind, val text: String)

/**
 * Per-request values for the theme links, set by the server around a request so pages built far from it need no extra
 * argument: the `ps_theme` cookie value, the account site's base URL and the absolute https URL of the page.
 */
data class PageChrome(val theme: String?, val accountBase: String?, val pageUrl: String?)

val pageChrome = ThreadLocal<PageChrome?>()

data class PageMeta(
    val site: Site,
    val title: String,
    val lang: String = "en",
    val passkeyScript: Boolean = false,
    val nav: List<NavItem> = emptyList(),
    val banner: Banner? = null,
    /** "light" or "dark" when the visitor chose one, else null (follow the system). */
    val theme: String? = pageChrome.get()?.theme,
    /** Base URL of the account site, home of `/theme`; null leaves the theme links out. */
    val accountBase: String? = pageChrome.get()?.accountBase,
    /** Absolute https URL of this page; where `/theme` returns to. */
    val pageUrl: String? = pageChrome.get()?.pageUrl,
)

/** The only script any page may load. A fixed string, so nothing from data reaches the markup. */
private const val PASSKEY_SCRIPT_TAG = """<script src="/static/webauthn.js" defer></script>"""

private fun HEAD.pageHead(meta: PageMeta) {
    meta(charset = "utf-8")
    meta(name = "viewport", content = "width=device-width, initial-scale=1")
    meta(name = "color-scheme", content = "light dark")
    title(meta.title)
    link(rel = "stylesheet", href = CSS_PATH)
    if (meta.passkeyScript) unsafe { +PASSKEY_SCRIPT_TAG }
}

/** A full HTML5 document: skip link, header, optional banner, `<main id="main">`, footer. */
fun renderPage(meta: PageMeta, tr: Translator, body: FlowContent.() -> Unit): String {
    fun t(key: String) = tr.t(Locale.EN, key)
    val doc = createHTML(prettyPrint = false).html {
        lang = meta.lang
        meta.theme?.let { attributes["data-theme"] = it }
        head { pageHead(meta) }
        body("site-${meta.site.key}") {
            a(href = "#main", classes = "skip-link") { +t("web-common-skip") }
            header("site-header") {
                div("bar") {
                    a(href = "/", classes = "brand") {
                        +t("web-common-brand")
                        if (meta.site != Site.WWW) small { +t("web-common-site-${meta.site.key}") }
                    }
                    if (meta.nav.isNotEmpty()) {
                        nav("site-nav") {
                            attributes["aria-label"] = t("web-common-nav-label")
                            ul {
                                meta.nav.forEach { item ->
                                    li {
                                        a(href = item.href) {
                                            if (item.current) attributes["aria-current"] = "page"
                                            +item.label
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            div("banner") { meta.banner?.let { alert(it.kind, it.text) } }
            main { id = "main"; body() }
            footer("site-footer") {
                div("footer-inner") {
                    p { +t("web-common-footer-licence") }
                    nav {
                        attributes["aria-label"] = t("web-common-footer-label")
                        ul {
                            li { a(href = SOURCE_URL) { +t("web-common-footer-source") } }
                            li { a(href = PRIVACY_URL) { +t("web-common-footer-privacy") } }
                            li { a(href = TERMS_URL) { +t("web-common-footer-terms") } }
                            li { a(href = COOKIES_URL) { +t("web-common-footer-cookies") } }
                            li { a(href = SECURITY_URL) { +t("web-common-footer-security") } }
                        }
                    }
                    if (meta.accountBase != null && meta.pageUrl != null) {
                        nav {
                            attributes["aria-label"] = t("web-common-theme")
                            +"${t("web-common-theme")}:"
                            val next = URLEncoder.encode(meta.pageUrl, Charsets.UTF_8)
                            for (v in listOf("light", "dark", "system")) {
                                a(href = "${meta.accountBase}/theme?set=$v&next=$next") {
                                    if ((meta.theme ?: "system") == v) attributes["aria-current"] = "true"
                                    +t("web-common-theme-$v")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    return "<!DOCTYPE html>\n$doc"
}
