package com.khalsatorrent.cs3builder.network

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * "Deep capture": performs the WebView's GET requests through OkHttp so the app can record what
 * the WebView alone never exposes — status codes, response headers, Set-Cookie and response bodies.
 *
 * Only safe requests are handled (GET, no Range header, not images/fonts/scripts/video segments).
 * Anything that fails or is unsuitable falls back to the WebView's own network stack.
 */
class DeepCapture(private val packageName: String) {

    private val client get() = sharedClient

    class Result(val response: WebResourceResponse?, val log: NetworkLog)

    fun canHandle(request: WebResourceRequest): Boolean {
        if (!request.method.equals("GET", ignoreCase = true)) return false
        val scheme = request.url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val headers = request.requestHeaders ?: emptyMap()
        if (headers.keys.any { it.equals("Range", true) }) return false
        // WebAssembly modules go to the WebView untouched: it streams and caches them natively
        // (instantiateStreaming needs the exact application/wasm response), and a copy through
        // OkHttp gains nothing for a binary the generator cannot read anyway.
        val path = request.url.path?.lowercase().orEmpty()
        if (path.endsWith(".wasm") || path.endsWith(".wasm.gz")) return false
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value
        // Server-sent events never end: buffering one would hang the page (and a WebView thread)
        if (accept?.contains("text/event-stream", true) == true) return false
        return when (LogKind.classify(request.url.toString(), null, accept)) {
            // Scripts are normally skipped: a bundle is megabytes of minified code that no
            // extension needs. But when a site encrypts its own api, the key is in there and
            // there is no other way to read it, so this is switchable.
            LogKind.IMAGE, LogKind.FONT, LogKind.STYLE, LogKind.MEDIA -> false
            LogKind.SCRIPT -> captureScripts
            else -> !(accept?.startsWith("image/") == true || accept?.startsWith("video/") == true)
        }
    }

    /** Returns null when the request should be left to the WebView (network error etc.). */
    fun fetch(request: WebResourceRequest, userAgent: String, pageUrl: String?): Result? {
        val url = request.url.toString()
        val cookieManager = CookieManager.getInstance()
        val start = System.currentTimeMillis()

        val outHeaders = LinkedHashMap<String, String>()
        (request.requestHeaders ?: emptyMap()).forEach { (k, v) ->
            when {
                k.equals("Accept-Encoding", true) -> Unit           // let OkHttp handle gzip
                k.equals("If-None-Match", true) || k.equals("If-Modified-Since", true) -> Unit // always get a body, never a 304
                k.equals("X-Requested-With", true) && v == packageName -> Unit  // WebView fingerprint
                else -> outHeaders[k] = v
            }
        }
        if (outHeaders.keys.none { it.equals("User-Agent", true) }) outHeaders["User-Agent"] = userAgent
        cookieManager.getCookie(url)?.takeIf { it.isNotBlank() }?.let { outHeaders["Cookie"] = it }

        val okRequest = try {
            Request.Builder().url(url).headers(Headers.Builder().apply {
                outHeaders.forEach { (k, v) -> try { add(k, v) } catch (_: Exception) { } }
            }.build()).get().build()
        } catch (_: Exception) { return null }

        val response = try { client.newCall(okRequest).execute() } catch (_: Exception) { return null }

        val setCookies = response.headers("Set-Cookie")
        setCookies.forEach { cookieManager.setCookie(url, it) }
        if (setCookies.isNotEmpty()) cookieManager.flush()

        val respHeaders = LinkedHashMap<String, String>()
        for (name in response.headers.names()) {
            respHeaders[name] = response.headers(name).joinToString(if (name.equals("Set-Cookie", true)) "\n" else ", ")
        }
        val contentType = response.header("Content-Type")
        // The first bytes tell what the server forgot (no Content-Type) or got wrong (playlists
        // sent as octet-stream, text/plain or even image/png).
        val head = if (response.code in 200..299) peek(response) else ""
        val sniffed = sniffMime(head)
        val declaredMime = contentType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val mime = declaredMime ?: sniffed
        val charsetName = contentType?.let { Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)?.trim('"', ' ') }
        val code = response.code
        val accept = outHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value
        val isXhr = outHeaders.entries.any { it.key.equals("X-Requested-With", true) && it.value.equals("XMLHttpRequest", true) }
        val kind = LogKind.sniff(head) ?: LogKind.classify(url, mime, accept, isXhr).let {
            // A tapped download (zip, apk, pdf) opens in the main frame too, but it is no page
            if (it == LogKind.OTHER && request.isForMainFrame && (mime == null || mime.startsWith("text/") || mime.contains("xml"))) LogKind.DOC else it
        }

        fun baseLog(body: String?, size: Long) = NetworkLog(
            id = UUID.randomUUID().toString(),
            timestamp = start,
            method = "GET",
            url = url,
            requestHeaders = outHeaders,
            requestBody = null,
            responseCode = code,
            responseHeaders = respHeaders,
            responseBody = body,
            cookies = setCookies,
            mimeType = mime,
            isXHR = isXhr,
            duration = System.currentTimeMillis() - start,
            source = "deep",
            kind = kind,
            isMainFrame = request.isForMainFrame,
            pageUrl = pageUrl,
            responseSize = size
        )

        // Cloudflare & co. fingerprint OkHttp differently from Chrome: when a request gets challenged,
        // record it but let the WebView make the real request so the user can pass the challenge.
        val challenged = (code == 403 || code == 503 || code == 429) &&
            (response.header("cf-mitigated") != null || response.header("Server")?.contains("cloudflare", true) == true ||
                response.header("Server")?.contains("ddos-guard", true) == true)

        // Redirects cannot be handed back to the WebView: record them and let the WebView redo it.
        // Same for a password prompt (401), which only the WebView can show.
        val wantsLogin = code == 401 && response.header("WWW-Authenticate") != null
        if (challenged || wantsLogin || code in 300..399 || code < 100 || code > 599) {
            response.close()
            return Result(null, baseLog(if (challenged) "[bot challenge for OkHttp — the WebView made this request itself]" else null, -1))
        }

        val body = response.body ?: run {
            response.close()
            return Result(null, baseLog(null, -1))
        }

        val passHeaders = respHeaders.filterKeys { k ->
            !k.equals("Content-Encoding", true) && !k.equals("Content-Length", true) &&
                !k.equals("Transfer-Encoding", true) && !k.equals("Set-Cookie", true)
        }
        val reason = response.message.filter { it in ' '..'~' }.ifBlank { "OK" }
        val textual = isTextual(mime, url) || kind == LogKind.STREAM && head.isNotEmpty() ||
            (sniffed != null && isBinaryLabel(mime) && body.contentLength() in 0..SNIFF_MAX)
        val declaredLength = body.contentLength()
        val maxBuffer = if (storeFullBodies) FULL_MAX_BUFFER else MAX_BUFFER

        if (!textual || declaredLength > maxBuffer) {
            // Stream straight through without buffering (large or binary content)
            val wr = WebResourceResponse(mime ?: "application/octet-stream", charsetName, code, reason, passHeaders, body.byteStream())
            return Result(wr, baseLog("[${mime ?: "binary"} — ${if (declaredLength >= 0) "$declaredLength bytes" else "streamed"}, body not stored]", declaredLength))
        }

        val rawStream = body.byteStream()
        // Read with a hard byte ceiling: chunked/unknown-length responses must not be buffered whole.
        val out = java.io.ByteArrayOutputStream(minOf(maxBuffer, 1L shl 20).toInt())
        val tmp = ByteArray(64 * 1024)
        var overflow = false
        var totalRead = 0L
        try {
            while (true) {
                val n = rawStream.read(tmp)
                if (n < 0) break
                // Bytes that were read must all reach the page, also the ones past the limit
                out.write(tmp, 0, n)
                totalRead += n
                if (totalRead > maxBuffer) { overflow = true; break }
            }
        } catch (_: Throwable) {
            try { response.close() } catch (_: Throwable) { }
            return null
        }
        val bytes = out.toByteArray()
        val charset = charsetOf(charsetName, bytes, mime)
        val text = if (looksBinary(bytes)) "[${mime ?: "binary"} — ${bytes.size} bytes, body not stored]" else String(bytes, charset)
        val maxStored = if (storeFullBodies) FULL_MAX_STORED else MAX_STORED
        val stored = when {
            text.length > maxStored -> text.substring(0, maxStored) + "\n…[TRUNCATED ${text.length - maxStored} chars]"
            overflow -> text + "\n…[TRUNCATED — response larger than ${maxBuffer / (1024 * 1024)} MB, remainder streamed unrecorded]"
            else -> text
        }

        if (!overflow) response.close()
        val stream: java.io.InputStream = if (overflow) {
            // The WebView reads the rest of the body itself; close releases the OkHttp connection.
            object : java.io.SequenceInputStream(ByteArrayInputStream(bytes), rawStream) {
                override fun close() {
                    try { super.close() } catch (_: Throwable) { } finally {
                        try { response.close() } catch (_: Throwable) { }
                    }
                }
            }
        } else ByteArrayInputStream(bytes)
        val wr = WebResourceResponse(mime ?: "text/plain", charsetName ?: charset.name(), code, reason, passHeaders, stream)
        return Result(wr, baseLog(stored, if (overflow) -1 else bytes.size.toLong()))
    }

    private fun isTextual(mime: String?, url: String): Boolean {
        if (mime == null) return LogKind.classify(url) != LogKind.MEDIA
        if (mime.contains("event-stream")) return false
        return mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") ||
            mime.contains("javascript") || mime.contains("mpegurl") || mime.contains("x-www-form-urlencoded")
    }

    companion object {
        private const val SNIFF_MAX = 4L * 1024 * 1024

        private fun peek(response: okhttp3.Response): String = try {
            String(response.peekBody(256).bytes(), Charsets.UTF_8)
        } catch (_: Throwable) { "" }

        fun isBinaryLabel(mime: String?) = mime == null || mime.contains("octet-stream") || mime.contains("binary")

        /** Content type from the first characters of a body; null when they are not conclusive. */
        fun sniffMime(head: String): String? {
            val h = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
            val l = h.lowercase()
            return when {
                h.isEmpty() || h.contains('\u0000') || h.contains('\uFFFD') && !l.startsWith("<") -> null
                h.startsWith("#EXTM3U") -> "application/vnd.apple.mpegurl"
                h.startsWith("WEBVTT") -> "text/vtt"
                l.startsWith("<mpd") || l.startsWith("<?xml") && l.contains("<mpd") -> "application/dash+xml"
                l.startsWith("<?xml") -> "application/xml"
                l.startsWith("<!doctype html") || l.startsWith("<html") || l.startsWith("<head") || l.startsWith("<body") ||
                    l.startsWith("<!--") || l.startsWith("<script") || l.startsWith("<div") || l.startsWith("<meta") -> "text/html"
                (h[0] == '{' || h[0] == '[') && h.length > 1 -> "application/json"
                else -> null
            }
        }

        private fun looksBinary(b: ByteArray): Boolean {
            val n = minOf(b.size, 1024)
            for (i in 0 until n) if (b[i].toInt() == 0) {
                // UTF-16 text has zero bytes too, but starts with a byte order mark
                return !(b.size > 1 && (b[0].toInt() and 0xFF) >= 0xFE && (b[1].toInt() and 0xFF) >= 0xFE)
            }
            return false
        }

        /** Header first, then the byte order mark, then the page's own meta tag, then UTF-8. */
        fun charsetOf(header: String?, bytes: ByteArray, mime: String?): Charset {
            fun named(n: String?) = try { n?.trim('"', '\'', ' ')?.takeIf { it.isNotEmpty() }?.let { Charset.forName(it) } } catch (_: Exception) { null }
            named(header)?.let { return it }
            fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
            if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) return Charsets.UTF_8
            if (at(0) == 0xFE && at(1) == 0xFF) return Charsets.UTF_16BE
            if (at(0) == 0xFF && at(1) == 0xFE) return Charsets.UTF_16LE
            if (mime == null || mime.contains("html") || mime.contains("xml")) {
                val start = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
                named(Regex("(?:charset|encoding)\\s*=\\s*[\"']?\\s*([\\w-]+)", RegexOption.IGNORE_CASE).find(start)?.groupValues?.get(1))?.let { return it }
            }
            return Charsets.UTF_8
        }

        /** One connection pool shared by every browser tab. */
        private val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)          // WebResourceResponse cannot represent 3xx
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        private const val MAX_BUFFER = 6L * 1024 * 1024
        private const val MAX_STORED = 400_000

        /**
         * With full bodies on, a page's HTML/JSON is kept whole - reverse engineering a site needs
         * the part that sits past the first 400 KB, and that is usually where the player config is.
         * The ceilings are high rather than absent so one runaway response cannot exhaust memory.
         */
        private const val FULL_MAX_BUFFER = 24L * 1024 * 1024
        private const val FULL_MAX_STORED = 4_000_000

        @Volatile
        var storeFullBodies: Boolean = true

        /** Store javascript bodies too. Off by default; needed for sites that encrypt their api. */
        @Volatile
        var captureScripts: Boolean = false
    }
}
