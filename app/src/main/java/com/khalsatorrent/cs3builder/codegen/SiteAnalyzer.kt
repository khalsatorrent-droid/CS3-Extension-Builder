package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.LoggingWebViewClient
import com.khalsatorrent.cs3builder.utils.Urls
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder

data class SearchInfo(
    val sampleUrl: String,
    val method: String,
    val query: String,
    /** Kotlin string-literal content (already escaped) with `§{query.enc()}` where the query goes. */
    val urlTemplate: String,
    /** For POST forms: key -> literal value, null = the search query. */
    val formBody: List<Pair<String, String?>>?,
    /** For JSON POST bodies: a Kotlin expression building the body with `query.toJson()` spliced in. */
    val jsonBody: String?,
    val isJson: Boolean,
    val json: JsonShape?,
    val cards: CardSelectors?,
    val extraHeaders: Map<String, String>,
    /** The answer is JSON with the result list as ready-made HTML in this field. */
    val htmlPath: List<String>? = null
)

data class StreamInfo(val url: String, val type: String, val referer: String?, val origin: String?, val host: String)
data class EmbedInfo(val url: String, val host: String, val knownAs: String?)
data class ApiInfo(val method: String, val url: String, val status: Int, val shape: JsonShape?, val requestBody: String?)

data class SiteAnalysis(
    val baseUrl: String,
    val host: String,
    val providerName: String,
    val language: String,
    val tvTypes: List<String>,
    val headers: Map<String, String>,
    val cookies: List<String>,
    val usesCloudflare: Boolean,
    val search: SearchInfo?,
    val listingCards: CardSelectors?,
    val sections: List<Pair<String, String>>,
    val pagination: String?,           // "path:/page/{n}/", "query:<param>" (?page=2) or null
    val detail: DetailSelectors?,
    val detailUrl: String?,
    val streams: List<StreamInfo>,
    val embeds: List<EmbedInfo>,
    val apis: List<ApiInfo>,
    val frameworks: List<String>,
    val pagesAnalyzed: Int,
    val notes: List<String>,
    /** JSON API flow (catalogue -> detail -> stream) reconstructed from the capture, when recognised. */
    val apiFlow: ApiFlow? = null,
    /** Episodes, servers and player address loaded in steps (HTML pieces), when captured. */
    val ajax: AjaxFlow? = null,
    /** The same for titles without an episode list. */
    val ajaxMovie: AjaxFlow? = null,
    /** Site built on themoviedb.org plus embedded players. */
    val tmdb: TmdbFlow? = null,
    /** The data comes as JSON inside the pages; the module has to dig it out ([EmbeddedJson]). */
    val embeddedJson: Boolean = false,
    /** A short-lived key the site hands out first. */
    val auth: AuthFlow? = null,
    /** Hosts of the pages between a title and its files ("Download Links" on another domain). */
    val linkHosts: List<String> = emptyList(),
    /** "Show more" requests that continue a list. */
    val more: List<MoreRequest> = emptyList(),
    /** Player addresses a script puts together from a code in the page. */
    val builtEmbeds: List<BuiltEmbed> = emptyList(),
    /** The "Watch" button of a title page that has no player itself. */
    val watchSelector: String? = null,
    /** Headers whose value stands in the page (a CSRF code). */
    val pageHeaders: List<Pair<String, IdSource>> = emptyList()
)

/** The next part of the list on [page]; [body] and [url] hold `{page}`, which is the page number plus [offset] (or times [step]). */
data class MoreRequest(val page: String, val url: String, val method: String, val body: String?, val htmlPath: List<String>?, val offset: Int, val step: Int)

/** [template] is the player's address with `{id}` where the value of [source] goes. */
data class BuiltEmbed(val template: String, val source: IdSource)

/** Where the value of a header such as `Authorization` came from. */
data class AuthFlow(val header: String, val prefix: String, val url: String, val method: String, val body: String?, val path: List<String>)

/** Finds what was searched for in what came back. */
internal object SearchWords {
    fun mentions(text: String?, query: String): Int {
        text ?: return 0
        val word = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).maxByOrNull { it.length }?.takeIf { it.length > 1 } ?: return 0
        var n = 0
        var at = text.indexOf(word, ignoreCase = true)
        while (at >= 0 && n < 50) { n++; at = text.indexOf(word, at + word.length, ignoreCase = true) }
        return n
    }
}

object SiteAnalyzer {

    private val NOISE_HOSTS = listOf(
        "google-analytics", "googletagmanager", "doubleclick", "googlesyndication", "facebook.", "fbcdn",
        "twitter.", "recaptcha", "gstatic.com", "hotjar", "disqus", "cloudflareinsights", "sentry.io",
        "clarity.ms", "yandex", "histats", "statcounter", "onesignal", "jsdelivr.net", "cdnjs.", "unpkg.com",
        "fonts.googleapis", "googleapis.com/ajax", "jquery.com", "bootstrapcdn", "fontawesome", "amazon-adsystem",
        "duckduckgo.com", "google.com/search", "gravatar", "wp.com", "pinterest", "tiktok", "scorecardresearch",
        "adservice.google", "pagead2.googlesyndication", "adsense", "adclick", "adform", "smartadserver",
        "taboola", "outbrain", "pushwoosh", "pushnami", "pushly", "cookiebot", "cookielaw", "cookieconsent",
        "quantserve", "moatads", "adsrvr.org", "bidswitch", "rubiconproject", "pubmatic", "appnexus",
        "criteo", "popads", "popcash", "juicyads", "exoclick", "trafficstars", "trafficjunky",
        "segment.io", "amplitude.com", "mixpanel", "bugsnag", "newrelic", "datadoghq",
        "turnstile.cloudflare", "hcaptcha", "google.com/recaptcha"
    )

    /** Judged by the host: "https://site/share?to=facebook.com" is still the site. */
    fun isNoise(url: String): Boolean {
        val host = Urls.host(url)
        return NOISE_HOSTS.any { n -> if (n.contains('/')) url.contains(n, true) else if (n == "wp.com") host == n || host.endsWith(".$n") else host.contains(n) }
    }

    val KNOWN_EXTRACTORS = linkedMapOf(
        "streamtape" to "StreamTape", "tape.com" to "StreamTape", "strtape" to "StreamTape", "stape" to "StreamTape",
        "dood" to "DoodStream", "d000d" to "DoodStream", "ds2play" to "DoodStream", "d0000d" to "DoodStream", "do0od" to "DoodStream",
        "filemoon" to "FileMoon", "moonplayer" to "FileMoon",
        "mixdrop" to "MixDrop", "mixdroop" to "MixDrop",
        "voe." to "Voe", "voeun" to "Voe", "voe-network" to "Voe",
        "streamwish" to "StreamWish", "wishembed" to "StreamWish", "swish" to "StreamWish", "strwish" to "StreamWish",
        "cwish" to "StreamWish", "awish" to "StreamWish", "dwish" to "StreamWish", "ewish" to "StreamWish", "swdyu" to "StreamWish",
        "vidhide" to "VidHide", "vid-hide" to "VidHide",
        "filelions" to "FileLions", "filelion" to "FileLions", "alions" to "FileLions",
        "mp4upload" to "Mp4Upload",
        "ok.ru" to "Odnoklassniki",
        "vidmoly" to "Vidmoly",
        "megacloud" to "MegaCloud", "megaf" to "MegaCloud",
        "rabbitstream" to "RabbitStream",
        "dokicloud" to "DokiCloud",
        "gogocdn" to "GogoCDN", "embtaku" to "Gogo", "ajax.gogocdn" to "GogoCDN",
        "streamsb" to "StreamSB", "sbembed" to "StreamSB", "sbplay" to "StreamSB", "sbfull" to "StreamSB", "sblongvu" to "StreamSB",
        "cloudembed" to "StreamSB", "tubesb" to "StreamSB", "embedsb" to "StreamSB", "sbspeed" to "StreamSB",
        "uqload" to "Uqload",
        "upstream" to "UpStream",
        "vidguard" to "VidGuard", "listeamed" to "VidGuard", "vgfplay" to "VidGuard", "v-guard" to "VidGuard",
        "lulustream" to "LuluStream", "lulu" to "LuluStream",
        "abyss" to "Abyss", "abysscdn" to "Abyss",
        "kwik" to "Kwik",
        "vtube" to "Vtube",
        "streamlare" to "Streamlare",
        "fembed" to "Fembed", "fcdn" to "Fembed", "feurl" to "Fembed",
        "vidplay" to "VidPlay", "vidstream" to "VidPlay", "vid2v" to "VidPlay",
        "mcloud" to "MyCloud",
        "chillx" to "Chillx", "boosterx" to "Chillx", "bestx" to "Chillx", "watchx" to "Chillx", "playerx" to "Chillx",
        "plyrx" to "Chillx", "boltx" to "Chillx",
        "rapid-cloud" to "RapidCloud", "rapidcloud" to "RapidCloud",
        "youtube" to "YouTube",
        "dailymotion" to "Dailymotion",
        "vimeo" to "Vimeo",
        "sendvid" to "SendVid",
        "yourupload" to "YourUpload",
        "vidoza" to "Vidoza",
        "hqq" to "Netu", "waaw" to "Netu",
        "supervideo" to "SuperVideo",
        "dropload" to "DropLoad",
        "pixeldrain" to "PixelDrain",
        "gofile" to "GoFile",
        "krakenfiles" to "Krakenfiles",
        "streamhub" to "StreamHub", "shub" to "StreamHub",
        "vixcloud" to "VixCloud",
        "savefiles" to "SaveFiles",
        "drive.google" to "GDrive",
        "closeload" to "Closeload",
        "vidcloud" to "VidCloud", "vid-cloud" to "VidCloud",
        "embedgram" to "Embedgram",
        "dhtpre" to "DhtPre",
        "wishonly" to "StreamWish",
        "hlswish" to "StreamWish",
        "sfastwish" to "StreamWish",
        "eplayment" to "StreamWish",
        "wishfast" to "StreamWish",
        "jodwish" to "StreamWish",
        "flaswish" to "StreamWish",
        "multimovies" to "MultiMovies",
        "hubcloud" to "HubCloud", "hubdrive" to "HubCloud",
        "gdmirrorbot" to "GDMirrorBot",
        "fastdl" to "FastDL",
        "vidsrc" to "VidSrc (needs custom code)", "2embed" to "2Embed (needs custom code)",
        "multiembed" to "MultiEmbed (needs custom code)"
    )

    private val SEARCH_PARAMS = listOf("s", "q", "query", "keyword", "keywords", "search", "term", "k", "key", "searchword", "search_query", "title", "name", "wd", "story", "subject", "find", "text", "words")
    private val STRONG_PARAMS = setOf("s", "q", "query", "keyword", "keywords", "search", "term", "searchword", "search_query", "wd", "story")

    /** Added to the key of pages that answered a POST, so they do not replace the page itself. */
    private const val POSTED = "#posted"

    // Bounds that keep analysis of very large captures safe on a phone.
    private const val MAX_PAGES = 24
    private const val MAX_PAGE_CHARS = 2_000_000
    private const val MAX_API_BODY_CHARS = 1_000_000
    private const val MAX_API_CANDIDATES = 60
    private const val MAX_SEARCH_CANDIDATES = 400
    private const val MAX_SEARCH_BODY_CHARS = 1_500_000

    fun analyze(allLogs: List<NetworkLog>, nameOverride: String? = null): SiteAnalysis {
        // oldest first is easier to reason about
        val everything = allLogs.sortedBy { it.timestamp }.filterNot { isNoise(it.url) }
        val notes = mutableListOf<String>()
        val site = CaptureSite.pick(everything)
        val logs = if (site == null) everything else CaptureSite.only(everything, site)
        if (logs.size < everything.size) notes += "The log also holds other sites. This extension is for $site, which was browsed last; clear the logs before you capture the next site."

        val baseUrl = detectBaseUrl(logs)
        val host = hostOf(baseUrl) ?: "example.com"
        val name = nameOverride?.takeIf { it.isNotBlank() }?.let { KotlinText.typeName(it, "Generated") } ?: providerName(host)

        // ---- HTML pages (prefer rendered DOM; fall back to raw HTML from deep capture)
        // Bounded so a capture full of gigantic pages cannot exhaust memory or freeze the generator.
        val pages = LinkedHashMap<String, Document>()
        // Pages are compared without the trailing slash, but opened exactly as the site writes them:
        // "/genre/action" is a 404 on sites that only know "/genre/action/".
        val realUrl = HashMap<String, String>()
        fun addPage(l: NetworkLog) {
            val body = l.responseBody ?: return
            if (body.length > MAX_PAGE_CHARS || !looksLikeHtml(body)) return
            val parsed = try { HtmlAnalyzer.parse(body, l.url) } catch (_: Throwable) { null } ?: return
            // The answer to a posted search has the address of the page it was posted to
            val key = norm(l.url) + if (l.responseHeaders.containsKey(LoggingWebViewClient.POST_RESULT) || l.method == "POST") POSTED else ""
            pages.remove(key)
            pages[key] = parsed
            realUrl[key] = l.url.substringBefore('#')
            while (pages.size > MAX_PAGES) {
                // Keep the home page pinned; evict the oldest other page.
                val victim = pages.keys.firstOrNull { pathOf(it).trim('/').isNotEmpty() } ?: pages.keys.first()
                pages.remove(victim)
            }
        }
        logs.filter { it.kind == LogKind.DOC && it.responseCode in 200..299 }.forEach { addPage(it) }
        logs.filter { it.kind == LogKind.DOM }.forEach { addPage(it) }
        val sitePages = pages.filterKeys { HtmlAnalyzer.sameSite(it, host) }

        // Old sites keep their front page at /index.php or in a folder
        val homeKey = sitePages.keys.firstOrNull { u -> !u.endsWith(POSTED) && !u.contains("?") && pathOf(u).trim('/').isEmpty() }
            ?: sitePages.keys.firstOrNull { u -> !u.endsWith(POSTED) && !u.contains("?") && HOME_PATH.matches(pathOf(u).trim('/')) }
        val home = homeKey?.let { sitePages[it] }
        val homeUrl = homeKey?.takeIf { pathOf(it).trim('/').isNotEmpty() }?.let { realUrl[it] ?: it } ?: "$baseUrl/"
        val language = (home ?: sitePages.values.firstOrNull())?.let { HtmlAnalyzer.language(it) } ?: "en"

        // ---- cards on every page
        val cardsByPage = sitePages.mapValues { (_, d) -> HtmlAnalyzer.detectCards(d, host) }
        val allCardHrefs = cardsByPage.values.filterNotNull().flatMap { it.hrefs }.map { norm(it) }.toSet()

        // ---- search
        val search = detectSearch(logs, host, sitePages, home?.let { cardsByPage[homeKey] })
        if (search == null) notes += "No search was captured — search for a title on the site, then regenerate."

        // ---- listing cards: home first, otherwise the page with the most cards
        val listingCards = home?.let { cardsByPage[homeKey] ?: HtmlAnalyzer.detectCards(it, host) }
            ?: cardsByPage.filterKeys { !it.endsWith(POSTED) }.values.filterNotNull().maxByOrNull { it.count }
            ?: search?.cards
        if (listingCards == null && search?.json == null) notes += "Could not find a repeating card layout — generic selectors were used; check toSearchResult()."

        // ---- pagination
        val searchPaths = searchPaths(logs, search, host)
        val navLinks = home?.let { HtmlAnalyzer.navSections(it, host) }.orEmpty().ifEmpty { commonLinks(sitePages.filterKeys { !it.endsWith(POSTED) }.values, host) }
            .filter { norm(it.first) != norm(homeUrl) && pathOf(it.first).trim('/') !in searchPaths }
        val listPages = cardsByPage.filterValues { it != null && it.count >= 4 }.keys.filter { it !in allCardHrefs }.toSet()
        val pagination = detectPagination(logs, sitePages, host, navLinks.map { it.first }, listPages)

        // ---- sections for the home page
        val sections = mutableListOf<Pair<String, String>>()
        val listing = cardsByPage[homeKey ?: norm(baseUrl)]
        if (listing != null && listing.count >= 4) {
            // The "2" at the bottom of a home page often leads into another list (/latest/2/);
            // that list is then what continues past the first page
            val list = home?.let { pagedList(it, pagination, host) }
            val own = navLinks.firstOrNull { list != null && norm(it.first) == norm(list) }
            sections += if (list == null || norm(list) == norm(homeUrl)) homeUrl to "Latest" else own ?: (list to "Latest")
        }
        cardsByPage.filterKeys { !it.endsWith(POSTED) }.forEach { (u, c) ->
            val real = realUrl[u] ?: u
            val first = firstPage(real, pagination)
            if (c != null && c.count >= 4 && norm(first) != norm(homeUrl) && plainList(first) && search?.sampleUrl?.let { norm(it) } != u &&
                u !in allCardHrefs && pathOf(first).trim('/') !in searchPaths && !Regex("/(search|find)(/|$)").containsMatchIn(first) && sections.none { norm(it.first) == norm(first) } && sections.size < 5
            ) {
                sections += first to labelFromPath(first)
            }
        }
        navLinks.forEach { (u, t) ->
            val i = sections.indexOfFirst { norm(it.first) == norm(u) }
            // The site's own name for a section beats the one made from its address
            if (i > 0) sections[i] = u to t
            else if (i < 0 && norm(u) != norm(homeUrl) && norm(u) !in allCardHrefs && sections.size < 9) sections += u to t
        }

        // ---- detail page: a captured page that a card linked to
        val detailEntry = sitePages.entries.filter { (u, _) -> u in allCardHrefs }
            .maxByOrNull { (_, d) -> (if (d.selectFirst("h1") != null) 2 else 0) + d.select("iframe").size + (HtmlAnalyzer.detectEpisodes(d, host)?.count ?: 0).coerceAtMost(5) }
            ?: sitePages.entries.firstOrNull { (u, d) ->
                u != norm(homeUrl) && (d.selectFirst("meta[property=og:type][content*=video]") != null || d.selectFirst("meta[property=og:type][content*=movie]") != null)
            }
        val detail = detailEntry?.let { HtmlAnalyzer.detectDetail(it.value, host) }?.let { d ->
            // The servers are often only on the page that plays (an episode or a movie)
            if (d.serverSelector != null) d
            else sitePages.values.firstNotNullOfOrNull { HtmlAnalyzer.detectServers(it) }?.let { (sel, attr) -> d.copy(serverSelector = sel, serverAttr = attr) } ?: d
        }?.let { d ->
            // The analysed page may be a movie, or a series that lists its episodes per season page
            if (d.episodes != null) d
            else sitePages.entries.filter { (u, _) -> u != norm(homeUrl) && !u.contains(POSTED) }.mapNotNull { (_, p) -> HtmlAnalyzer.detectEpisodes(p, host) }.maxByOrNull { it.count }?.let { d.copy(episodes = it) } ?: d
        }?.let { d -> if (d.isDooPlay || sitePages.values.none { it.selectFirst("li.dooplay_player_option, [data-post][data-nume]") != null }) d else d.copy(isDooPlay = true) }
        if (detailEntry == null) notes += "No detail page captured — open a movie/show page from the list, then regenerate."

        // ---- streams, embeds, APIs
        val ads = adVideos(logs)
        val streams = logs.filter { (it.kind == LogKind.STREAM || it.kind == LogKind.MEDIA) && isPlayable(it.url) && it.url.substringBefore('?') !in ads }
            .distinctBy { it.url.substringBefore('?') }
            .map { l ->
                StreamInfo(
                    url = l.url,
                    type = when {
                        l.url.contains(".m3u8", true) || l.mimeType?.contains("mpegurl") == true -> "m3u8"
                        l.url.contains(".mpd", true) -> "dash"
                        else -> "video"
                    },
                    referer = l.header("Referer"),
                    origin = l.header("Origin"),
                    host = l.host
                )
            }
        if (streams.isEmpty()) notes += "No video stream (.m3u8/.mp4) was captured — press play on an episode/movie and let it start, then regenerate."

        // A site that encrypts its own api hides everything - the list, the detail and the stream
        // url - behind a key that lives in its javascript. Saying so here saves a wasted capture:
        // the fix is the scripts toggle, not another press of play.
        val encryptedApi = logs.any { l ->
            val b = l.responseBody?.take(1_000_000) ?: return@any false
            b.contains("\"payload\"") && b.contains("U2FsdGVkX1")
        }
        if (encryptedApi) {
            notes += "This site's API is encrypted (CryptoJS payloads). The key is in its javascript bundle, so turn on " +
                "\"Capture JavaScript files\" in the browser menu, clear site data, reload and capture again — " +
                "without the bundle the api cannot be read."
        }

        val embedUrls = LinkedHashSet<String>()
        logs.filter { it.kind == LogKind.DOC && !it.isMainFrame && it.host.isNotBlank() && !HtmlAnalyzer.sameSite(it.url, host) }
            .forEach { embedUrls += it.url }
        sitePages.values.forEach { d -> d.select("iframe[src], iframe[data-src]").forEach { f ->
            val src = f.absUrl("data-src").ifBlank { f.absUrl("src") }
            if (src.startsWith("http") && !HtmlAnalyzer.sameSite(src, host) && !isNoise(src)) embedUrls += src
        } }
        streams.mapNotNull { it.referer }.filter { it.startsWith("http") && !HtmlAnalyzer.sameSite(it, host) }.forEach { embedUrls += it }
        val embeds = embedUrls.distinctBy { hostOf(it) }.map { u ->
            val h = hostOf(u) ?: ""
            EmbedInfo(u, h, KNOWN_EXTRACTORS.entries.firstOrNull { h.contains(it.key) }?.value)
        }

        val apis = logs.filter { it.kind == LogKind.XHR && it.responseBody != null }
            .distinctBy { it.method + it.url.substringBefore('?') }
            .mapNotNull { l ->
                val body = l.responseBody ?: return@mapNotNull null
                if (body.length > MAX_API_BODY_CHARS) return@mapNotNull null
                val shape = try { JsonShape.analyze(body) } catch (_: Throwable) { null }
                ApiInfo(l.method, l.url, l.responseCode, shape, l.requestBody?.take(20_000))
            }
            .sortedByDescending { (if (HtmlAnalyzer.sameSite(it.url, host)) 2 else 0) + (if (it.shape != null) 1 else 0) }
            .take(MAX_API_CANDIDATES)

        // ---- headers & cookies
        val headers = LinkedHashMap<String, String>()
        headers["Referer"] = "$baseUrl/"
        logs.filter { it.kind == LogKind.XHR }.flatMap { it.requestHeaders.entries }
            .filter { (k, _) ->
                val lk = k.lowercase()
                (lk.startsWith("x-") && lk != "x-requested-with") || lk == "authorization" || lk.contains("token") || lk.contains("api-key") || lk == "apikey"
            }
            .groupBy { it.key.lowercase() }
            .forEach { (_, entries) ->
                val e = entries.groupingBy { it.value }.eachCount().maxByOrNull { it.value } ?: return@forEach
                headers[entries.first().key] = e.key
            }

        val cookieSet = LinkedHashSet<String>()
        logs.filter { HtmlAnalyzer.sameSite(it.url, host) }.forEach { l ->
            l.cookies.forEach { c -> c.substringBefore(';').trim().takeIf { it.contains('=') }?.let { cookieSet += it } }
            l.header("Cookie")?.split(';')?.map { it.trim() }?.filter { it.contains('=') }?.forEach { cookieSet += it }
        }
        val cookies = cookieSet.distinctBy { it.substringBefore('=') }
        val cloudflare = cookies.any { it.startsWith("cf_clearance") } ||
            logs.any { HtmlAnalyzer.sameSite(it.url, host) && it.responseCode in listOf(403, 503) && it.responseHeader("server")?.contains("cloudflare", true) == true }
        if (cloudflare) notes += "Cloudflare protection detected: the bypass is switched on in the extension's settings (gear icon in CloudStream). Turn it off there if the site works without it."

        val siteUrls = logs.filter { HtmlAnalyzer.sameSite(it.url, host) }.map { it.url }

        // ---- frameworks
        val frameworks = mutableListOf<String>()
        if (siteUrls.any { it.contains("/wp-content/") || it.contains("/wp-json/") || it.contains("admin-ajax.php") }) frameworks += "WordPress"
        if (detail?.isDooPlay == true || logs.any { it.requestBody?.contains("doo_player_ajax") == true }) frameworks += "DooPlay"
        if (siteUrls.any { it.contains("/_next/") }) frameworks += "Next.js"
        if (siteUrls.any { it.contains("/_nuxt/") }) frameworks += "Nuxt"

        val types = detectTypes(siteUrls + listOf(host), detail)

        // Selectors the user picked in the browser win over the guesses
        val (pickedCards, pickedDetail) = SelectorHints.apply(host, listingCards, detail)
        if (SelectorHints.get(host).isNotEmpty()) notes += "Using ${SelectorHints.get(host).size} selector(s) you picked in the browser."

        // ---- JSON API flow (catalogue list -> detail/episodes -> stream pipeline)
        var apiFlow = try { ApiFlowAnalyzer.analyze(logs, host, baseUrl) } catch (_: Throwable) { null }
        // Cards that are on the screen but not in the page the server sent were drawn by a script
        val drawn = cardsByPage.entries.mapNotNull { (u, c) ->
            val raw = logs.lastOrNull { it.kind == LogKind.DOC && it.responseCode in 200..299 && norm(it.url) == u }?.responseBody?.takeIf { looksLikeHtml(it) && it.length <= MAX_PAGE_CHARS }
            if (c == null || c.count < 4 || raw == null) null else try { org.jsoup.Jsoup.parse(raw).select(c.container).size < c.count * 0.3 } catch (_: Throwable) { null }
        }
        // A capture from another tool has no drawn pages at all: then nothing but empty pages is the sign
        val onlyEmpty = drawn.isEmpty() && sitePages.isNotEmpty() && cardsByPage.values.all { it == null || it.count < 4 }
        var embeddedJson = false
        if ((onlyEmpty || drawn.count { it } > drawn.size / 2) && (apiFlow == null || !ApiProviderGenerator.canGenerate(apiFlow))) {
            val inside = try { ApiFlowAnalyzer.analyze(logs + EmbeddedJson.asApiAnswers(logs, host), host, baseUrl) } catch (_: Throwable) { null }
            if (inside != null && ApiProviderGenerator.canGenerate(inside)) {
                apiFlow = inside
                embeddedJson = true
                notes += "The pages are drawn in the browser from JSON inside them; the module reads that JSON."
            } else if (inside == null) notes += "The pages are drawn in the browser, so the module may find them empty. Scroll the lists and open a title while capturing to catch the requests behind them."
        }
        val tmdb = try { TmdbAnalyzer.analyze(logs, host) } catch (_: Throwable) { null }
        if (apiFlow != null && tmdb == null) notes += apiFlow.notes
        if (tmdb != null) notes += tmdb.notes
        val (ajax, ajaxMovie) = (if (detail?.isDooPlay == true) null else try { AjaxAnalyzer.analyze(logs, host, sitePages) } catch (_: Throwable) { null }) ?: (null to null)
        for (f in listOfNotNull(ajax, ajaxMovie)) notes += "The player is opened in steps (" + (f.steps.map { it.url } + f.finalUrl).joinToString(" → ") { it.substringAfter("://").substringAfter('/', "").take(60) } + "); the module follows them."

        // ---- a key that came from an earlier answer
        val auth = try { detectAuth(logs) } catch (_: Throwable) { null }
        if (auth != null) notes += "Requests need a key (${auth.header}) that the site hands out at ${auth.url.substringAfter("://").take(80)}; the module asks for a fresh one itself."

        // ---- "Download Links" pages on another domain
        val outgoing = sitePages.values.flatMap { d -> d.select("a[href]").map { norm(it.absUrl("href")) } }.toSet()
        val linkHosts = logs.filter { (it.kind == LogKind.DOC || it.kind == LogKind.DOM) && it.isMainFrame && it.url.startsWith("http") && !HtmlAnalyzer.sameSite(it.url, host) && norm(it.url) in outgoing }
            .mapNotNull { hostOf(it.url) }.distinct().take(5)
        if (linkHosts.isNotEmpty()) notes += "The files are behind pages on ${linkHosts.joinToString()}; the module opens them too."

        val more = if (pagination != null || listingCards == null) emptyList() else try { detectMore(logs, host, listingCards) } catch (_: Throwable) { emptyList() }
        val builtEmbeds = try { detectBuiltEmbeds(logs, host, sitePages) } catch (_: Throwable) { emptyList() }
        val watchSelector = detail?.let { d -> try { detectWatchButton(logs, host, sitePages, allCardHrefs, d) } catch (_: Throwable) { null } }
        val pageHeaders = try { detectPageHeaders(logs, host, sitePages) } catch (_: Throwable) { emptyList() }

        return SiteAnalysis(
            baseUrl = baseUrl, host = host, providerName = name, language = language, tvTypes = types,
            headers = headers, cookies = cookies, usesCloudflare = cloudflare, search = search,
            listingCards = pickedCards, sections = sections, pagination = pagination,
            detail = pickedDetail, detailUrl = detailEntry?.key, streams = streams, embeds = embeds, apis = apis,
            frameworks = frameworks, pagesAnalyzed = sitePages.size, notes = notes, apiFlow = apiFlow, ajax = ajax, ajaxMovie = ajaxMovie, tmdb = tmdb,
            embeddedJson = embeddedJson, auth = auth, linkHosts = linkHosts,
            more = more, builtEmbeds = builtEmbeds, watchSelector = watchSelector, pageHeaders = pageHeaders
        )
    }

    private val HOME_PATH = Regex("(?i)([\\w-]{1,12}/)?((index|home|default|main)(\\.\\w{2,5})?|(?!tv)[a-z]{2}|[a-z]{2}-[a-z]{2})")

    /** A list with a filter in its address ("list.php?cat=movies") is a section too; a search is not. */
    private fun plainList(url: String): Boolean {
        val q = url.substringAfter('?', "")
        return q.isEmpty() || q.length < 80 && q.split('&').none { p -> p.substringBefore('=').lowercase() in STRONG_PARAMS || p.substringAfter('=', "").isEmpty() }
    }

    /** Sites without a proper menu: short text links that are on every captured page. */
    private fun commonLinks(pages: Collection<Document>, host: String): List<Pair<String, String>> {
        if (pages.size < 3) return emptyList()
        val seen = LinkedHashMap<Pair<String, String>, Int>()
        for (d in pages) d.select("a[href]").toList().filter { it.selectFirst("img") == null }.map { it.absUrl("href").substringBefore('#') to it.text().trim() }.distinct()
            .filter { (u, t) -> t.length in 3..24 && t.any { it.isLetter() } && HtmlAnalyzer.sameSite(u, host) && plainList(u) && !Regex("(?i)(home|login|register|sign|account|contact|dmca|privacy|terms|about|faq|request|rss|sitemap)").containsMatchIn(t + u.substringAfterLast('/')) }
            .forEach { seen.merge(it, 1) { a, b -> a + b } }
        return seen.filter { it.value >= pages.size * 0.7 }.keys.take(8).toList()
    }

    /** "/find" of "/find?kw=golden": the menu may link to it, but without words to look for it is empty. */
    private fun searchPaths(logs: List<NetworkLog>, search: SearchInfo?, host: String): Set<String> {
        val words = search?.query?.takeIf { it.isNotBlank() } ?: return emptySet()
        return logs.filter { it.isMainFrame && it.url.contains('?') && HtmlAnalyzer.sameSite(it.url, host) && it.url.substringAfter('?').split('&').any { p -> (try { java.net.URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") } catch (_: Exception) { "" }).equals(words, true) } }
            .map { pathOf(it.url).trim('/') }.filter { it.isNotEmpty() }.toSet()
    }

    /**
     * A header like `Authorization: Bearer x` whose value was part of an earlier answer. The value
     * itself is dead by the time the module runs; the request that gives a new one is not.
     */
    private fun detectAuth(logs: List<NetworkLog>): AuthFlow? {
        val asked = LinkedHashMap<Pair<String, String>, NetworkLog>()
        for (l in logs) for ((k, v) in l.requestHeaders) {
            if (Regex("(?i)^(authorization|.*(token|auth|session|access|api-?key).*)$").matches(k) && v.length >= 12 && !k.equals("Cookie", true)) asked.putIfAbsent(k.lowercase() to v, l)
        }
        for ((key, user) in asked) {
            val value = key.second.substringAfterLast(' ')
            if (value.length < 12) continue
            for (l in logs) {
                if (l === user || l.kind != LogKind.XHR || l.method !in setOf("GET", "POST")) continue
                if (l.requestHeaders.values.any { it.contains(value) }) continue // it already had the key
                val body = l.responseBody?.takeIf { it.length < 300_000 && it.contains(value) } ?: continue
                val path = pathTo(JsonShape.parse(body) ?: continue, value) ?: continue
                val name = user.requestHeaders.keys.first { it.equals(key.first, true) }
                return AuthFlow(name, key.second.removeSuffix(value), l.url, l.method, l.requestBody, path)
            }
        }
        return null
    }

    private fun pathTo(root: com.google.gson.JsonElement, value: String): List<String>? {
        if (root.isJsonPrimitive) return if (root.asString == value) emptyList() else null
        if (root.isJsonObject) for ((k, v) in root.asJsonObject.entrySet()) pathTo(v, value)?.let { return listOf(k) + it }
        if (root.isJsonArray) root.asJsonArray.take(5).forEachIndexed { i, v -> pathTo(v, value)?.let { return listOf(i.toString()) + it } }
        return null
    }

    private val MORE_PAGE = Regex("(?i)^(page|paged|p|pg|page_?no|page_?num|current_?page|next_?page)$")
    private val MORE_OFFSET = Regex("(?i)^(offset|start|skip|from|loaded|count_loaded)$")

    /** Lists that go on with a request of their own, answered with more cards as HTML. */
    private fun detectMore(logs: List<NetworkLog>, host: String, cards: CardSelectors): List<MoreRequest> {
        val out = LinkedHashMap<String, MoreRequest>()
        for (l in logs.sortedBy { it.timestamp }) {
            if (l.kind == LogKind.DOM || l.isMainFrame || l.method !in setOf("GET", "POST") || l.responseCode !in 200..299 || !HtmlAnalyzer.sameSite(l.url, host)) continue
            val body = l.responseBody?.takeIf { it.length < MAX_PAGE_CHARS && !looksLikeHtml(it) } ?: continue
            val packed = htmlInJson(body)
            val html = packed?.second ?: body.takeIf { it.trimStart().startsWith("<") } ?: continue
            if (org.jsoup.Jsoup.parse(html, l.url).select(cards.container).size < 2) continue
            val form = l.requestBody?.takeIf { l.method == "POST" && !it.trimStart().startsWith("{") }
            var offset = 0
            var step = 1
            var found = false
            fun mark(query: String) = query.split('&').joinToString("&") { p ->
                val k = decode(p.substringBefore('='))
                val v = decode(p.substringAfter('=', "")).toIntOrNull()
                when {
                    found || v == null -> p
                    MORE_PAGE.matches(k) && v in 0..3 -> { found = true; offset = v - 2; p.substringBefore('=') + "={page}" }
                    MORE_OFFSET.matches(k) && v in 4..200 -> { found = true; step = v; p.substringBefore('=') + "={page}" }
                    else -> p
                }
            }
            val url = if (l.url.contains('?')) l.url.substringBefore('?') + "?" + mark(l.url.substringAfter('?')) else l.url
            val marked = form?.let { mark(it) }
            val from = l.pageUrl?.substringBefore('#') ?: continue
            if (found && norm(from) !in out) out[norm(from)] = MoreRequest(from, url, l.method, marked, packed?.first, offset, step)
        }
        return out.values.take(12)
    }

    /**
     * Players whose address is nowhere in the page: a script makes "https://host/embed-<code>.html"
     * from the code on a button (or from the page's own address).
     */
    private fun detectBuiltEmbeds(logs: List<NetworkLog>, host: String, pages: Map<String, Document>): List<BuiltEmbed> {
        val out = LinkedHashMap<String, BuiltEmbed>()
        for (l in logs) {
            if (l.kind != LogKind.DOC || l.isMainFrame || HtmlAnalyzer.sameSite(l.url, host) || isNoise(l.url)) continue
            // The referer often names the site only ("strict-origin"), not the page
            val from = listOfNotNull(l.pageUrl, l.header("Referer")).firstOrNull { HtmlAnalyzer.sameSite(it, host) && pages.containsKey(norm(it)) } ?: continue
            val raw = logs.lastOrNull { it.kind == LogKind.DOC && it.isMainFrame && norm(it.url) == norm(from) }?.responseBody ?: continue
            val path = l.url.substringAfter("://")
            val plain = raw.replace("\\/", "/")
            // Written into the page, or handed over by a request: other parts of the module deal with those
            if (plain.contains(path.substringBefore('?'))) continue
            val encoded = java.util.Base64.getEncoder().encodeToString(l.url.toByteArray()).trimEnd('=').dropLast(2)
            if (encoded.length > 8 && raw.contains(encoded)) continue
            if (logs.any { it.kind != LogKind.DOM && it !== l && it.responseBody?.replace("\\/", "/")?.contains(path.substringBefore('?')) == true && it.isXHR }) continue
            val tokens = Regex("[A-Za-z0-9_-]{4,}").findAll(path.substringAfter('/', "")).map { it.value }.flatMap { listOf(it) + it.split('-', '_') }.filter { t -> t.length >= 5 && t.any { it.isDigit() } || t.length >= 8 }.distinct().sortedByDescending { it.length }
            for (t in tokens) {
                val source = AjaxAnalyzer.pageSource(from, t, pages) ?: continue
                val at = l.url.lastIndexOf(t)
                out.getOrPut(l.host) { BuiltEmbed(l.url.replaceRange(at, at + t.length, "{id}"), source) }
                break
            }
        }
        return out.values.take(6)
    }

    /** A link on a title page to the page that plays, when it is not one of the episodes. */
    private fun detectWatchButton(logs: List<NetworkLog>, host: String, pages: Map<String, Document>, cards: Set<String>, d: DetailSelectors): String? {
        val ads = adVideos(logs)
        val playing = logs.filter { it.url.substringBefore('?') !in ads && it.url !in ads }.filter { it.kind == LogKind.STREAM || it.kind == LogKind.MEDIA || it.kind == LogKind.DOC && !it.isMainFrame && !HtmlAnalyzer.sameSite(it.url, host) }
            .flatMap { listOfNotNull(it.pageUrl, it.header("Referer")) }.filter { HtmlAnalyzer.sameSite(it, host) }.map { norm(it) }.toSet()
        for ((u, doc) in pages) {
            if (u !in cards || u in playing) continue
            val episodes = d.episodes?.let { e -> try { doc.select(e.selector).toSet() } catch (_: Exception) { null } }.orEmpty()
            val a = doc.select("a[href]").toList().firstOrNull { it !in episodes && norm(it.absUrl("href")) in playing && norm(it.absUrl("href")) != u && norm(it.absUrl("href")) !in cards } ?: continue
            val shape = Regex("^(?:https?://[^/]+)?(/[\\w-]+/)").find(a.attr("href"))?.groupValues?.get(1)
            return HtmlAnalyzer.signature(a)?.takeIf { sel -> doc.select(sel).size <= 3 } ?: shape?.let { "a[href*=\"$it\"]" }
        }
        return null
    }

    /** Headers such as X-CSRF-TOKEN whose value was written in the page that sent them. */
    private fun detectPageHeaders(logs: List<NetworkLog>, host: String, pages: Map<String, Document>): List<Pair<String, IdSource>> {
        val out = LinkedHashMap<String, Pair<String, IdSource>>()
        for (l in logs) for ((k, v) in l.requestHeaders) {
            if (k.lowercase() in out || v.length < 8 || !k.startsWith("x-", true) && !k.contains("token", true) || k.equals("X-Requested-With", true) || !HtmlAnalyzer.sameSite(l.url, host)) continue
            val doc = pages[norm(l.pageUrl ?: continue)] ?: continue
            val meta = doc.select("meta[content], input[value]").firstOrNull { it.attr("content") == v || it.attr("value") == v }
            val source = if (meta != null) IdSource(null, meta.tagName() + (listOf("name", "property", "id").firstOrNull { meta.hasAttr(it) }?.let { "[$it=\"${meta.attr(it)}\"]" } ?: ""), if (meta.hasAttr("content")) "content" else "value", null)
                else AjaxAnalyzer.pageSource(l.pageUrl, v, pages) ?: continue
            out[k.lowercase()] = k to source
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------------- search

    private fun detectSearch(logs: List<NetworkLog>, host: String, pages: Map<String, Document>, listing: CardSelectors? = null): SearchInfo? {
        data class Cand(val log: NetworkLog, val param: String?, val value: String, val score: Int, val pathStyle: Boolean)
        val cands = mutableListOf<Cand>()
        for (l in logs) {
            if (cands.size >= MAX_SEARCH_CANDIDATES) break
            if (l.kind !in setOf(LogKind.DOC, LogKind.XHR, LogKind.DOM, LogKind.OTHER)) continue
            if (l.method != "GET" && l.method != "POST" && l.method != "DOM") continue
            val onSite = HtmlAnalyzer.sameSite(l.url, host)
            val params = queryParams(l.url)
            val path = pathOf(l.url).lowercase()
            val hasSearchPath = path.contains("search") || path.contains("find") || path.contains("filter")
            params.entries.firstOrNull { (k, v) -> k.lowercase() in SEARCH_PARAMS && v.isNotBlank() && v.length < 60 && !v.matches(Regex("\\d+")) }
                ?.let { (k, v) ->
                    var s = 0
                    if (k.lowercase() in STRONG_PARAMS) s += 3
                    if (hasSearchPath) s += 3
                    if (onSite) s += 2
                    if (l.responseBody != null) s += 2
                    if (l.kind == LogKind.XHR) s += 1
                    // A one-time code in the address stops working after a while
                    if (params.keys.any { it.contains("nonce", true) || it.contains("token", true) }) s -= 4
                    if (s >= 4) cands += Cand(l, k, v, s, false)
                }
            Regex("/search/([^/?#]+)", RegexOption.IGNORE_CASE).find(l.url)?.takeIf { !it.groupValues[1].matches(Regex("(?i)(multi|movie|movies|tv|all|anime|series|results?|index(\\.\\w+)?|page|ajax|suggest.*)")) }?.let { m ->
                val v = decode(m.groupValues[1])
                if (v.isNotBlank() && v.length < 60) cands += Cand(l, null, v, 6 + (if (onSite) 2 else 0) + (if (l.responseBody != null) 2 else 0), true)
            }
            if (l.method == "POST" && !l.requestBody.isNullOrBlank() && l.requestBody.length <= 200_000 && l.requestBody.trimStart().startsWith("{")) {
                val obj = try { com.google.gson.JsonParser.parseString(l.requestBody).asJsonObject } catch (_: Throwable) { null }
                (obj?.let { queryIn(it) })
                    ?.let { (k, v) -> cands += Cand(l, k, v, 6 + (if (onSite) 2 else 0) + (if (hasSearchPath) 3 else 0) + (if (l.responseBody != null) 2 else 0), false) }
            }
            if (l.method == "POST" && !l.requestBody.isNullOrBlank() && l.requestBody.length <= 200_000 && !l.requestBody.trimStart().startsWith("{")) {
                val body = formParams(l.requestBody)
                body.entries.firstOrNull { (k, v) -> k.lowercase() in SEARCH_PARAMS && v.isNotBlank() && v.length < 60 }?.let { (k, v) ->
                    cands += Cand(l, k, v, 5 + (if (onSite) 2 else 0) + (if (hasSearchPath || l.requestBody.contains("search", true)) 2 else 0), false)
                }
            }
        }
        // Prefer requests that came back with a body; the most specific/highest score wins.
        // Advertisers and trackers are told what was searched for as well, but do not answer with it.
        val answers = cands.associateWith { c ->
            val shown = pages[norm(c.log.url) + if (c.log.method == "POST") POSTED else ""]?.text() ?: c.log.responseBody?.take(400_000)
            // Words offered while typing: text without anything to open
            val t = if (c.log.kind == LogKind.XHR) c.log.responseBody?.trimStart().orEmpty() else ""
            if ((t.startsWith("[") || t.startsWith("{")) && t.length < 200_000 && !t.contains("href", true) &&
                try { JsonShape.analyze(t)?.let { it.urlKey == null && it.idKey == null } != false } catch (_: Throwable) { false }) return@associateWith -8
            when { shown.isNullOrEmpty() -> 0; SearchWords.mentions(shown, c.value) > 1 -> 4; SearchWords.mentions(shown, c.value) == 1 -> 1; HtmlAnalyzer.sameSite(c.log.url, host) -> 0; else -> -8 }
        }
        val order = compareBy<Cand> { it.score + (answers[it] ?: 0) }.thenBy { minOf(it.log.responseBody?.length ?: 0, 1_500_000) }
        var best = cands.maxWithOrNull(order) ?: return null
        // A results page that is filled in by a script is empty for the module: take the request behind it
        if (best.log.kind == LogKind.DOC || best.log.kind == LogKind.DOM) {
            val raw = logs.lastOrNull { it.kind == LogKind.DOC && norm(it.url) == norm(best.log.url) }?.responseBody
            val shown = pages[norm(best.log.url)]?.let { HtmlAnalyzer.detectCards(it, host) }?.hrefs.orEmpty()
            // Left too early, the page had not been filled in yet: then it shows no results at all
            val drawn = raw != null && if (shown.isEmpty()) listing == null || try { org.jsoup.Jsoup.parse(raw).select(listing.container).isEmpty() } catch (_: Exception) { false }
                else shown.take(5).none { u -> // links are written in full, from the root or from the folder
                    val path = u.substringAfter("://").substringAfter('/').trimEnd('/')
                    raw.contains(path) || path.substringAfterLast('/').let { it.length > 5 && (raw.contains(it) || raw.contains(it.replace("&", "&amp;"))) }
                }
            if (drawn) cands.filter { it.log.kind == LogKind.XHR && it.log.responseBody != null && it.value.equals(best.value, true) && (answers[it] ?: 0) >= 0 }.maxWithOrNull(order)?.let { best = it }
        }
        val l = best.log
        val resultPage = pages[norm(l.url) + if (l.method == "POST") POSTED else ""]
        val rawBody = l.responseBody ?: resultPage?.outerHtml()
        val body = rawBody?.takeIf { it.length <= MAX_SEARCH_BODY_CHARS }
        val json = try { JsonShape.analyze(body) } catch (_: Throwable) { null }
        // {"html": "<div class=...>"} - the results are HTML packed in JSON
        val packed = if (json == null || json.titleKey == null) htmlInJson(body) else null
        val cards = if (json == null || packed != null) (packed?.second?.let { HtmlAnalyzer.parse(it, l.url) } ?: resultPage ?: body?.takeIf { looksLikeHtml(it) || it.trimStart().startsWith("<") }?.let {
            try { HtmlAnalyzer.parse(it, l.url) } catch (_: Throwable) { null }
        })?.let { d ->
            // Results usually look like the cards of the lists; one lonely result forms no pattern
            HtmlAnalyzer.detectCards(d, host) ?: listing?.takeIf { d.selectFirst(it.container) != null }
        } else null

        val extra = l.requestHeaders.filterKeys { k ->
            val lk = k.lowercase()
            lk == "x-requested-with" && l.requestHeaders[k] == "XMLHttpRequest" || (lk.startsWith("x-") && lk != "x-requested-with") || lk == "authorization"
        }

        val formBody: List<Pair<String, String?>>?
        val template: String
        var jsonBody: String? = null
        if (l.method == "POST" && !l.requestBody.isNullOrBlank() && l.requestBody.trimStart().startsWith("{") && !best.pathStyle) {
            formBody = null
            template = KotlinText.esc(l.url)
            val raw = l.requestBody
            val m = Regex("\"" + Regex.escape(best.param ?: "") + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(raw)
            // Algolia and others: {"params": "query=batman&hitsPerPage=20"}
            val inside = if (m == null) Regex("(?<=[\"&?])" + Regex.escape(best.param ?: "") + "=([^&\"]+)").find(raw) else null
            jsonBody = if (inside != null) {
                val g = inside.groups[1]!!.range
                KotlinText.lit(raw.substring(0, g.first)) + " + query.enc() + " + KotlinText.lit(raw.substring(g.last + 1))
            } else if (m != null) {
                val g = m.groups[1]!!.range
                KotlinText.lit(raw.substring(0, g.first - 1)) + " + query.toJson() + " + KotlinText.lit(raw.substring(g.last + 2))
            } else KotlinText.lit(raw) + " // TODO: put the query into this JSON body"
        } else if (l.method == "POST" && !l.requestBody.isNullOrBlank() && !best.pathStyle) {
            formBody = formParams(l.requestBody).map { (k, v) -> k to (if (k == best.param && v == best.value) null else v) }
            template = KotlinText.esc(l.url)
        } else {
            formBody = null
            template = when {
                best.pathStyle -> {
                    val m = Regex("/search/([^/?#]+)", RegexOption.IGNORE_CASE).find(l.url)!!
                    KotlinText.esc(l.url.substring(0, m.range.first) + "/search/") + "§{query.encPath()}" +
                        KotlinText.esc(l.url.substring(m.range.last + 1))
                }
                else -> {
                    // rebuild "?a=1&s=<query>&b=2" keeping other params as captured
                    val base = l.url.substringBefore('?')
                    val raw = l.url.substringAfter('?', "").substringBefore('#')
                    val parts = raw.split('&').filter { it.isNotEmpty() }.map { p ->
                        val k = p.substringBefore('=')
                        if (decode(k) == best.param) KotlinText.esc("$k=") + "§{query.enc()}" else KotlinText.esc(p)
                    }
                    KotlinText.esc(base) + "?" + parts.joinToString("&")
                }
            }
        }
        return SearchInfo(
            sampleUrl = l.url, method = if (l.method == "DOM") "GET" else l.method, query = best.value, urlTemplate = template, formBody = formBody, jsonBody = jsonBody,
            isJson = json != null && packed == null, json = if (packed == null) json else null, cards = cards, extraHeaders = extra, htmlPath = packed?.first
        )
    }

    /** The searched words in a JSON body, at any depth, also as "params": "query=...". */
    private fun queryIn(o: com.google.gson.JsonObject, depth: Int = 0): Pair<String, String>? {
        for ((k, v) in o.entrySet()) {
            if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                val t = v.asString
                if (k.lowercase() in SEARCH_PARAMS && t.isNotBlank() && t.length < 100 && !t.contains('{')) return k to t
                if (t.contains('=') && t.length < 2000) formParams(t.substringAfter('?')).entries.firstOrNull { (n, x) -> n.lowercase() in STRONG_PARAMS && x.isNotBlank() && x.length < 60 }?.let { return it.key to it.value }
            }
            if (depth < 4 && v.isJsonObject) queryIn(v.asJsonObject, depth + 1)?.let { return it }
            if (depth < 4 && v.isJsonArray) v.asJsonArray.take(5).filter { it.isJsonObject }.firstNotNullOfOrNull { queryIn(it.asJsonObject, depth + 1) }?.let { return it }
        }
        return null
    }

    private fun htmlInJson(body: String?): Pair<List<String>, String>? {
        val root = JsonShape.parse(body)?.takeIf { it.isJsonObject } ?: return null
        var best: Pair<List<String>, String>? = null
        fun visit(o: com.google.gson.JsonObject, path: List<String>) {
            o.entrySet().forEach { (k, v) ->
                if (v.isJsonObject && path.size < 3) visit(v.asJsonObject, path + k)
                else if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                    val t = v.asString
                    if (t.contains("<a ", true) && t.contains("href", true) && t.length > (best?.second?.length ?: 0)) best = path + k to t
                }
            }
        }
        visit(root.asJsonObject, emptyList())
        return best
    }

    // ------------------------------------------------------------------------- pagination

    private val PAGE_QUERY = Regex("[?&](page|paged|p|pg|pageno|page_no|pagina|seite|sayfa)=(\\d{1,4})(?=&|$)", RegexOption.IGNORE_CASE)
    private val PAGE_PATH = Regex("(/page/|/page-|/pagina/|/seite/|/sayfa/|/p/|-page-|/page=|/index-|/)(\\d{1,4})(/|\\.html?)?$", RegexOption.IGNORE_CASE)

    /** How page 2 of a list is addressed, from the page links on the lists and the pages that were opened. */
    private fun detectPagination(logs: List<NetworkLog>, pages: Map<String, Document>, host: String, sections: List<String>, listPages: Set<String>): String? {
        val votes = HashMap<String, Int>()
        val lists = (listPages + sections.map { norm(it) } + listPages.map { norm(it.replace(PAGE_PATH, "")) }).toSet()
        fun vote(url: String, weight: Int, sure: Boolean) {
            if (!HtmlAnalyzer.sameSite(url, host)) return
            PAGE_QUERY.find(url)?.let { m ->
                if ((m.groupValues[2].toIntOrNull() ?: 0) >= 1) votes.merge("query:" + m.groupValues[1], weight) { a, b -> a + b }
                return
            }
            val clean = url.substringBefore('?').substringBefore('#')
            val m = PAGE_PATH.find(clean) ?: return
            // "/movie/12" is a title; "/latest/2" is page 2 only when "/latest" is a list
            val base = norm(clean.substring(0, m.range.first))
            val named = m.groupValues[1] != "/"
            if (!named && (!sure || base !in lists || (m.groupValues[2].toIntOrNull() ?: 0) > 500)) return
            votes.merge("path:" + m.groupValues[1] + "{n}" + m.groupValues[3], weight) { a, b -> a + b }
        }
        for (d in pages.values) for (a in d.select("a[href]")) {
            val t = a.text().trim()
            val number = t.toIntOrNull()
            val label = t.matches(Regex("(?i)(\\d{1,4}|next|older|more|»|›|>|→|next page.*|last)")) || a.attr("rel") == "next" || a.hasClass("next") ||
                a.parents().take(3).any { p -> p.className().contains("pag", true) }
            if (label) vote(a.absUrl("href"), if (number == 2 || number == null) 3 else 1, sure = true)
        }
        logs.filter { it.kind == LogKind.DOC && it.isMainFrame || it.kind == LogKind.DOM && it.isMainFrame }.forEach { vote(it.url, 5, sure = true) }
        return votes.maxByOrNull { it.value }?.key
    }

    /** The list that the page links of [home] belong to; null when there are none. */
    private fun pagedList(home: Document, pagination: String?, host: String): String? {
        if (pagination == null) return null
        for (a in home.select("a[href]")) {
            if (a.text().trim() != "2" && a.attr("rel") != "next" && !a.text().trim().equals("next", true)) continue
            val url = a.absUrl("href").substringBefore('#')
            val first = firstPage(url, pagination)
            if (first != url && HtmlAnalyzer.sameSite(first, host)) return first
        }
        return null
    }

    /** The first page of the list that [url] is a page of. */
    private fun firstPage(url: String, pagination: String?): String {
        if (pagination == null) return url
        if (pagination.startsWith("query:")) {
            val p = pagination.removePrefix("query:")
            val q = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() && !it.substringBefore('=').equals(p, true) }
            return url.substringBefore('?') + if (q.isEmpty()) "" else "?" + q.joinToString("&")
        }
        val tpl = pagination.removePrefix("path:")
        val rx = Regex(Regex.escape(tpl.substringBefore("{n}")) + "\\d{1,4}" + Regex.escape(tpl.substringAfter("{n}")) + "$")
        val m = rx.find(url.substringBefore('?')) ?: return url
        return url.substring(0, m.range.first) + if (tpl.endsWith("/")) "/" else ""
    }

    // ------------------------------------------------------------------------- helpers

    private fun detectBaseUrl(logs: List<NetworkLog>): String {
        val site = CaptureSite.pick(logs)
        val main = logs.filter { it.isMainFrame && it.url.startsWith("http") && (site == null || Urls.registrable(Urls.host(it.url)) == site) }
        val pool = main.ifEmpty { logs.filter { it.kind == LogKind.XHR || it.kind == LogKind.DOC } }.ifEmpty { logs }
        // With the port: "http://192.168.1.5:8096" without it is another site
        val counts = pool.mapNotNull { l -> Urls.origin(l.url).ifEmpty { null } }.groupingBy { it }.eachCount()
        return counts.maxByOrNull { it.value }?.key ?: "https://example.com"
    }

    fun providerName(host: String): String {
        val parts = host.lowercase().split('.').filter { it.isNotEmpty() }
        val label = parts.dropWhile { it in setOf("www", "m", "ww1", "ww2", "ww3", "ww4", "w1", "web", "v2", "new", "api") }
            .firstOrNull() ?: parts.firstOrNull() ?: "Generated"
        val clean = label.replace(Regex("[^a-z0-9]"), " ").split(' ').filter { it.isNotEmpty() }
            .joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }
        return when {
            clean.isEmpty() -> "Generated"
            clean.first().isDigit() -> "Site$clean"
            else -> clean
        }
    }

    private fun detectTypes(urls: List<String>, detail: DetailSelectors?): List<String> {
        val joined = urls.joinToString(" ").lowercase()
        val types = mutableListOf<String>()
        if (Regex("//[^/ ]*(porn|xxx|xnxx|xvideo|hentai|milf|\\bjav|sex|nsfw|fuck|erotic|naked)").containsMatchIn(joined)) return listOf("NSFW")
        if (Regex("anime|donghua|animepahe|gogoanime|aniwatch|zoro").containsMatchIn(joined)) types += "Anime"
        if (Regex("movie|film|cinema").containsMatchIn(joined) || types.isEmpty()) types += "Movie"
        if (Regex("series|/tv|season|episode|drama|show|/ep[-/]").containsMatchIn(joined) || detail?.episodes != null) types += "TvSeries"
        if (Regex("drama|kdrama|korean|asian|cdrama|jdrama|doramas").containsMatchIn(joined)) types += "AsianDrama"
        if (Regex("/live(-?tv)?(/|\\b)|iptv|/channels?/").containsMatchIn(joined)) types += "Live"
        if (Regex("cartoon|toon|nick|disney").containsMatchIn(joined)) types += "Cartoon"
        if (Regex("documentary|docu").containsMatchIn(joined)) types += "Documentary"
        return types.distinct()
    }

    private val AD_VIDEO = Regex("(?i)(/(vast|vpaid|vmap|pre-?roll|mid-?roll|ads?|adverts?|advertising|commercials?)[/._-]|googlevideo\\.com/|[/._-](pre-?roll|vast|teaser|advert)[/._-])")

    /** Videos and frames in front of the film, or beside it: the same one on page after page, or named so. */
    fun adVideos(logs: List<NetworkLog>): Set<String> {
        val pages = HashMap<String, HashSet<String>>()
        val out = HashSet<String>()
        for (l in logs) {
            val frame = l.kind == LogKind.DOC && !l.isMainFrame
            if (l.kind != LogKind.STREAM && l.kind != LogKind.MEDIA && !frame) continue
            // A player tells its films apart by what follows the "?"
            val u = if (frame) l.url else l.url.substringBefore('?')
            if (!frame && AD_VIDEO.containsMatchIn(u) && l.pageUrl?.let { Urls.registrable(Urls.host(it)) } != Urls.registrable(l.host)) out += u
            l.pageUrl?.let { p -> pages.getOrPut(u) { HashSet() } += norm(p) }
        }
        // A film can have a few addresses itself: its title, the player, the second server
        pages.forEach { (u, p) -> if (p.size > 3 || p.size == 3 && p.any { pathOf(it).trim('/').isEmpty() }) out += u }
        return out
    }

    private fun isPlayable(url: String): Boolean {
        val p = url.substringBefore('?').lowercase()
        return listOf(".m3u8", ".mpd", ".mp4", ".mkv", ".webm", ".m4v", ".ts", ".m4s").any { p.endsWith(it) } ||
            p.contains(".m3u8") || p.contains("/hls/") || p.contains("master.m3u") ||
            p.contains("/playlist/") || p.contains("/manifest") || p.contains("/dash/") ||
            p.contains("index.m3u") || p.contains("video.mp4") || p.contains("/stream")
    }

    fun looksLikeHtml(s: String?): Boolean {
        if (s.isNullOrBlank()) return false
        val head = s.take(600).lowercase()
        return head.contains("<html") || head.contains("<!doctype html") || head.contains("<head") || head.contains("<body")
    }

    fun hostOf(url: String): String? = Urls.host(url).ifEmpty { null }

    private fun pathOf(url: String): String = try { URI(url).rawPath ?: "" } catch (_: Exception) { url.substringAfter("://").substringAfter('/', "") }

    /** Normalises a URL for comparison: no fragment, no trailing slash. */
    fun norm(url: String): String = url.substringBefore('#').trimEnd('/')

    private fun labelFromPath(url: String): String {
        val seg = pathOf(url).trim('/').split('/').lastOrNull { it.isNotBlank() && !it.matches(Regex("\\d+")) && it != "page" } ?: "Latest"
        return decode(seg).replace('-', ' ').replace('_', ' ').split(' ').filter { it.isNotEmpty() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }.ifBlank { "Latest" }
    }

    private fun queryParams(url: String): Map<String, String> {
        val q = url.substringAfter('?', "").substringBefore('#')
        if (q.isEmpty()) return emptyMap()
        return formParams(q)
    }

    private fun formParams(body: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        body.split('&').forEach { p ->
            if (p.isEmpty()) return@forEach
            out[decode(p.substringBefore('='))] = decode(p.substringAfter('=', ""))
        }
        return out
    }

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }
}
