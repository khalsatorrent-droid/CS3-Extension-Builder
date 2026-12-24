package com.khalsatorrent.cs3builder

import com.google.gson.Gson
import com.khalsatorrent.cs3builder.export.LogExporter
import com.khalsatorrent.cs3builder.export.LogImporter
import com.khalsatorrent.cs3builder.export.PcapImporter
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

class ImportExportTest {

    private fun log(url: String, time: Long, method: String = "GET", kind: String = LogKind.XHR, body: String? = "{}", page: String? = null, main: Boolean = false, reqBody: String? = null) =
        NetworkLog("$time$url", time, method, url, mapOf("Accept" to "*/*"), reqBody, if (kind == LogKind.DOM) 0 else 200, emptyMap(), body, emptyList(), "application/json", kind == LogKind.XHR, 5, "deep", kind, main, page)

    // ---- session / HAR

    @Test fun sessionComesBackOldestFirst() {
        val newestFirst = listOf(log("https://a/3", 3), log("https://a/2", 2), log("https://a/1", 1))
        val back = LogImporter.import(Gson().toJson(newestFirst))
        assertEquals("session", back.format)
        assertEquals(listOf("https://a/1", "https://a/2", "https://a/3"), back.logs.map { it.url })
    }

    @Test fun harKeepsWhatTheGeneratorNeeds() {
        val logs = listOf(
            log("https://a/", 1, kind = LogKind.DOC, body = "<html></html>", page = "https://a/", main = true),
            log("https://a/api", 2, page = "https://a/"),
            log("https://a/", 3, method = "DOM", kind = LogKind.DOM, body = "<html><p>rendered</p></html>", page = "https://a/", main = true)
        )
        val back = LogImporter.import(LogExporter.har(logs, "1")).logs
        assertEquals(listOf(LogKind.DOC, LogKind.XHR, LogKind.DOM), back.map { it.kind })
        assertTrue(back[0].isMainFrame)
        assertEquals("https://a/", back[1].pageUrl)
        assertEquals("<html><p>rendered</p></html>", back[2].responseBody)
    }

    @Test fun chromeHar() {
        val playlist = Base64.getEncoder().encodeToString("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\na.m3u8".toByteArray())
        fun e(url: String, type: String, mime: String, text: String, extra: String = "") =
            """{"startedDateTime":"2026-12-01T10:00:00.123456Z","time":1.5,"pageref":"page_1","_resourceType":"$type","request":{"method":"GET","url":"$url","headers":[{"name":":authority","value":"a"}]},"response":{"status":200,"headers":[],"content":{"size":9,"mimeType":"$mime","text":"$text"$extra}}}"""
        val har = """{"log":{"version":"1.2","pages":[{"id":"page_1","title":"https://a/watch"}],"entries":[
            ${e("https://a/watch", "document", "text/html", "<html>")},
            ${e("https://b/embed", "document", "text/html", "<html>")},
            ${e("https://a/data", "fetch", "text/plain", "x")},
            {"broken":true},
            ${e("https://c/list", "xhr", "application/octet-stream", playlist, ",\"encoding\":\"base64\"")}]}}"""
        val r = LogImporter.import(har).logs
        assertEquals(4, r.size)
        assertEquals(listOf(true, false, false, false), r.map { it.isMainFrame })
        assertEquals(LogKind.XHR, r[2].kind)
        assertEquals(LogKind.STREAM, r[3].kind)
        assertTrue(r[3].responseBody!!.startsWith("#EXTM3U"))
        assertEquals("https://a/watch", r[3].pageUrl)
    }

    /** Reqable, HttpCanary, Charles …: no page list and no kinds, only the headers. */
    @Test fun proxyHarTellsPagesFromFrames() {
        fun e(second: Int, url: String, accept: String, referer: String?, mime: String, text: String = "") =
            """{"startedDateTime":"2026-12-01T10:00:%02d.000Z","time":1,"request":{"method":"GET","url":"$url","headers":[{"name":"accept","value":"$accept"}${referer?.let { ",{\"name\":\"referer\",\"value\":\"$it\"}" } ?: ""}]},"response":{"status":200,"headers":[],"content":{"size":1,"mimeType":"$mime","text":"$text"}}}""".format(second)
        val page = "text/html,application/xhtml+xml"
        val r = LogImporter.import("""{"log":{"version":"1.2","entries":[
            ${e(1, "http://a.test/", page, null, "text/html", "<a href='http://a.test/film'>")},
            ${e(1, "http://a.test/film", page, "http://a.test/", "text/html", "<a href='http://files.test/get'>")},
            ${e(2, "http://player.test/e/1", page, "http://a.test/", "text/html", "x")},
            ${e(2, "http://a.test/ajax", "*/*", "http://a.test/film", "text/html", "<li>")},
            ${e(9, "http://files.test/get", page, "http://a.test/", "text/html", "x")}]}}""").logs
        assertEquals(listOf(true, true, false, false, true), r.map { it.isMainFrame })
        assertEquals("only the site was named: the page opened last is meant", "http://a.test/film", r[2].pageUrl)
        assertTrue("asked for by a script", r[3].isXHR)
    }

    @Test fun postedSearchKeepsItsPageApart() {
        val dom = log("https://a/", 3, method = "DOM", kind = LogKind.DOC, body = "<html>results</html>", page = "https://a/", main = true)
            .copy(kind = LogKind.DOM, responseHeaders = mapOf(com.khalsatorrent.cs3builder.network.LoggingWebViewClient.POST_RESULT to "1"))
        assertEquals(dom.responseHeaders, LogImporter.import(LogExporter.har(listOf(dom), "1")).logs.single().responseHeaders)
    }

    // ---- limits

    @Test fun longCapturesKeepTheFirstPages() {
        val list = ArrayList<NetworkLog>()
        list += log("https://a/", 1, kind = LogKind.DOC, main = true)
        list += log("https://a/?s=x", 2, kind = LogKind.DOC, main = true)
        for (i in 0 until 3000) list += log("https://a/img/$i.jpg", 10L + i, kind = LogKind.IMAGE)
        for (i in 0 until 4000) list += log("https://cdn/seg-$i.ts", 4000L + i, kind = LogKind.MEDIA)
        list.reverse() // newest first
        com.khalsatorrent.cs3builder.network.LogLimits.capRequests(list, 5000)
        assertEquals(4750, list.size)
        assertEquals("https://a/", list.last().url)
        assertEquals("https://cdn/seg-3999.ts", list.first().url)
        com.khalsatorrent.cs3builder.network.LogLimits.capRequests(list, 1000)
        assertEquals("https://a/", list.last().url)
        assertTrue(list.size <= 950)
    }

    @Test fun bodiesGoByWhatTheyAreWorth() {
        val big = "x".repeat(1000)
        val list = arrayListOf(log("https://a/app.js", 9, kind = LogKind.SCRIPT, body = big), log("https://a/api", 8, body = big), log("https://a/api", 7, body = big), log("https://a/api", 6, body = big), log("https://a/", 1, kind = LogKind.DOC, body = big))
        com.khalsatorrent.cs3builder.network.LogLimits.capBodies(list, 3000)
        assertEquals(listOf(null, big, big, null, big), list.map { it.responseBody })
    }

    @Test fun cutOffFileKeepsTheReadablePart() {
        val har = LogExporter.har((1..5).map { log("https://a/$it", it.toLong()) }, "1")
        val r = LogImporter.import(har.substring(0, har.length * 7 / 10))
        assertTrue(r.logs.isNotEmpty())
        assertTrue(r.format.contains("incomplete"))
    }

    @Test(expected = IllegalArgumentException::class) fun otherJsonIsRefused() { LogImporter.import("{\"a\":1}") }

    @Test fun snippetsUseRealMethods() {
        val dom = log("https://a/", 1, method = "DOM", kind = LogKind.DOM, body = "x")
        assertTrue(LogExporter.fetchSnippet(dom).contains("method: \"GET\""))
        assertFalse(LogExporter.curl(dom).contains("-X"))
        val get = log("https://a/", 1, reqBody = "a=1")
        assertFalse(LogExporter.fetchSnippet(get).contains("body:"))
        assertTrue(LogExporter.fetchSnippet(log("https://a/", 1, method = "POST", reqBody = "a\r\nb")).contains("a\\r\\nb"))
    }

    // ---- packet captures

    private class Pcap(private val link: Int = 101) {
        val out = ByteArrayOutputStream()
        fun le(v: Long, n: Int) { for (i in 0 until n) out.write((v shr (8 * i)).toInt() and 0xff) }
        init { le(0xa1b2c3d4, 4); le(2, 2); le(4, 2); le(0, 8); le(65535, 4); le(link.toLong(), 4) }
        var t = 1_700_000_000L
        fun frame(b: ByteArray) { le(t++, 4); le(0, 4); le(b.size.toLong(), 4); le(b.size.toLong(), 4); out.write(b) }
        fun ip(src: Int, dst: Int, proto: Int, l4: ByteArray): ByteArray {
            val n = 20 + l4.size
            return byteArrayOf(0x45, 0, (n shr 8).toByte(), n.toByte(), 0, 0, 0, 0, 64, proto.toByte(), 0, 0, 10, 0, 0, src.toByte(), 10, 0, 0, dst.toByte()) + l4
        }
        fun tcp(src: Int, sp: Int, dst: Int, dp: Int, seq: Long, data: ByteArray, flags: Int = 0x18) = ip(src, dst, 6, byteArrayOf(
            (sp shr 8).toByte(), sp.toByte(), (dp shr 8).toByte(), dp.toByte(), (seq shr 24).toByte(), (seq shr 16).toByte(), (seq shr 8).toByte(), seq.toByte(),
            0, 0, 0, 0, 0x50, flags.toByte(), 0, 0, 0, 0, 0, 0) + data)
    }

    private fun clientHello(host: String, padding: Int): ByteArray {
        fun len(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
        val name = host.toByteArray()
        val sni = len(0) + len(name.size + 5) + len(name.size + 3) + byteArrayOf(0) + len(name.size) + name
        val pad = len(0x15) + len(padding) + ByteArray(padding)
        val ext = pad + sni                       // the name comes after the big part, like with post-quantum keys
        val body = byteArrayOf(3, 3) + ByteArray(32) + byteArrayOf(0) + len(2) + byteArrayOf(0x13, 1) + byteArrayOf(1, 0) + len(ext.size) + ext
        val hs = byteArrayOf(1, 0) + len(body.size) + body
        return byteArrayOf(0x16, 3, 1) + len(hs.size) + hs
    }

    @Test fun clientHelloSplitOverPackets() {
        val p = Pcap()
        val hello = clientHello("api.site.com", 1800)
        p.frame(p.tcp(1, 40000, 2, 443, 0xfffffff0, ByteArray(0), flags = 2))      // sequence numbers wrap around
        p.frame(p.tcp(1, 40000, 2, 443, (0xfffffff1 + 1400) and 0xffffffffL, hello.copyOfRange(1400, hello.size)))   // out of order
        p.frame(p.tcp(1, 40000, 2, 443, 0xfffffff1, hello.copyOfRange(0, 1400)))
        p.frame(p.tcp(1, 40000, 2, 443, 0xfffffff1, hello.copyOfRange(0, 1400)))    // sent twice
        val r = PcapImporter.parse(p.out.toByteArray()).logs
        assertEquals(listOf("https://api.site.com"), r.map { it.url })
        assertEquals("CONNECT", r[0].method)
    }

    @Test fun httpRequestAndReplyAreOneEntry() {
        val p = Pcap()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write("{\"title\":\"Golden River\"}".toByteArray()) } }.toByteArray()
        val q1 = "GET /a?x=1 HTTP/1.1\r\nHost: api.site.com:8080\r\n\r\n".toByteArray()
        val q2 = "POST /b HTTP/1.1\r\nHost: api.site.com:8080\r\nContent-Length: 3\r\n\r\nq=1".toByteArray()
        val chunk1 = gz.copyOfRange(0, 10); val chunk2 = gz.copyOfRange(10, gz.size)
        val r1 = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Encoding: gzip\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray() +
            "a\r\n".toByteArray() + chunk1 + "\r\n${Integer.toHexString(chunk2.size)}\r\n".toByteArray() + chunk2 + "\r\n0\r\n\r\n".toByteArray()
        val r2 = "HTTP/1.1 404 Not Found\r\nContent-Length: 2\r\nSet-Cookie: a=1\r\nSet-Cookie: b=2\r\n\r\nno".toByteArray()
        p.frame(p.tcp(1, 50000, 2, 8080, 1000, q1 + q2))
        p.frame(p.tcp(2, 8080, 1, 50000, 9000, r1.copyOfRange(0, 60)))
        p.frame(p.tcp(2, 8080, 1, 50000, 9060, r1.copyOfRange(60, r1.size) + r2))
        val r = PcapImporter.parse(p.out.toByteArray()).logs
        assertEquals(listOf("http://api.site.com:8080/a?x=1", "http://api.site.com:8080/b"), r.map { it.url })
        assertEquals("{\"title\":\"Golden River\"}", r[0].responseBody)
        assertEquals(200, r[0].responseCode)
        assertEquals("q=1", r[1].requestBody)
        assertEquals(404, r[1].responseCode)
        assertEquals(listOf("a=1", "b=2"), r[1].cookies)
    }

    @Test fun dnsAnswersAreShown() {
        val p = Pcap()
        val q = byteArrayOf(0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 3) + "api".toByteArray() + byteArrayOf(4) + "site".toByteArray() + byteArrayOf(3) + "com".toByteArray() + byteArrayOf(0, 0, 1, 0, 1)
        val a = q.copyOf().also { it[2] = 0x81.toByte(); it[7] = 1 } + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 1, 2, 3, 4)
        fun udp(s: Int, d: Int, b: ByteArray) = byteArrayOf((s shr 8).toByte(), s.toByte(), (d shr 8).toByte(), d.toByte(), 0, (8 + b.size).toByte(), 0, 0) + b
        p.frame(p.ip(1, 2, 17, udp(5000, 53, q)))
        p.frame(p.ip(2, 1, 17, udp(53, 5000, a)))
        val r = PcapImporter.parse(p.out.toByteArray()).logs
        assertEquals(1, r.size)
        assertEquals("dns://api.site.com", r[0].url)
        assertEquals("1.2.3.4", r[0].responseBody)
    }

    @Test fun nanosecondPcapngWithVlan() {
        val o = ByteArrayOutputStream()
        fun le(v: Long, n: Int) { for (i in 0 until n) o.write((v shr (8 * i)).toInt() and 0xff) }
        le(0x0a0d0d0a, 4); le(28, 4); le(0x1a2b3c4d, 4); le(1, 2); le(0, 2); le(-1, 8); le(28, 4)
        le(1, 4); le(32, 4); le(1, 2); le(0, 2); le(65535, 4); le(9, 2); le(1, 2); le(9, 4); le(0, 4); le(32, 4)      // Ethernet, nanoseconds
        val eth = ByteArray(12) + byteArrayOf(0x81.toByte(), 0, 0, 5, 8, 0)
        val f = eth + Pcap().let { it.tcp(1, 40000, 2, 443, 5, clientHello("vlan.site.com", 10)) }
        val pad = (4 - f.size % 4) % 4
        val ts = 1_700_000_000_000_000_000L
        le(6, 4); le((32 + f.size + pad).toLong(), 4); le(0, 4); le(ts shr 32, 4); le(ts and 0xffffffffL, 4); le(f.size.toLong(), 4); le(f.size.toLong(), 4)
        o.write(f); o.write(ByteArray(pad)); le((32 + f.size + pad).toLong(), 4)
        val r = PcapImporter.parse(o.toByteArray())
        assertEquals("PCAPNG", r.format)
        assertEquals("https://vlan.site.com", r.logs.single().url)
        assertEquals(1_700_000_000_000L, r.logs.single().timestamp)
    }

    @Test fun damagedCapturesDoNotCrash() {
        val p = Pcap()
        val q = p.tcp(1, 50000, 2, 80, 1000, "GET / HTTP/1.1\r\nHost: a.com\r\nContent-Length: 999\r\n\r\nabc".toByteArray())
        p.frame(q)
        val all = p.out.toByteArray()
        val rnd = java.util.Random(7)
        for (n in 0..all.size) PcapImporter.parse(all.copyOf(maxOf(n, 24)))
        repeat(3000) { val b = all.copyOf(); repeat(4) { b[24 + rnd.nextInt(b.size - 24)] = rnd.nextInt().toByte() }; PcapImporter.parse(b) }
        assertNull(PcapImporter.parse(all).logs.single().responseBody)
    }
}
