package com.khalsatorrent.cs3builder.monitor

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.lifecycle.MutableLiveData
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.LogRepository
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Watches one app's network activity without a certificate and without touching any other app.
 *
 * It is a VPN that only that app is placed in (addAllowedApplication), and the only thing routed
 * into it is DNS. Every other packet of that app still goes straight to the internet, so the app
 * keeps working normally; the service just sees — and answers — each hostname lookup the app makes.
 * The result is the list of servers the app talks to (API, video CDN, ads…), which is what you need
 * to start reverse engineering it. Request bodies stay encrypted (that would need a certificate).
 */
class AppMonitorService : VpnService() {

    data class Host(
        val host: String,
        val kind: HostClassifier.Kind,
        val count: Int,
        val addresses: List<String>,
        val firstSeen: Long,
        val lastSeen: Long
    )

    data class Session(val pkg: String, val label: String, val started: Long)

    @Volatile private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private var pool: ExecutorService? = null
    @Volatile private var running = false
    private var out: FileOutputStream? = null
    private val seen = ConcurrentHashMap<String, Host>()
    private var pkg = ""
    private var label = ""

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                val p = intent.getStringExtra(EXTRA_PKG) ?: return START_NOT_STICKY
                shutdown()
                pkg = p
                label = intent.getStringExtra(EXTRA_LABEL) ?: p
                val ok = try { startTunnel() } catch (t: Throwable) {
                    error.postValue("Could not start the monitor: ${t.message ?: t.javaClass.simpleName}")
                    false
                }
                if (!ok) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(): Boolean {
        val builder = Builder()
            .setSession("Monitoring $label")
            .setMtu(1500)
            .addAddress(TUN_ADDRESS, 32)
            .addDnsServer(TUN_DNS)
            .addRoute(TUN_DNS, 32)
        // Apps that hard-code a public resolver still get answered (and logged)
        PUBLIC_DNS.forEach { builder.addRoute(it, 32) }
        try {
            builder.addAllowedApplication(pkg)
        } catch (e: Exception) {
            error.postValue("Can't monitor $label: ${e.message}")
            return false
        }
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        // Only DNS is routed in, over IPv4. Without this Android would block the app's IPv6
        // connections altogether, and on many mobile networks that is most of its traffic.
        try { builder.allowFamily(OsConstants.AF_INET); builder.allowFamily(OsConstants.AF_INET6) } catch (_: Throwable) { }
        // Non-blocking + poll: a thread stuck in read() keeps the VPN (and its key icon) alive
        // after Stop until the app happens to send one more packet.
        builder.setBlocking(false)

        val fd = try { builder.establish() } catch (e: Exception) {
            error.postValue("Could not start the monitor: ${e.message}"); null
        } ?: return false

        tun = fd
        try {
            out = FileOutputStream(fd.fileDescriptor)
        } catch (t: Throwable) {
            error.postValue("Could not open the monitor: ${t.message ?: t.javaClass.simpleName}")
            try { fd.close() } catch (_: Throwable) { }
            tun = null
            return false
        }
        pool = Executors.newFixedThreadPool(8)
        running = true
        seen.clear()
        val started = Session(pkg, label, System.currentTimeMillis())
        lastSession = started
        session.postValue(started)
        hosts.postValue(emptyList())
        error.postValue(null)
        reader = Thread({ readLoop(fd) }, "cs3-monitor").apply { start() }
        return true
    }

    private fun readLoop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val buf = ByteArray(32767)
        val poll = arrayOf(StructPollfd().apply { this.fd = fd.fileDescriptor; events = OsConstants.POLLIN.toShort() })
        while (running && tun === fd) {
            val ready = try {
                poll[0].revents = 0
                Os.poll(poll, 500)
            } catch (e: ErrnoException) { if (e.errno == OsConstants.EINTR) 0 else -1 } catch (_: Throwable) { -1 }
            if (ready < 0) break
            if (ready == 0) continue
            if (poll[0].revents.toInt() and OsConstants.POLLIN == 0) break // closed
            val n = try { input.read(buf) } catch (e: java.io.IOException) {
                if ((e.cause as? ErrnoException)?.errno == OsConstants.EAGAIN) 0 else -1
            } catch (_: Throwable) { -1 }
            if (n < 0) break
            if (n == 0) continue
            val q = try { DnsPacket.parseIpv4Udp(buf, n) } catch (_: Throwable) { null } ?: continue   // only DNS is routed here; drop the rest
            if (q.dstPort != 53) continue
            try { pool?.execute { try { answer(q) } catch (_: Throwable) { } } } catch (_: Throwable) { }
        }
    }

    private fun answer(q: DnsPacket.Query) {
        val dst = try { InetAddress.getByAddress(q.dstIp).hostAddress } catch (_: Throwable) { null } ?: return
        val upstreams = if (dst == TUN_DNS) systemResolvers() else listOf(try { InetAddress.getByAddress(q.dstIp) } catch (_: Throwable) { return })
        var reply: ByteArray? = null
        for (server in upstreams) {
            reply = try {
                DatagramSocket().use { s ->
                    protect(s)
                    s.soTimeout = 4000
                    s.send(DatagramPacket(q.dns, q.dns.size, server, 53))
                    val rb = ByteArray(4096)
                    val rp = DatagramPacket(rb, rb.size)
                    s.receive(rp)
                    rb.copyOf(rp.length)
                }
            } catch (_: Exception) { null }
            if (reply != null) break
        }
        val payload = reply ?: DnsPacket.servfail(q.dns)
        val packet = DnsPacket.buildIpv4Udp(q.dstIp, q.srcIp, 53, q.srcPort, payload)
        try { synchronized(this) { out?.write(packet) } } catch (_: Exception) { }
        record(q.dns, reply)
    }

    /** The real network's resolvers (our own app is outside the VPN, so this is the underlying network). */
    private fun systemResolvers(): List<InetAddress> {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val found = try { cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty() } catch (_: Exception) { emptyList() }
        return (found + PUBLIC_DNS.take(2).map { InetAddress.getByName(it) }).distinct()
    }

    private fun record(query: ByteArray, reply: ByteArray?) {
        val (name, type) = DnsPacket.question(query) ?: return
        if (name.isBlank() || name.endsWith(".arpa")) return
        val addrs = reply?.let { DnsPacket.answers(it) }.orEmpty()
        val now = System.currentTimeMillis()
        // Lookups are answered on a thread pool: read-modify-write under one lock so counts are
        // not lost and a new host is logged exactly once.
        var isNew = false
        val host = synchronized(seen) {
            val old = seen[name]
            isNew = old == null
            Host(
                host = name,
                kind = old?.kind ?: HostClassifier.classify(name, pkg),
                count = (old?.count ?: 0) + 1,
                addresses = ((old?.addresses ?: emptyList()) + addrs).distinct().take(12),
                firstSeen = old?.firstSeen ?: now,
                lastSeen = now
            ).also { seen[name] = it }
        }
        if (isNew) {
            LogRepository.addLog(
                NetworkLog(
                    id = UUID.randomUUID().toString(), timestamp = now, method = "DNS", url = "dns://$name",
                    requestHeaders = linkedMapOf("App" to label, "Package" to pkg, "Query" to type, "Category" to host.kind.label),
                    requestBody = null, responseCode = 0, responseHeaders = emptyMap(),
                    responseBody = if (addrs.isEmpty()) "(no answer)" else addrs.joinToString("\n"),
                    cookies = emptyList(), mimeType = null, isXHR = false, duration = 0,
                    source = "monitor", kind = LogKind.OTHER, pageUrl = "app://$pkg"
                )
            )
        }
        schedulePublish()
    }

    @Volatile private var publishPending = false
    private fun schedulePublish() {
        if (publishPending) return
        publishPending = true
        main.postDelayed({
            publishPending = false
            hosts.value = seen.values.sortedWith(compareBy<Host> { it.kind.rank }.thenByDescending { it.count })
        }, 300)
    }

    private fun shutdown() {
        running = false
        try { tun?.close() } catch (_: Exception) { }
        tun = null
        out = null
        pool?.shutdownNow()
        pool = null
        reader?.interrupt()
        reader = null
        session.postValue(null)
    }

    override fun onRevoke() { shutdown(); stopSelf() }

    override fun onDestroy() { shutdown(); super.onDestroy() }

    companion object {
        const val ACTION_START = "com.khalsatorrent.cs3builder.monitor.START"
        const val ACTION_STOP = "com.khalsatorrent.cs3builder.monitor.STOP"
        const val EXTRA_PKG = "pkg"
        const val EXTRA_LABEL = "label"

        private const val TUN_ADDRESS = "10.111.222.1"
        private const val TUN_DNS = "10.111.222.2"
        private val PUBLIC_DNS = listOf("8.8.8.8", "1.1.1.1", "8.8.4.4", "1.0.0.1", "9.9.9.9")

        private val main = Handler(Looper.getMainLooper())

        /** The app being monitored, or null. */
        val session = MutableLiveData<Session?>(null)
        /** Hostnames seen this session, most interesting first. */
        val hosts = MutableLiveData<List<Host>>(emptyList())
        val error = MutableLiveData<String?>(null)
        /** The session that ended last; its hosts stay readable until they are dismissed. */
        @Volatile var lastSession: Session? = null
            private set

        fun dismissResults() {
            lastSession = null
            hosts.value = emptyList()
        }

        fun start(context: Context, pkg: String, label: String) {
            try {
                context.startService(
                    Intent(context, AppMonitorService::class.java)
                        .setAction(ACTION_START).putExtra(EXTRA_PKG, pkg).putExtra(EXTRA_LABEL, label)
                )
            } catch (t: Throwable) {
                error.postValue("Could not start the monitor: ${t.message ?: t.javaClass.simpleName}")
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, AppMonitorService::class.java).setAction(ACTION_STOP))
            } catch (_: Throwable) { }
        }
    }
}
