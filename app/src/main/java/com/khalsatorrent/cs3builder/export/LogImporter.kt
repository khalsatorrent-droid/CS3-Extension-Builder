package com.khalsatorrent.cs3builder.export

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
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

    /** Text (HAR / session JSON) import ceiling. JSON trees take several times the file size in RAM. */
    const val MAX_TEXT_IMPORT_BYTES = 24L * 1024 * 1024

    /** PCAP import ceiling (bytes kept in memory while parsing). */
    const val MAX_PCAP_IMPORT_BYTES = 96L * 1024 * 1024

    /** Per-body cap for imported requests. */
    const val MAX_IMPORTED_BODY_CHARS = 400_000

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

    fun import(reader: Reader, source: String = "import"): Result {
        val root = try {
            JsonParser.parseReader(JsonReader(skipBomAndWhitespace(reader)))
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (t: Throwable) {
            throw IllegalArgumentException("Not a HAR or JSON file (${t.message?.take(80)})")
        }
        if (root.isJsonObject && root.asJsonObject.has("log")) return Result(fromHar(root.asJsonObject, source), "HAR")
        if (root.isJsonArray) {
            val type = object : TypeToken<List<NetworkLog>>() {}.type
            val list: List<NetworkLog> = try {
                Gson().fromJson(root, type) ?: emptyList()
            } catch (t: Throwable) {
                throw IllegalArgumentException("Unreadable session file (${t.message?.take(80)})")
            }
            @Suppress("SENSELESS_COMPARISON")
            val clean = list.filter { it.url != null && it.method != null }.map { l ->
                l.copy(
                    id = l.id ?: UUID.randomUUID().toString(),
                    requestHeaders = l.requestHeaders ?: emptyMap(),
                    responseHeaders = l.responseHeaders ?: emptyMap(),
                    cookies = l.cookies ?: emptyList(),
                    source = l.source ?: source,
                    kind = l.kind ?: LogKind.classify(l.url, l.mimeType),
                    requestBody = capBody(l.requestBody),
                    responseBody = capBody(l.responseBody)
                )
            }.take(MAX_IMPORTED_LOGS)
            return Result(clean, "session")
        }
        throw IllegalArgumentException("Unrecognised file — expected a .har export or a session .json")
    }

    private fun capBody(body: String?): String? {
        if (body == null || body.length <= MAX_IMPORTED_BODY_CHARS) return body
        return body.substring(0, MAX_IMPORTED_BODY_CHARS) + "\n…[TRUNCATED]"
    }

    private fun fromHar(root: JsonObject, source: String): List<NetworkLog> {
        val entries = root.objOrNull("log")?.arrOrNull("entries") ?: return emptyList()
        val out = ArrayList<NetworkLog>(minOf(entries.size(), MAX_IMPORTED_LOGS))
        var fallbackTime = System.currentTimeMillis() - entries.size() * 10L
        for (e in entries) {
            // One malformed entry must not abort the whole import.
            try { harEntry(e, source, out, { fallbackTime }, { fallbackTime = it }) } catch (_: Exception) { }
            if (out.size > MAX_IMPORTED_LOGS) out.removeAt(0)
        }
        return out
    }

    private fun harEntry(e: JsonElement, source: String, out: MutableList<NetworkLog>, getFallback: () -> Long, setFallback: (Long) -> Unit) {
        run {
            var fallbackTime = getFallback()
            val o = e.asObj() ?: return
            val req = o.objOrNull("request") ?: return
            val resp = o.objOrNull("response")
            val url = req.str("url") ?: return
            val method = (req.str("method") ?: "GET").uppercase()
            val reqHeaders = headers(req)
            val respHeaders = resp?.let { headers(it) } ?: emptyMap()
            val content = resp?.objOrNull("content")
            val mime = (content?.str("mimeType") ?: respHeaders.ci("content-type"))?.substringBefore(';')?.trim()?.ifBlank { null }
            var body = content?.str("text")
            if (body != null && content?.str("encoding").equals("base64", true)) {
                body = if (isTextual(mime)) try { String(Base64.getDecoder().decode(body.trim()), Charsets.UTF_8) } catch (_: Throwable) { null }
                else "[binary ${mime ?: "content"}, base64 not imported]"
            }
            body = capBody(body)
            val reqBody = capBody(req.objOrNull("postData")?.let { pd ->
                pd.str("text") ?: pd.arrOrNull("params")?.joinToString("&") { p ->
                    val po = p.asObj(); "${po?.str("name")}=${po?.str("value") ?: ""}"
                }
            })
            val cookieHeader = reqHeaders.ci("cookie")
            val setCookies = respHeaders.entries.filter { it.key.equals("set-cookie", true) }.flatMap { it.value.split('\n') }
            val time = parseTime(o.str("startedDateTime")) ?: fallbackTime.also { fallbackTime += 10; setFallback(fallbackTime) }
            val xhr = reqHeaders.ci("x-requested-with")?.equals("XMLHttpRequest", true) == true
            var kind = LogKind.classify(url, mime, reqHeaders.ci("accept"), xhr)
            if (kind == LogKind.OTHER && mime == null && method != "GET") kind = LogKind.XHR
            out += NetworkLog(
                id = UUID.randomUUID().toString(),
                timestamp = time,
                method = method,
                url = url,
                requestHeaders = if (cookieHeader != null || reqHeaders.isNotEmpty()) reqHeaders else emptyMap(),
                requestBody = reqBody,
                responseCode = resp?.get("status")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
                responseHeaders = respHeaders,
                responseBody = body,
                cookies = setCookies,
                mimeType = mime,
                isXHR = xhr || kind == LogKind.XHR,
                duration = o.get("time")?.takeIf { it.isJsonPrimitive }?.asDouble?.toLong() ?: 0L,
                source = source,
                kind = kind,
                isMainFrame = kind == LogKind.DOC && reqHeaders.ci("sec-fetch-dest")?.equals("document", true) == true,
                responseSize = content?.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L
            )
        }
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
