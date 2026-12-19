package com.khalsatorrent.cs3builder.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.MutableLiveData
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import java.io.File

/**
 * Single in-memory store of captured traffic (newest first).
 *
 * - Merges duplicate reports of the same request (e.g. the WebView sees the URL, then the JS hook
 *   reports the bodies) into one entry.
 * - Caps the list so long sessions do not run the app out of memory.
 * - Can be paused, and persisted so a session survives the app being killed.
 */
object LogRepository {

    const val MAX_LOGS = 5000
    private const val MERGE_WINDOW_MS = 60_000L
    private const val MERGE_SCAN = 300
    private const val SESSION_FILE = "last_session.json"

    /** No single captured request body may exceed this many chars (keeps a stray huge body from OOMing). */
    private const val MAX_BODY_CHARS = 4_000_000

    /** Rough cap on all request/response body chars held in memory at once. Oldest bodies are dropped first. */
    private const val MAX_TOTAL_BODY_CHARS = 24_000_000L
    private const val MAX_SESSION_FILE_BYTES = 48L * 1024 * 1024

    private val lock = Any()
    private val list = ArrayList<NetworkLog>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var postScheduled = false
    private val saving = java.util.concurrent.atomic.AtomicBoolean(false)

    val logs = MutableLiveData<List<NetworkLog>>(emptyList())
    val paused = MutableLiveData(false)

    val isPaused: Boolean get() = paused.value == true

    fun setPaused(value: Boolean) {
        if (Looper.myLooper() == Looper.getMainLooper()) paused.value = value else paused.postValue(value)
    }

    fun addLog(log: NetworkLog) {
        if (isPaused) return
        val safe = clampBodies(log)
        synchronized(lock) {
            val idx = findMergeTarget(safe)
            if (idx >= 0) {
                list[idx] = merge(list[idx], safe)
            } else {
                list.add(0, safe)
                while (list.size > MAX_LOGS) list.removeAt(list.size - 1)
            }
            trimBodyBudget()
        }
        schedulePost()
    }

    /** Bulk insert used by imports and the script grabber: one UI update and one budget pass. */
    fun addLogs(logs: List<NetworkLog>) {
        if (isPaused || logs.isEmpty()) return
        val safe = logs.map { clampBodies(it) }
        synchronized(lock) {
            // Repository order is newest first; callers pass oldest first.
            list.addAll(0, safe.asReversed())
            while (list.size > MAX_LOGS) list.removeAt(list.size - 1)
            trimBodyBudget()
        }
        schedulePost()
    }

    /** DOM snapshots replace the previous snapshot of the same page instead of piling up. */
    fun upsertDom(log: NetworkLog) {
        if (isPaused) return
        val safe = clampBodies(log)
        synchronized(lock) {
            val idx = list.indexOfFirst { it.kind == LogKind.DOM && it.url == safe.url }
            if (idx >= 0) list.removeAt(idx)
            list.add(0, safe)
            while (list.size > MAX_LOGS) list.removeAt(list.size - 1)
            trimBodyBudget()
        }
        schedulePost()
    }

    private fun clamp(s: String?): String? {
        if (s == null || s.length <= MAX_BODY_CHARS) return s
        return s.substring(0, MAX_BODY_CHARS) + "\n…[truncated ${s.length - MAX_BODY_CHARS} chars]"
    }

    private fun clampBodies(l: NetworkLog): NetworkLog {
        if ((l.requestBody?.length ?: 0) <= MAX_BODY_CHARS && (l.responseBody?.length ?: 0) <= MAX_BODY_CHARS) return l
        return l.copy(requestBody = clamp(l.requestBody), responseBody = clamp(l.responseBody))
    }

    /** Drops bodies from the oldest requests (end of the newest-first list) when the in-memory budget is exceeded. */
    private fun trimBodyBudget() {
        var total = 0L
        for (l in list) total += (l.requestBody?.length ?: 0) + (l.responseBody?.length ?: 0)
        if (total <= MAX_TOTAL_BODY_CHARS) return
        for (i in list.indices.reversed()) {
            if (total <= MAX_TOTAL_BODY_CHARS) break
            val l = list[i]
            val rb = l.responseBody
            if (rb != null) {
                total -= rb.length
                list[i] = l.copy(responseBody = null)
                continue
            }
            val qb = l.requestBody
            if (qb != null) {
                total -= qb.length
                list[i] = l.copy(requestBody = null)
            }
        }
    }

    /** Fills in a status code reported by WebViewClient.onReceivedHttpError. */
    fun updateStatus(url: String, code: Int, headers: Map<String, String>) {
        synchronized(lock) {
            val idx = list.asSequence().take(MERGE_SCAN).indexOfFirst { it.url == url && it.responseCode == 0 }
            if (idx < 0) return
            val old = list[idx]
            list[idx] = old.copy(
                responseCode = code,
                responseHeaders = if (old.responseHeaders.isEmpty()) headers else old.responseHeaders
            )
        }
        schedulePost()
    }

    fun clearLogs() {
        synchronized(lock) { list.clear() }
        schedulePost()
    }

    fun getSnapshot(): List<NetworkLog> = synchronized(lock) { ArrayList(list) }

    fun size(): Int = synchronized(lock) { list.size }

    private fun findMergeTarget(log: NetworkLog): Int {
        if (log.kind == LogKind.DOM) return -1
        val limit = minOf(list.size, MERGE_SCAN)
        for (i in 0 until limit) {
            val o = list[i]
            if (o.url != log.url || !o.method.equals(log.method, true)) continue
            if (o.source == log.source) continue
            if (kotlin.math.abs(log.timestamp - o.timestamp) > MERGE_WINDOW_MS) continue
            // Only merge into an entry that is still missing something the new one has
            val adds = (o.responseCode == 0 && log.responseCode > 0) ||
                (o.responseBody == null && log.responseBody != null) ||
                (o.requestBody == null && log.requestBody != null)
            if (adds || o.source == "webview") return i
        }
        return -1
    }

    private fun merge(old: NetworkLog, new: NetworkLog): NetworkLog {
        val better = if (old.source == "webview") new else old
        return old.copy(
            requestHeaders = old.requestHeaders + new.requestHeaders.filterKeys { k ->
                old.requestHeaders.keys.none { it.equals(k, true) }
            },
            requestBody = old.requestBody ?: new.requestBody,
            responseCode = if (old.responseCode > 0) old.responseCode else new.responseCode,
            responseHeaders = old.responseHeaders.ifEmpty { new.responseHeaders },
            responseBody = old.responseBody ?: new.responseBody,
            cookies = (old.cookies + new.cookies).distinct(),
            mimeType = old.mimeType ?: new.mimeType,
            isXHR = old.isXHR || new.isXHR,
            duration = if (old.duration > 0) old.duration else new.duration,
            source = better.source,
            kind = if (old.kind == LogKind.OTHER) new.kind else old.kind,
            pageUrl = old.pageUrl ?: new.pageUrl,
            responseSize = if (old.responseSize >= 0) old.responseSize else new.responseSize
        )
    }

    private fun schedulePost() {
        if (postScheduled) return
        postScheduled = true
        main.postDelayed({
            postScheduled = false
            logs.value = getSnapshot()
        }, 120)
    }

    // ---- persistence ----

    fun saveSession(context: Context) {
        // Single-flight: onStop can fire repeatedly while a previous save is still writing.
        if (!saving.compareAndSet(false, true)) return
        try {
            val snapshot = getSnapshot()
            val file = File(context.filesDir, SESSION_FILE)
            if (snapshot.isEmpty()) { file.delete(); return }
            val tmp = File(context.filesDir, "$SESSION_FILE.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { Gson().toJson(snapshot, it) }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Throwable) {
        } finally {
            saving.set(false)
        }
    }

    /** Restores the last session if nothing has been captured yet. Returns the number restored. */
    fun restoreSession(context: Context): Int {
        val file = File(context.filesDir, SESSION_FILE)
        if (!file.exists() || size() > 0) return 0
        // A session file this large cannot be parsed into the heap anyway; start fresh instead of crashing.
        if (file.length() > MAX_SESSION_FILE_BYTES) {
            runCatching { file.delete() }
            return 0
        }
        return try {
            val type = object : TypeToken<List<NetworkLog>>() {}.type
            val restored: List<NetworkLog> = file.bufferedReader(Charsets.UTF_8).use { Gson().fromJson(it, type) } ?: return 0
            // Gson bypasses Kotlin defaults for missing fields, so normalise nullable-unsafe ones
            val clean = restored.mapNotNull { l ->
                @Suppress("SENSELESS_COMPARISON")
                if (l.url == null || l.method == null) null else clampBodies(l.copy(
                    requestHeaders = l.requestHeaders ?: emptyMap(),
                    responseHeaders = l.responseHeaders ?: emptyMap(),
                    cookies = l.cookies ?: emptyList(),
                    source = l.source ?: "webview",
                    kind = l.kind ?: LogKind.OTHER,
                    id = l.id ?: java.util.UUID.randomUUID().toString()
                ))
            }
            synchronized(lock) {
                if (list.isNotEmpty()) return 0
                val kept = clean.take(MAX_LOGS)
                list.addAll(kept)
                trimBodyBudget()
                kept.size
            }.also { schedulePost() }
        } catch (_: Throwable) { 0 }
    }
}
