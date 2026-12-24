package com.khalsatorrent.cs3builder.network

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog

/**
 * Decides what a capture gives up when it grows too big, for live captures and imports alike.
 *
 * The first pages of a session (home, search, a title) are what the generator needs most, so age
 * alone never decides: noise goes first, then repetitions, and only then the oldest requests.
 * Lists are newest first, like the ones [LogRepository] keeps.
 */
internal object LogLimits {

    private val NOISE = setOf(LogKind.SCRIPT, LogKind.STYLE, LogKind.IMAGE, LogKind.FONT, LogKind.OTHER)
    private val NUMBERS = Regex("\\d+|[0-9a-fA-F-]{16,}")

    /** Makes room when there are more than [max] requests; a few hundred at once, not one per new request. */
    fun capRequests(list: MutableList<NetworkLog>, max: Int) {
        if (list.size <= max) return
        val target = max - max / 20
        val gone = BooleanArray(list.size)
        var left = list.size
        fun drop(pick: (NetworkLog) -> Boolean) {
            for (i in list.indices.reversed()) {
                if (left <= target) return
                if (!gone[i] && pick(list[i])) { gone[i] = true; left-- }
            }
        }
        drop { it.kind in NOISE && it.source != "monitor" }
        if (left > target) {
            // Video pieces and polling: "/seg-1041.ts", "/api/status/1041" - a few of each say it all
            val seen = HashMap<String, Int>()
            fun pattern(l: NetworkLog) = l.method + l.kind + NUMBERS.replace(l.url.substringBefore('?'), "#")
            list.forEachIndexed { i, l -> if (!gone[i]) seen[pattern(l)] = (seen[pattern(l)] ?: 0) + 1 }
            drop { l ->
                val p = pattern(l)
                val n = seen[p] ?: 0
                if (n > 40 && l.kind != LogKind.DOC && l.kind != LogKind.DOM) { seen[p] = n - 1; true } else false
            }
        }
        drop { true }
        val kept = list.filterIndexed { i, _ -> !gone[i] }
        list.clear()
        list.addAll(kept)
    }

    fun chars(l: NetworkLog): Long = (l.requestBody?.length ?: 0).toLong() + (l.responseBody?.length ?: 0)

    /**
     * Drops bodies until they fit in [max] characters: scripts first (a few bundles would push out
     * everything else), then files and leftovers, then all but the newest answers of an address that
     * was asked again and again, and only then the oldest pages and API answers.
     */
    fun capBodies(list: MutableList<NetworkLog>, max: Long) {
        var total = 0L
        for (l in list) total += chars(l)
        if (total <= max) return
        fun drop(pick: (NetworkLog) -> Boolean) {
            for (i in list.indices.reversed()) {
                if (total <= max) return
                val l = list[i]
                if (l.responseBody == null && l.requestBody == null || !pick(l)) continue
                total -= chars(l)
                list[i] = l.copy(requestBody = null, responseBody = null)
            }
        }
        drop { it.kind == LogKind.SCRIPT || it.kind == LogKind.STYLE }
        drop { it.kind != LogKind.DOC && it.kind != LogKind.DOM && it.kind != LogKind.XHR && it.kind != LogKind.STREAM }
        if (total > max) {
            val left = HashMap<String, Int>()
            fun address(l: NetworkLog) = l.method + l.url.substringBefore('?')
            for (l in list) if (l.responseBody != null) left[address(l)] = (left[address(l)] ?: 0) + 1
            drop { l -> val n = left[address(l)] ?: 0; if (l.responseBody != null && n > 2) { left[address(l)] = n - 1; true } else false }
        }
        drop { true }
    }
}
