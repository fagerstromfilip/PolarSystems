package net.polarsystems.site

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val MAX_SEARCH_TEXT = 20_000

class SearchEntry(val path: String, val title: String, val headings: List<String>, val text: String)

/** Cuts to [max] chars without splitting a surrogate pair. */
private fun cut(s: String, max: Int): String {
    if (s.length <= max) return s
    val n = if (Character.isHighSurrogate(s[max - 1])) max - 1 else max
    return s.substring(0, n)
}

/** `[{"path":...,"title":...,"headings":[...],"text":...}]`, text cut to at most [MAX_SEARCH_TEXT] characters. */
fun searchIndexJson(entries: List<SearchEntry>): String =
    Json.encodeToString(JsonArray.serializer(), JsonArray(entries.map { e ->
        JsonObject(mapOf(
            "path" to JsonPrimitive(e.path),
            "title" to JsonPrimitive(e.title),
            "headings" to JsonArray(e.headings.map { JsonPrimitive(it) }),
            "text" to JsonPrimitive(cut(e.text, MAX_SEARCH_TEXT)),
        ))
    })) + "\n"
