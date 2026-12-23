package com.khalsatorrent.cs3builder.utils

import java.net.URI

/** Small URL helpers that must agree everywhere in the app (no Android classes, so testable). */
object Urls {

    /** Second-level names that belong to a country suffix: in "site.co.uk" the site is "site", not "co". */
    private val SECOND_LEVEL = setOf(
        "co", "com", "net", "org", "gov", "edu", "ac", "gob", "nom", "or", "ne", "go", "in", "web", "biz", "info", "me", "my"
    )

    /** Hosts where every customer has their own subdomain, so the last two labels are not one site. */
    private val SHARED_HOSTS = setOf(
        "workers.dev", "pages.dev", "vercel.app", "netlify.app", "github.io", "herokuapp.com", "onrender.com",
        "web.app", "firebaseapp.com", "blogspot.com", "deno.dev", "fly.dev", "surge.sh", "glitch.me", "r2.dev"
    )

    /** "www.site.co.uk" -> "site.co.uk", "api.site.com" -> "site.com", "me.vercel.app" stays whole. */
    fun registrable(host: String): String {
        val h = host.trim().trim('.').lowercase()
        if (h.isEmpty() || h.contains(':') || h.all { it.isDigit() || it == '.' }) return h
        val parts = h.split('.')
        if (parts.size <= 2) return h
        val lastTwo = parts.takeLast(2)
        val three = parts.takeLast(3).joinToString(".")
        if (lastTwo.joinToString(".") in SHARED_HOSTS) return three
        // co.uk, com.br, co.in … a two-letter country with a generic second level in front of it
        if (lastTwo[1].length == 2 && lastTwo[0] in SECOND_LEVEL) return three
        return lastTwo.joinToString(".")
    }

    fun host(url: String): String = try { URI(clean(url)).host?.lowercase().orEmpty() } catch (_: Exception) {
        // URI is strict (it rejects "|", spaces, some IDNs); WebView addresses are not
        url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':').lowercase()
    }

    private fun clean(url: String) = url.substringBefore('#').replace(" ", "%20").replace("|", "%7C")
        .replace("[", "%5B").replace("]", "%5D").replace("{", "%7B").replace("}", "%7D").replace("\"", "%22")

    fun sameSite(a: String, b: String): Boolean {
        val x = registrable(host(a)); val y = registrable(host(b))
        return x.isNotEmpty() && x == y
    }

    /** scheme://host[:port] without a trailing slash; the port is kept because it is part of the site. */
    fun origin(url: String): String {
        val scheme = url.substringBefore("://", "")
        if (scheme.isEmpty()) return ""
        val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        if (authority.isEmpty()) return ""
        val s = scheme.lowercase()
        val a = authority.lowercase()
        return s + "://" + when {
            s == "https" && a.endsWith(":443") -> a.removeSuffix(":443")
            s == "http" && a.endsWith(":80") -> a.removeSuffix(":80")
            else -> a
        }
    }

    /**
     * Turns what was typed in the address bar into something to open: an address is opened,
     * anything else is searched for.
     */
    fun fromTyped(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return ""
        val scheme = Regex("^(https?)://", RegexOption.IGNORE_CASE).find(t)
        if (scheme != null) return scheme.groupValues[1].lowercase() + "://" + t.substring(scheme.value.length).replace(" ", "%20")
        if (t.startsWith("//")) return "https:$t"
        if (t.startsWith("about:", true) || t.startsWith("data:", true) || t.startsWith("view-source:", true)) return t
        val authority = t.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':', "")
        val okPort = !authority.contains(':') || port.toIntOrNull() != null
        val isIp = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)
        val isName = Regex("^[\\p{L}\\p{N}_-]+(\\.[\\p{L}\\p{N}_-]+)*\\.(\\p{L}{2,}|xn--[a-z0-9-]+)$", RegexOption.IGNORE_CASE).matches(host)
        val local = host.equals("localhost", true)
        if (!t.contains(' ') && okPort && (isIp || isName || local)) {
            return (if (isIp || local) "http://" else "https://") + t
        }
        return "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(t, "UTF-8")
    }
}
