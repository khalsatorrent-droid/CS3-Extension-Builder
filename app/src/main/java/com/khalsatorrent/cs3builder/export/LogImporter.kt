package com.khalsatorrent.cs3builder.export

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.DeepCapture
import com.khalsatorrent.cs3builder.network.LogLimits
import com.khalsatorrent.cs3builder.network.LoggingWebViewClient
import com.khalsatorrent.cs3builder.utils.Urls
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackReader
import java.io.Reader
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Imports traffic captured elsewhere — HAR files from Reqable, HttpCanary, PCAPdroid (with TLS
 * decryption), Chrome DevTools, Charles, mitmproxy… — or a session JSON exported by this app.
 *
 * All entry points are bounded: giant capture files are rejected with a readable error instead of
 * exhausting the heap, and per-request bodies are capped.
 */
object LogImporter {

    class Result(val logs: List<NetworkLog>, val format: String)

    /** Text (HAR / session JSON) import ceiling. Files are read one request at a time, never whole. */
    const val MAX_TEXT_IMPORT_BYTES = 256L * 1024 * 1024

    /** PCAP import ceiling (bytes kept in memory while parsing). */
    const val MAX_PCAP_IMPORT_BYTES = 96L * 1024 * 1024

    /** Per-body cap for imported requests. */
    const val MAX_IMPORTED_BODY_CHARS = 2_000_000

    /** All bodies together, as in the live capture. */
    private const val MAX_TOTAL_BODY_CHARS = 24_000_000L

    /** Matches LogRepository.MAX_LOGS; keeps one giant HAR from exceeding the in-memory store. */
    const val MAX_IMPORTED_LOGS = 5000

    /**
     * Streaming import entry point: sniffs PCAP vs. HAR/session JSON without loading the whole file
     * twice, and enforces size limits while reading. Blocking — call on a background thread.
     */
    fun importStream(input: InputStream, source: String = "import"): Result {
        val buf = BufferedInputStream(input, 64 * 1024)
        buf.mark(16)
        val head = ByteArray(16)
        val n = buf.read(head)
        buf.reset()
        if (n > 0 && PcapImporter.isPcap(if (n == head.size) head else head.copyOf(n))) {
            val bytes = readUpTo(buf, MAX_PCAP_IMPORT_BYTES, "Capture file")
            val r = PcapImporter.parse(bytes)
            return Result(r.logs, r.format)
        }
        val limited = LimitedInputStream(buf, MAX_TEXT_IMPORT_BYTES)
        return import(InputStreamReader(limited, Charsets.UTF_8), source)
    }

    fun import(text: String, source: String = "import"): Result = import(StringReader(text), source)

    /** Oldest request first, which is what [com.khalsatorrent.cs3builder.network.LogRepository.addLogs] expects. */
    fun import(reader: Reader, source: String = "import"): Result {
        val json = JsonReader(skipBomAndWhitespace(reader)).apply { isLenient = true }
        val store = Collected()
        try {
            return when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    val har = readHar(json, store, source)
                    if (!har) throw IllegalArgumentException("Unrecognised file — expected a .har export or a session .json")
                    Result(store.finish(), "HAR")
                }
                JsonToken.BEGIN_ARRAY -> {
                    readSession(json, store, source)
                    // This app writes sessions newest first; keep that order for equal timestamps
                    store.logs.reverse()
                    Result(store.finish(), "session")
                }
                else -> throw IllegalArgumentException("Not a HAR or JSON file")
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: OutOfMemoryError) {
            store.logs.clear()
            throw IllegalArgumentException("This file is too big for this phone's memory. Export fewer requests, or without content/bodies.")
        } catch (t: Throwable) {
            // An export that was cut off: what was read before the damage is still good
            if (store.logs.isNotEmpty()) return Result(store.finish(), "incomplete file, imported what was readable")
            throw IllegalArgumentException("Not a HAR or JSON file (${t.message?.take(80)})")
        }
    }

    /** Requests read so far, within the limits on their number and on the memory their bodies take. */
    private class Collected {
        val logs = ArrayList<NetworkLog>()
        private var chars = 0L

        /** Requests of which the file does not say what page they belong to. */
        val unsure = HashSet<String>()

        /** Those of which it does not even say whether they were a page or a frame. */
        val guessed = HashSet<String>()

        fun add(l: NetworkLog) {
            logs += l
            chars += LogLimits.chars(l)
            // Only now and then: every pass looks at all requests read so far
            if (chars > MAX_TOTAL_BODY_CHARS * 5 / 4) {
                LogLimits.capBodies(logs.asReversed(), MAX_TOTAL_BODY_CHARS)
                chars = logs.sumOf { LogLimits.chars(it) }
            }
        }

        fun finish(): List<NetworkLog> {
            val newestFirst = ArrayList(settleFrames(logs.sortedBy { it.timestamp }).asReversed())
            LogLimits.capBodies(newestFirst, MAX_TOTAL_BODY_CHARS)
            LogLimits.capRequests(newestFirst, MAX_IMPORTED_LOGS)
            return newestFirst.asReversed().toList()
        }

        /**
         * Proxy apps do not tell pages and frames apart. A document asked for by another page is a
         * player in a frame when it comes from another site or right after that page - unless the
         * page links to it, then the user went there. The referer often names only the site
         * ("strict-origin"): the page is then the one that was opened there last.
         */
        private fun settleFrames(sorted: List<NetworkLog>): List<NetworkLog> {
            if (unsure.isEmpty()) return sorted
            val read = ArrayList<String>()
            val opened = HashMap<String, NetworkLog>()
            return sorted.map { l ->
                val from = l.header("Referer")
                val page = from?.let { opened[Urls.host(it)] }
                val frame = l.id in guessed && l.kind == LogKind.DOC && from != null &&
                    (Urls.registrable(Urls.host(from)) != Urls.registrable(Urls.host(l.url)) || page != null && l.timestamp - page.timestamp < 1500) &&
                    read.none { linksTo(it, l.url) }
                if ((l.kind == LogKind.DOC || l.kind == LogKind.XHR) && l.responseBody?.contains("href") == true) read += l.responseBody
                if (read.size > 30) read.removeAt(0) // a link is followed soon or never; big files stay quick
                when {
                    l.id !in unsure -> l
                    l.isMainFrame && !frame -> l.also { opened[l.host] = l }
                    else -> l.copy(isMainFrame = false, pageUrl = if (page != null && from.substringAfter("://").substringAfter('/', "").isEmpty()) page.url else from)
                }
            }
        }

        private fun linksTo(body: String, url: String): Boolean {
            var at = -1
            while (true) {
                at = body.indexOf(url, at + 1).takeIf { it >= 0 } ?: return false
                if (body.substring(maxOf(0, at - 8), at).replace(" ", "").let { it.endsWith("href=\"") || it.endsWith("href='") || it.endsWith("href=") }) return true
            }
        }
    }

    private fun readSession(json: JsonReader, out: Collected, source: String) {
        val gson = Gson()
        json.beginArray()
        while (json.hasNext()) {
            val l: NetworkLog = gson.fromJson(json, NetworkLog::class.java) ?: continue
            @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
            if (l.url == null || l.method == null) continue
            @Suppress("USELESS_ELVIS")
            out.add(l.copy(
                id = l.id ?: UUID.randomUUID().toString(),
                requestHeaders = withoutNulls(l.requestHeaders),
                responseHeaders = withoutNulls(l.responseHeaders),
                cookies = (l.cookies as List<String?>?).orEmpty().filterNotNull(),
                source = l.source ?: source,
                kind = l.kind ?: LogKind.classify(l.url, l.mimeType),
                requestBody = capBody(l.requestBody),
                responseBody = capBody(l.responseBody)
            ))
        }
        json.endArray()
    }

    /** Gson puts null where the file says null, whatever the type promises. */
    @Suppress("UNCHECKED_CAST")
    private fun withoutNulls(m: Map<String, String>?): Map<String, String> {
        val given = m as Map<String?, String?>? ?: return emptyMap()
        return given.entries.mapNotNull { (k, v) -> if (k == null || v == null) null else k to v }.toMap()
    }

    /** Returns false when the object is not a HAR. */
    private fun readHar(json: JsonReader, out: Collected, source: String): Boolean {
        var found = false
        json.beginObject()
        while (json.hasNext()) {
            if (json.nextName() != "log" || json.peek() != JsonToken.BEGIN_OBJECT) { json.skipValue(); continue }
            found = true
            json.beginObject()
            val pages = HashMap<String, String>()               // page id -> address
            val opened = HashSet<String>()                      // pages whose document was seen
            var fallbackTime = System.currentTimeMillis()
            while (json.hasNext()) {
                val name = json.nextName()
                when {
                    name == "pages" && json.peek() == JsonToken.BEGIN_ARRAY ->
                        JsonParser.parseReader(json).asJsonArray.forEach { p ->
                            val o = p.asObj() ?: return@forEach
                            val title = o.str("title")?.takeIf { it.startsWith("http") } ?: return@forEach
                            o.str("id")?.let { pages[it] = title }
                        }
                    name == "entries" && json.peek() == JsonToken.BEGIN_ARRAY -> {
                        json.beginArray()
                        while (json.hasNext()) {
                            val e = JsonParser.parseReader(json)
                            // One malformed entry must not abort the whole import.
                            try { harEntry(e, source, pages, opened, out, fallbackTime)?.let { out.add(it); fallbackTime = it.timestamp + 10 } } catch (_: Exception) { }
                        }
                        json.endArray()
                    }
                    // Rendered pages, which HAR has no place for (written by this app)
                    name == LogExporter.HAR_DOM && json.peek() == JsonToken.BEGIN_ARRAY -> {
                        json.beginArray()
                        while (json.hasNext()) domEntry(JsonParser.parseReader(json))?.let { out.add(it) }
                        json.endArray()
                    }
                    else -> json.skipValue()
                }
            }
            json.endObject()
        }
        json.endObject()
        return found
    }

    private fun domEntry(e: JsonElement): NetworkLog? {
        val o = e.asObj() ?: return null
        val url = o.str("url") ?: return null
        val html = capBody(o.str("html")) ?: return null
        return NetworkLog(
            id = UUID.randomUUID().toString(), timestamp = o.str("time")?.toLongOrNull() ?: System.currentTimeMillis(), method = "DOM", url = url,
            requestHeaders = emptyMap(), requestBody = null, responseCode = 0,
            responseHeaders = if (o.str("posted") == "true") mapOf(LoggingWebViewClient.POST_RESULT to "1") else emptyMap(), responseBody = html,
            cookies = emptyList(), mimeType = "text/html", isXHR = false, duration = 0, source = "dom", kind = LogKind.DOM,
            isMainFrame = o.str("mainFrame") != "false", pageUrl = o.str("pageUrl") ?: url, responseSize = html.length.toLong()
        )
    }

    private fun capBody(body: String?): String? {
        if (body == null || body.length <= MAX_IMPORTED_BODY_CHARS) return body
        return body.substring(0, MAX_IMPORTED_BODY_CHARS) + "\n…[TRUNCATED]"
    }

    private fun harEntry(e: JsonElement, source: String, pages: Map<String, String>, opened: MutableSet<String>, out: Collected, fallbackTime: Long): NetworkLog? {
        val o = e.asObj() ?: return null
        val req = o.objOrNull("request") ?: return null
        val resp = o.objOrNull("response")
        val url = req.str("url") ?: return null
        val method = (req.str("method") ?: "GET").uppercase()
        val reqHeaders = headers(req)
        val respHeaders = resp?.let { headers(it) } ?: emptyMap()
        val content = resp?.objOrNull("content")
        val mime = (content?.str("mimeType") ?: respHeaders.ci("content-type"))?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.isNotBlank() && it != "x-unknown" }
        val body = capBody(harBody(content, mime, respHeaders.ci("content-type")))
        val reqBody = capBody(req.objOrNull("postData")?.let { pd ->
            pd.str("text")?.ifEmpty { null } ?: pd.arrOrNull("params")?.takeIf { it.size() > 0 }?.joinToString("&") { p ->
                val po = p.asObj(); "${po?.str("name")}=${po?.str("value") ?: ""}"
            }
        })
        val setCookies = respHeaders.entries.filter { it.key.equals("set-cookie", true) }.flatMap { it.value.split('\n') }
        val time = parseTime(o.str("startedDateTime")) ?: fallbackTime
        // Chrome writes what kind of request it was; other tools leave it to the headers
        val resource = o.str("_resourceType")?.lowercase()
        val dest = reqHeaders.ci("sec-fetch-dest")?.lowercase()
        val mode = reqHeaders.ci("sec-fetch-mode")?.lowercase()
        // Without any of those headers: a browser asks for a page with "text/html,…", a script with "*/*"
        val accept = reqHeaders.ci("accept")
        val byScript = resource == null && dest == null && method in setOf("GET", "POST") && mime?.contains("html") == true &&
            (mode != null && mode != "navigate" || accept != null && !accept.contains("text/html"))
        val xhr = resource == "xhr" || resource == "fetch" || dest == "empty" || byScript ||
            reqHeaders.ci("x-requested-with")?.equals("XMLHttpRequest", true) == true
        var kind = o.str("_kind")?.takeIf { it in KINDS } ?: LogKind.sniff(body) ?: LogKind.classify(url, mime, accept, xhr)
        if (kind == LogKind.OTHER && resource == "document") kind = LogKind.DOC
        if (kind == LogKind.OTHER && resource == "websocket") kind = LogKind.SOCKET
        if (kind == LogKind.OTHER && mime == null && method != "GET") kind = LogKind.XHR
        val pageRef = o.str("pageref")
        val id = UUID.randomUUID().toString()
        if (o.str("_pageUrl") == null && pageRef == null) out.unsure += id
        if (o.str("_mainFrame") == null && dest == null && pageRef == null) out.guessed += id
        val main = when {
            o.str("_mainFrame") != null -> o.str("_mainFrame") == "true"
            kind != LogKind.DOC || xhr -> false
            dest != null -> dest == "document"
            // Without that header: the first document of a page is the page, the next ones are frames
            pageRef != null -> opened.add(pageRef)
            else -> mode?.equals("navigate") ?: (mime == null || mime.contains("html"))
        }
        val page = o.str("_pageUrl") ?: if (main) url else pageRef?.let { pages[it] } ?: reqHeaders.ci("referer")
        return NetworkLog(
            id = id,
            timestamp = time,
            method = method,
            url = url,
            requestHeaders = reqHeaders,
            requestBody = reqBody,
            responseCode = resp?.num("status")?.toInt()?.coerceAtLeast(0) ?: 0,
            responseHeaders = respHeaders,
            responseBody = body,
            cookies = setCookies,
            mimeType = mime,
            isXHR = xhr || kind == LogKind.XHR,
            duration = o.num("time")?.toLong()?.coerceAtLeast(0L) ?: 0L,
            source = o.str("_source") ?: source,
            kind = kind,
            isMainFrame = main,
            pageUrl = page,
            responseSize = content?.num("size")?.toLong() ?: -1L
        )
    }

    private val KINDS = setOf(
        LogKind.DOC, LogKind.XHR, LogKind.STREAM, LogKind.MEDIA, LogKind.SCRIPT, LogKind.STYLE, LogKind.IMAGE, LogKind.FONT, LogKind.SOCKET, LogKind.OTHER
    )

    /** Tools store anything they are not sure about as base64, playlists and JSON included. */
    private fun harBody(content: JsonObject?, mime: String?, contentType: String?): String? {
        val text = content?.str("text") ?: return null
        if (!content.str("encoding").equals("base64", true)) return text
        if (text.length > 12_000_000) return "[${mime ?: "binary"} — ${text.length / 4 * 3} bytes, body not stored]"
        val bytes = try { Base64.getMimeDecoder().decode(text) } catch (_: Throwable) { return null }
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8)
        val binary = (0 until minOf(bytes.size, 1024)).any { bytes[it].toInt() == 0 }
        if (binary || !(isTextual(mime) || DeepCapture.sniffMime(head) != null)) return "[${mime ?: "binary"} — ${bytes.size} bytes, body not stored]"
        val charset = contentType?.let { Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        return String(bytes, DeepCapture.charsetOf(charset, bytes, mime))
    }

    private fun headers(o: JsonObject): Map<String, String> {
        val arr = o.arrOrNull("headers") ?: return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (h in arr) {
            val ho = h.asObj() ?: continue
            val name = ho.str("name") ?: continue
            if (name.startsWith(":")) continue // HTTP/2 pseudo headers
            val value = ho.str("value") ?: ""
            val existing = map.keys.firstOrNull { it.equals(name, true) }
            if (existing != null) map[existing] = map[existing] + (if (name.equals("set-cookie", true)) "\n" else ", ") + value
            else map[name] = value
        }
        return map
    }

    private fun JsonObject.objOrNull(k: String): JsonObject? = get(k)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.arrOrNull(k: String): com.google.gson.JsonArray? = get(k)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun Map<String, String>.ci(name: String) = entries.firstOrNull { it.key.equals(name, true) }?.value

    private fun JsonElement.asObj(): JsonObject? = if (isJsonObject) asJsonObject else null

    private fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.num(k: String): Double? = get(k)?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull()

    private fun isTextual(mime: String?): Boolean {
        val m = mime?.lowercase() ?: return true
        return m.startsWith("text/") || m.contains("json") || m.contains("xml") || m.contains("javascript") || m.contains("mpegurl") || m.contains("urlencoded")
    }

    private fun parseTime(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
        val trimmed = s.replace(Regex("(\\.\\d{3})\\d+"), "$1")
        for (p in patterns) {
            try {
                return SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(trimmed)?.time
            } catch (_: Exception) { }
        }
        return null
    }

    /** Skips a UTF-8 BOM and leading whitespace so JsonReader sees the first real token. */
    private fun skipBomAndWhitespace(reader: Reader): PushbackReader {
        val pr = PushbackReader(BufferedReader(reader, 64 * 1024), 4)
        while (true) {
            val c = pr.read()
            if (c == -1) break
            if (c == 0xFEFF || Character.isWhitespace(c)) continue
            pr.unread(c)
            break
        }
        return pr
    }

    private fun readUpTo(input: InputStream, max: Long, what: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) throw IllegalArgumentException("$what is too large to import (max ${max / (1024 * 1024)} MB)")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Throws [IllegalArgumentException] as soon as more than [max] bytes are read. */
    private class LimitedInputStream(private val inner: InputStream, private val max: Long) : FilterInputStream(inner) {
        private var count = 0L
        private fun check(n: Int) {
            count += n
            if (count > max) throw IllegalArgumentException("File is too large to import (max ${max / (1024 * 1024)} MB)")
        }
        override fun read(): Int {
            val b = super.read()
            if (b >= 0) check(1)
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) check(n)
            return n
        }
    }
}
