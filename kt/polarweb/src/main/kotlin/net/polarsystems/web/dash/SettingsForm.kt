package net.polarsystems.web.dash

import kotlinx.html.FORM
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.textArea
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import net.polarsystems.botapi.Change
import net.polarsystems.botapi.DirectoryAnswer
import net.polarsystems.botapi.SettingDto
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.webui.codeBlock
import net.polarsystems.webui.dataTable
import net.polarsystems.webui.primaryButton

/** The setting types the bot sends (lowercase on the wire). Anything else is shown as read-only text. */
internal enum class Kind {
    BOOL, INT_RANGE, ENUM, CHANNEL, ROLE, ROLE_LEVEL_MAP, TEXT, READ_ONLY;

    val editable get() = this != ROLE_LEVEL_MAP && this != READ_ONLY
}

internal fun SettingDto.kind(): Kind = Kind.entries.firstOrNull { it.name.equals(type, ignoreCase = true) } ?: Kind.READ_ONLY

private const val TEXT_MAX = 4000
private const val ID_MAX = 20
internal const val MARK = "~"

/** Each editable field also carries the value it was shown with, so a stale form changes only what the person touched. */
internal const val OLD = "o."

/** Settings that cannot be switched off with an empty choice. */
private val NOT_EMPTY = setOf("welcome.channel")

/** The form fields a POST for [settings] may carry: each key, and a marker for each checkbox (an unchecked box sends nothing). */
internal fun formFields(settings: List<SettingDto>): Map<String, Int> {
    val out = LinkedHashMap<String, Int>()
    for (s in settings) {
        val k = s.kind()
        if (!k.editable) continue
        out[s.key] = if (k == Kind.TEXT) TEXT_MAX else 64
        out[OLD + s.key] = out.getValue(s.key)
        if (k == Kind.BOOL) out[MARK + s.key] = 1
    }
    return out
}

/** What a submitted form changes: the changes to send (only keys whose value differs) and the per-field messages (keys of `web-dash-err-*`). */
internal class FormDiff(val changes: List<Change>, val problems: Map<String, String>)

private fun SettingDto.current(): String = when (val v = value) {
    is JsonNull -> ""
    is JsonPrimitive -> v.content
    else -> v.toString()
}

/**
 * Compares [form] with the current values. A setting the user's [level] is too low for, a read-only one and one that was not on
 * the form are skipped, so a forged field changes nothing here (the bot checks the level again anyway).
 */
internal fun changesFor(settings: List<SettingDto>, level: Int, form: Map<String, String>): FormDiff {
    val changes = ArrayList<Change>()
    val problems = LinkedHashMap<String, String>()
    for (s in settings) {
        val kind = s.kind()
        if (!kind.editable || s.requiredLevel > level) continue
        val raw = form[s.key]
        // What the form showed; without it (a hand-made request) what is stored now.
        val old = form[OLD + s.key] ?: s.current()
        when (kind) {
            Kind.BOOL -> if ((MARK + s.key) in form) {
                val on = raw != null
                val was = form[OLD + s.key]?.let { it == "1" } ?: ((s.value as? JsonPrimitive)?.booleanOrNull == true)
                if (on != was) changes += Change(s.key, JsonPrimitive(on))
            }
            Kind.INT_RANGE -> if (raw != null) {
                val n = raw.trim().takeIf { it.length in 1..18 }?.toLongOrNull()
                val range = s.allowed as? JsonObject
                val min = (range?.get("min") as? JsonPrimitive)?.longOrNull
                val max = (range?.get("max") as? JsonPrimitive)?.longOrNull
                when {
                    n == null || (min != null && n < min) || (max != null && n > max) -> problems[s.key] = "number"
                    n != old.toLongOrNull() -> changes += Change(s.key, JsonPrimitive(n))
                }
            }
            Kind.ENUM -> if (raw != null) {
                val choices = (s.allowed as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                when {
                    raw !in choices -> problems[s.key] = "choice"
                    raw != old -> changes += Change(s.key, JsonPrimitive(raw))
                }
            }
            Kind.CHANNEL, Kind.ROLE -> if (raw != null) {
                val id = raw.trim()
                when {
                    id.isNotEmpty() && (id.length > ID_MAX || !id.all { it in '0'..'9' }) -> problems[s.key] = "id"
                    id != old -> changes += Change(s.key, if (id.isEmpty()) JsonNull else JsonPrimitive(id))
                }
            }
            Kind.TEXT -> if (raw != null) {
                val text = raw.replace("\r\n", "\n")
                if (text != old.replace("\r\n", "\n")) changes += Change(s.key, JsonPrimitive(text))
            }
            else -> Unit
        }
    }
    return FormDiff(changes, problems)
}

/** The grouped settings form. [errors] are messages by setting key; [submitted] is what was typed, shown again after an error. */
internal class SettingsForm(private val tr: Translator) {
    private fun t(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, "web-dash-$key", args)

    /** The bot's keys have dots (`config.log-channel`); Fluent ids have none. */
    private fun slug(key: String) = key.replace('.', '-')

    private fun labelOf(s: SettingDto) = tr.t(Locale.EN, "web-dash-setting-${slug(s.key)}").takeIf { tr.has("web-dash-setting-${slug(s.key)}") } ?: s.key

    private fun helpOf(s: SettingDto) = "web-dash-setting-${slug(s.key)}-help".takeIf { tr.has(it) }?.let { tr.t(Locale.EN, it) }

    fun FORM.render(settings: List<SettingDto>, level: Int, errors: Map<String, String>, submitted: Map<String, String>?, dir: DirectoryAnswer? = null) {
        for ((group, items) in settings.groupBy { it.group }) {
            h2 { +(("web-dash-group-${slug(group)}").takeIf { tr.has(it) }?.let { tr.t(Locale.EN, it) } ?: group) }
            for (s in items) field(s, level, errors[s.key], submitted, dir)
        }
        primaryButton(t("save"))
    }

    private fun FORM.field(s: SettingDto, level: Int, error: String?, submitted: Map<String, String>?, dir: DirectoryAnswer?) {
        val kind = s.kind()
        val id = "f-" + slug(s.key)
        val locked = s.requiredLevel > level
        val disabled = locked || !kind.editable
        val shown = submitted?.get(s.key) ?: s.current()
        val text = labelOf(s)
        div("field") {
            if (!disabled) input(type = InputType.hidden, name = OLD + s.key) {
                value = submitted?.get(OLD + s.key) ?: if (kind == Kind.BOOL) (if ((s.value as? JsonPrimitive)?.booleanOrNull == true) "1" else "0") else s.current()
            }
            if (kind != Kind.BOOL) label { htmlFor = id; +text }
            when (kind) {
                Kind.BOOL -> {
                    if (!disabled) input(type = InputType.hidden, name = MARK + s.key) { value = "1" }
                    val on = if (submitted != null) s.key in submitted else (s.value as? JsonPrimitive)?.booleanOrNull == true
                    input(type = InputType.checkBox, name = s.key) {
                        this.id = id
                        value = "1"
                        if (on) attributes["checked"] = "checked"
                        if (disabled) attributes["disabled"] = "disabled"
                    }
                    label { htmlFor = id; +text }
                }
                Kind.INT_RANGE -> input(type = InputType.number, name = s.key) {
                    this.id = id
                    value = shown
                    ((s.allowed as? JsonObject)?.get("min") as? JsonPrimitive)?.content?.let { attributes["min"] = it }
                    ((s.allowed as? JsonObject)?.get("max") as? JsonPrimitive)?.content?.let { attributes["max"] = it }
                    if (disabled) attributes["disabled"] = "disabled"
                }
                Kind.ENUM -> select {
                    this.id = id
                    name = s.key
                    if (disabled) attributes["disabled"] = "disabled"
                    for (c in (s.allowed as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()) {
                        val name = "web-dash-setting-${slug(s.key)}-opt-$c"
                        option { value = c; selected = c == shown; +(if (tr.has(name)) tr.t(Locale.EN, name) else c) }
                    }
                }
                Kind.CHANNEL, Kind.ROLE -> if (dir != null) {
                    val choices = if (kind == Kind.CHANNEL) dir.channels else dir.roles
                    select {
                        this.id = id
                        name = s.key
                        if (disabled) attributes["disabled"] = "disabled"
                        if (s.key !in NOT_EMPTY) option { value = ""; selected = shown.isEmpty(); +t("none") }
                        // A stored ID the list does not have (a deleted role, a voice channel) stays as it is, shown by its ID.
                        if (shown.isNotEmpty() && choices.none { it.id.toString() == shown }) option { value = shown; selected = true; +shown }
                        for (c in choices) option { value = c.id.toString(); selected = c.id.toString() == shown; +(if (kind == Kind.CHANNEL) "#${c.name}" else c.name) }
                    }
                } else input(type = InputType.text, name = s.key) {
                    this.id = id
                    value = shown
                    attributes["inputmode"] = "numeric"
                    attributes["pattern"] = "[0-9]*"
                    attributes["maxlength"] = ID_MAX.toString()
                    attributes["autocomplete"] = "off"
                    if (disabled) attributes["disabled"] = "disabled"
                }
                Kind.TEXT -> textArea(rows = "4") {
                    this.id = id
                    name = s.key
                    attributes["maxlength"] = TEXT_MAX.toString()
                    if (disabled) attributes["disabled"] = "disabled"
                    +shown
                }
                Kind.ROLE_LEVEL_MAP -> dataTable(text, listOf(t("col-role"), t("col-level")), (s.value as? JsonObject).orEmpty().map { (role, lv) ->
                    listOf(role, (lv as? JsonPrimitive)?.content.orEmpty())
                })
                Kind.READ_ONLY -> codeBlock(readOnlyText(s.value))
            }
            helpOf(s)?.let { p("hint") { +it } }
            if (locked && kind.editable) p("hint") { +t("needs-level", mapOf("level" to levelName(s.requiredLevel))) }
            if (!kind.editable) p("hint") { +t("read-only") }
            if (error != null) p("field-error") { +error }
        }
    }

    fun levelName(level: Int) = t("level-$level")
}

private fun readOnlyText(v: JsonElement): String = when (v) {
    is JsonNull -> "-"
    is JsonPrimitive -> v.content
    is JsonArray -> v.joinToString(", ") { readOnlyText(it) }.ifEmpty { "-" }
    is JsonObject -> v.entries.joinToString(", ") { "${it.key}: ${readOnlyText(it.value)}" }.ifEmpty { "-" }
}.take(2000)

