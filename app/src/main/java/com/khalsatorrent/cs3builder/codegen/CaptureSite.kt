package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.utils.Urls

/**
 * Which site a capture is about. The log keeps what was there before (last time's session is even
 * read back in), so it often holds yesterday's site as well, plus the pages of ad pop-ups. The site
 * meant is the one that was really browsed last, and only its own requests should be looked at.
 */
object CaptureSite {

    private class Visit(val site: String) {
        val pages = LinkedHashMap<String, NetworkLog>()
        var last = 0L

        /** Pages worth the name: "/landing?c=1", "/landing?c=2" … is one ad that popped up again and again. */
        val size: Int by lazy { pages.keys.map { it.substringBefore('?').trimEnd('/') }.distinct().size.let { n -> minOf(pages.size, n + 1) } }
    }

    private fun isPage(l: NetworkLog) = l.isMainFrame && (l.kind == LogKind.DOC || l.kind == LogKind.DOM) && l.url.startsWith("http")

    private fun siteOf(url: String) = Urls.registrable(Urls.host(url))

    /** Registrable domain of the site ("example.com"), or null when no page was captured. */
    fun pick(logs: List<NetworkLog>): String? {
        val visits = LinkedHashMap<String, Visit>()
        for (l in logs) {
            if (!isPage(l) || SiteAnalyzer.isNoise(l.url)) continue
            val site = siteOf(l.url).ifEmpty { null } ?: continue
            val v = visits.getOrPut(site) { Visit(site) }
            val page = l.url.substringBefore('#').trimEnd('/')
            if (v.pages.size < 60 && (page !in v.pages || v.pages.getValue(page).responseBody == null)) v.pages[page] = l
            if (l.timestamp > v.last) v.last = l.timestamp
        }
        if (visits.size < 2) return visits.keys.firstOrNull()
        val most = visits.values.maxOf { it.size }
        val real = visits.values.filter { it.size >= 3 || it.size * 2 >= most }
        // "Download Links" pages and pop-ups were opened from the site; they are not a site of their own
        val own = real.filter { v -> real.none { o -> o !== v && o.size >= v.size && openedFrom(v, o) } }.ifEmpty { real }
        return own.maxWithOrNull(compareBy<Visit> { it.last }.thenBy { it.size })?.site
    }

    private fun openedFrom(v: Visit, o: Visit): Boolean {
        val first = v.pages.values.minByOrNull { it.timestamp } ?: return false
        if (first.header("Referer")?.let { siteOf(it) } == o.site) return true
        val host = Urls.host(first.url)
        return o.pages.values.any { it.responseBody?.contains("//$host") == true }
    }

    /**
     * The part of [logs] that belongs to [site]: its pages, what they loaded, and the pages it
     * leads to. Left out are the visits to other sites. Requests that do not say where they came
     * from stay.
     */
    fun only(logs: List<NetworkLog>, site: String): List<NetworkLog> {
        val pages = logs.filter { isPage(it) }
        val others = pages.map { siteOf(it.url) }.filter { it.isNotEmpty() && it != site }.toMutableSet()
        if (others.isEmpty()) return logs
        val own = pages.filter { siteOf(it.url) == site }
        // Pages the site links to (another domain with the files, the new address of a moved site)
        others.removeAll { o ->
            own.any { p -> p.responseBody?.contains("//$o") == true || p.responseBody?.contains(".$o/") == true } ||
                pages.any { siteOf(it.url) == o && it.header("Referer")?.let { r -> siteOf(r) } == site }
        }
        if (others.isEmpty()) return logs
        return logs.filter { l ->
            val from = (if (l.isMainFrame) l.url else l.pageUrl ?: l.header("Referer") ?: l.url).let { siteOf(it) }
            from !in others
        }
    }
}
