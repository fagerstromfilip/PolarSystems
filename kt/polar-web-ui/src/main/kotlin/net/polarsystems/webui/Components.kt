package net.polarsystems.webui

import kotlinx.html.ButtonType
import kotlinx.html.FORM
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.pre
import kotlinx.html.span
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import kotlinx.html.code
import kotlinx.html.FormMethod
import kotlinx.html.tabIndex

enum class AlertKind(internal val cls: String) {
    INFO("alert-info"), SUCCESS("alert-success"), WARNING("alert-warning"), ERROR("alert-error"),
}

enum class BadgeKind(internal val cls: String?) {
    NEUTRAL(null), OK("badge-ok"), WARN("badge-warn"), ERROR("badge-error"),
}

/** A message box. Errors and warnings are announced at once; the rest politely. */
fun FlowContent.alert(kind: AlertKind, text: String) {
    div("alert ${kind.cls}") {
        attributes["role"] = if (kind == AlertKind.ERROR || kind == AlertKind.WARNING) "alert" else "status"
        p { +text }
    }
}

/**
 * A POST form in a card. Adds the hidden `_csrf` field when [csrf] is not null. Pass the page's own
 * action path; the server refuses cross-site posts, and the CSP only allows `form-action 'self'`.
 */
fun FlowContent.formCard(action: String, csrf: String?, block: FORM.() -> Unit) {
    form(action = action, method = FormMethod.post, classes = "formcard card") {
        if (csrf != null) input(type = InputType.hidden, name = "_csrf") { value = csrf }
        block()
    }
}

/**
 * A labelled input. With an [error], the input gets `aria-invalid` and `aria-describedby`, and the message
 * is shown under it. [maxLength] always applies, because every field has a length cap.
 */
fun FORM.field(
    name: String,
    label: String,
    type: InputType,
    autocomplete: String,
    required: Boolean,
    maxLength: Int,
    error: String? = null,
) {
    val inputId = "f-$name"
    val errorId = "$inputId-error"
    div("field") {
        label { htmlFor = inputId; +label }
        input(type = type, name = name) {
            id = inputId
            attributes["autocomplete"] = autocomplete
            attributes["maxlength"] = maxLength.toString()
            if (required) attributes["required"] = "required"
            if (error != null) {
                attributes["aria-invalid"] = "true"
                attributes["aria-describedby"] = errorId
            }
        }
        if (error != null) p("field-error") { id = errorId; +error }
    }
}

private fun FORM.styledButton(text: String, cls: String) {
    button(type = ButtonType.submit, classes = "btn $cls") { +text }
}

fun FORM.primaryButton(text: String) = styledButton(text, "btn-primary")
fun FORM.secondaryButton(text: String) = styledButton(text, "btn-secondary")
fun FORM.dangerButton(text: String) = styledButton(text, "btn-danger")

/** A table that scrolls sideways inside its own wrapper instead of widening the page. */
fun FlowContent.dataTable(label: String, headers: List<String>, rows: List<List<String>>) {
    div("table-wrap") {
        tabIndex = "0"
        attributes["role"] = "region"
        attributes["aria-label"] = label
        table {
            thead { tr { headers.forEach { th { attributes["scope"] = "col"; +it } } } }
            tbody { rows.forEach { row -> tr { row.forEach { td { +it } } } } }
        }
    }
}

fun FlowContent.codeBlock(text: String) {
    pre("code-block") { code { +text } }
}

fun FlowContent.badge(text: String, kind: BadgeKind = BadgeKind.NEUTRAL) {
    span(listOfNotNull("badge", kind.cls).joinToString(" ")) { +text }
}
