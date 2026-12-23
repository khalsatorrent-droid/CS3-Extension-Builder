package com.khalsatorrent.cs3builder.updates

/** Version comparison and release-note formatting (no Android classes, so testable). */
object Versions {

    /** Numeric x.y.z comparison; returns false if either version cannot be parsed. */
    fun isNewer(current: String, latest: String): Boolean {
        val a = semver(current) ?: return false
        val b = semver(latest) ?: return false
        for (i in 0..2) {
            if (b[i] != a[i]) return b[i] > a[i]
        }
        return false
    }

    private fun semver(v: String): IntArray? {
        val m = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").find(v) ?: return null
        return intArrayOf(
            m.groupValues[1].toIntOrNull() ?: return null,
            m.groupValues[2].toIntOrNull() ?: return null,
            m.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: return null
        )
    }

    /** Version in the name of a downloaded update ("CS3-Extension-Builder-v2.0.28.apk"). */
    fun ofApk(fileName: String): String? = Regex("v(\\d+\\.\\d+(?:\\.\\d+)?)").find(fileName)?.groupValues?.get(1)

    /** Turns the release body's Markdown into something readable in a plain dialog. */
    fun prettyNotes(raw: String): String {
        val out = StringBuilder()
        var blanks = 0
        for (line in raw.lineSequence()) {
            var l = line.trimEnd()
            if (l.trim().let { it == "---" || it == "***" }) continue
            l = when {
                l.startsWith("### ") -> plain(l.removePrefix("### ")).uppercase()
                l.startsWith("## ") -> plain(l.removePrefix("## "))
                l.startsWith("# ") -> plain(l.removePrefix("# "))
                else -> plain(l.replace(Regex("^(\\s*)[-*+] "), "$1• "))
            }
            if (l.isBlank()) {
                blanks++
                if (blanks > 1) continue
            } else {
                blanks = 0
            }
            out.appendLine(l)
        }
        return out.toString().trim()
    }

    private fun plain(s: String): String = s
        .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
        .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("__(.+?)__"), "$1")
        .replace(Regex("(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])"), "$1")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("<[a-zA-Z/][^>]*>"), "")
}
