package com.khalsatorrent.cs3builder.codegen

import com.google.gson.JsonElement
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.utils.Urls
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder

/** Where an id comes from: the page's address, an element of the page, or text in its scripts. */
data class IdSource(val urlRegex: String?, val selector: String?, val attr: String?, val textRegex: String?)

/** One request that answers with a piece of HTML. The id it needs replaces `{id}`. */
data class AjaxStep(
    val url: String,
    val method: String,
    val body: String?,
    /** Path to the HTML inside a JSON answer; null when the answer is the HTML itself. */
    val htmlPath: List<String>?,
    /** The elements of that HTML that carry the id for the next step. */
    val selector: String,
    val attr: String,
    /** Attribute with the episode number, when there is one. */
    val numberAttr: String?,
    val count: Int
)

/**
 * A player that is opened in steps: the page asks for its episode list, then for the servers of
 * an episode, then for the address of one server. Each answer holds the ids for the next request.
 */
data class AjaxFlow(
    val start: IdSource,
    val steps: List<AjaxStep>,
    /** Which step lists the episodes; -1 when the title has none. */
    val episodeStep: Int,
    /** Last request: answers with the address of the player or the stream. */
    val finalUrl: String,
    val finalMethod: String,
    val finalBody: String?,
    /** Where the address is in the answer; null when it has to be searched for in the text. */
    val linkPath: List<String>?,
    val sampleLink: String,
    /** More values the last request takes from the page (a one-time code, the server, the episode): `{x0}`, `{x1}`… */
    val extras: List<IdSource> = emptyList()
)

/** Recognises [AjaxFlow]s by following the ids from one captured answer into the next request. */
object AjaxAnalyzer {

    private class Fragment(val log: NetworkLog, val doc: Document, val path: List<String>?)

    private const val MAX_BODY = 1_500_000

    /**
     * Series and movies often take different ways (seasons, episodes, servers / servers only), so
     * there can be two flows: the first with an episode list, the second without.
     */
    fun analyze(logs: List<NetworkLog>, host: String, pages: Map<String, Document>): Pair<AjaxFlow?, AjaxFlow?> {
        val calls = logs.filter { l ->
            (l.kind == LogKind.XHR || l.isXHR || l.kind == LogKind.OTHER || l.kind == LogKind.DOC && !l.isMainFrame) &&
                l.responseBody != null && l.responseBody.length <= MAX_BODY && l.responseCode in 200..299 &&
                l.method in setOf("GET", "POST") && HtmlAnalyzer.sameSite(l.url, host)
        }.distinctBy { it.method + it.url + it.requestBody.orEmpty() }
        if (calls.isEmpty()) return null to null
        val fragments = calls.mapNotNull { fragment(it) }

        var series: AjaxFlow? = null
        var movie: AjaxFlow? = null
        // Work backwards from every answer that contains a player address
        for (last in calls.sortedByDescending { it.timestamp }) {
            val (linkPath, link) = linkIn(last) ?: continue
            val flow = follow(last, linkPath, link, fragments, pages) ?: continue
            if (flow.episodeStep >= 0) { if (series == null) series = flow } else if (movie == null) movie = flow
        }
        return series to movie
    }

    private fun follow(last: NetworkLog, linkPath: List<String>?, link: String, fragments: List<Fragment>, pages: Map<String, Document>): AjaxFlow? {
        val steps = ArrayList<AjaxStep>()
        var cur = last
        var finalUrl: String? = null
        var finalBody: String? = null
        var episodeStep = -1
        for (depth in 0 until 5) {
            val tokens = tokensOf(cur)
            if (tokens.isEmpty()) return null
            var next: Fragment? = null
            var hit: Pair<Element, String>? = null
            var token: String? = null
            search@ for (t in tokens) for (f in fragments) {
                if (f.log === cur || f.log.timestamp > cur.timestamp) continue
                val e = holder(f.doc, t) ?: continue
                next = f; hit = e; token = t
                break@search
            }
            if (next != null && hit != null && token != null) {
                val template = put(cur, token)
                if (cur === last) { finalUrl = template.first; finalBody = template.second }
                else steps[0] = steps[0].copy(url = template.first, body = template.second)
                val (el, attr) = hit
                val sel = selectorFor(el, attr)
                val all = try { next.doc.select(sel) } catch (_: Exception) { return null }
                val numberAttr = listOf("data-number", "data-num", "data-ep", "data-episode", "data-episode-number", "data-epnum").firstOrNull { a -> all.any { it.attr(a).toIntOrNull() != null } }
                steps.add(0, AjaxStep(next.log.url, next.log.method, next.log.requestBody, next.path, sel, attr, numberAttr, all.size))
                if (looksLikeEpisodes(all, numberAttr)) episodeStep = 0 else if (episodeStep >= 0) episodeStep++
                cur = next.log
                continue
            }
            // Nothing earlier carries the id, so it must come from the page itself
            for (t in tokens) {
                val start = pageSource(cur.pageUrl, t, pages) ?: continue
                val template = put(cur, t)
                if (cur === last) { finalUrl = template.first; finalBody = template.second }
                else steps[0] = steps[0].copy(url = template.first, body = template.second)
                val flow = AjaxFlow(start, steps, episodeStep, finalUrl ?: return null, last.method, finalBody, linkPath, link)
                return if (steps.isEmpty()) withPageValues(flow, last, pages) else flow
            }
            return null
        }
        return null
    }

    /**
     * `action=player&nonce=8f2c…&episode=1&server=1&postid=12`: everything the page holds under the
     * same name is read from the page again; what is left ("action=player") stays as it is.
     */
    private fun withPageValues(flow: AjaxFlow, last: NetworkLog, pages: Map<String, Document>): AjaxFlow {
        val doc = pages[SiteAnalyzer.norm(last.pageUrl ?: return flow)] ?: return flow
        val scripts = doc.select("script").joinToString("\n") { it.data() }
        val extras = ArrayList<IdSource>()
        fun plain(k: String) = k.lowercase().filter { it.isLetterOrDigit() }
        fun source(key: String, value: String): IdSource? {
            val k = plain(key)
            if (k.length < 2 || value.isBlank() || value.length > 200) return null
            fun same(other: String) = plain(other).let { it.length >= 2 && (it == k || it.endsWith(k) || k.endsWith(it)) }
            Regex("([\\w$-]{2,40})[\"']?\\s*[:=]\\s*[\"']?" + Regex.escape(value) + "(?![\\w-])").findAll(scripts).firstOrNull { same(it.groupValues[1]) }?.let {
                return IdSource(null, null, null, "(?<![\\w-])" + Regex.escape(it.groupValues[1]) + "[\"']?\\s*[:=]\\s*[\"']?([\\w-]+)")
            }
            for (e in doc.allElements) for (a in e.attributes()) if (a.value == value && a.key.startsWith("data-") && same(a.key.removePrefix("data-"))) {
                return IdSource(null, (HtmlAnalyzer.signature(e) ?: e.tagName()) + "[${a.key}]", a.key, null)
            }
            return null
        }
        fun fill(query: String) = query.split('&').joinToString("&") { p ->
            val v = p.substringAfter('=', "")
            if (v.isEmpty() || v.contains('{')) return@joinToString p
            val src = source(decode(p.substringBefore('=')), decode(v)) ?: return@joinToString p
            extras += src
            p.substringBefore('=') + "={x${extras.size - 1}}"
        }
        val url = if (flow.finalUrl.contains('?')) flow.finalUrl.substringBefore('?') + "?" + fill(flow.finalUrl.substringAfter('?')) else flow.finalUrl
        val body = flow.finalBody?.let { if (it.trimStart().startsWith("{")) it else fill(it) }
        return flow.copy(finalUrl = url, finalBody = body, extras = extras)
    }

    // ------------------------------------------------------------------ answers

    private fun fragment(l: NetworkLog): Fragment? {
        val body = l.responseBody?.trim() ?: return null
        if (body.startsWith("{") || body.startsWith("[")) {
            val root = JsonShape.parse(body) ?: return null
            val (path, html) = strings(root).filter { (_, s) -> s.length > 20 && s.contains("</") && Regex("<\\w+[^>]*\\s[\\w-]+=").containsMatchIn(s) }
                .maxByOrNull { it.second.length } ?: return null
            return Fragment(l, Jsoup.parse(html, l.url), path)
        }
        if (!body.startsWith("<") || SiteAnalyzer.looksLikeHtml(body)) return null
        return Fragment(l, Jsoup.parse(body, l.url), null)
    }

    /** A player or stream address in the answer, with its path (null = somewhere in the text). */
    private fun linkIn(l: NetworkLog): Pair<List<String>?, String>? {
        val body = l.responseBody ?: return null
        val t = body.trim()
        if (t.startsWith("{") || t.startsWith("[")) {
            val root = JsonShape.parse(t) ?: return null
            val all = strings(root)
            all.filter { (p, s) ->
                isAddress(s) && !Regex("(image|poster|thumb|cover|avatar|icon|logo|sub|track|caption)", RegexOption.IGNORE_CASE).containsMatchIn(p.joinToString(".")) &&
                    !Regex("\\.(jpe?g|png|webp|gif|vtt|srt|css|js)([?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(s) &&
                    (Regex("(link|url|embed|src|file|iframe|source|stream|play|video)", RegexOption.IGNORE_CASE).containsMatchIn(p.lastOrNull { it.toIntOrNull() == null }.orEmpty()))
            }.minByOrNull { it.first.size }?.let { return it.first to it.second }
            all.firstOrNull { it.second.contains("<iframe", true) }?.let { return null to it.second }
            return null
        }
        if (t.contains("<iframe", true) && !SiteAnalyzer.looksLikeHtml(t)) return null to t.take(300)
        if (isAddress(t) && t.length < 600 && !t.contains('\n')) return null to t
        return null
    }

    private fun isAddress(s: String) = Regex("^(https?:)?//[^\\s\"'<>]+$").matches(s.trim())

    private fun strings(root: JsonElement): List<Pair<List<String>, String>> {
        val out = ArrayList<Pair<List<String>, String>>()
        fun visit(e: JsonElement, path: List<String>, depth: Int) {
            if (depth > 6 || out.size > 400) return
            when {
                e.isJsonObject -> e.asJsonObject.entrySet().forEach { (k, v) -> visit(v, path + k, depth + 1) }
                e.isJsonArray -> e.asJsonArray.take(5).forEachIndexed { i, v -> visit(v, path + i.toString(), depth + 1) }
                e.isJsonPrimitive && e.asJsonPrimitive.isString -> out += path to e.asString
            }
        }
        visit(root, emptyList(), 0)
        return out
    }

    // ------------------------------------------------------------------ ids

    /** Values in a request that could be an id from an earlier answer, the most distinctive first. */
    private fun tokensOf(l: NetworkLog): List<String> {
        val out = LinkedHashSet<String>()
        fun params(q: String) = q.split('&').forEach { p ->
            val k = p.substringBefore('=').lowercase()
            val v = decode(p.substringAfter('=', ""))
            if (v.length in 1..120 && (v.length >= 3 || k.contains("id"))) out += v
        }
        params(l.url.substringAfter('?', "").substringBefore('#'))
        l.requestBody?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("{") && it.length < 4000 }?.let { params(it) }
        pathOf(l.url).split('/').filter { s -> s.length >= 2 && s.any { it.isDigit() } && !s.matches(Regex("v\\d")) }.forEach { out += decode(it) }
        return out.filter { it.isNotBlank() && !it.matches(Regex("(?i)true|false|get|sub|dub|iframe|movie|tv")) }.sortedByDescending { it.length }
    }

    private fun holder(doc: Document, token: String): Pair<Element, String>? {
        for (e in doc.allElements) for (a in e.attributes()) {
            if (a.value == token && a.key !in setOf("class", "style", "href", "title", "alt", "type", "width", "height")) return e to a.key
        }
        return null
    }

    private fun selectorFor(el: Element, attr: String): String {
        val base = HtmlAnalyzer.signature(el) ?: el.tagName()
        return if (attr == "id") "$base[id]" else "$base[$attr]"
    }

    private fun looksLikeEpisodes(els: List<Element>, numberAttr: String?): Boolean {
        if (els.isEmpty()) return false
        if (numberAttr != null) return true
        val named = els.count { e ->
            Regex("(?i)(episode|\\bep\\b|\\bep[.-]?\\d|chapter|folge|cap[ií]tulo)").containsMatchIn(e.text() + " " + e.attr("title") + " " + e.className())
        }
        return named >= els.size * 0.6 || els.size >= 3 && els.count { HtmlAnalyzer.episodeNumbers("", it.text()).second != null } >= els.size * 0.8
    }

    internal fun pageSource(pageUrl: String?, token: String, pages: Map<String, Document>): IdSource? {
        if (pageUrl == null) return null
        val at = Regex("(?<![A-Za-z0-9])" + Regex.escape(token) + "(?![A-Za-z0-9])")
        val path = pageUrl.substringBefore('#').substringAfter("://").substringAfter('/', "")
        at.find(path)?.let { m ->
            val before = path.substring(0, m.range.first)
            val after = path.substring(m.range.last + 1)
            val digits = token.all { it.isDigit() }
            val core = if (digits) "(\\d+)" else "([^/?&#]+)"
            val param = Regex("[?&]([\\w-]+)=$").find(before)?.groupValues?.get(1)
            val rx = when {
                param != null -> "[?&]" + Regex.escape(param) + "=" + (if (digits) core else "([^&#]+)")
                after.trim('/').isEmpty() -> (if (before.isNotEmpty() && before.last() in "-./") Regex.escape(before.last().toString()) else "/") + core + "/?(?:[?#].*)?$"
                else -> (before.trimEnd('/').substringAfterLast('/').takeIf { it.isNotEmpty() && it.none { c -> c.isDigit() } }?.let { "/" + Regex.escape(it) + "/" } ?: "/") + core
            }
            // The rule has to give the same id back on the page it came from
            if (Regex(rx).find(pageUrl)?.groupValues?.get(1) == token) return IdSource(rx, null, null, null)
        }
        val doc = pages[SiteAnalyzer.norm(pageUrl)] ?: return null
        holder(doc, token)?.let { (e, a) ->
            val id = e.id().takeIf { it.isNotBlank() && it.none { c -> c.isDigit() || c == ' ' } }
            return IdSource(null, (if (id != null) "#$id" else HtmlAnalyzer.signature(e) ?: e.tagName()) + "[$a]", a, null)
        }
        val scripts = doc.select("script").joinToString("\n") { it.data() }
        Regex("([\\w$]{1,30})[\"']?\\s*[:=]\\s*[\"']?" + Regex.escape(token) + "(?![\\w])").find(scripts)?.let { m ->
            return IdSource(null, null, null, Regex.escape(m.groupValues[1]) + "[\"']?\\s*[:=]\\s*[\"']?([\\w-]+)")
        }
        return null
    }

    /** Puts `{id}` where the id is in the address or the form body of a request. */
    private fun put(l: NetworkLog, token: String): Pair<String, String?> {
        val enc = try { java.net.URLEncoder.encode(token, "UTF-8") } catch (_: Exception) { token }
        val body = l.requestBody?.takeIf { l.method == "POST" }
        for (t in listOf(token, enc)) {
            val rx = Regex("(?<![A-Za-z0-9])" + Regex.escape(t) + "(?![A-Za-z0-9])")
            val from = l.url.indexOf("://") + 3
            rx.findAll(l.url).lastOrNull { it.range.first > from }?.let { return l.url.replaceRange(it.range, "{id}") to body }
            if (body != null) rx.findAll(body).lastOrNull()?.let { return l.url to body.replaceRange(it.range, "{id}") }
        }
        return l.url to body
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun pathOf(url: String) = url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "").let { if (Urls.host(url).isEmpty()) "" else it }
}
