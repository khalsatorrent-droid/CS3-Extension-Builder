package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.codegen.KotlinText.esc
import com.khalsatorrent.cs3builder.codegen.KotlinText.fill
import com.khalsatorrent.cs3builder.codegen.KotlinText.ident
import com.khalsatorrent.cs3builder.codegen.KotlinText.indent
import com.khalsatorrent.cs3builder.codegen.KotlinText.lit
import com.khalsatorrent.cs3builder.model.CS3Template
import com.khalsatorrent.cs3builder.model.GeneratedFile
import com.khalsatorrent.cs3builder.model.NetworkLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns captured traffic into a complete CloudStream 3 plugin module:
 * `<Name>/build.gradle.kts`, `<Name>Provider.kt`, `<Name>Plugin.kt`, models and capture notes.
 *
 * Templates below are raw strings: `§` stands for `$` in the generated code and `{{key}}`
 * placeholders are filled by [KotlinText.fill].
 */
object CS3CodeGenerator {

    private const val GENERIC_CARDS = "article, .item, .movie, .post, .card, .flw-item, .ml-item, .film-poster, .TPostMv, .result-item, .items .item"
    private const val GENERIC_EPISODES = "a[href*=episode], a[href*=/ep-], .episodes a, [class*=episode] a, .eplister a, ul.episodios a"

    fun generate(logs: List<NetworkLog>, nameOverride: String? = null, author: String = ""): CS3Template {
        val a = SiteAnalyzer.analyze(logs, nameOverride)
        val pkg = "com." + a.providerName.lowercase().replace(Regex("[^a-z0-9]"), "")
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        // When a full JSON API flow (list -> detail/episode -> stream) was captured, generate the
        // API-driven provider; otherwise keep the HTML/selector template as the fallback.
        val flow = a.apiFlow?.takeIf { ApiProviderGenerator.canGenerate(it) }
        val apiGen = flow?.let { runCatching { ApiProviderGenerator.generate(a, it, pkg, date) }.getOrNull() }
        val provider = apiGen?.provider ?: buildProvider(a, pkg, date)
        val plugin = buildPlugin(a, pkg)
        val settings = buildSettings(a, pkg)
        val gradleTypes = if (flow != null) ApiProviderGenerator.resolveTypes(a, flow) else a.tvTypes
        val gradle = buildGradle(a, author, gradleTypes)
        val models = if (apiGen != null) null else buildApiModels(a, pkg)
        val summary = buildSummary(logs, a)

        val dir = "src/main/kotlin/" + pkg.replace('.', '/')
        val files = mutableListOf(
            GeneratedFile("${a.providerName}Provider.kt", "$dir/${a.providerName}Provider.kt", provider),
            GeneratedFile("${a.providerName}Plugin.kt", "$dir/${a.providerName}Plugin.kt", plugin),
            GeneratedFile("${a.providerName}Settings.kt", "$dir/${a.providerName}Settings.kt", settings),
            GeneratedFile("build.gradle.kts", "build.gradle.kts", gradle),
            GeneratedFile("AndroidManifest.xml", "src/main/AndroidManifest.xml",
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<manifest package=\"$pkg\" />\n")
        )
        if (models != null) files += GeneratedFile("${a.providerName}Models.kt", "$dir/${a.providerName}Models.kt", models)
        if (apiGen?.proxy != null && apiGen.proxyFileName != null) {
            files += GeneratedFile(apiGen.proxyFileName, "$dir/${apiGen.proxyFileName}", apiGen.proxy)
        }
        files += GeneratedFile("CAPTURE_NOTES.md", "CAPTURE_NOTES.md", summary)

        return CS3Template(
            baseUrl = a.baseUrl,
            providerName = a.providerName,
            detectedHeaders = a.headers,
            detectedCookies = a.cookies,
            searchEndpoint = a.search?.sampleUrl,
            searchQueryParam = a.search?.query,
            mediaUrls = a.streams.map { it.url },
            apiEndpoints = a.apis.map { it.url },
            generatedCode = provider,
            logSummary = summary,
            files = files
        )
    }

    // =========================================================================== provider

    private fun buildProvider(a: SiteAnalysis, pkg: String, date: String): String {
        val cardSel = a.listingCards?.container ?: GENERIC_CARDS
        val searchCardSel = a.search?.cards?.container ?: cardSel

        val capturedHeaders = ArrayList<Pair<String, String>>()
        val headers = a.headers.entries.mapNotNull { (k, v) ->
            if (k.equals("Referer", true)) return@mapNotNull "\"Referer\" to \"§mainUrl/\""
            if (ApiProviderGenerator.looksEphemeralHeader(k, v)) {
                capturedHeaders += k to v
                return@mapNotNull null
            }
            "${lit(k)} to ${lit(v)}"
        }.joinToString(",\n") +
            capturedHeaders.joinToString("") { (k, v) ->
                "\n        // captured once, may expire: ${lit(k)} = ${lit(v.take(120))}"
            }
        val cookieComment = if (a.cookies.isEmpty()) "" else
            "\n    // Cookie names seen while capturing (values are intentionally not embedded):\n" +
                a.cookies.take(10).distinctBy { it.substringBefore('=') }.joinToString("\n") { "    //   ${it.substringBefore('=').take(48)}" } + "\n"

        val sections = (a.sections.ifEmpty { listOf(a.baseUrl + "/" to "Latest") })
            .joinToString(",\n") { (u, t) ->
                val path = if (u.startsWith(a.baseUrl)) "§mainUrl" + esc(u.removePrefix(a.baseUrl)) else esc(u)
                "\"$path\" to ${lit(t)}"
            }

        val types = a.tvTypes.joinToString(", ") { "TvType.$it" }

        val template = """
// Generated by CS3 Extension Builder on {{date}}
// Site: {{baseUrl}}
// Selectors and endpoints were inferred from captured traffic — search for TODO and verify.
package {{pkg}}

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.nodes.Element
import java.net.URLEncoder

class {{name}}Provider : MainAPI() {
    override var mainUrl = {{baseUrlLit}}
    override var name = {{displayName}}
    override var lang = {{lang}}
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf({{types}})

    private val defaultHeaders = mapOf(
{{headers}}
    )
{{cookies}}
    private val cf by lazy { CloudflareKiller() }
    private fun log(message: String) = {{name}}Settings.log(message)
    private val httpInterceptor = okhttp3.Interceptor { chain ->
        log(chain.request().method + " " + chain.request().url)
        val res = if ({{name}}Settings.useCloudflare) cf.intercept(chain) else chain.proceed(chain.request())
        log("  -> " + res.code)
        res
    }
    override val mainPage = mainPageOf(
{{sections}}
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
{{mainPage}}
    }

    override suspend fun search(query: String): List<SearchResponse> {
{{search}}
    }

    override suspend fun load(url: String): LoadResponse? {
{{load}}
    }

{{streamComment}}
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
{{loadLinks}}
    }

{{toSearchResult}}

    /** Finds .m3u8 / .mp4 URLs in a page (or the given HTML) and reports them as links. */
    private suspend fun extractDirect(
        pageUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        preloaded: String? = null
    ): Boolean {
        val html = preloaded
            ?: runCatching { app.get(pageUrl, referer = referer, headers = defaultHeaders, interceptor = httpInterceptor).text }.getOrNull()
            ?: return false
        val links = (
            STREAM_REGEX.findAll(html).map { it.groupValues[1] } +
            STREAM_REGEX_ESCAPED.findAll(html).map { it.groupValues[1] } +
            SOURCE_TAG_REGEX.findAll(html).map { it.groupValues[1] } +
            FILE_URL_REGEX.findAll(html).map { it.groupValues[1] }
                .filter { it.contains(Regex("\\.(m3u8|mp4|mkv|mpd|webm)")) }
        ).map { it.replace("\\/", "/").replace("\\\\", "") }
            .filter { it.startsWith("http") }
            .distinct()
            .toList()
        links.forEach { link ->
            val isM3u8 = link.contains(".m3u8")
            val isDash = !isM3u8 && link.contains(".mpd")
            callback(
                newExtractorLink(
                    source = name,
                    name = if (isM3u8) "§name HLS" else if (isDash) "§name DASH" else "§name Video",
                    url = link,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else if (isDash) ExtractorLinkType.DASH else ExtractorLinkType.VIDEO
                ) {
                    this.referer = {{streamReferer}}
                    this.quality = getQualityFromName(link)
{{streamHeaders}}
                }
            )
        }
        return links.isNotEmpty()
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotBlank() }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

    private fun originOf(url: String): String = Regex("^(https?://[^/]+)").find(url)?.value ?: url
{{models}}
    companion object {
        private val STREAM_REGEX =
            Regex("[\"'](https?:\\\\?/\\\\?/[^\"'\\s]+?\\.(?:m3u8|mp4|mkv|mpd|webm)[^\"'\\s]*)[\"']")
        private val STREAM_REGEX_ESCAPED =
            Regex("(https?:\\\\{0,2}/\\\\{0,2}/[^\\s\"'\\\\]+?\\.(?:m3u8|mp4|mkv|mpd|webm)[^\\s\"'\\\\]*)")
        private val SOURCE_TAG_REGEX =
            Regex("<(?:source|video)[^>]+src\\s*=\\s*[\"']([^\"']+\\.(?:m3u8|mp4|mkv|mpd|webm)[^\"']*)[\"']", RegexOption.IGNORE_CASE)
        private val FILE_URL_REGEX =
            Regex("(?:file|source|src|url|video_?url|stream_?url|hls_?url|dash_?url|play_?url|mp4_?url)\\s*[:=]\\s*[\"'](https?://[^\"'\\s]+)[\"']", RegexOption.IGNORE_CASE)
    }
}
""".trimStart()

        return fill(
            template,
            "date" to date,
            "baseUrl" to a.baseUrl,
            "pkg" to pkg,
            "name" to a.providerName,
            "baseUrlLit" to lit(a.baseUrl),
            "displayName" to lit(a.providerName),
            "lang" to lit(a.language),
            "types" to types,
            "headers" to indent(headers, 8),
            "cookies" to cookieComment,
            "sections" to indent(sections, 8),
            "mainPage" to indent(mainPageBody(a, cardSel), 8),
            "search" to indent(searchBody(a, searchCardSel), 8),
            "load" to indent(loadBody(a, cardSel), 8),
            "streamComment" to streamComment(a),
            "loadLinks" to indent(loadLinksBody(a), 8),
            "toSearchResult" to indent(toSearchResult(a), 4),
            "streamReferer" to streamReferer(a),
            "streamHeaders" to streamHeaders(a),
            "models" to searchModels(a)
        )
    }

    private fun mainPageBody(a: SiteAnalysis, cardSel: String): String {
        val urlExpr = when {
            a.pagination == "path" -> "val url = if (page <= 1) request.data else \"§{request.data.trimEnd('/')}/page/§page/\""
            a.pagination?.startsWith("query:") == true -> {
                val p = a.pagination.removePrefix("query:")
                "val url = if (page <= 1) request.data\n    else request.data + (if (request.data.contains(\"?\")) \"&\" else \"?\") + \"${esc(p)}=§page\""
            }
            else -> "// TODO: no pagination was captured; only the first page is loaded\n" +
                "if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)\n" +
                "val url = request.data"
        }
        val hasNext = if (a.pagination == null) "false" else "items.isNotEmpty()"
        return """
$urlExpr
val doc = app.get(url, headers = defaultHeaders, interceptor = httpInterceptor).document
val items = doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() }
return newHomePageResponse(request.name, items, hasNext = $hasNext)
""".trim()
    }

    private fun searchBody(a: SiteAnalysis, cardSel: String): String {
        val s = a.search ?: return """
// No search was captured — trying multiple common patterns
val results = mutableListOf<SearchResponse>()
// WordPress-style: ?s=query
var doc = runCatching { app.get("§mainUrl/?s=§{query.enc()}", headers = defaultHeaders, interceptor = httpInterceptor).document }.getOrNull()
if (doc != null) results.addAll(doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() })
if (results.isEmpty()) {
    // Path-style: /search/query
    doc = runCatching { app.get("§mainUrl/search/§{query.enc()}", headers = defaultHeaders, interceptor = httpInterceptor).document }.getOrNull()
    if (doc != null) results.addAll(doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() })
}
if (results.isEmpty()) {
    // admin-ajax (WordPress/DooPlay): action=ajaxsearchlite_search or similar
    doc = runCatching { app.get("§mainUrl/?s=§{query.enc()}&post_type=post", headers = defaultHeaders, interceptor = httpInterceptor).document }.getOrNull()
    if (doc != null) results.addAll(doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() })
}
return results.distinctBy { it.url }
""".trim()

        val extra = s.extraHeaders.filter { (k, v) -> a.headers.entries.none { it.key.equals(k, true) && it.value == v } }
        val headerExpr = if (extra.isEmpty()) "defaultHeaders" else
            "defaultHeaders + mapOf(" + extra.entries.joinToString(", ") { (k, v) -> "${lit(k)} to ${lit(v)}" } + ")"
        val baseEsc = esc(a.baseUrl)
        val tpl = if (s.urlTemplate.startsWith("$baseEsc/") || s.urlTemplate == baseEsc) "§mainUrl" + s.urlTemplate.removePrefix(baseEsc) else s.urlTemplate
        val request = if (s.jsonBody != null) {
            "app.post(\"$tpl\", headers = $headerExpr, requestBody = (${s.jsonBody.substringBefore(" // TODO")}).toRequestBody(\"application/json\".toMediaType()))" +
                (if (s.jsonBody.contains("// TODO")) " // TODO: put the query into this JSON body" else "")
        } else if (s.formBody != null) {
            val form = s.formBody.joinToString(", ") { (k, v) -> "${lit(k)} to " + (v?.let { lit(it) } ?: "query") }
            "app.post(\"$tpl\", headers = $headerExpr, data = mapOf($form))"
        } else {
            "app.get(\"$tpl\", headers = $headerExpr, interceptor = httpInterceptor)"
        }
        val captured = "// Captured: ${s.method} ${s.sampleUrl.take(150)}  (query was \"${s.query.take(40)}\")"

        val json = s.json
        if (json != null) {
            val access = if (json.path.isEmpty()) "" else json.path.joinToString("") { "?.${ident(it)}" }
            return if (json.path.isEmpty()) """
$captured
val items = tryParseJson<List<SearchItem>>($request.text) ?: return emptyList()
return items.mapNotNull { it.toSearchResponse() }
""".trim() else """
$captured
val res = $request.parsedSafe<SearchRoot>()
return res$access?.mapNotNull { it.toSearchResponse() } ?: emptyList()
""".trim()
        }
        return """
$captured
val doc = $request.document
return doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() }
""".trim()
    }

    private fun loadBody(a: SiteAnalysis, cardSel: String): String {
        val d = a.detail
        val title = buildList {
            d?.title?.let { add("doc.selectFirst(${lit(it)})?.text().clean()") }
            add("doc.selectFirst(\"meta[property=og:title]\")?.attr(\"content\").clean()")
            if (d?.title == null) add("doc.selectFirst(\"h1, .entry-title, [itemprop=name]\")?.text().clean()")
        }.joinToString("\n    ?: ") + "\n    ?: return null"
        val poster = buildList {
            add("doc.selectFirst(\"meta[property=og:image]\")?.attr(\"content\").clean()")
            add("doc.selectFirst(${lit(d?.posterSelector ?: ".poster img, [class*=poster] img, .thumb img")})?.let { it.attr(\"data-src\").ifBlank { it.attr(\"src\") } }.clean()")
        }.joinToString("\n    ?: ")
        val plot = buildList {
            d?.plotSelector?.let { add("doc.selectFirst(${lit(it)})?.text().clean()") }
            add("doc.selectFirst(\"meta[property=og:description], meta[name=description]\")?.attr(\"content\").clean()")
        }.joinToString("\n    ?: ")
        val tagsSel = d?.tagsSelector ?: "a[rel=tag], [class*=genre] a"
        val episodeSel = d?.episodes?.selector ?: GENERIC_EPISODES
        val epNote = d?.episodes?.let { "// Episodes detected with \"${it.selector}\" (${it.count} links, e.g. ${it.sample.joinToString(" | ")})" }
            ?: "// TODO: no episode list was captured — verify this selector on a series page"
        val urlNote = a.detailUrl?.let { "// Detail page analysed: ${it.take(140)}" } ?: "// TODO: no detail page was captured; selectors are generic"

        return """
$urlNote
val doc = app.get(url, headers = defaultHeaders, interceptor = httpInterceptor).document
val title = $title
val poster = fixUrlNull(
    $poster
)
val plot = $plot
val tags = doc.select(${lit(tagsSel)}).map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
val year = Regex("\\b(19|20)\\d{2}\\b")
    .find(doc.select("[class*=year], [class*=date], [class*=meta], [class*=info]").text())
    ?.value?.toIntOrNull()
val recommendations = doc.select(${lit(cardSel)}).mapNotNull { it.toSearchResult() }.filter { it.url != url }

$epNote
val episodes = doc.select(${lit(episodeSel)}).mapIndexedNotNull { index, el ->
    val href = fixUrlNull(el.attr("href")) ?: return@mapIndexedNotNull null
    val label = el.text().trim()
    newEpisode(href).apply {
        this.name = label.takeIf { it.isNotBlank() }
        this.episode = Regex("(?i)(?:ep(?:isode)?\\.?\\s*)?(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: (index + 1)
    }
}.distinctBy { it.data }

return if (episodes.isNotEmpty()) {
    newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
        this.posterUrl = poster
        this.plot = plot
        this.tags = tags
        this.year = year
        this.recommendations = recommendations
    }
} else {
    newMovieLoadResponse(title, url, TvType.Movie, url) {
        this.posterUrl = poster
        this.plot = plot
        this.tags = tags
        this.year = year
        this.recommendations = recommendations
    }
}
""".trim()
    }

    private fun streamComment(a: SiteAnalysis): String {
        val lines = mutableListOf<String>()
        if (a.streams.isNotEmpty()) {
            lines += "Streams captured:"
            a.streams.take(5).forEach { s ->
                lines += "  [${s.type}] ${s.url.take(120)}"
                if (s.referer != null) lines += "      Referer: ${s.referer.take(100)}"
                if (s.origin != null) lines += "      Origin: ${s.origin}"
            }
        }
        if (a.embeds.isNotEmpty()) {
            lines += "Embedded players seen:"
            a.embeds.take(8).forEach { e -> lines += "  ${e.host}" + (e.knownAs?.let { " → CloudStream extractor: $it" } ?: " → no built-in extractor known (may need custom code)") }
        }
        if (lines.isEmpty()) return "    // TODO: no streams were captured — play a video while capturing, then regenerate."
        return lines.joinToString("\n") { "    // $it" }
    }

    private fun loadLinksBody(a: SiteAnalysis): String {
        val d = a.detail
        val dooplay = if (d?.isDooPlay == true || a.frameworks.contains("DooPlay")) """
// DooPlay (WordPress) player options -> admin-ajax -> embed URL
doc.select("li.dooplay_player_option, [data-post][data-nume]").forEach { opt ->
    val post = opt.attr("data-post")
    val nume = opt.attr("data-nume")
    if (post.isBlank() || nume == "trailer") return@forEach
    val res = app.post(
        "§mainUrl/wp-admin/admin-ajax.php",
        headers = defaultHeaders + mapOf("X-Requested-With" to "XMLHttpRequest"),
        interceptor = httpInterceptor,
        data = mapOf("action" to "doo_player_ajax", "post" to post, "nume" to nume, "type" to opt.attr("data-type"))
    ).parsedSafe<DooPlayResponse>()
    val embed = res?.embedUrl?.let { e ->
        if (e.contains("<iframe")) Regex("src=[\"']([^\"']+)").find(e)?.groupValues?.get(1) else e
    }
    if (embed != null) {
        val link = fixUrl(embed)
        if (loadExtractor(link, data, subtitleCallback, callback) || extractDirect(link, data, callback)) found = true
    }
}

""".trimStart() else ""

        val serverSel = d?.serverSelector
        val serverPart = if (serverSel != null && d.serverAttr != null) """
// Server buttons carrying the embed URL in "${d.serverAttr}"
doc.select(${lit(serverSel)}).forEach { el ->
    val raw = el.attr(${lit(d.serverAttr)}).trim()
    val link = when {
        raw.startsWith("http") || raw.startsWith("//") -> fixUrl(raw)
        raw.matches(Regex("[A-Za-z0-9+/=]{16,}")) -> runCatching { base64Decode(raw) }.getOrNull()?.takeIf { it.startsWith("http") }
        else -> null
    } ?: return@forEach
    if (loadExtractor(link, data, subtitleCallback, callback) || extractDirect(link, data, callback)) found = true
}

""".trimStart() else ""

        return """
val doc = app.get(data, headers = defaultHeaders, interceptor = httpInterceptor).document
var found = false

$dooplay${serverPart}// Embedded players: CloudStream's built-in extractors handle the known hosts
doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src]").forEach { frame ->
    val link = fixUrlNull(frame.attr("data-lazy-src").ifBlank { frame.attr("data-src").ifBlank { frame.attr("src") } }) ?: return@forEach
    if (!link.startsWith("http")) return@forEach
    if (loadExtractor(link, data, subtitleCallback, callback) || extractDirect(link, data, callback)) found = true
}

// <source> and <video> tags with direct stream URLs
doc.select("source[src], video[src], video source[src]").forEach { el ->
    val link = fixUrlNull(el.attr("src")) ?: return@forEach
    if (link.startsWith("http")) {
        val isM3u8 = link.contains(".m3u8")
        callback(newExtractorLink(
            source = name,
            name = if (isM3u8) "§name HLS" else "§name Video",
            url = link,
            type = if (isM3u8) ExtractorLinkType.M3U8 else if (link.contains(".mpd")) ExtractorLinkType.DASH else ExtractorLinkType.VIDEO
        ) { this.referer = data; this.quality = getQualityFromName(link) })
        found = true
    }
}

// Download links (many sites offer direct download alongside streaming)
doc.select("a[href*=download], a[href*=.mp4], a[href*=.mkv], a.download-link, [class*=download] a").forEach { el ->
    val link = fixUrlNull(el.attr("href")) ?: return@forEach
    if (link.startsWith("http") && Regex("\\.(mp4|mkv|avi|webm)").containsMatchIn(link)) {
        callback(newExtractorLink(
            source = name,
            name = "§name Download",
            url = link,
            type = ExtractorLinkType.VIDEO
        ) { this.referer = data; this.quality = getQualityFromName(link) })
        found = true
    } else if (link.startsWith("http")) {
        if (loadExtractor(link, data, subtitleCallback, callback)) found = true
    }
}

// Links inside script tags (common pattern: file:"url" or sources:[{src:"url"}])
val scripts = doc.select("script").map { it.data() }.joinToString("\n")
Regex("(?:file|source|src|url|video_?url|stream_?url|hls_?url|play_?url)\\s*[:=]\\s*[\"'](https?://[^\"'\\s]+)[\"']", RegexOption.IGNORE_CASE)
    .findAll(scripts).map { it.groupValues[1].replace("\\/", "/") }
    .filter { it.contains(Regex("\\.(m3u8|mp4|mkv|mpd|webm)")) }
    .distinct().forEach { link ->
        val isM3u8 = link.contains(".m3u8")
        callback(newExtractorLink(
            source = name,
            name = if (isM3u8) "§name HLS" else "§name Video",
            url = link,
            type = if (isM3u8) ExtractorLinkType.M3U8 else if (link.contains(".mpd")) ExtractorLinkType.DASH else ExtractorLinkType.VIDEO
        ) { this.referer = data; this.quality = getQualityFromName(link) })
        found = true
    }

// Direct .m3u8 / .mp4 links in the page itself
if (!found) found = extractDirect(data, "§mainUrl/", callback, doc.html())
return found
""".trim()
    }

    private fun streamReferer(a: SiteAnalysis): String {
        val ref = a.streams.mapNotNull { it.referer }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return when {
            ref == null -> "pageUrl"
            ref.trimEnd('/').count { it == '/' } <= 2 -> "originOf(pageUrl) + \"/\" // captured Referer was ${esc(ref)}"
            else -> "pageUrl // captured Referer was ${esc(ref.take(100))}"
        }
    }

    private fun streamHeaders(a: SiteAnalysis): String =
        if (a.streams.any { it.origin != null }) "                    this.headers = mapOf(\"Origin\" to originOf(pageUrl))" else ""

    private fun toSearchResult(a: SiteAnalysis): String {
        val c = a.listingCards ?: a.search?.cards
        val titles = buildList {
            c?.titleSelector?.let { add("selectFirst(${lit(it)})?.text().clean()") }
            if (c?.titleAttr != null) add("selectFirst(\"a[title]\")?.attr(\"title\").clean()")
            add("attr(\"title\").clean()")
            add("selectFirst(\"h2, h3, h4, .title, [class*=title]\")?.text().clean()")
            add("selectFirst(\"img[alt]\")?.attr(\"alt\").clean()")
        }.distinct()
        val posterChain = (listOfNotNull(c?.posterAttr) + listOf("data-src", "src")).distinct()
            .mapIndexed { i, attr -> if (i == 0) "img.attr(${lit(attr)})" else ".ifBlank { img.attr(${lit(attr)}) }" }
            .joinToString("")
        val note = c?.let { "// Cards detected: \"${it.container}\" ×${it.count}, e.g. ${it.sampleTitles.take(3).joinToString(" | ") { t -> "\"${t.take(30)}\"" }}" }
            ?: "// TODO: no card layout was detected — adjust these selectors"
        return """
$note
private fun Element.toSearchResult(): SearchResponse? {
    val href = fixUrlNull(attr("href").ifBlank { selectFirst("a[href]")?.attr("href") ?: "" }) ?: return null
    val title = ${titles.joinToString("\n        ?: ")}
        ?: return null
    val poster = selectFirst("img")?.let { img ->
        ${posterChain}.substringBefore(" ")
    }
    val type = when {
        href.contains("anime", true) -> TvType.Anime
        Regex("/(tv|series|show|drama)", RegexOption.IGNORE_CASE).containsMatchIn(href) -> TvType.TvSeries
        else -> TvType.Movie
    }
    return newMovieSearchResponse(title, href, type) { this.posterUrl = fixUrlNull(poster) }
}
""".trim()
    }

    /** Data classes for a JSON search response plus DooPlay, nested inside the provider. */
    private fun searchModels(a: SiteAnalysis): String {
        val out = StringBuilder()
        val json = a.search?.json
        if (json != null) {
            out.append("\n    // ---- search response models (from the captured response)\n")
            // wrappers along the path
            json.path.forEachIndexed { i, key ->
                val cls = if (i == 0) "SearchRoot" else "SearchL$i"
                val next = if (i == json.path.lastIndex) "List<SearchItem>" else "SearchL${i + 1}"
                out.append("    data class $cls(@JsonProperty(${lit(key)}) val ${ident(key)}: $next? = null)\n")
            }
            out.append(dataClass("SearchItem", json, 4))
            val f = { k: String? -> k?.let { ident(it) } }
            val titleExpr = f(json.titleKey)?.let { if (json.fields[json.titleKey] == "String") "$it.clean()" else "$it?.toString()" }
                ?: json.fields.entries.firstOrNull { it.value == "String" }?.let { "${ident(it.key)}.clean() // TODO: pick the title field" }
                ?: "null"
            val urlKey = json.urlKey
            val hrefExpr = when {
                urlKey != null && urlKey.lowercase() in setOf("url", "link", "href", "permalink", "detail_url", "watch_url", "uri") ->
                    "fixUrlNull(${ident(urlKey)}) ?: return null"
                urlKey != null -> "${ident(urlKey)}?.let { \"§mainUrl/\" + it.trimStart('/') } ?: return null // TODO: confirm the detail URL pattern"
                json.idKey != null -> "${ident(json.idKey)}?.let { \"§mainUrl/watch/§it\" } ?: return null // TODO: confirm the detail URL pattern"
                else -> "return null // TODO: no URL/slug/id field found"
            }
            val posterExpr = json.posterKey?.let { k ->
                if (k.contains("_path")) "${ident(k)}?.let { if (it.startsWith(\"/\")) \"https://image.tmdb.org/t/p/w500§it\" else fixUrlNull(it) }"
                else "fixUrlNull(${ident(k)})"
            } ?: "null"
            out.append(
                """
    private fun SearchItem.toSearchResponse(): SearchResponse? {
        val title = $titleExpr ?: return null
        val href = $hrefExpr
        return newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = $posterExpr }
    }
""".trimEnd() + "\n"
            )
        }
        if (a.detail?.isDooPlay == true || a.frameworks.contains("DooPlay")) {
            out.append("\n    data class DooPlayResponse(\n        @JsonProperty(\"embed_url\") val embedUrl: String? = null,\n        @JsonProperty(\"type\") val type: String? = null\n    )\n")
        }
        return out.toString()
    }

    private fun dataClass(name: String, shape: JsonShape, indentBy: Int): String {
        val pad = " ".repeat(indentBy)
        val used = HashSet<String>()
        val fields = shape.fields.entries.take(40).joinToString(",\n") { (k, t) ->
            var id = ident(k)
            while (!used.add(id)) id += "_"
            val sample = shape.sample[k]?.let { "  // e.g. ${it.replace("\n", " ").replace("*/", "").take(40)}" } ?: ""
            "$pad    @JsonProperty(${lit(k)}) val $id: $t? = null$sample"
        }
        // trailing comments after commas break nothing, but keep the comma before the comment
        val fixed = fields.lines().joinToString("\n") { line ->
            val i = line.indexOf("  // e.g.")
            if (i > 0 && line.trimEnd().endsWith(",")) line.substring(0, i) + "," + line.substring(i).trimEnd().removeSuffix(",") else line
        }
        return "${pad}data class $name(\n$fixed\n$pad)\n"
    }

    // =========================================================================== other files

    private fun buildApiModels(a: SiteAnalysis, pkg: String): String? {
        val apis = a.apis.filter { it.shape != null && it.url != a.search?.sampleUrl }.take(4)
        if (apis.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("// Models for JSON APIs captured on ${a.host}. Not wired up — use them in load()/loadLinks() if useful.\n")
        sb.append("package $pkg\n\nimport com.fasterxml.jackson.annotation.JsonProperty\n\n")
        apis.forEachIndexed { i, api ->
            val shape = api.shape!!
            val base = KotlinText.typeName(api.url.substringBefore('?').trimEnd('/').substringAfterLast('/'), "Api${i + 1}") + "Item"
            sb.append("// ${api.method} ${api.url.take(160)}  →  list at ${if (shape.path.isEmpty()) "root" else shape.path.joinToString(".")} (${shape.itemCount} items)\n")
            if (!api.requestBody.isNullOrBlank()) sb.append("// body: ${api.requestBody.take(160).replace("\n", " ")}\n")
            sb.append(dataClass(if (i == 0) base else base.removeSuffix("Item") + "${i + 1}Item", shape, 0)).append('\n')
        }
        return sb.toString()
    }

    private fun buildPlugin(a: SiteAnalysis, pkg: String): String = fill(
        """
package {{pkg}}

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class {{name}}Plugin : Plugin() {
    override fun load(context: Context) {
        {{name}}Settings.init(context)
        registerMainAPI({{name}}Provider())
        openSettings = { ctx -> {{name}}Settings.show(ctx) }
    }
}
""".trimStart(),
        "pkg" to pkg, "name" to a.providerName
    )

    /**
     * The extension's own settings screen: the Cloudflare bypass switch, a connection test and a
     * debug log. Shown from the gear icon (Plugin.openSettings).
     */
    private fun buildSettings(a: SiteAnalysis, pkg: String): String = fill(
        """
package {{pkg}}

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.text.method.ScrollingMovementMethod
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.app
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings of the {{name}} extension: the Cloudflare bypass, a connection test and a debug log.
 * Open it from Extensions -> {{name}} -> the gear icon.
 */
object {{name}}Settings {
    private const val SITE = {{baseUrlLit}}
    private const val MAX_LINES = 400
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lines = ArrayDeque<String>()

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences("{{prefs}}", Context.MODE_PRIVATE)
        }
    }

    private fun get(key: String, def: Boolean): Boolean = prefs?.getBoolean(key, def) ?: def
    private fun set(key: String, value: Boolean) {
        prefs?.edit()?.putBoolean(key, value)?.apply()
    }

    /** Send the requests through CloudflareKiller. On when the capture showed a challenge. */
    var useCloudflare: Boolean
        get() = get("use_cloudflare", {{cfDefault}})
        set(value) = set("use_cloudflare", value)

    /** Keep a log of the requests, answers and errors. */
    var debugLog: Boolean
        get() = get("debug_log", false)
        set(value) = set("debug_log", value)

    fun log(message: String) {
        if (!debugLog) return
        synchronized(lines) {
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + message)
        }
    }

    fun logs(): String = synchronized(lines) {
        if (lines.isEmpty()) "Nothing logged yet. Turn the debug log on and use the extension."
        else lines.joinToString("\n")
    }

    fun clearLogs() = synchronized(lines) { lines.clear() }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun show(context: Context) {
        val act = (context as? Activity)
            ?: try { CommonActivity.activity } catch (_: Throwable) { null }
            ?: return
        init(act)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(act, 16), dp(act, 16), dp(act, 16), dp(act, 16))
        }
        fun header(text: String) = TextView(act).apply {
            this.text = text
            setTypeface(typeface, Typeface.BOLD)
            textSize = 15f
            setPadding(0, dp(act, 12), 0, dp(act, 4))
        }
        fun button(text: String, onClick: () -> Unit) = Button(act).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        root.addView(TextView(act).apply {
            text = "{{name}} settings"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })

        root.addView(header("Cloudflare"))
        val cbCf = CheckBox(act).apply {
            text = "Use the Cloudflare bypass (CloudflareKiller)"
            isChecked = useCloudflare
        }
        root.addView(cbCf)
        val cfStatus = TextView(act).apply {
            text = "When the site shows a challenge, the bypass solves it in a hidden web view."
            textSize = 12f
        }
        root.addView(cfStatus)
        root.addView(button("Test the site connection") {
            cfStatus.text = "Testing..."
            scope.launch {
                val message = try {
                    val res = app.get(SITE, timeout = 25L)
                    "HTTP " + res.code + " - " + res.text.length + " chars" +
                        if (res.code in 200..299) "" else " (blocked?)"
                } catch (e: Throwable) {
                    "Failed: " + (e.message ?: e.javaClass.simpleName)
                }
                withContext(Dispatchers.Main) { cfStatus.text = message }
            }
        })

        root.addView(header("Debug log"))
        val cbLog = CheckBox(act).apply {
            text = "Keep a debug log (requests, answers, errors)"
            isChecked = debugLog
        }
        root.addView(cbLog)
        root.addView(button("View the log") {
            val view = TextView(act).apply {
                text = logs()
                textSize = 10f
                setTypeface(Typeface.MONOSPACE)
                setTextIsSelectable(true)
                movementMethod = ScrollingMovementMethod()
            }
            AlertDialog.Builder(act)
                .setTitle("Debug log")
                .setView(ScrollView(act).apply { addView(view) })
                .setPositiveButton("Close", null)
                .setNeutralButton("Clear") { _, _ -> clearLogs() }
                .show()
        })

        AlertDialog.Builder(act)
            .setView(root)
            .setPositiveButton("Save") { _, _ ->
                useCloudflare = cbCf.isChecked
                debugLog = cbLog.isChecked
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
""".trimStart(),
        "pkg" to pkg,
        "name" to a.providerName,
        "baseUrlLit" to lit(a.baseUrl),
        "prefs" to (a.providerName.lowercase().replace(Regex("[^a-z0-9]"), "") + "_settings"),
        "cfDefault" to a.usesCloudflare.toString()
    )

    private fun buildGradle(a: SiteAnalysis, author: String, types: List<String>): String = fill(
        """
// use an integer for version numbers
version = 1

cloudstream {
    language = {{lang}}
    description = {{desc}}
    authors = listOf({{author}})

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     */
    status = 3 // generated — mark 1 once tested

    tvTypes = listOf({{types}})

    iconUrl = {{icon}}
}
""".trimStart(),
        "lang" to lit(a.language),
        "desc" to lit("${a.providerName} (${a.host}) — generated with CS3 Extension Builder"),
        "author" to lit(author.ifBlank { "CS3 Extension Builder" }),
        "types" to types.joinToString(", ") { lit(it) },
        "icon" to lit("https://www.google.com/s2/favicons?domain=${a.host}&sz=%size%")
    )

    // =========================================================================== summary

    private fun buildSummary(all: List<NetworkLog>, a: SiteAnalysis): String = buildString {
        fun ok(b: Boolean) = if (b) "✓" else "✗"
        appendLine("# ${a.providerName} — capture analysis")
        appendLine()
        appendLine("Site: ${a.baseUrl}")
        appendLine("Requests captured: ${all.size}  ·  pages analysed: ${a.pagesAnalyzed}  ·  language: ${a.language}")
        if (a.frameworks.isNotEmpty()) appendLine("Looks like: ${a.frameworks.joinToString()}")
        appendLine("Types: ${a.tvTypes.joinToString()}")
        appendLine()
        appendLine("## Detected")
        appendLine("${ok(a.listingCards != null)} Listing cards: ${a.listingCards?.let { "${it.container} ×${it.count} (title: ${it.titleSelector ?: it.titleAttr ?: if (it.titleFromImgAlt) "img alt" else "?"}, poster: img[${it.posterAttr ?: "?"}])" } ?: "not found"}")
        appendLine("${ok(a.search != null)} Search: ${a.search?.let { "${it.method} ${it.sampleUrl.take(110)} — ${if (it.isJson) "JSON (${it.json?.itemCount} items at ${it.json?.path?.joinToString(".")?.ifBlank { "root" }})" else "HTML (${it.cards?.container ?: "generic cards"})"}" } ?: "not captured"}")
        appendLine("${ok(a.sections.isNotEmpty())} Home sections: ${a.sections.joinToString { it.second }.ifBlank { "none (uses home page)" }}")
        appendLine("${ok(a.pagination != null)} Pagination: ${a.pagination ?: "not seen"}")
        appendLine("${ok(a.detail != null)} Detail page: ${a.detailUrl?.take(110) ?: "not captured"}")
        a.detail?.let { d ->
            appendLine("    title=${d.title ?: "og:title"} · poster=${if (d.hasOgImage) "og:image" else d.posterSelector ?: "?"} · plot=${d.plotSelector ?: if (d.hasOgDescription) "meta description" else "?"} · tags=${d.tagsSelector ?: "?"}")
            appendLine("    episodes=${d.episodes?.let { "${it.selector} ×${it.count}" } ?: "none"} · iframes=${d.iframeCount}${if (d.isDooPlay) " · DooPlay player" else ""}${d.serverSelector?.let { " · servers=$it" } ?: ""}")
        }
        appendLine("${ok(a.streams.isNotEmpty())} Streams: ${a.streams.size}")
        a.streams.take(4).forEach { appendLine("    [${it.type}] ${it.url.take(110)}${it.referer?.let { r -> "  (Referer: ${r.take(60)})" } ?: ""}") }
        appendLine("${ok(a.embeds.isNotEmpty())} Embeds: ${a.embeds.joinToString { e -> e.host + (e.knownAs?.let { " ($it)" } ?: "") }.ifBlank { "none" }}")
        appendLine("  JSON APIs: ${a.apis.count { it.shape != null }}")
        a.apis.filter { it.shape != null }.take(6).forEach { appendLine("    ${it.method} ${it.url.take(110)}") }
        a.apiFlow?.let { f ->
            val used = ApiProviderGenerator.canGenerate(f)
            appendLine()
            appendLine("## JSON API flow " + (if (used) "✓ (used for the generated provider)" else "— incomplete, HTML provider generated"))
            appendLine("- List: ${f.list.endpoint.method} ${f.list.endpoint.urlTemplate}  (${f.list.itemCount} items at ${f.list.items.itemsPath.joinToString(".").ifBlank { "root" }}, page start ${f.list.pageStart})")
            f.detail?.let { d ->
                appendLine("- Detail: ${d.endpoint.method} ${d.endpoint.urlTemplate}  " +
                    (d.episodesPath?.let { "episodes at ${it.joinToString(".")} ×${d.episodeCount}" } ?: "no episode list"))
            }
            f.episodeLookup?.let { d ->
                appendLine("- Episode lookup: ${d.endpoint.method} ${d.endpoint.urlTemplate}  " +
                    (d.episodesPath?.let { "playlist at ${it.joinToString(".")} ×${d.episodeCount}" } ?: "single episode"))
            }
            f.search?.let { s ->
                appendLine("- Search: ${s.endpoint.method} ${s.endpoint.urlTemplate}" + (s.endpoint.bodyTemplate?.let { "  body=$it" } ?: ""))
            } ?: appendLine("- Search: not captured (fallback filters the first catalogue page)")
            if (f.stream == null && f.embed == null) {
                appendLine("- Playback: not captured - loadLinks is a stub. Play an episode while capturing, then regenerate.")
            }
            f.stream?.let { s ->
                appendLine("- Playback: ${s.start.method} ${s.start.urlTemplate}" + (if (s.imageWrapped) "  (image-wrapped HLS → localhost proxy ${a.providerName}Proxy)" else ""))
                s.metadata?.let { m -> appendLine("  · metadata: ${m.method} ${m.urlTemplate}") }
                s.startBodyTemplate?.let { b -> appendLine("  · start body template: ${b.take(160)}") }
            }
            appendLine("- Card link: ${f.detailUrlTemplate ?: f.cardUrlTemplate ?: "not determined"}" +
                (f.idField?.let { "  (id field: $it)" } ?: "") +
                (f.cardField?.let { "  (card field: $it)" } ?: ""))
        }
        if (a.headers.size > 1) appendLine("  Custom headers: ${a.headers.keys.filter { it != "Referer" }.joinToString()}")
        if (a.cookies.isNotEmpty()) appendLine("  Cookies: ${a.cookies.joinToString { it.substringBefore('=') }.take(200)}")
        if (a.notes.isNotEmpty()) {
            appendLine()
            appendLine("## To improve the result")
            a.notes.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("## Using the module")
        appendLine("Copy the `${a.providerName}` folder into your extensions repo (next to the other providers) and build with `./gradlew ${a.providerName}:make`.")
    }
}
