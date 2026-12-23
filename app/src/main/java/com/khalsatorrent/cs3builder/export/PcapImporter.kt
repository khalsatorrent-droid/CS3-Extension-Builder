package com.khalsatorrent.cs3builder.export

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.monitor.DnsPacket
import java.util.UUID

/**
 * Parses a `.pcap` / `.pcapng` capture (e.g. from PCAPdroid with TLS decryption OFF — no certificate,
 * per-app, so banking apps are never involved) into [NetworkLog]s.
 *
 * Without TLS decryption the bytes of HTTPS are encrypted, so this extracts what is visible in the
 * clear: the destination host of each HTTPS connection (from the TLS ClientHello SNI), full plaintext
 * HTTP requests/responses, and DNS lookups. That is enough to learn an app's API endpoints; capture
 * those hosts in the in-app browser to get the response bodies.
 */
object PcapImporter {

    class Result(val logs: List<NetworkLog>, val format: String)

    fun isPcap(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val m = be32(bytes, 0)
        return m == 0xa1b2c3d4.toInt() || m == 0xd4c3b2a1.toInt() ||    // pcap (us / swapped)
            m == 0xa1b23c4d.toInt() || m == 0x4d3cb2a1.toInt() ||        // pcap (ns / swapped)
            m == 0x0a0d0d0a                                             // pcapng SHB
    }

    fun parse(bytes: ByteArray): Result {
        val ng = be32(bytes, 0) == 0x0a0d0d0a
        val packets = if (ng) parsePcapng(bytes) else parseClassic(bytes)
        val logs = ArrayList<NetworkLog>()
        val flows = LinkedHashMap<String, Flow>()
        val connections = ArrayList<Flow>()
        val dnsIndex = HashMap<String, Int>()       // host -> its entry in logs
        for (p in packets) {
            val ip = parseIp(p) ?: continue
            when (ip.protocol) {
                6 -> collectTcp(ip, p.timeMs, flows, connections)
                17 -> {
                    val o = ip.l4Offset
                    if (ip.l4Length < 8) continue
                    val src = u16(ip.data, o, false)
                    val dst = u16(ip.data, o + 2, false)
                    if (src != 53 && dst != 53) continue
                    val dns = ip.data.copyOfRange(o + 8, o + ip.l4Length)
                    val name = DnsPacket.question(dns)?.first?.takeIf { it.contains('.') && !it.endsWith(".arpa") } ?: continue
                    val at = dnsIndex.getOrPut(name) { logs += dnsLog(name, p.timeMs); logs.lastIndex }
                    if (src == 53) {
                        val answers = DnsPacket.answers(dns)
                        if (answers.isNotEmpty() && logs[at].responseBody?.startsWith("[") == true)
                            logs[at] = logs[at].copy(responseBody = answers.distinct().joinToString("\n"))
                    }
                }
            }
        }
        val seenHttps = HashSet<String>()           // one entry per host and server address
        for (f in connections) {
            val data = f.bytes()
            if (data.isEmpty()) continue
            val sni = tlsSni(data)
            if (sni != null) {
                if (seenHttps.add("$sni|${f.dst}")) logs += httpsLog(sni, f)
                continue
            }
            if (HTTP_METHODS.any { startsWith(data, it) }) {
                val back = f.other
                logs += httpLogs(f, HttpMessages.parse(data, response = false), back?.let { HttpMessages.parse(it.bytes(), response = true) }.orEmpty())
            } else if (startsWith(data, "HTTP/") && f.other?.bytes()?.let { b -> HTTP_METHODS.any { startsWith(b, it) } } != true) {
                // The capture started in the middle: a reply without its request
                logs += HttpMessages.parse(data, response = true).map { r -> httpLog(f.dst, f.src, null, r, f.timeMs, f.srcPort) }
            }
        }
        return Result(logs.sortedBy { it.timestamp }, if (ng) "PCAPNG" else "PCAP")
    }

    // ---------------------------------------------------------------- TCP streams

    /**
     * One direction of a TCP connection. A request, or the first message of an HTTPS connection, is
     * regularly split over several packets (every current Chrome/Android ClientHello is), so the
     * pieces have to be put back in order before anything can be read from them.
     */
    private class Flow(val src: String, val srcPort: Int, val dst: String, val dstPort: Int, val timeMs: Long) {
        var isn: Long? = null
        var other: Flow? = null
        private var limit = 0
        private var stored = 0
        private val parts = ArrayList<Pair<Long, ByteArray>>()

        fun add(seq: Long, payload: ByteArray) {
            if (payload.isEmpty()) return
            // Plain HTTP is kept whole; of everything else (video, encrypted data) only the start matters
            if (limit == 0) limit = if (startsWith(payload, "HTTP/") || HTTP_METHODS.any { startsWith(payload, it) }) 6_000_000 else 40_000
            if (stored >= limit) return
            stored += payload.size
            parts += seq to payload
        }

        private var joined: ByteArray? = null
        fun bytes(): ByteArray = joined ?: join().also { joined = it }

        private fun join(): ByteArray {
            if (parts.isEmpty()) return ByteArray(0)
            val base = isn?.let { (it + 1) and MASK } ?: parts[0].first
            // Sequence numbers wrap around at 2^32, so positions are signed distances from the start
            fun pos(seq: Long): Long { val d = (seq - base) and MASK; return if (d > MASK / 2) d - MASK - 1 else d }
            val sorted = parts.map { pos(it.first) to it.second }.sortedBy { it.first }
            var at = sorted[0].first
            if (isn != null) { if (at > 0) return ByteArray(0); at = 0 }
            val out = java.io.ByteArrayOutputStream()
            for ((p, b) in sorted) {
                if (p > at) break                                   // a packet is missing from the capture
                val skip = (at - p).toInt()                         // sent twice
                if (skip >= b.size) continue
                out.write(b, skip, b.size - skip)
                at += b.size - skip
            }
            return out.toByteArray()
        }
    }

    private const val MASK = 0xffffffffL

    private fun collectTcp(ip: IpInfo, timeMs: Long, flows: MutableMap<String, Flow>, all: MutableList<Flow>) {
        val b = ip.data; val o = ip.l4Offset
        if (ip.l4Length < 20) return
        val srcPort = u16(b, o, false); val dstPort = u16(b, o + 2, false)
        val seq = be32(b, o + 4).toLong() and MASK
        val dataOff = ((b[o + 12].toInt() and 0xf0) ushr 4) * 4
        if (dataOff < 20 || dataOff > ip.l4Length) return
        val syn = b[o + 13].toInt() and 0x02 != 0
        val key = "${ip.src}:$srcPort>${ip.dst}:$dstPort"
        val back = "${ip.dst}:$dstPort>${ip.src}:$srcPort"
        var flow = flows[key]
        if (flow == null || (syn && flow.isn != null && flow.isn != seq)) {   // same ports used again
            flow = Flow(ip.src, srcPort, ip.dst, dstPort, timeMs)
            flows[key] = flow
            all += flow
            if (syn && b[o + 13].toInt() and 0x10 == 0) flows.remove(back)    // a new connection, forget its old replies
            else flows[back]?.let { flow.other = it; it.other = flow }
        }
        if (syn) { flow.isn = seq; return }
        flow.add(seq, b.copyOfRange(o + dataOff, o + ip.l4Length))
    }

    private fun startsWith(b: ByteArray, s: String): Boolean {
        if (b.size < s.length) return false
        for (i in s.indices) if (b[i].toInt() != s[i].code) return false
        return true
    }

    /** Splits a byte stream into the HTTP/1.x messages it carries. */
    internal object HttpMessages {
        class Message(val first: String, val headers: Map<String, String>, val cookies: List<String>, val body: ByteArray?) {
            fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        }

        fun parse(b: ByteArray, response: Boolean): List<Message> {
            val out = ArrayList<Message>()
            var o = 0
            while (o < b.size && out.size < 2000) {
                val end = headerEnd(b, o)
                val headText = String(b, o, (if (end < 0) b.size else end) - o, Charsets.ISO_8859_1)
                val lines = headText.split("\r\n")
                val ok = if (response) lines[0].startsWith("HTTP/") else HTTP_METHODS.any { lines[0].startsWith(it) }
                if (!ok) break
                val headers = LinkedHashMap<String, String>()
                val cookies = ArrayList<String>()
                lines.drop(1).forEach { line ->
                    val i = line.indexOf(':')
                    if (i > 0) {
                        val k = line.substring(0, i).trim(); val v = line.substring(i + 1).trim()
                        if (k.equals("Set-Cookie", true)) cookies += v
                        headers[k] = headers[k]?.let { "$it, $v" } ?: v
                    }
                }
                if (end < 0) { out += Message(lines[0], headers, cookies, null); break }
                o = end + 4
                fun h(n: String) = headers.entries.firstOrNull { it.key.equals(n, true) }?.value
                val code = if (response) lines[0].split(' ').getOrNull(1)?.toIntOrNull() ?: 0 else 0
                val length = h("Content-Length")?.trim()?.toLongOrNull()
                val body: ByteArray? = when {
                    response && (code in 100..199 || code == 204 || code == 304) -> null
                    h("Transfer-Encoding")?.contains("chunked", true) == true -> {
                        val (data, next) = dechunk(b, o); o = next; data
                    }
                    length != null -> {
                        val e = minOf(b.size.toLong(), o + length).toInt()
                        // The reply to a HEAD request announces a length but has no body
                        if (response && startsWith(b.copyOfRange(o, minOf(b.size, o + 5)), "HTTP/")) null
                        else b.copyOfRange(o, e).also { o = e }
                    }
                    response -> b.copyOfRange(o, b.size).also { o = b.size }
                    else -> null
                }
                if (response && code in 100..199 && code != 101) continue
                out += Message(lines[0], headers, cookies, body?.let { unpack(it, h("Content-Encoding")) })
                if (code == 101) break // switched to another protocol (WebSocket)
            }
            return out
        }

        private fun headerEnd(b: ByteArray, from: Int): Int {
            var i = from
            while (i + 3 < b.size) {
                if (b[i] == 13.toByte() && b[i + 1] == 10.toByte() && b[i + 2] == 13.toByte() && b[i + 3] == 10.toByte()) return i
                i++
            }
            return -1
        }

        private fun dechunk(b: ByteArray, start: Int): Pair<ByteArray, Int> {
            val out = java.io.ByteArrayOutputStream()
            var o = start
            while (o < b.size) {
                var e = o
                while (e + 1 < b.size && !(b[e] == 13.toByte() && b[e + 1] == 10.toByte())) e++
                if (e + 1 >= b.size) return out.toByteArray() to b.size
                val size = String(b, o, e - o, Charsets.ISO_8859_1).substringBefore(';').trim().toIntOrNull(16) ?: return out.toByteArray() to b.size
                o = e + 2
                if (size == 0) {
                    // optional trailers, then an empty line
                    while (o + 1 < b.size && !(b[o] == 13.toByte() && b[o + 1] == 10.toByte())) {
                        while (o + 1 < b.size && !(b[o] == 13.toByte() && b[o + 1] == 10.toByte())) o++
                        o += 2
                    }
                    return out.toByteArray() to minOf(o + 2, b.size)
                }
                if (size < 0) return out.toByteArray() to b.size
                val n = minOf(size.toLong(), (b.size - o).toLong()).toInt()
                out.write(b, o, n)
                o = minOf(o.toLong() + size + 2, b.size.toLong()).toInt()
            }
            return out.toByteArray() to b.size
        }

        /** Undoes gzip/deflate; keeps what could be read when the capture ends early. */
        private fun unpack(body: ByteArray, encoding: String?): ByteArray {
            val enc = encoding?.lowercase().orEmpty()
            val input = body.inputStream()
            val stream = try {
                when {
                    enc.contains("gzip") -> java.util.zip.GZIPInputStream(input)
                    enc.contains("deflate") -> java.util.zip.InflaterInputStream(input)
                    else -> return body
                }
            } catch (_: Exception) { return body }
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            try {
                while (out.size() < 8_000_000) { val n = stream.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            } catch (_: Exception) { }
            return if (out.size() == 0) body else out.toByteArray()
        }
    }

    private fun httpLogs(f: Flow, requests: List<HttpMessages.Message>, replies: List<HttpMessages.Message>): List<NetworkLog> =
        requests.mapIndexed { i, q -> httpLog(f.src, f.dst, q, replies.getOrNull(i), f.timeMs + i, f.dstPort) }

    private fun httpLog(client: String, server: String, q: HttpMessages.Message?, r: HttpMessages.Message?, timeMs: Long, port: Int): NetworkLog {
        val first = q?.first?.split(' ').orEmpty()
        val target = first.getOrElse(1) { "/" }
        val fallbackHost = (if (server.contains(':')) "[$server]" else server) + if (port == 80 || port == 0) "" else ":$port"
        val host = q?.header("Host") ?: fallbackHost
        val url = if (target.startsWith("http://", true)) target else "http://$host" + (if (target.startsWith("/")) target else "/")
        val ctype = r?.header("Content-Type")
        val mime = ctype?.substringBefore(';')?.trim()?.lowercase()?.ifEmpty { null }
        val text = r?.body?.let { bodyText(it, ctype, r.header("Content-Encoding")) }
        return NetworkLog(
            id = UUID.randomUUID().toString(), timestamp = timeMs, method = first.getOrElse(0) { "GET" },
            url = url, requestHeaders = q?.headers.orEmpty(), requestBody = q?.body?.takeIf { it.isNotEmpty() }?.let { bodyText(it, q.header("Content-Type"), null) },
            responseCode = r?.first?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0,
            responseHeaders = r?.headers.orEmpty().let { h -> if (q == null) h + ("X-Note" to "request not in the capture") else h },
            responseBody = text, cookies = r?.cookies.orEmpty(),
            mimeType = mime, isXHR = q?.header("X-Requested-With")?.equals("XMLHttpRequest", true) == true, duration = 0, source = "pcap",
            kind = LogKind.sniff(text) ?: LogKind.classify(url, mime, q?.header("Accept")),
            pageUrl = q?.header("Referer"), responseSize = r?.body?.size?.toLong() ?: -1L
        )
    }

    private fun bodyText(b: ByteArray, contentType: String?, encoding: String?): String? {
        if (b.isEmpty()) return null
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase()
        val media = mime != null && (mime.startsWith("image/") && !mime.contains("svg") || mime.startsWith("video/") || mime.startsWith("audio/") && !mime.contains("mpegurl"))
        val packed = encoding != null && Regex("\\b(br|zstd)\\b", RegexOption.IGNORE_CASE).containsMatchIn(encoding)
        if (packed || media || (0 until minOf(b.size, 1024)).any { b[it].toInt() == 0 }) return "[${mime ?: "binary"} — ${b.size} bytes${if (packed) " ($encoding)" else ""}, body not stored]"
        val charset = contentType?.let { Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        return String(b, com.khalsatorrent.cs3builder.network.DeepCapture.charsetOf(charset, b, mime)).take(LogImporter.MAX_IMPORTED_BODY_CHARS)
    }

    // ---------------------------------------------------------------- container formats

    private class Pkt(val data: ByteArray, val offset: Int, val length: Int, val linkType: Int, val timeMs: Long)

    private fun parseClassic(b: ByteArray): List<Pkt> {
        val magic = be32(b, 0)
        val little = magic == 0xd4c3b2a1.toInt() || magic == 0x4d3cb2a1.toInt()
        val nano = magic == 0xa1b23c4d.toInt() || magic == 0x4d3cb2a1.toInt()
        val linkType = u32(b, 20, little) and 0xffff   // the upper bits hold flags
        val out = ArrayList<Pkt>()
        var o = 24
        while (o + 16 <= b.size) {
            val tsSec = u32(b, o, little).toLong() and 0xffffffffL
            val tsFrac = u32(b, o + 4, little).toLong() and 0xffffffffL
            val inclLen = u32(b, o + 8, little)
            o += 16
            if (inclLen < 0 || o + inclLen > b.size) break
            val ms = tsSec * 1000 + (if (nano) tsFrac / 1_000_000 else tsFrac / 1000)
            out += Pkt(b, o, inclLen, linkType, if (tsSec > 0) ms else System.currentTimeMillis())
            o += inclLen
        }
        return out
    }

    private fun parsePcapng(b: ByteArray): List<Pkt> {
        val out = ArrayList<Pkt>()
        val linkTypes = ArrayList<Int>()      // by interface id, starting over in every section
        val ticks = ArrayList<Double>()       // timestamp units per millisecond, by interface id
        var o = 0
        // Section Header Block declares byte order via the 0x1A2B3C4D magic
        var little = false
        while (o + 12 <= b.size) {
            // The SHB block type (0x0A0D0D0A) is endian-independent; it carries the byte order for
            // every following block, whose type must then be read with that endianness.
            val type = u32(b, o, little)
            if (type == 0x0a0d0d0a) { little = be32(b, o + 8) == 0x4d3c2b1a; linkTypes.clear(); ticks.clear() }
            val total = u32(b, o + 4, little)
            if (total < 12 || o + total > b.size) break
            when (type) {
                0x00000001 -> {  // Interface Description Block
                    linkTypes += u16(b, o + 8, little)
                    ticks += ticksPerMs(b, o + 16, o + total - 4, little)
                }
                0x00000006 -> {  // Enhanced Packet Block
                    val ifaceId = u32(b, o + 8, little)
                    val tsHigh = u32(b, o + 12, little).toLong() and 0xffffffffL
                    val tsLow = u32(b, o + 16, little).toLong() and 0xffffffffL
                    val capLen = u32(b, o + 20, little)
                    val dataOff = o + 28
                    if (capLen in 0..(total - 28) && dataOff + capLen <= b.size) {
                        val ts = (tsHigh shl 32) or tsLow
                        val ms = (ts / (ticks.getOrNull(ifaceId) ?: 1000.0)).toLong()
                        out += Pkt(b, dataOff, capLen, linkTypes.getOrNull(ifaceId) ?: 1, if (ts > 0) ms else System.currentTimeMillis())
                    }
                }
                0x00000003 -> {  // Simple Packet Block
                    val capLen = minOf(u32(b, o + 8, little), total - 16)
                    val dataOff = o + 12
                    if (capLen >= 0 && dataOff + capLen <= b.size)
                        out += Pkt(b, dataOff, capLen, linkTypes.getOrNull(0) ?: 1, System.currentTimeMillis())
                }
            }
            o += total
        }
        return out
    }

    /** The if_tsresol option of an interface: microseconds unless it says otherwise (often nanoseconds). */
    private fun ticksPerMs(b: ByteArray, from: Int, end: Int, little: Boolean): Double {
        var o = from
        while (o + 4 <= end) {
            val code = u16(b, o, little); val len = u16(b, o + 2, little)
            if (code == 0) break
            if (code == 9 && len >= 1 && o + 4 < end) {
                val v = b[o + 4].toInt() and 0xff
                val perSecond = if (v and 0x80 != 0) Math.pow(2.0, (v and 0x7f).toDouble()) else Math.pow(10.0, v.toDouble())
                return perSecond / 1000.0
            }
            o += 4 + ((len + 3) and 3.inv())
        }
        return 1000.0
    }

    // ---------------------------------------------------------------- link + IP

    private class IpInfo(
        val protocol: Int, val src: String, val dst: String,
        val data: ByteArray, val l4Offset: Int, val l4Length: Int
    )

    /** Strips the link-layer header, then parses the IPv4/IPv6 header. */
    private fun parseIp(p: Pkt): IpInfo? {
        val b = p.data; val o = p.offset; val end = minOf(p.offset + p.length, b.size)
        val header = when (p.linkType) {
            1 -> {                                          // Ethernet, possibly with VLAN tags
                var h = 14
                var type = u16(b, o + 12, false)
                while ((type == 0x8100 || type == 0x88a8 || type == 0x9100) && h < 26) { type = u16(b, o + h + 2, false); h += 4 }
                if (type == 0x8864) h += 8                  // PPPoE
                h
            }
            0, 108 -> 4                                     // BSD loopback
            113 -> 16                                       // Linux "any" device
            276 -> 20
            else -> 0                                       // raw IP (12, 14, 101, 228, 229)
        }
        ip(b, o + header, end)?.let { return it }
        return if (header > 0) ip(b, o, end) else null      // mislabelled link type
    }

    private fun ip(b: ByteArray, o: Int, end: Int): IpInfo? {
        if (o >= end) return null
        return when (b[o].toInt() and 0xf0) {
            0x40 -> parseIpv4(b, o, end)
            0x60 -> parseIpv6(b, o, end)
            else -> null
        }
    }

    private fun parseIpv4(b: ByteArray, o: Int, end: Int): IpInfo? {
        if (o + 20 > end) return null
        val ihl = (b[o].toInt() and 0x0f) * 4
        if (ihl < 20) return null
        // The later pieces of a fragmented packet have no TCP/UDP header to read
        if (u16(b, o + 6, false) and 0x1fff != 0) return null
        val total = u16(b, o + 2, false)
        fun addr(i: Int) = (0..3).joinToString(".") { (b[o + i + it].toInt() and 0xff).toString() }
        val stop = if (total >= ihl && o + total <= end) o + total else end
        if (o + ihl > stop) return null
        return IpInfo(b[o + 9].toInt() and 0xff, addr(12), addr(16), b, o + ihl, stop - o - ihl)
    }

    private fun parseIpv6(b: ByteArray, o: Int, end: Int): IpInfo? {
        if (o + 40 > end) return null
        val payLen = u16(b, o + 4, false)
        fun addr(i: Int) = (0..7).joinToString(":") { Integer.toHexString(u16(b, o + i + it * 2, false)) }
        val stop = if (payLen > 0 && o + 40 + payLen <= end) o + 40 + payLen else end
        var next = b[o + 6].toInt() and 0xff
        var l4 = o + 40
        // Extension headers sit between the IPv6 header and TCP/UDP
        while (next in setOf(0, 43, 44, 60) && l4 + 8 <= stop) {
            if (next == 44 && u16(b, l4 + 2, false) and 0xfff8 != 0) return null   // later fragment
            val len = if (next == 44) 8 else ((b[l4 + 1].toInt() and 0xff) + 1) * 8
            next = b[l4].toInt() and 0xff
            l4 += len
        }
        if (l4 > stop) return null
        return IpInfo(next, addr(8), addr(24), b, l4, stop - l4)
    }

    // ---------------------------------------------------------------- app protocols

    /** Extracts the SNI host from a TLS ClientHello record, or null. */
    private fun tlsSni(p: ByteArray): String? {
        try {
            if (p.size < 43) return null
            if (p[0].toInt() != 0x16) return null                 // handshake
            if (p[5].toInt() != 0x01) return null                 // ClientHello
            var o = 43                                            // record(5)+hs(4)+ver(2)+random(32)
            if (o > p.size) return null
            val sidLen = p[o].toInt() and 0xff; o += 1 + sidLen
            if (o + 2 > p.size) return null
            val csLen = u16(p, o, false); o += 2 + csLen
            if (o + 1 > p.size) return null
            val compLen = p[o].toInt() and 0xff; o += 1 + compLen
            if (o + 2 > p.size) return null
            val extTotal = u16(p, o, false); o += 2
            val extEnd = minOf(o + extTotal, p.size)
            while (o + 4 <= extEnd) {
                val type = u16(p, o, false); val len = u16(p, o + 2, false); o += 4
                if (type == 0x0000) {                              // server_name
                    if (o + 5 > p.size) return null
                    val nameLen = u16(p, o + 3, false)
                    val s = o + 5
                    if (s + nameLen <= p.size) return String(p, s, nameLen, Charsets.US_ASCII).takeIf { it.isNotBlank() }
                    return null
                }
                o += len
            }
        } catch (_: Exception) {}
        return null
    }

    private val HTTP_METHODS = listOf("GET ", "POST ", "PUT ", "DELETE ", "HEAD ", "OPTIONS ", "PATCH ")

    private fun httpsLog(sni: String, f: Flow) = NetworkLog(
        id = UUID.randomUUID().toString(), timestamp = f.timeMs, method = "CONNECT",
        url = "https://$sni", requestHeaders = linkedMapOf("Host" to sni, "X-Dest-IP" to "${f.dst}:${f.dstPort}"),
        requestBody = null, responseCode = 0, responseHeaders = emptyMap(),
        responseBody = "[HTTPS connection — encrypted. Open https://$sni in the browser tab to capture the response.]",
        cookies = emptyList(), mimeType = null, isXHR = false, duration = 0, source = "pcap", kind = LogKind.OTHER, pageUrl = null
    )

    private fun dnsLog(host: String, timeMs: Long) = NetworkLog(
        id = UUID.randomUUID().toString(), timestamp = timeMs, method = "DNS",
        url = "dns://$host", requestHeaders = emptyMap(), requestBody = null, responseCode = 0,
        responseHeaders = emptyMap(), responseBody = "[DNS lookup for $host]", cookies = emptyList(),
        mimeType = null, isXHR = false, duration = 0, source = "pcap", kind = LogKind.OTHER, pageUrl = null
    )

    // ---------------------------------------------------------------- byte helpers

    private fun be32(b: ByteArray, o: Int) =
        if (o + 4 > b.size) 0 else ((b[o].toInt() and 0xff) shl 24) or ((b[o+1].toInt() and 0xff) shl 16) or ((b[o+2].toInt() and 0xff) shl 8) or (b[o+3].toInt() and 0xff)

    private fun u32(b: ByteArray, o: Int, little: Boolean): Int {
        if (o + 4 > b.size) return 0
        return if (little) (b[o].toInt() and 0xff) or ((b[o+1].toInt() and 0xff) shl 8) or ((b[o+2].toInt() and 0xff) shl 16) or ((b[o+3].toInt() and 0xff) shl 24)
        else ((b[o].toInt() and 0xff) shl 24) or ((b[o+1].toInt() and 0xff) shl 16) or ((b[o+2].toInt() and 0xff) shl 8) or (b[o+3].toInt() and 0xff)
    }

    /** u16: network byte order unless [little]. */
    private fun u16(b: ByteArray, o: Int, little: Boolean): Int {
        if (o + 2 > b.size) return 0
        return if (little) (b[o].toInt() and 0xff) or ((b[o+1].toInt() and 0xff) shl 8)
        else ((b[o].toInt() and 0xff) shl 8) or (b[o+1].toInt() and 0xff)
    }
}
