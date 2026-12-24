package com.khalsatorrent.cs3builder.export

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.stream.JsonWriter
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.LoggingWebViewClient
import java.io.File
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Text / HAR / JSON exports of captured traffic. */
object LogExporter {

    private val NOISY_HEADERS = setOf(
        "sec-ch-ua", "sec-ch-ua-mobile", "sec-ch-ua-platform", "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site",
        "sec-fetch-user", "upgrade-insecure-requests", "accept-language", "accept-encoding", "priority", "dnt",
        "cache-control", "pragma", "connection"
    )
    private val KEEP_RESPONSE_HEADERS = setOf(
        "content-type", "location", "set-cookie", "access-control-allow-origin", "access-control-allow-credentials",
        "server", "cf-ray", "x-powered-by", "content-disposition", "refresh"
    )
    private const val MAX_TOTAL = 1_800_000

    /** Private HAR field for rendered page snapshots, read back by [LogImporter]. */
    const val HAR_DOM = "_cs3Pages"

    /** Entries that are not HTTP requests ("DNS", "DOM"…) are replayed as a plain GET. */
    private fun httpMethod(l: NetworkLog) = l.method.uppercase().takeIf { it in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS") } ?: "GET"

    /** Whole bodies instead of the old per-kind caps. Set from Prefs at startup. */
    @Volatile
    var fullBodies: Boolean = true

    /** Generous ceiling so one huge export cannot run the device out of memory. */
    private const val FULL_MAX_TOTAL = 12_000_000

    /** Per-request ceiling for full-body exports; bigger bodies are cut with a marker. */
    private const val FULL_BODY_MAX = 2_000_000

    /** Gson pretty-printing doubles memory; only pretty-print moderately sized bodies. */
    private const val PRETTY_MAX = 300_000

    /**
     * A readable log meant to be pasted/uploaded to Claude (or any reviewer) to build an extension:
     * analysis first, then every important request in full, then a one-line index of the rest.
     */
    fun claudeLog(logs: List<NetworkLog>, analysisSummary: String?, title: String = "CS3 Extension Builder — Network Log"): String {
        val chrono = logs.sortedBy { it.timestamp }
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val important = chrono.filter { isImportant(it) }
        val rest = chrono.filterNot { isImportant(it) }
        val sb = StringBuilder()
        sb.appendLine(title)
        sb.appendLine("Exported: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("Requests: ${logs.size} (${important.size} shown in full, ${rest.size} listed)")
        sb.appendLine("Order: oldest first. Sources — deep: fetched with full response · js: page fetch/XHR hook · dom: rendered HTML · webview: URL only")
        sb.appendLine("=".repeat(72))
        if (!analysisSummary.isNullOrBlank()) {
            sb.appendLine()
            sb.appendLine(analysisSummary.trim())
            sb.appendLine()
            sb.appendLine("=".repeat(72))
        }
        sb.appendLine()
        sb.appendLine("## FULL REQUESTS")
        sb.appendLine()
        var truncated = false
        important.forEachIndexed { i, l ->
            if (truncated) return@forEachIndexed
            val totalCap = if (fullBodies) FULL_MAX_TOTAL else MAX_TOTAL
            if (sb.length > totalCap) { sb.appendLine("…[log truncated — export HAR for everything]"); truncated = true; return@forEachIndexed }
            sb.appendLine("[${i + 1}] ${time.format(Date(l.timestamp))}  ${l.method} ${statusText(l)}  ${LogKind.label(l.kind)}  (${l.source})")
            sb.appendLine("URL: ${l.url}")
            if (!l.pageUrl.isNullOrBlank() && l.pageUrl != l.url) sb.appendLine("From page: ${l.pageUrl}")
            val reqH = l.requestHeaders.filterKeys { it.lowercase() !in NOISY_HEADERS }
            if (reqH.isNotEmpty()) {
                sb.appendLine("Request headers:")
                reqH.forEach { (k, v) -> sb.appendLine("  $k: $v") }
            }
            if (!l.requestBody.isNullOrBlank()) sb.appendLine("Request body: ${l.requestBody}")
            val respH = l.responseHeaders.filterKeys { it.lowercase() in KEEP_RESPONSE_HEADERS }
            if (respH.isNotEmpty()) {
                sb.appendLine("Response headers:")
                respH.forEach { (k, v) -> sb.appendLine("  $k: $v") }
            }
            if (l.cookies.isNotEmpty() && l.kind != LogKind.DOM) {
                sb.appendLine("Set-Cookie:")
                l.cookies.forEach { sb.appendLine("  $it") }
            }
            val body = l.responseBody
            if (!body.isNullOrBlank()) {
                val limit = if (fullBodies) {
                    FULL_BODY_MAX
                } else {
                    when (l.kind) {
                        LogKind.DOC, LogKind.DOM -> 20_000
                        LogKind.STREAM -> 4_000
                        else -> 8_000
                    }
                }
                val shown = body.take(limit)
                val cut = body.length > shown.length
                sb.appendLine("Response body (${body.length} chars${if (cut) ", first $limit" else ""}):")
                sb.appendLine(prettyIfJson(shown))
                if (cut) sb.appendLine("…[${body.length - shown.length} more chars omitted from this export]")
            }
            sb.appendLine("-".repeat(72))
        }
        sb.appendLine()
        sb.appendLine("## OTHER REQUESTS (index)")
        rest.forEach { l -> sb.appendLine("${time.format(Date(l.timestamp))} ${l.method.padEnd(4)} ${statusText(l).padEnd(4)} ${LogKind.label(l.kind).padEnd(5)} ${l.url}") }
        return sb.toString()
    }

    private fun statusText(l: NetworkLog) = if (l.responseCode > 0) l.responseCode.toString() else "—"

    fun isImportant(l: NetworkLog): Boolean = when (l.kind) {
        LogKind.IMAGE, LogKind.FONT, LogKind.STYLE -> false
        // a script is only interesting when its body was deliberately captured
        LogKind.SCRIPT -> l.responseBody != null
        LogKind.MEDIA -> !l.url.substringBefore('?').let { it.endsWith(".ts") || it.endsWith(".m4s") || it.endsWith(".aac") }
        LogKind.DOC -> l.isMainFrame || l.responseBody != null || l.method != "GET"
        LogKind.OTHER -> l.responseBody != null || l.method == "POST"
        else -> true
    }

    private fun prettyIfJson(s: String): String {
        if (s.length > PRETTY_MAX) return s
        val t = s.trim()
        if (!(t.startsWith("{") || t.startsWith("["))) return s
        return try { GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(JsonParser.parseString(t)) } catch (_: Throwable) { s }
    }

    fun prettyBody(s: String): String = prettyIfJson(s)

    /** HTTP Archive 1.2 — opens in Chrome DevTools, Charles, Fiddler, HAR viewers, etc. */
    fun har(logs: List<NetworkLog>, appVersion: String): String {
        val sw = StringWriter()
        val jw = JsonWriter(sw)
        jw.setIndent("  ")
        writeHar(jw, logs, appVersion)
        jw.close()
        return sw.toString()
    }

    /** Streams the HAR straight to disk so a big log never needs a second full copy in memory. */
    fun writeHar(file: File, logs: List<NetworkLog>, appVersion: String) {
        file.bufferedWriter(Charsets.UTF_8).use { w ->
            val jw = JsonWriter(w)
            jw.setIndent("  ")
            writeHar(jw, logs, appVersion)
            jw.flush()
        }
    }

    private fun writeHar(jw: JsonWriter, logs: List<NetworkLog>, appVersion: String) {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        jw.beginObject().name("log").beginObject()
        jw.name("version").value("1.2")
        jw.name("creator").beginObject().name("name").value("CS3 Extension Builder").name("version").value(appVersion).endObject()
        jw.name("pages").beginArray().endArray()
        jw.name("entries").beginArray()
        logs.sortedBy { it.timestamp }.filter { it.kind != LogKind.DOM && it.url.startsWith("http") }.forEach { l ->
            jw.beginObject()
            jw.name("startedDateTime").value(iso.format(Date(l.timestamp)))
            jw.name("time").value(l.duration.coerceAtLeast(0))
            jw.name("request").beginObject()
            jw.name("method").value(l.method)
            jw.name("url").value(l.url)
            jw.name("httpVersion").value("HTTP/1.1")
            jw.name("headers")
            writeHeaderArray(jw, l.requestHeaders)
            jw.name("queryString").beginArray()
            l.url.substringAfter('?', "").substringBefore('#').split('&').filter { it.isNotEmpty() }.forEach { p ->
                jw.beginObject().name("name").value(p.substringBefore('=')).name("value").value(p.substringAfter('=', "")).endObject()
            }
            jw.endArray()
            jw.name("cookies").beginArray().endArray()
            jw.name("headersSize").value(-1)
            jw.name("bodySize").value((l.requestBody?.length ?: 0).toLong())
            if (l.requestBody != null) {
                jw.name("postData").beginObject()
                jw.name("mimeType").value(l.header("Content-Type") ?: "application/x-www-form-urlencoded")
                jw.name("text").value(l.requestBody)
                jw.endObject()
            }
            jw.endObject() // request
            jw.name("response").beginObject()
            jw.name("status").value(l.responseCode)
            jw.name("statusText").value("")
            jw.name("httpVersion").value("HTTP/1.1")
            jw.name("headers")
            writeHeaderArray(jw, l.responseHeaders)
            jw.name("cookies").beginArray().endArray()
            jw.name("content").beginObject()
            jw.name("size").value(if (l.responseSize >= 0) l.responseSize else (l.responseBody?.length ?: 0).toLong())
            jw.name("mimeType").value(l.mimeType ?: "")
            if (l.responseBody != null) jw.name("text").value(l.responseBody)
            jw.endObject()
            jw.name("redirectURL").value(l.responseHeader("Location") ?: "")
            jw.name("headersSize").value(-1)
            jw.name("bodySize").value(-1)
            jw.endObject() // response
            jw.name("cache").beginObject().endObject()
            jw.name("timings").beginObject().name("send").value(0).name("wait").value(l.duration.coerceAtLeast(0)).name("receive").value(0).endObject()
            jw.name("_source").value(l.source)
            jw.name("_kind").value(l.kind)
            jw.name("_mainFrame").value(l.isMainFrame)
            if (l.pageUrl != null) jw.name("_pageUrl").value(l.pageUrl)
            jw.endObject()
        }
        jw.endArray()
        // The rendered pages have no place in the HAR format; other tools skip names with "_"
        jw.name(HAR_DOM).beginArray()
        logs.sortedBy { it.timestamp }.filter { it.kind == LogKind.DOM && it.responseBody != null }.forEach { l ->
            jw.beginObject().name("url").value(l.url).name("time").value(l.timestamp).name("mainFrame").value(l.isMainFrame)
            // The result of a posted search has the same address as the page it was sent from
            if (l.responseHeaders.containsKey(LoggingWebViewClient.POST_RESULT)) jw.name("posted").value(true)
            jw.name("pageUrl").value(l.pageUrl).name("html").value(l.responseBody).endObject()
        }
        jw.endArray()
        jw.endObject().endObject()
    }

    private fun writeHeaderArray(jw: JsonWriter, h: Map<String, String>) {
        jw.beginArray()
        h.forEach { (k, v) -> v.split('\n').forEach { line ->
            jw.beginObject().name("name").value(k).name("value").value(line).endObject()
        } }
        jw.endArray()
    }

    /**
     * The same request as a fetch() call, ready to paste into a browser console on the site.
     * curl replays from a shell; this replays from the page itself, which is what you want when
     * the endpoint checks Origin, cookies or a token that only exists in that tab.
     */
    fun fetchSnippet(l: NetworkLog): String = buildString {
        append("await fetch(").append(jsq(l.url)).append(", {\n")
        append("  method: ").append(jsq(httpMethod(l))).append(",\n")
        append("  credentials: \"include\",\n")
        if (l.requestHeaders.isNotEmpty()) {
            append("  headers: {\n")
            l.requestHeaders.entries
                .filter { it.key.lowercase() !in NOISY_HEADERS && it.key.lowercase() != "cookie" }
                .forEach { (k, v) -> append("    ").append(jsq(k)).append(": ").append(jsq(v)).append(",\n") }
            append("  },\n")
        }
        if (!l.requestBody.isNullOrBlank() && httpMethod(l) !in setOf("GET", "HEAD")) {
            append("  body: ").append(jsq(l.requestBody)).append(",\n")
        }
        if (!l.pageUrl.isNullOrBlank()) {
            append("  referrer: ").append(jsq(l.pageUrl)).append(",\n")
        }
        append("}).then(r => r.text()).then(console.log);")
    }

    /** A JS string literal, escaped so urls and bodies survive the paste. */
    private fun jsq(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        return "\"$escaped\""
    }

    /** curl command that replays the request. */
    fun curl(l: NetworkLog): String = buildString {
        append("curl")
        when (val m = httpMethod(l)) {
            "GET" -> Unit
            "HEAD" -> append(" --head")
            else -> append(" -X ").append(m)
        }
        append(" ").append(shq(l.url))
        l.requestHeaders.forEach { (k, v) -> if (k.lowercase() !in NOISY_HEADERS) append(" \\\n  -H ").append(shq("$k: $v")) }
        if (!l.requestBody.isNullOrBlank()) append(" \\\n  --data-raw ").append(shq(l.requestBody))
        append(" \\\n  --compressed")
    }

    private fun shq(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
