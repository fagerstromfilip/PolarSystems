package net.polarsystems.web.link

import kotlinx.html.a
import kotlinx.html.p
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.web.account.accountPage
import net.polarsystems.webui.Banner
import net.polarsystems.webui.dangerButton
import net.polarsystems.webui.formCard

/** Pages of the Discord link. Only the account is ever named; the Discord ID is not shown. Strings are in `web-account.ftl`. */
internal class DiscordPages(private val tr: Translator) {
    private fun t(key: String) = tr.t(Locale.EN, "web-account-link-$key")

    fun overview(linked: Boolean, banner: Banner?, gameAccounts: Boolean = false) = tr.accountPage(t("title"), banner) {
        if (linked) {
            p { +t("linked") }
            p { a(href = UNLINK_PAGE) { +t("unlink") } }
            if (gameAccounts) p { a(href = "/link/games") { +tr.t(Locale.EN, "web-account-games-link") } }
        } else {
            p { +t("not-linked") }
            p { a(href = "/link/discord", classes = "btn btn-primary") { +t("start") } }
        }
    }

    fun confirmUnlink(csrf: String) = tr.accountPage(t("unlink-title")) {
        p { +t("unlink-text") }
        formCard(UNLINK_PAGE, csrf) { dangerButton(t("unlink-submit")) }
        p { a(href = LINK_PAGE) { +t("cancel") } }
    }

    fun failed() = tr.accountPage(t("failed-title")) {
        p { +t("failed-text") }
        p { a(href = LINK_PAGE) { +t("back") } }
    }

    fun taken() = tr.accountPage(t("taken-title")) {
        p { +t("taken-text") }
        p { a(href = LINK_PAGE) { +t("back") } }
    }

    fun alreadyLinked() = tr.accountPage(t("already-title")) {
        p { +t("already-text") }
        p { a(href = LINK_PAGE) { +t("back") } }
    }
}
