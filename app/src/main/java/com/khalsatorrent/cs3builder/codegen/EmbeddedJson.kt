package com.khalsatorrent.cs3builder.codegen

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Many sites send an almost empty page with their data as JSON inside it and draw the page in the
 * browser: Next.js (`__NEXT_DATA__`), Laravel + Inertia (`data-page`), Nuxt 3 (`__NUXT_DATA__`) or
 * plain `window.__STATE__ = {...}`. An extension never sees the drawn page, so it has to read that
 * JSON. [KOTLIN] is the same reader for the generated module - change both together.
 */
internal object EmbeddedJson {

    private const val MIN_CHARS = 120

    /** The data of a page, without the framework's wrapping; null when it holds none. */
    fun of(doc: Document): JsonElement? {
        parse(doc.selectFirst("script#__NEXT_DATA__")?.data())?.let { return at(it, "props", "pageProps") ?: it }
        doc.selectFirst("[data-page]")?.attr("data-page")?.takeIf { it.trimStart().startsWith("{") }?.let { parse(it) }?.let { return at(it, "props") ?: it }
        (parse(doc.selectFirst("script#__NUXT_DATA__")?.data()) as? JsonArray)?.let { a -> return Nuxt(a).read(0, 0).let { values(at(it, "data")) ?: it } }
        var best: JsonElement? = null
        var size = MIN_CHARS
        for (s in doc.select("script")) {
            val code = s.data()
            if (code.length < size) continue
            if (s.attr("type").contains("json")) {
                if (!s.attr("type").contains("ld+json")) parse(code)?.let { best = it; size = code.length }
                continue
            }
            for (m in ASSIGNED.findAll(code)) {
                val text = balanced(code, m.range.last) ?: continue
                if (text.length > size) parse(text)?.let { best = it; size = text.length }
            }
        }
        return best
    }

    private val ASSIGNED = Regex("[\\w$\\])\"']\\s*[=:]\\s*[\\[{]")

    /** The piece of code from the bracket at [from] to the one that closes it. */
    private fun balanced(code: String, from: Int): String? {
        var depth = 0
        var quote = '\u0000'
        var i = from
        while (i < code.length) {
            val c = code[i]
            if (quote != '\u0000') {
                if (c == '\\') i++ else if (c == quote) quote = '\u0000'
            } else when (c) {
                '"', '\'', '`' -> quote = c
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return code.substring(from, i + 1)
            }
            i++
        }
        return null
    }

    private fun parse(text: String?): JsonElement? {
        val t = text?.trim() ?: return null
        if (!t.startsWith("{") && !t.startsWith("[") || t.length > 6_000_000) return null
        // Strict: Gson also accepts plain javascript objects, which org.json in the module may read differently
        return try { com.google.gson.Gson().getAdapter(JsonElement::class.java).fromJson(t) } catch (_: Exception) { null }
    }

    private fun at(root: JsonElement?, vararg path: String): JsonElement? {
        var cur = root ?: return null
        for (k in path) cur = (if (cur.isJsonObject) cur.asJsonObject.get(k) else null) ?: return null
        return cur.takeIf { !it.isJsonNull }
    }

    /** Nuxt names its data after the request ("movie-123"), which differs from page to page: only the order counts. */
    private fun values(v: JsonElement?): JsonElement? {
        if (v == null || !v.isJsonObject || v.asJsonObject.size() == 0) return null
        val all = v.asJsonObject.entrySet().map { it.value }
        return if (all.size == 1) all[0] else JsonArray().apply { all.forEach { add(it) } }
    }

    /** Nuxt writes one flat list in which every value is the position of the real one. */
    private class Nuxt(private val all: JsonArray) {
        fun read(i: Int, depth: Int): JsonElement {
            val e = if (i in 0 until all.size() && depth < 40) all.get(i) else return JsonNull.INSTANCE
            return when {
                e.isJsonObject -> JsonObject().apply { e.asJsonObject.entrySet().forEach { (k, v) -> add(k, ref(v, depth)) } }
                e.isJsonArray -> {
                    val a = e.asJsonArray
                    val kind = a.firstOrNull()?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                    if (kind != null) (if (a.size() > 1) ref(a.get(1), depth) else JsonNull.INSTANCE)
                    else JsonArray().apply { a.forEach { add(ref(it, depth)) } }
                }
                else -> e
            }
        }

        private fun ref(v: JsonElement, depth: Int): JsonElement =
            if (v.isJsonPrimitive && v.asJsonPrimitive.isNumber) read(v.asInt, depth + 1) else v
    }

    /** The captured pages as if their data had come from an API with the address of the page. */
    fun asApiAnswers(logs: List<NetworkLog>, host: String): List<NetworkLog> = logs.mapNotNull { l ->
        val html = l.responseBody
        if (l.kind != LogKind.DOC || html == null || html.length > 6_000_000 || l.responseCode !in 200..299 || !HtmlAnalyzer.sameSite(l.url, host)) return@mapNotNull null
        val data = try { of(Jsoup.parse(html, l.url)) } catch (_: Throwable) { null } ?: return@mapNotNull null
        l.copy(id = l.id + "-data", kind = LogKind.XHR, isXHR = true, mimeType = "application/json", responseBody = data.toString(), pageUrl = l.url)
    }

    /** For the generated module; `§` stands for `$`. */
    const val KOTLIN = """
    /** The site draws its pages in the browser; this reads the data it draws them from. */
    private fun embedded(html: String): Any? {
        val doc = Jsoup.parse(html)
        parse(doc.selectFirst("script#__NEXT_DATA__")?.data())?.let { return at(it, "props", "pageProps") ?: it }
        parse(doc.selectFirst("[data-page]")?.attr("data-page"))?.let { return at(it, "props") ?: it }
        (parse(doc.selectFirst("script#__NUXT_DATA__")?.data()) as? JSONArray)?.let { a -> 
            val data = at(nuxt(a, 0, 0), "data") as? JSONObject ?: return null
            // The names in there differ from page to page
            val all = data.keys().asSequence().map { data.opt(it) }.toList()
            return if (all.size == 1) all[0] else JSONArray(all)
        }
        var best: Any? = null
        var size = 120
        for (s in doc.select("script")) {
            val code = s.data()
            if (code.length < size) continue
            if (s.attr("type").contains("json")) {
                if (!s.attr("type").contains("ld+json")) parse(code)?.let { best = it; size = code.length }
                continue
            }
            for (m in Regex("[\\w§\\])\"']\\s*[=:]\\s*[\\[{]").findAll(code)) {
                val text = balanced(code, m.range.last) ?: continue
                if (text.length > size) parse(text)?.let { best = it; size = text.length }
            }
        }
        return best
    }

    private fun balanced(code: String, from: Int): String? {
        var depth = 0
        var quote = ' '
        var i = from
        while (i < code.length) {
            val c = code[i]
            if (quote != ' ') {
                if (c == '\\') i++ else if (c == quote) quote = ' '
            } else when (c) {
                '"', '\'', '`' -> quote = c
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return code.substring(from, i + 1)
            }
            i++
        }
        return null
    }

    /** Nuxt writes one flat list in which every value is the position of the real one. */
    private fun nuxt(all: JSONArray, i: Int, depth: Int): Any? {
        fun ref(v: Any?): Any? = if (v is Number) nuxt(all, v.toInt(), depth + 1) else v
        if (i !in 0 until all.length() || depth >= 40) return null
        return when (val e = all.opt(i)) {
            is JSONObject -> JSONObject().also { o -> e.keys().forEach { k -> ref(e.opt(k))?.let { o.put(k, it) } } }
            is JSONArray -> if (e.opt(0) is String) ref(e.opt(1)) else JSONArray().also { a -> for (n in 0 until e.length()) a.put(ref(e.opt(n)) ?: JSONObject.NULL) }
            else -> e
        }
    }
"""
}
