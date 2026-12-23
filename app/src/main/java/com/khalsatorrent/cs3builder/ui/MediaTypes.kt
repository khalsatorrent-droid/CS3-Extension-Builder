package com.khalsatorrent.cs3builder.ui

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog

/** Decides what the player can open, and as what (no Android classes, so testable). */
object MediaTypes {

    enum class Source { HLS, DASH, FILE }

    /** Pieces of a stream, subtitles and keys: "media" traffic, but nothing you can press play on. */
    private val PIECES = listOf(".ts", ".m4s", ".aac", ".vtt", ".srt", ".ass", ".key", ".jpg", ".jpeg", ".png", ".webp", ".gif", ".js", ".css", ".html")
    private val FILES = listOf(".mp4", ".mkv", ".webm", ".m4v", ".mov", ".avi", ".flv", ".mp3", ".m4a", ".ogg", ".wav", ".3gp")

    private fun path(url: String) = url.substringBefore('#').substringBefore('?').trimEnd('/').lowercase()

    /** "https://cdn/proxy?url=https://x/master.m3u8" - the real name is sometimes in the query. */
    private fun query(url: String) = url.substringAfter('?', "").lowercase()

    private fun hasExt(text: String, ext: String) = Regex(Regex.escape(ext) + "(?![a-z0-9])").containsMatchIn(text)

    fun isPlayable(log: NetworkLog): Boolean {
        if (!log.url.startsWith("http", true)) return false
        if (log.kind == LogKind.DOM || log.kind == LogKind.SCRIPT || log.kind == LogKind.STYLE) return false
        if (log.kind == LogKind.STREAM) return true
        val p = path(log.url)
        if (PIECES.any { p.endsWith(it) }) return false
        if (log.kind == LogKind.MEDIA) return true
        // Opening a page like /watch/movie.mp4.html is not a video
        return looksPlayable(log.url)
    }

    fun looksPlayable(url: String): Boolean {
        if (!url.startsWith("http", true)) return false
        val p = path(url)
        if (PIECES.any { p.endsWith(it) }) return false
        return (listOf(".m3u8", ".m3u", ".mpd") + FILES).any { p.endsWith(it) } ||
            listOf(".m3u8", ".mpd").any { hasExt(p, it) || hasExt(query(url), it) }
    }

    /**
     * How to open [url]. The file extension wins: ".../hls/movie.mp4" is a plain file even though
     * the folder is called hls.
     */
    fun sourceOf(url: String, kind: String? = null): Source {
        val p = path(url)
        val q = query(url)
        return when {
            p.endsWith(".m3u8") || p.endsWith(".m3u") -> Source.HLS
            p.endsWith(".mpd") -> Source.DASH
            FILES.any { p.endsWith(it) } -> Source.FILE
            hasExt(p, ".m3u8") || hasExt(q, ".m3u8") || p.contains("mpegurl") -> Source.HLS
            hasExt(p, ".mpd") || hasExt(q, ".mpd") -> Source.DASH
            p.contains("/dash/") -> Source.DASH
            p.contains("/hls/") || kind == LogKind.STREAM -> Source.HLS
            else -> Source.FILE
        }
    }

    /** What to try next when the first guess could not be read as that format. */
    fun fallbacks(first: Source): List<Source> = when (first) {
        Source.FILE -> listOf(Source.HLS, Source.DASH)
        Source.HLS -> listOf(Source.FILE, Source.DASH)
        Source.DASH -> listOf(Source.HLS, Source.FILE)
    }
}
