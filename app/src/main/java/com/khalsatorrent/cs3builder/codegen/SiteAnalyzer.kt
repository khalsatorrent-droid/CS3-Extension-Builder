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
    val tmdb: TmdbFlow? = null
)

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
        val logs = allLogs.sortedBy { it.timestamp }.filterNot { isNoise(it.url) }
        val notes = mutableListOf<String>()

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

        val home = sitePages.entries.firstOrNull { (u, _) -> !u.endsWith(POSTED) && !u.contains("?") && pathOf(u).trim('/').isEmpty() }?.value
        val language = (home ?: sitePages.values.firstOrNull())?.let { HtmlAnalyzer.language(it) } ?: "en"

        // ---- cards on every page
        val cardsByPage = sitePages.mapValues { (_, d) -> HtmlAnalyzer.detectCards(d, host) }
        val allCardHrefs = cardsByPage.values.filterNotNull().flatMap { it.hrefs }.map { norm(it) }.toSet()

        // ---- search
        val search = detectSearch(logs, host, sitePages, home?.let { cardsByPage[norm(baseUrl)] })
        if (search == null) notes += "No search was captured — search for a title on the site, then regenerate."

        // ---- listing cards: home first, otherwise the page with the most cards
        val listingCards = home?.let { cardsByPage[norm(baseUrl)] ?: HtmlAnalyzer.detectCards(it, host) }
            ?: cardsByPage.filterKeys { !it.endsWith(POSTED) }.values.filterNotNull().maxByOrNull { it.count }
            ?: search?.cards
        if (listingCards == null && search?.json == null) notes += "Could not find a repeating card layout — generic selectors were used; check toSearchResult()."

        // ---- pagination
        val navLinks = home?.let { HtmlAnalyzer.navSections(it, host) }.orEmpty()
        val pagination = detectPagination(logs, sitePages, host, navLinks.map { it.first })

        // ---- sections for the home page
        val sections = mutableListOf<Pair<String, String>>()
        val listing = cardsByPage[norm(baseUrl)]
        if (listing != null && listing.count >= 4) {
            // The "2" at the bottom of a home page often leads into another list (/latest/2/);
            // that list is then what continues past the first page
            val list = home?.let { pagedList(it, pagination, host) }
            val own = navLinks.firstOrNull { list != null && norm(it.first) == norm(list) }
            sections += if (list == null || norm(list) == norm(baseUrl)) "$baseUrl/" to "Latest" else own ?: (list to "Latest")
        }
        cardsByPage.filterKeys { !it.endsWith(POSTED) }.forEach { (u, c) ->
            val real = realUrl[u] ?: u
            val first = firstPage(real, pagination)
            if (c != null && c.count >= 4 && norm(first) != norm(baseUrl) && !first.contains('?') && search?.sampleUrl?.let { norm(it) } != u &&
                u !in allCardHrefs && !Regex("/(search|find)(/|$)").containsMatchIn(first) && sections.none { norm(it.first) == norm(first) } && sections.size < 5
            ) {
                sections += first to labelFromPath(first)
            }
        }
        navLinks.forEach { (u, t) ->
            val i = sections.indexOfFirst { norm(it.first) == norm(u) }
            // The site's own name for a section beats the one made from its address
            if (i > 0) sections[i] = u to t
            else if (i < 0 && norm(u) != norm(baseUrl) && norm(u) !in allCardHrefs && sections.size < 9) sections += u to t
        }

        // ---- detail page: a captured page that a card linked to
        val detailEntry = sitePages.entries.filter { (u, _) -> u in allCardHrefs }
            .maxByOrNull { (_, d) -> (if (d.selectFirst("h1") != null) 2 else 0) + d.select("iframe").size + (HtmlAnalyzer.detectEpisodes(d, host)?.count ?: 0).coerceAtMost(5) }
            ?: sitePages.entries.firstOrNull { (u, d) ->
                u != norm(baseUrl) && (d.selectFirst("meta[property=og:type][content*=video]") != null || d.selectFirst("meta[property=og:type][content*=movie]") != null)
            }
        val detail = detailEntry?.let { HtmlAnalyzer.detectDetail(it.value, host) }?.let { d ->
            // The servers are often only on the page that plays (an episode or a movie)
            if (d.serverSelector != null) d
            else sitePages.values.firstNotNullOfOrNull { HtmlAnalyzer.detectServers(it) }?.let { (sel, attr) -> d.copy(serverSelector = sel, serverAttr = attr) } ?: d
        }?.let { d ->
            // The analysed page may be a movie, or a series that lists its episodes per season page
            if (d.episodes != null) d
            else sitePages.entries.filter { (u, _) -> u != norm(baseUrl) && !u.contains(POSTED) }.mapNotNull { (_, p) -> HtmlAnalyzer.detectEpisodes(p, host) }.maxByOrNull { it.count }?.let { d.copy(episodes = it) } ?: d
        }?.let { d -> if (d.isDooPlay || sitePages.values.none { it.selectFirst("li.dooplay_player_option, [data-post][data-nume]") != null }) d else d.copy(isDooPlay = true) }
        if (detailEntry == null) notes += "No detail page captured — open a movie/show page from the list, then regenerate."

        // ---- streams, embeds, APIs
        val streams = logs.filter { (it.kind == LogKind.STREAM || it.kind == LogKind.MEDIA) && isPlayable(it.url) }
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
                "\"Capture JavaScript bodies (encrypted APIs)\" in the browser menu, clear site data, reload and capture again — " +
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
        val apiFlow = try { ApiFlowAnalyzer.analyze(logs, host, baseUrl) } catch (_: Throwable) { null }
        val tmdb = try { TmdbAnalyzer.analyze(logs, host) } catch (_: Throwable) { null }
        if (apiFlow != null && tmdb == null) notes += apiFlow.notes
        if (tmdb != null) notes += tmdb.notes
        val (ajax, ajaxMovie) = (if (detail?.isDooPlay == true) null else try { AjaxAnalyzer.analyze(logs, host, sitePages) } catch (_: Throwable) { null }) ?: (null to null)
        for (f in listOfNotNull(ajax, ajaxMovie)) notes += "The player is opened in steps (" + (f.steps.map { it.url } + f.finalUrl).joinToString(" → ") { it.substringAfter("://").substringAfter('/', "").take(60) } + "); the module follows them."

        return SiteAnalysis(
            baseUrl = baseUrl, host = host, providerName = name, language = language, tvTypes = types,
            headers = headers, cookies = cookies, usesCloudflare = cloudflare, search = search,
            listingCards = pickedCards, sections = sections, pagination = pagination,
            detail = pickedDetail, detailUrl = detailEntry?.key, streams = streams, embeds = embeds, apis = apis,
            frameworks = frameworks, pagesAnalyzed = sitePages.size, notes = notes, apiFlow = apiFlow, ajax = ajax, ajaxMovie = ajaxMovie, tmdb = tmdb
        )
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
                obj?.entrySet()?.firstOrNull { (k, v) -> k.lowercase() in SEARCH_PARAMS && v.isJsonPrimitive && v.asJsonPrimitive.isString && v.asString.isNotBlank() }
                    ?.let { (k, v) -> cands += Cand(l, k, v.asString, 6 + (if (onSite) 2 else 0) + (if (hasSearchPath) 3 else 0) + (if (l.responseBody != null) 2 else 0), false) }
            }
            if (l.method == "POST" && !l.requestBody.isNullOrBlank() && l.requestBody.length <= 200_000 && !l.requestBody.trimStart().startsWith("{")) {
                val body = formParams(l.requestBody)
                body.entries.firstOrNull { (k, v) -> k.lowercase() in SEARCH_PARAMS && v.isNotBlank() && v.length < 60 }?.let { (k, v) ->
                    cands += Cand(l, k, v, 5 + (if (onSite) 2 else 0) + (if (hasSearchPath || l.requestBody.contains("search", true)) 2 else 0), false)
                }
            }
        }
        // Prefer requests that came back with a body; the most specific/highest score wins.
        val best = cands.maxWithOrNull(compareBy<Cand> { it.score }.thenBy { minOf(it.log.responseBody?.length ?: 0, 1_500_000) }) ?: return null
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
            jsonBody = if (m != null) {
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
    private fun detectPagination(logs: List<NetworkLog>, pages: Map<String, Document>, host: String, sections: List<String>): String? {
        val votes = HashMap<String, Int>()
        val lists = (pages.keys + sections.map { norm(it) } + pages.keys.map { norm(it.replace(PAGE_PATH, "")) }).toSet()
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
        val main = logs.filter { it.isMainFrame && it.url.startsWith("http") }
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
