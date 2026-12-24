package com.khalsatorrent.cs3builder.codegen

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import java.net.URLDecoder

/**
 * One JSON API request. URL/body templates use `{token}` markers:
 * `{id}`, `{page}`, `{query}`, `{quality}`, `{server}`, `{audio}`.
 */
data class ApiEndpoint(
    val urlTemplate: String,
    val method: String,
    val bodyTemplate: String? = null,
    val bodyIsJson: Boolean = true
)

/** Fields of one item/object in a JSON API, in the order they were captured. */
data class ApiItemSpec(
    val itemsPath: List<String>,
    val fields: LinkedHashMap<String, String>,
    val sample: LinkedHashMap<String, String>,
    val titleKeys: List<String>,
    val idKeys: List<String>,
    val slugKey: String?,
    val urlField: String?,
    val posterKey: String?,
    val yearKey: String?
)

data class ApiList(
    val endpoint: ApiEndpoint,
    val items: ApiItemSpec,
    val itemCount: Int,
    val pageStart: Int,
    val pageInUrl: Boolean,
    val pageInBody: Boolean,
    val pageParam: String?,
    val totalPagesPath: List<String>?,
    val hasNextPath: List<String>?,
    /** 1 for page numbers; the page size when the site counts items ("offset=40"). */
    val pageStep: Int = 1,
    val label: String = "Latest"
)

data class ApiDetail(
    val endpoint: ApiEndpoint,
    val rootPath: List<String>,
    val spec: ApiItemSpec,
    val plotKeys: List<String>,
    val bannerKey: String?,
    val scoreKey: String?,
    val genreKey: String?,
    val genreIsArray: Boolean,
    val episodesPath: List<String>?,
    val episodeIdKeys: List<String>,
    val episodeNumberKeys: List<String>,
    val episodeTitleKeys: List<String>,
    val episodeThumbKey: String?,
    val episodeCount: Int,
    val isEpisodeLookup: Boolean
)

data class ApiStream(
    val metadata: ApiEndpoint?,
    val metadataServersPath: List<String>?,
    val metadataServerUrlKey: String?,
    val metadataQualitiesPath: List<String>?,
    val metadataQualityKey: String?,
    val start: ApiEndpoint,
    val streamUrlPath: List<String>,
    val imageWrapped: Boolean,
    val defaultQuality: String,
    val defaultServer: String?,
    val defaultAudioIndex: Int,
    val startBodyTemplate: String?,
    val startBodyIsJson: Boolean,
    val sampleUrl: String = "",
    /** Array of subtitle objects in the same answer. */
    val subtitlesPath: List<String>? = null,
    /** The request names the title and the episode number instead of an episode id ({id}, {s}, {e}). */
    val byNumber: Boolean = false,
    /** The request names both: the title as {t} and the episode as {id}. */
    val withTitle: Boolean = false
)

data class ApiSearch(
    val endpoint: ApiEndpoint,
    val items: ApiItemSpec,
    val sameShapeAsList: Boolean,
    /** The results come in several lists: {"movies": [...], "shows": [...]}. */
    val grouped: Boolean = false
)

/** The separate endpoint that lists a title's episodes (e.g. /api/video/{id} next to /api/anime?id={id}). */
data class ApiEpisodeList(
    val endpoint: ApiEndpoint,
    val path: List<String>,
    val idKeys: List<String>,
    val numberKeys: List<String>,
    val titleKeys: List<String>,
    val thumbKey: String?,
    /** One request per season: the address contains {s}. */
    val perSeason: Boolean = false
)

/** A captured embed-player chain: episode embed page -> player id -> JSON with stream url and tracks. */
data class ApiEmbed(
    /** Path inside an episode object that holds the embed page URL, e.g. ["embed_url", "sub"]. */
    val embedField: List<String>,
    /** Attribute in the embed page HTML whose value is the player id, e.g. "data-id". */
    val playerIdAttr: String,
    /** Player JSON endpoint; the player id is the {id} token. */
    val sources: ApiEndpoint,
    val tracksPath: List<String>?,
    val encKey: String?,
    /** Referer the stream host expects. */
    val referer: String?
)

/** How movies are asked for when that differs from series. */
data class ApiMovie(val endpoint: ApiEndpoint, val pageTemplate: String, val stream: ApiStream?)

data class ApiFlow(
    val list: ApiList,
    val detail: ApiDetail?,
    val episodeLookup: ApiDetail?,
    /** Episode array on its own request when the detail API does not carry the episodes. */
    val episodeList: ApiEpisodeList? = null,
    /** Embed player chain (page -> player id -> sources), when it was captured. */
    val embed: ApiEmbed? = null,
    val search: ApiSearch?,
    val stream: ApiStream?,
    /** Absolute URL template for a list card link (detail flow). Contains `{id}` and optionally `{slug}`. */
    val detailUrlTemplate: String?,
    /** Episode-lookup flow: list field whose value goes into [cardUrlTemplate]. */
    val cardField: String?,
    val cardUrlTemplate: String?,
    /** List field whose value is substituted for `{id}` in [detailUrlTemplate]. */
    val idField: String? = null,
    /** List field whose value is substituted for `{slug}` in [detailUrlTemplate]. */
    val slugField: String? = null,
    /** Player page URL template for the episode lookup API, when that route was captured too. */
    val lookupUrlTemplate: String? = null,
    /** List field whose value is substituted for `{id}` in [lookupUrlTemplate]. */
    val lookupIdField: String? = null,
    /** Every catalogue list that was captured, [list] first. */
    val lists: List<ApiList> = listOf(list),
    /** Where an episode object already holds its stream address(es). */
    val episodeStream: List<String>? = null,
    /** The same in the detail object, for movies. */
    val detailStream: List<String>? = null,
    /** Seasons of the detail object (array or a plain count) for [ApiEpisodeList.perSeason]. */
    val seasonsPath: List<String>? = null,
    /** Movies have an address of their own (`/api/movie/{id}` next to `/api/show/{id}`). */
    val movie: ApiMovie? = null,
    /** Address in front of the picture paths, when the API gives only paths and the site adds a host. */
    val posterPrefix: String? = null,
    val notes: List<String>
)

/**
 * Reads JSON API traffic captured from a site and reconstructs the flow a provider needs:
 * catalogue list + pagination, detail object + episode list, search, and the metadata ->
 * stream-start POST pipeline (including image-wrapped HLS).
 *
 * It only relies on fields that were actually seen in the capture. Anything inferred is
 * written to [ApiFlow.notes] and repeated in CAPTURE_NOTES.md.
 */
object ApiFlowAnalyzer {

    private val NOISE_PATH = Regex("(cdn-cgi|/health($|/)|/comments?($|/)|speculation|favicon|/beacon|/collect)", RegexOption.IGNORE_CASE)
    private val TITLE_PREFS = listOf(
        "english_title", "english_name", "title_english", "title", "name", "series_name",
        "romaji_title", "original_title", "original_name", "native_title", "label", "display_name",
        "bookname", "dramaname", "seriesname", "seriestitle", "moviename", "movietitle", "videoname", "videotitle", "vodname", "vod_name", "shortplayname", "showname", "book_name", "drama_name"
    )
    private val LOOKUP_TITLE_PREFS = listOf(
        "series_name", "series_title", "show_name", "anime_title", "english_title", "english_name",
        "title", "name", "original_title", "romaji_title"
    )
    private val ID_PREFS = listOf(
        "id", "uuid", "_id", "anime_id", "series_id", "movie_id", "show_id", "episode_id", "episode_uuid",
        "episode_hash", "hash", "key", "code", "slug"
    )
    private val EPISODE_ID_PREFS = listOf(
        "id", "uuid", "episode_id", "episode_uuid", "hash", "episode_hash", "episodeid", "chapterid", "chapter_id", "videoid", "vid", "code", "key", "slug", "file", "url", "link"
    )
    private val EPISODE_NUMBER_PREFS = listOf("episode_number", "episodeNumber", "episode_no", "episodeNo", "ep_number", "ep_num", "episode_num", "episode", "number", "ep", "chapterIndex", "chapter_index", "chapterNo", "index", "idx", "sequence", "sort", "order", "num", "no")
    private val EPISODE_TITLE_PREFS = listOf("title", "name", "episode_title", "episode_name", "episodeTitle", "episodeName", "chapterName", "chapter_name", "label")
    private val EPISODE_THUMB_PREFS = listOf("thumbnail", "thumb", "still_path", "still", "image", "img", "poster", "cover", "coverUrl", "cover_url", "chapterImg", "screenshot")
    private val SEASON_PREFS = listOf("season_number", "seasonNumber", "season_no", "seasonNo", "season", "season_num", "number")
    private val POSTER_PREFS = listOf(
        "cover_image", "poster_image", "poster_path", "poster_url", "poster", "posterurl", "image_url",
        "image", "display_image", "backdrop_image", "backdrop_path", "banner_image", "banner", "cover",
        "thumbnail", "thumb", "picture", "coverimage", "coverurl", "cover_url", "posterurl", "posterimage", "poster_img", "imageurl", "img", "pic", "photo", "artwork", "thumbnailurl", "thumbnail_url"
    )
    private val PLOT_PREFS = listOf("description", "synopsis", "overview", "plot", "summary", "desc", "story", "storyline", "introduction", "intro", "about", "content", "abstract")
    private val YEAR_PREFS = listOf("season_year", "release_year", "releaseyear", "year", "aired_year", "start_year", "premiered_year", "release_date", "releasedate", "first_air_date", "air_date", "aired", "premiered", "released", "date")
    private val SCORE_PREFS = listOf("anilist_score", "score", "rating", "mal_score", "vote_average", "imdb_rating")
    private val GENRE_PREFS = listOf("genre", "genres", "categories", "tags", "category")
    private val SEARCH_PARAMS = setOf("q", "query", "s", "search", "keyword", "keywords", "term", "k", "search_query", "searchterm", "title", "name", "story", "wd", "searchword", "text")
    private val PAGE_PARAMS = listOf("page", "p", "pg", "pageno", "page_no", "pagenum", "page_num", "pageindex", "page_index", "pagenumber", "page_number", "currentpage", "current_page", "current", "offset", "start", "skip", "from")
    /** These count items, not pages. */
    private val OFFSET_PARAMS = setOf("offset", "start", "skip", "from")
    private val SIZE_PARAMS = setOf("limit", "size", "count", "per_page", "perpage", "page_size", "pagesize", "rows", "take", "num", "first")
    private val URL_FIELDS = listOf("url", "link", "href", "watch_url", "detail_url", "permalink", "web_url", "page_url", "path", "uri")

    private data class JsonLog(val log: NetworkLog, val root: JsonElement) {
        val obj: JsonObject? get() = if (root.isJsonObject) root.asJsonObject else null
    }

    private data class ListPick(val list: ApiList, val log: NetworkLog, val root: JsonElement, val arr: JsonArray)

    private data class DetailPick(val detail: ApiDetail, val log: NetworkLog, val score: Double)

    private data class EpArray(
        val path: List<String>,
        val arr: JsonArray,
        val idKeys: List<String>,
        val numberKeys: List<String>,
        val titleKeys: List<String>,
        val thumbKey: String?
    )

    /** Max response body size (chars) the analyzer will parse. Giant XHR bodies are skipped. */
    private const val MAX_JSON_BODY = 2_000_000

    /** How many representative requests to keep for one endpoint shape. */
    private const val PER_ENDPOINT_LIMIT = 4

    private fun canonicalEndpoint(l: NetworkLog): String {
        val path = pathOf(l.url).trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { seg ->
            if (seg.all { it.isDigit() } || looksLikeIdValue(seg) || looksLikeIdValue(decode(seg))) "*" else seg.lowercase()
        }
        val keys = queryParams(l.url).keys.joinToString("&") { it.lowercase() }
        // Some APIs have one address for everything and say in the body what they want
        val body = if (l.method == "POST") bodyFields(l).filter { (k, _) -> k.last().lowercase() in setOf("action", "method", "cmd", "operationname", "type", "op", "route", "path") }
            .joinToString("&") { (k, v) -> "${k.last()}=$v" } + bodyFields(l).joinToString(",") { it.first.last() } else ""
        return "${l.method.uppercase()} ${hostOf(l.url)}/$path?$keys $body"
    }

    /**
     * A request the site itself made: to its own hosts, or from one of its pages to an API that
     * lives on another domain. Requests of embedded players are not (their referer is the player).
     */
    private fun inScope(l: NetworkLog, host: String): Boolean {
        if (sameSite(l.url, host)) return true
        if (SiteAnalyzer.isNoise(l.url)) return false
        val from = l.header("Referer")?.takeIf { it.startsWith("http") } ?: l.pageUrl ?: return false
        return sameSite(from, host)
    }

    /** Every plain value of a JSON or form body with its path. */
    private fun bodyFields(l: NetworkLog): List<Pair<List<String>, String>> {
        val t = l.requestBody?.trim()?.takeIf { it.isNotEmpty() && it.length < 200_000 } ?: return emptyList()
        if (!t.startsWith("{")) return if (t.startsWith("[") || !t.contains('=')) emptyList() else queryParams("?$t").map { listOf(it.key) to it.value }
        val root = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { return emptyList() }
        val out = ArrayList<Pair<List<String>, String>>()
        fun visit(o: JsonObject, path: List<String>) {
            for ((k, v) in o.entrySet()) {
                if (v.isJsonObject && path.size < 3) visit(v.asJsonObject, path + k) else stringOf(v)?.let { out += (path + k) to it }
            }
        }
        visit(root, emptyList())
        return out
    }

    /** The body with some of its values replaced by `{token}`s; [pick] says which. Returns null when nothing matched. */
    private fun templateBody(l: NetworkLog, pick: (key: String, value: String) -> String?): Pair<String, Boolean>? {
        val t = l.requestBody?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var hits = 0
        if (!t.startsWith("{")) {
            if (!t.contains('=')) return null
            val out = t.split('&').joinToString("&") { p ->
                val token = pick(decode(p.substringBefore('=')), decode(p.substringAfter('=', "")))
                if (token == null) p else { hits++; p.substringBefore('=') + "=" + token }
            }
            return if (hits == 0) null else out to false
        }
        val root = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { return null }
        // The value is swapped inside the parsed body (a text search for "2" would also hit "20"),
        // marked, and the marks turned into tokens after writing it out again
        fun visit(o: JsonObject) {
            for (k in o.keySet().toList()) {
                val v = o.get(k)
                if (v.isJsonObject) { visit(v.asJsonObject); continue }
                if (!v.isJsonPrimitive) continue
                val token = pick(k, stringOf(v) ?: continue) ?: continue
                hits++
                o.addProperty(k, "\u0001" + token + (if (v.asJsonPrimitive.isString) "" else "\u0002") + "\u0001")
            }
        }
        visit(root)
        if (hits == 0) return null
        val text = com.google.gson.GsonBuilder().disableHtmlEscaping().serializeNulls().create().toJson(root)
        // {id} for a text value, {idraw} for a number: the generated code quotes the first
        return Regex("\"\\\\u0001\\{(\\w+)\\}(\\\\u0002)?\\\\u0001\"").replace(text) { m -> "{" + m.groupValues[1] + (if (m.groupValues[2].isEmpty()) "" else "raw") + "}" } to true
    }

    /**
     * Keeps memory bounded on very large captures: only same-site JSON XHRs under the size cap,
     * and at most a few representative requests per endpoint shape (the analyzer never needs 50
     * identical list/detail calls).
     */
    private fun boundedJsonLogs(logs: List<NetworkLog>, host: String): List<Pair<NetworkLog, JsonElement>> {
        val perShape = HashMap<String, Int>()
        val out = ArrayList<Pair<NetworkLog, JsonElement>>()
        for (l in logs) {
            if (l.kind != LogKind.XHR || l.responseBody == null || l.responseCode !in 200..299) continue
            if (!inScope(l, host)) continue
            if (NOISE_PATH.containsMatchIn(pathOf(l.url))) continue
            if (l.responseBody.length > MAX_JSON_BODY) continue
            val key = canonicalEndpoint(l)
            val seen = perShape[key] ?: 0
            if (seen >= PER_ENDPOINT_LIMIT) continue
            val parsed = parseJson(l.responseBody) ?: continue
            perShape[key] = seen + 1
            out += l to parsed
        }
        return out
    }

    fun analyze(logs: List<NetworkLog>, host: String, baseUrl: String): ApiFlow? {
        val notes = mutableListOf<String>()
        val jsonLogs = boundedJsonLogs(logs, host).map { (l, root) -> JsonLog(l, root) }
        if (jsonLogs.isEmpty()) return null

        val allPicks = pickLists(jsonLogs, host)
        val listPick = allPicks.firstOrNull() ?: return null
        val list = listPick.list

        val listTokens = itemIdValues(listPick.root, list.items, limit = 24)
        val allItemTokens = allItemValueTokens(listPick.root, list.items, limit = 24)
        // "More like this" of one title is not a section of the home page
        val known = allPicks.flatMap { itemIdValues(it.root, it.list.items, 24) }.filter { it.length >= 3 }.toSet()
        val listPicks = allPicks.filter { p -> p === listPick || requestTokens(p.log).none { it in known } }
        val listLogs = listPicks.map { it.log }.toSet()

        // ---- detail / episode lookup
        val detailPicks = mutableListOf<DetailPick>()
        val lookupPicks = mutableListOf<DetailPick>()
        val listEndpointKeys = listPicks.map { canonicalEndpoint(it.log) }.toSet()
        for (jl in jsonLogs) {
            // the catalogue endpoint (even a repeated request of it) is never the detail
            if (jl.log in listLogs || canonicalEndpoint(jl.log) in listEndpointKeys && requestTokens(jl.log).none { it in known }) continue
            // neither is the site's search endpoint - its items are the same catalogue again
            if (searchEndpointInfo(jl.log) != null) continue
            val epArr = findEpisodeArray(jl.root)
            val candidates = objectCandidates(jl.root)
            var bestForLog: DetailPick? = null
            for ((path, obj) in candidates) {
                val spec = objectSpec(obj, path, lookup = false)
                if (spec.titleKeys.isEmpty()) continue
                // "label" alone names a quality or a server, not a title
                if (spec.titleKeys.all { it.equals("label", true) || it.equals("display_name", true) }) continue
                val isLookupLog = pathOf(jl.log.url).contains("episode", true) &&
                    (epArr != null || spec.titleKeys.any { it.equals("series_name", true) })
                val titleKeys = if (isLookupLog) titleKeysOf(spec.fields, LOOKUP_TITLE_PREFS) else spec.titleKeys
                if (titleKeys.isEmpty()) continue
                val fieldsLower = spec.fields.keys.map { it.lowercase() }.toSet()
                val plotKeys = keyOrder(spec.fields.keys, PLOT_PREFS).filter { spec.fields[it] == "String" }
                val posterKey = spec.posterKey
                val bannerKey = pickKey(spec.fields.keys, listOf("banner_image", "banner", "backdrop", "backdrop_path", "backdrop_url"))
                val scoreKey = pickKey(spec.fields.keys, SCORE_PREFS)
                val genreKey = pickKey(spec.fields.keys, GENRE_PREFS)
                val yearKey = pickKey(spec.fields.keys, YEAR_PREFS)

                var score = 0.0
                score += 5.0
                if (plotKeys.isNotEmpty()) score += 3.0
                if (posterKey != null) score += 2.0
                if (genreKey != null) score += 1.0
                if (yearKey != null) score += 0.5
                if (scoreKey != null) score += 0.5
                if (inScope(jl.log, host)) score += 4.0
                val asked = requestTokens(jl.log)
                if (asked.any { it in known || it in allItemTokens }) score += 8.0
                if (contextTokensOf(jl.log).any { it in asked || tokenInUrl(jl.log.url, it) }) score += 4.0
                // The object that repeats the id that was asked for is the title itself
                if (spec.idKeys.any { spec.sample[it] in asked }) score += 3.0
                if (epArr != null) score += 6.0
                val pathLower = pathOf(jl.log.url).lowercase()
                if (Regex("(detail|anime|movie|series|show|info|title|media)").containsMatchIn(pathLower)) score += 2.5
                if (Regex("(episode|player|watch)").containsMatchIn(pathLower)) score += if (isLookupLog) 4.0 else 1.0
                if (Regex("(comments?|reviews?|related|recommend|health)").containsMatchIn(pathLower)) score -= 14.0
                if (Regex("(metadata|config|servers?|sources?|streams?|playback|settings|user|account)(/|$)").containsMatchIn(pathLower)) score -= 8.0
                if (path.isNotEmpty()) {
                    val last = path.last().lowercase()
                    score += when {
                        last in setOf("series", "anime", "movie", "show", "detail", "data", "result", "info", "media", "current", "entry", "item") -> 1.5
                        last in setOf("episodes", "playlist", "related", "servers") -> -6.0
                        else -> 0.0
                    }
                }
                if (fieldsLower.any { it in setOf("episode_number", "episode", "ep") } && isLookupLog) score += 3.0
                if (score < 9.0) continue

                val built = ApiDetail(
                    endpoint = endpointFor(jl.log, known.toList() + contextTokensOf(jl.log)),
                    rootPath = path,
                    spec = spec.copy(titleKeys = titleKeys),
                    plotKeys = plotKeys,
                    bannerKey = bannerKey,
                    scoreKey = scoreKey,
                    genreKey = genreKey,
                    genreIsArray = genreKey != null && spec.fields[genreKey] == "Array",
                    episodesPath = epArr?.path,
                    episodeIdKeys = epArr?.idKeys.orEmpty(),
                    episodeNumberKeys = epArr?.numberKeys.orEmpty(),
                    episodeTitleKeys = epArr?.titleKeys.orEmpty(),
                    episodeThumbKey = epArr?.thumbKey,
                    episodeCount = epArr?.arr?.size() ?: 0,
                    isEpisodeLookup = isLookupLog
                )
                // "/api/menu" and "/api/settings" are the same for every title
                if (!built.endpoint.urlTemplate.contains('{') && built.endpoint.bodyTemplate?.contains("{id}") != true && spec.idKeys.none { spec.sample[it] in asked }) continue
                val dp = DetailPick(built, jl.log, score)
                if (isLookupLog) {
                    if (lookupPicks.none { it.log === jl.log } || (lookupPicks.firstOrNull { it.log === jl.log }?.score ?: -1.0) < score) {
                        lookupPicks.removeAll { it.log === jl.log }
                        lookupPicks += dp
                    }
                }
                if (bestForLog == null || score > bestForLog.score) bestForLog = dp
            }
            if (bestForLog != null && !bestForLog.detail.isEpisodeLookup) detailPicks += bestForLog
        }

        // Prefer a detail endpoint that actually lists episodes; fall back to any detail.
        // Watched a movie first? Then a series whose episodes come from a request of their own says more.
        fun episodeRequest(d: DetailPick): JsonLog? {
            val tokens = (requestTokens(d.log) + contextTokensOf(d.log)).toSet()
            return jsonLogs.firstOrNull { jl -> jl.log !in listLogs && jl.log !== d.log && jl.log.method in setOf("GET", "POST") && requestTokens(jl.log).any { it in tokens } && findEpisodeArray(jl.root) != null }
        }
        var detailPick = detailPicks.filter { it.detail.episodesPath != null }.maxByOrNull { it.score }
            ?: detailPicks.filter { episodeRequest(it) != null }.maxByOrNull { it.score }
            ?: detailPicks.maxByOrNull { it.score }
        val lookupPick = lookupPicks.filter { it.detail.episodesPath != null }.maxByOrNull { it.score }
            ?: lookupPicks.maxByOrNull { it.score }

        // ---- the same request for movies: one word of the address differs ("/api/movie/12", "/api/show/34")
        var moviePick = detailPick?.takeIf { it.detail.episodesPath != null || detailPicks.any { o -> o.detail.episodesPath != null } }?.let { d ->
            fun words(u: String) = u.substringBefore('?').split('/')
            detailPicks.filter { o ->
                val a = words(o.detail.endpoint.urlTemplate); val b = words(d.detail.endpoint.urlTemplate)
                o.detail.episodesPath == null && o.detail.rootPath == d.detail.rootPath && a.size == b.size && a.indices.count { a[it] != b[it] } == 1 &&
                    o.detail.spec.titleKeys.first() == d.detail.spec.titleKeys.first()
            }.maxByOrNull { it.score }
        }

        // ---- card/detail links
        val pageCandidates = pageUrls(logs, host)
        var detailUrlTemplate: String? = null
        var cardField: String? = null
        var cardUrlTemplate: String? = null
        var idField: String? = null
        var slugField: String? = null
        var lookupUrlTemplate: String? = null
        var lookupIdField: String? = null

        val listSpec = list.items
        val idFieldCandidates = (listSpec.idKeys + listOfNotNull(listSpec.slugKey)).distinct()
        val idTokenFields = idFieldCandidates.flatMap { f -> itemValues(listPick.root, listSpec, f, 24).map { it to f } }
            .filter { it.first.isNotBlank() }
            .distinctBy { it.first }
        val slugTokenFields = listSpec.slugKey?.let { k -> itemValues(listPick.root, listSpec, k, 24).map { it to k } }.orEmpty()
            .distinctBy { it.first }

        // "/titles/1234-the-name": the address holds the id and the name together
        fun pair(url: String?): String? {
            val slugKey = listSpec.slugKey ?: return null
            for (p in listPicks) for (o in (getAt(p.root, p.list.items.itemsPath)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue)) {
                if (!o.isJsonObject) continue
                val slug = stringOf(o.asJsonObject.get(slugKey))?.takeIf { it.length >= 2 } ?: continue
                for (k in listSpec.idKeys) {
                    val id = stringOf(o.asJsonObject.get(k))?.takeIf { it != slug } ?: continue
                    if (url?.contains("/$id-$slug") == true) return url.substringBefore('#').replaceFirst("/$id-$slug", "/{id}-{slug}")
                    if (url?.contains("/$slug-$id") == true) return url.substringBefore('#').replaceFirst("/$slug-$id", "/{slug}-{id}")
                }
            }
            return null
        }
        val pairPage = detailPick?.let { pair(it.log.pageUrl) }
        detailPick = detailPick?.let { d -> pair(d.log.url)?.let { u -> d.copy(detail = d.detail.copy(endpoint = d.detail.endpoint.copy(urlTemplate = u))) } ?: d }

        if (detailPick != null) {
            val dp = detailPick.detail
            val fromDetailPage = templateFromPageUrl(
                detailPick.log.pageUrl,
                requestTokens(detailPick.log) + contextTokensOf(detailPick.log) + listTokens + allItemTokens,
                host
            )
            val m = pageTemplateMatch(pageCandidates, idTokenFields, slugTokenFields)
            if (detailUrlTemplate == null) detailUrlTemplate = fromDetailPage ?: m?.template
            idField = if (fromDetailPage != null && detailUrlTemplate == fromDetailPage) null else m?.idField
            slugField = if (fromDetailPage != null && detailUrlTemplate == fromDetailPage) null else m?.slugField
            if (dp.endpoint.urlTemplate.contains("{id}")) {
                if (detailUrlTemplate == null) detailUrlTemplate = inferPageTemplate(dp.endpoint.urlTemplate, notes)
            }
            // A page of its own is not needed for an API: any address that holds the id will do
            if (detailUrlTemplate == null && (dp.endpoint.urlTemplate.contains("{id}") || dp.endpoint.bodyTemplate?.contains("{id") == true)) {
                detailUrlTemplate = baseUrl.trimEnd('/') + "/title/{id}"
                notes += "The site shows titles without an address of their own; the module uses $detailUrlTemplate internally."
            }
            val used = requestTokens(detailPick.log)
            (idFieldCandidates + listSpec.fields.keys).firstOrNull { f -> listPicks.any { p -> itemValues(p.root, p.list.items, f, 60).any { it in used && it.length >= 2 } } }
                ?.let { if (detailUrlTemplate?.contains("{slug}") != true) idField = it }
            if (idField == null) idField = listSpec.idKeys.firstOrNull() ?: listSpec.slugKey
            if (pairPage != null || dp.endpoint.urlTemplate.contains("{slug}") && dp.endpoint.urlTemplate.contains("{id}")) {
                detailUrlTemplate = pairPage ?: dp.endpoint.urlTemplate
                idField = listSpec.idKeys.firstOrNull { it != listSpec.slugKey }
                slugField = listSpec.slugKey
            }
            if (detailUrlTemplate == null) {
                notes += "Could not work out the detail page URL from the capture — open one title from the list so the generator can see the link."
            }
        }

        if (lookupPick != null) {
            // Episode-page flow: the player API returns the episode's series info + full playlist.
            val epField = list.items.fields.entries
                .filter { it.value == "String" }
                .map { it.key }
                .filter { k -> k.lowercase().let { it.contains("episode") && (it.contains("id") || it.contains("latest") || it.contains("current") || it.contains("hash")) } }
                .sortedWith(compareBy({ if (it.contains("id", true)) 0 else 1 }, { if (it.contains("latest", true)) 0 else 1 }))
                .firstOrNull { k ->
                    val vals = itemValues(listPick.root, list.items, k, 8)
                    vals.isNotEmpty() && vals.any { v -> v.length >= 6 || v.matches(Regex("[0-9a-f-]{8,}")) }
                }
            if (epField != null) {
                val epTokens = itemValues(listPick.root, list.items, epField, 12)
                val logTokens = (epTokens + uriTokens(lookupPick.log.url) + contextTokensOf(lookupPick.log) + listTokens + allItemTokens)
                    .filter { it.length >= 3 }.distinct()
                val fromLookupPage = templateFromPageUrl(lookupPick.log.pageUrl, logTokens, host)
                val m = pageTemplateMatch(pageCandidates, logTokens.map { it to epField }, emptyList())
                lookupUrlTemplate = fromLookupPage ?: m?.template
                lookupIdField = if (lookupUrlTemplate != null) epField else null
                if (detailPick == null) {
                    cardField = epField
                    idField = epField
                    cardUrlTemplate = lookupUrlTemplate ?: inferPageTemplate(lookupPick.detail.endpoint.urlTemplate, notes)
                    if (lookupUrlTemplate == null) notes += "Card links for the episode page were inferred from the API URL — verify them on a title that was not captured."
                }
            } else if (detailPick == null) {
                notes += "The list API does not expose an episode id, so cards cannot link to the captured player API. Open a series page so a series detail API is captured too."
            }
        }

        if (detailPick == null && lookupPick == null) {
            notes += "No detail/episode API was recognised. Open a title (and an episode) while capturing, then regenerate."
        }

        // ---- separate episode-list endpoint
        var episodeList: ApiEpisodeList? = null
        var episodeSrc: Pair<JsonElement, List<String>>? = null
        var episodeListLog: NetworkLog? = null
        if (detailPick != null && detailPick.detail.episodesPath == null && !detailPick.detail.isEpisodeLookup) {
            val detailTokens = (requestTokens(detailPick.log) + contextTokensOf(detailPick.log)).toSet()
            episodeRequest(detailPick)?.let { jl ->
                val epArr = findEpisodeArray(jl.root)!!
                val plain = endpointFor(jl.log, detailTokens.toList())
                val seasonal = seasonTemplate(plain)
                episodeList = ApiEpisodeList(
                    endpoint = seasonal ?: plain,
                    perSeason = seasonal != null,
                    path = epArr.path,
                    idKeys = epArr.idKeys,
                    numberKeys = epArr.numberKeys,
                    titleKeys = epArr.titleKeys,
                    thumbKey = epArr.thumbKey
                )
                episodeSrc = jl.root to epArr.path
                episodeListLog = jl.log
                notes += "Episodes come from a second request (${pathOf(jl.log.url)}) - the module fetches it after the detail."
            }
        }
        if (episodeSrc == null && detailPick?.detail?.episodesPath != null) {
            val root = parseJson(detailPick.log.responseBody)
            if (root != null) episodeSrc = root to detailPick.detail.episodesPath.orEmpty()
        }

        val seasonsPath = if (episodeList?.perSeason == true && detailPick != null) {
            getAt(parseJson(detailPick.log.responseBody) ?: com.google.gson.JsonNull.INSTANCE, detailPick.detail.rootPath)?.let { o ->
                findPathTo(o, Regex("^(seasons|season_list|seasonList)$", RegexOption.IGNORE_CASE)) { it.isJsonArray }
                    ?: findPathTo(o, Regex("^(number_of_seasons|numberOfSeasons|season_count|seasonCount|total_seasons|totalSeasons|seasons)$", RegexOption.IGNORE_CASE)) { it.isJsonPrimitive }
            }?.let { detailPick.detail.rootPath + it }
        } else null

        // ---- stream address already inside the episode (or movie) object
        val episodeObjects = episodeSrc?.let { (root, path) -> collect(root, path) }.orEmpty()
        val frames = openedFrames(logs)
        // ... or the address of a player page that was opened from it
        var episodeStream = episodeObjects.firstNotNullOfOrNull { o -> findStreamUrlPath(o, strict = true) ?: findEmbedPath(o, frames) }
        val detailStream = detailPick?.takeIf { it.detail.episodesPath == null && episodeList == null }?.let { p ->
            getAt(parseJson(p.log.responseBody) ?: com.google.gson.JsonNull.INSTANCE, p.detail.rootPath)?.let { findStreamUrlPath(it, strict = true) ?: findEmbedPath(it, frames) }
        }

        // ---- embed player chain (page -> player id -> sources JSON)
        val embed = episodeSrc?.let { (root, path) -> detectEmbed(logs, root, path) }
        if (embed != null) {
            notes += "Embed player captured: the module opens the episode embed page, reads the player id and calls the player JSON for the stream and subtitles."
        }

        // ---- search
        val search = detectSearch(jsonLogs, host, list)

        // ---- streams
        val epTokens = episodeObjects.take(400).flatMap { o -> o.entrySet().mapNotNull { stringOf(it.value) } }.filter { looksLikeIdValue(it) && it.length >= 3 }.toSet()
        // An answer that already gave the title and its video addresses is not a playback request as well
        val inline = if (episodeStream != null || detailStream != null || embed != null) listOfNotNull(detailPick?.log?.let { canonicalEndpoint(it) }, episodeListLog?.let { canonicalEndpoint(it) }) else emptyList()
        val streamPicks = detectStreams(if (inline.isEmpty()) logs else logs.filter { canonicalEndpoint(it) !in inline }, host, (known + allItemTokens + epTokens).toList(), epTokens, known - epTokens, notes)
        val streamPick = streamPicks.firstOrNull()
        var stream = streamPick?.first
        if (embed != null) episodeStream = null // the chain reads that page itself
        // Which field of an episode (or of the title) does the playback request want?
        val askedFor = streamPick?.second?.let { requestTokens(it) }.orEmpty()
        val playKey = episodeObjects.firstNotNullOfOrNull { o -> o.entrySet().firstOrNull { (_, v) -> stringOf(v)?.let { it in askedFor && it.length >= 3 } == true }?.key }
        if (stream != null && stream.byNumber && playKey != null) stream = stream.copy(byNumber = false)
        fun order(keys: List<String>) = if (playKey == null) keys else (listOf(playKey) + keys).distinct()
        val detailFinal = detailPick?.detail?.let { it.copy(episodeIdKeys = order(it.episodeIdKeys)) }
        episodeList = episodeList?.let { it.copy(idKeys = order(it.idKeys)) }
        if (stream != null && stream.imageWrapped) {
            notes += "The stream URLs are image-wrapped HLS (playlists/segments disguised as images). The module will include a small localhost proxy that strips the image headers."
        }

        if (stream == null && embed == null && (episodeStream != null || detailStream != null)) notes += "The video addresses are part of the ${if (episodeStream != null) "episode list" else "title data"}; no separate playback request is needed."

        if (search == null) notes += "No search request was captured — search fallback will filter the first catalogue page. Search once on the site to get a real search endpoint."

        // ---- what plays a movie, when it is not what plays an episode
        val movieIds = moviePick?.let { requestTokens(it.log) }.orEmpty().toSet() + known
        val playedUrls = logs.filter { it.kind == LogKind.STREAM || it.kind == LogKind.MEDIA || it.kind == LogKind.DOC && !it.isMainFrame }.map { it.url.substringBefore('?') }.toSet()
        val movieStream = streamPicks.drop(1).firstOrNull { (st, log) ->
            // Only an address that was really played, and never the title's own data (its poster is a link too)
            stream != null && st.sampleUrl.substringBefore('?') in playedUrls && log !== moviePick?.log && log !== detailPick?.log && canonicalEndpoint(log).substringBefore('?') != canonicalEndpoint(streamPick!!.second).substringBefore('?') && !st.byNumber && !st.withTitle &&
                requestTokens(log).let { t -> t.any { it in movieIds } && t.none { it in epTokens } } && (stream.byNumber || askedFor.any { it in epTokens })
        }?.first
        val movie = if (moviePick == null && movieStream == null || detailFinal == null || detailUrlTemplate == null) null else {
            val endpoint = moviePick?.detail?.endpoint ?: detailFinal.endpoint
            val page = moviePick?.log?.pageUrl?.let { templateFromPageUrl(it, requestTokens(moviePick.log) + known, host) }?.takeIf { it != detailUrlTemplate }
                ?: if (moviePick != null) detailUrlTemplate + (if (detailUrlTemplate.contains('?')) "&" else "?") + "kind=movie" else detailUrlTemplate
            if (moviePick != null) notes += "Movies are asked for at ${endpoint.urlTemplate.substringAfter("://").substringAfter('/').take(60)}, series at ${detailFinal.endpoint.urlTemplate.substringAfter("://").substringAfter('/').take(60)}."
            ApiMovie(endpoint, page, movieStream)
        }

        return ApiFlow(
            movie = movie,
            list = list,
            detail = detailFinal,
            episodeLookup = lookupPick?.detail,
            episodeList = episodeList,
            embed = embed,
            search = search,
            stream = stream,
            detailUrlTemplate = detailUrlTemplate,
            cardField = cardField,
            cardUrlTemplate = cardUrlTemplate,
            idField = idField,
            slugField = slugField,
            lookupUrlTemplate = lookupUrlTemplate,
            lookupIdField = lookupIdField,
            lists = listPicks.sortedBy { it.log.timestamp }.map { it.list },
            episodeStream = if (stream == null) episodeStream else null,
            detailStream = if (stream == null) detailStream else null,
            seasonsPath = seasonsPath,
            posterPrefix = posterPrefix(logs, listPicks),
            notes = notes
        )
    }

    /** Finds "https://img.site/w500" for a poster that the API only calls "/abc.jpg". */
    private fun posterPrefix(logs: List<NetworkLog>, picks: List<ListPick>): String? {
        val samples = picks.flatMap { p -> p.list.items.posterKey?.let { itemValues(p.root, p.list.items, it, 12) }.orEmpty() }.filter { it.length > 4 }
        if (samples.isEmpty() || samples.any { it.startsWith("http") || it.startsWith("//") }) return null
        val pages = logs.filter { it.kind == LogKind.DOM && it.responseBody != null }.map { it.responseBody!! }
        for (s in samples) {
            val rx = Regex("(https?:)?//[^\"'()\\s<>]{3,200}?/?" + Regex.escape(s.trimStart('/')))
            val hit = logs.firstOrNull { it.kind == LogKind.IMAGE && it.url.substringBefore('?').endsWith(s.trimStart('/')) }?.url
                ?: pages.firstNotNullOfOrNull { rx.find(it)?.value } ?: continue
            val prefix = hit.substringBefore('?').removeSuffix(s.trimStart('/')).trimEnd('/')
            if (prefix.length > 10) return if (prefix.startsWith("//")) "https:$prefix" else prefix
        }
        return null
    }

    // =================================================================== list detection

    /** Paths of the arrays in [root] that hold objects, the longest array first. */
    private fun objectArrays(root: JsonElement): List<List<String>> {
        val out = ArrayList<Pair<List<String>, Int>>()
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (depth > 5) return
            if (el.isJsonArray) {
                val arr = el.asJsonArray
                val objs = objectsOf(arr)
                if (objs.size >= 2 && objs.count { it.size() >= 2 } >= minOf(arr.size(), 25) / 2) out += path to arr.size()
                // rows of a home page: [{"title":"Popular","items":[...]}, ...]
                else if (objs.isEmpty()) return
                objs.take(12).forEachIndexed { i, o -> o.entrySet().forEach { (k, v) -> if (v.isJsonArray && v.asJsonArray.size() >= 2) visit(v, path + i.toString() + k, depth + 2) } }
            } else if (el.isJsonObject) el.asJsonObject.entrySet().forEach { (k, v) -> if (!JsonShape.URL_KEY.containsMatchIn(k)) visit(v, path + k, depth + 1) }
        }
        visit(root, emptyList(), 0)
        return out.sortedByDescending { it.second }.map { it.first }.take(24)
    }

    private fun pickLists(logs: List<JsonLog>, host: String): List<ListPick> {
        val picks = ArrayList<Pair<Double, ListPick>>()
        for (jl in logs) for (path in objectArrays(jl.root)) {
            val arr = getAt(jl.root, path)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            if (arr.size() < 2) continue
            val objs = objectsOf(arr)
            val (fields, sample) = fieldTypes(objs)
            if (fields.isEmpty()) continue
            val titleKeys = titleKeysOf(fields, TITLE_PREFS)
            val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
            if (titleKeys.isEmpty()) continue
            val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
            val posterKey = posterKeyOf(fields, sample)
            val yearKey = pickKey(fields.keys, YEAR_PREFS)?.takeIf { fields[it] in setOf("Int", "Long", "String") }
            val urlField = URL_FIELDS.firstOrNull { f ->
                fields[f] == "String" && looksLikeUrls(jl.root, ApiItemSpec(path, fields, sample, titleKeys, idKeys, slugKey, null, posterKey, yearKey), f)
            }
            if (idKeys.isEmpty() && slugKey == null && urlField == null) continue

            val pathLower = pathOf(jl.log.url).lowercase()
            var score = minOf(arr.size(), 30).toDouble()
            if (inScope(jl.log, host)) score += 10.0
            if (jl.log.method == "GET") score += 2.0
            if (Regex("(anime|movie|series|show|film|catalog|explore|list|popular|latest|trending|discover|home|browse|media)").containsMatchIn(pathLower)) score += 4.0
            if (Regex("(comments?|episode|detail|info|metadata|servers?|resolutions?|health|genres?$|categories$|countries$|tags$|menu|config|banner|cast|actors?|person|people|users?$)").containsMatchIn(pathLower)) score -= 12.0
            // an episode/playlist array is not the catalogue
            val arrayKey = path.lastOrNull { it.toIntOrNull() == null }?.lowercase().orEmpty()
            if (arrayKey in setOf("episodes", "episode", "eps", "playlist", "servers", "sources", "resolutions", "seasons", "tracks", "chapterlist", "chapters", "episodelist", "subtitles", "captions",
                    "genres", "tags", "categories", "cast", "actors", "crew", "comments", "reviews", "languages", "countries", "networks", "production_companies", "videos", "links", "qualities")) score -= 25.0
            if (arrayKey.contains("recommend") || arrayKey.contains("related") || arrayKey.contains("similar")) score -= 15.0
            if (fields.keys.any { it.lowercase() in setOf("embed_url", "episode_embed_id", "embed_id", "episode_number", "chapterindex") }) score -= 10.0
            if (titleKeys.any { it.lowercase() in setOf("english_title", "title", "name", "title_english") }) score += 2.0
            // A catalogue has pictures; a menu, a list of genres or of languages does not
            if (posterKey != null) score += 6.0 else score -= 8.0
            val ps = pageParamOfFull(jl.log)
            if (ps.param != null) score += 6.0
            if (findPath(jl.root, Regex("^(total_pages|totalPages|last_page|lastPage|total_page|pages)$", RegexOption.IGNORE_CASE)) != null) score += 5.0
            if (findPath(jl.root, Regex("^(total_results|totalItems|total_count|totalCount|count|total)$", RegexOption.IGNORE_CASE)) != null) score += 4.0
            if (searchEndpointInfo(jl.log) != null) score -= 30.0
            // The site's front page shows the catalogue; a title page shows its own data
            val from = jl.log.pageUrl
            if (from != null && sameSite(from, host) && pathOf(from).trim('/').isEmpty()) score += 5.0
            if (score < 14.0) continue

            val totalPath = findPath(jl.root, Regex("^(total_pages|totalPages|last_page|lastPage|total_page|totalPage|pages|pageCount|page_count)$", RegexOption.IGNORE_CASE))
            val hasNextPath = findPath(jl.root, Regex("^(has_next|hasNext|has_more|hasMore|hasNextPage|has_next_page)$", RegexOption.IGNORE_CASE))
            val offset = ps.param?.lowercase() in OFFSET_PARAMS
            val step = if (offset) pageSize(jl.log) ?: arr.size() else 1
            val bodyTpl = when {
                jl.log.requestBody.isNullOrBlank() -> null
                ps.inBody && ps.param != null -> templateBody(jl.log) { k, v -> if (k == ps.param && v.toIntOrNull() != null) "{page}" else null }?.let { (t, json) -> t.replace("{pageraw}", "{page}") to json }
                else -> jl.log.requestBody.trim() to jl.log.requestBody.trimStart().startsWith("{")
            }
            val endpoint = ApiEndpoint(
                urlTemplate = listUrlTemplate(jl.log.url, ps.param, ps.inUrl),
                method = if (jl.log.method == "DOM") "GET" else jl.log.method,
                bodyTemplate = bodyTpl?.first,
                bodyIsJson = bodyTpl?.second ?: true
            )
            val spec = ApiItemSpec(path, fields, sample, titleKeys, idKeys, slugKey, urlField, posterKey, yearKey)
            picks += score to ListPick(
                ApiList(
                    endpoint = endpoint, items = spec, itemCount = arr.size(), pageStart = if (offset) 0 else ps.start,
                    pageInUrl = ps.inUrl, pageInBody = ps.inBody, pageParam = ps.param,
                    totalPagesPath = totalPath, hasNextPath = hasNextPath, pageStep = step, label = labelOf(jl, path)
                ), jl.log, jl.root, arr
            )
        }
        val best = picks.maxByOrNull { it.first } ?: return emptyList()
        // The same list on page 1 and page 2 is one list; "genre=action" and "genre=comedy" are two
        val out = LinkedHashMap<String, ListPick>()
        val first = best.second
        fun key(p: ListPick) = p.list.endpoint.method + p.list.endpoint.urlTemplate + p.list.endpoint.bodyTemplate + p.list.items.itemsPath
        out[key(first)] = first
        picks.sortedBy { it.second.log.timestamp }.forEach { (_, p) ->
            val same = p.list.items.titleKeys.first() == first.list.items.titleKeys.first() &&
                (p.list.items.idKeys.firstOrNull() == first.list.items.idKeys.firstOrNull() || p.list.items.slugKey != null && p.list.items.slugKey == first.list.items.slugKey)
            if (same && out.size < 14) out.getOrPut(key(p)) { p }
        }
        // Two rows called "Latest" help nobody: the address says which is which
        val twice = out.values.groupingBy { it.list.label }.eachCount().filterValues { it > 1 }.keys
        val used = HashSet<String>()
        return out.values.map { p ->
            val own = if (p.list.label !in twice) null else pathOf(p.log.url).trim('/').substringAfterLast('/').substringBefore('.').replace(Regex("[-_]"), " ").trim()
                .replaceFirstChar { it.uppercaseChar() }.takeIf { it.length in 2..30 && it.none { c -> c.isDigit() } && it !in used }
            var name = own ?: p.list.label
            var n = 2
            while (!used.add(name)) name = "${p.list.label} ${n++}"
            p.copy(list = p.list.copy(label = name))
        }
    }

    private fun pageSize(l: NetworkLog): Int? =
        (queryParams(l.url).entries.map { it.key to it.value } + bodyFields(l).map { it.first.last() to it.second })
            .firstOrNull { (k, v) -> k.lowercase() in SIZE_PARAMS && v.toIntOrNull() in 1..200 }?.second?.toIntOrNull()

    /** A name for a home section: the row's own title, the filter, or the address. */
    private fun labelOf(jl: JsonLog, path: List<String>): String {
        val row = path.indexOfLast { it.toIntOrNull() != null }
        if (row >= 0) {
            val o = getAt(jl.root, path.take(row + 1))?.takeIf { it.isJsonObject }?.asJsonObject
            o?.let { r -> titleKeysOf(fieldTypes(listOf(r)).first, TITLE_PREFS).firstOrNull()?.let { stringOf(r.get(it)) } }?.takeIf { it.isNotBlank() && it.length < 40 }?.let { return it }
        }
        fun nice(s: String) = decode(s).replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('-', ' ').replace('_', ' ').trim().split(' ').filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
        val generic = setOf("data", "items", "results", "list", "records", "result", "rows", "docs", "content", "movies", "series", "anime", "api", "v1", "v2", "v3", "all", "get", "home", "catalog", "book", "h5-api", "page", "browse", "index", "media", "titles", "filter", "title", "library")
        val filter = (queryParams(jl.log.url).entries.map { it.key to it.value } + bodyFields(jl.log).map { it.first.last() to it.second })
            .filter { (k, v) -> k.lowercase().let { n -> n.contains("genre") || n.contains("categ") || n == "type" || n == "sort" || n == "order" || n.contains("sort") || n == "country" || n == "tag" } && v.length in 3..24 && v.any { it.isLetter() } }
            .map { nice(it.second) }
        val array = path.lastOrNull { it.toIntOrNull() == null }?.takeIf { it.lowercase() !in generic }
        val segment = pathOf(jl.log.url).trim('/').split('/').lastOrNull { it.lowercase() !in generic && it.isNotEmpty() && !it.any { c -> c.isDigit() } }
        val base = array?.let { nice(it) } ?: segment?.let { nice(it) }
        return (listOfNotNull(base) + filter).distinct().take(2).joinToString(" · ").ifBlank {
            pathOf(jl.log.url).trim('/').split('/').lastOrNull { it.lowercase() in setOf("movies", "series", "anime", "home") }?.let { nice(it) } ?: "Latest"
        }.take(40)
    }

    private data class PageSpec(val param: String?, val inUrl: Boolean, val inBody: Boolean, val start: Int)

    /** Finds the pagination parameter in a captured list request: URL path, URL query or POST body. */
    private fun pageParamOfFull(log: NetworkLog): PageSpec {
        // path style: /page/2 or /p/2
        val pathRx = Regex("(/(?:page|p|pg)/)(\\d+)(?=[/?#]|$)", RegexOption.IGNORE_CASE)
        val m = pathRx.find(log.url)
        if (m != null) {
            val n = m.groupValues[2].toIntOrNull() ?: 1
            return PageSpec("page", true, false, if (n <= 0) 0 else 1)
        }
        // query style: ?page=2
        val qp = queryParams(log.url)
        for (p in PAGE_PARAMS) {
            val hit = qp.entries.firstOrNull { it.key.equals(p, true) && it.value.toIntOrNull() != null }
            if (hit != null) {
                val n = hit.value.toIntOrNull() ?: 1
                return PageSpec(hit.key, true, false, if (n <= 0) 0 else 1)
            }
        }
        // POST body
        if (log.method == "POST" && !log.requestBody.isNullOrBlank()) {
            val t = log.requestBody.trim()
            if (t.startsWith("{")) {
                val obj = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { null }
                if (obj != null) {
                    for (p in PAGE_PARAMS) {
                        // also inside {"params": {"page": 1}} and GraphQL's "variables"
                        val hit = bodyFields(log).firstOrNull { it.first.last().equals(p, true) && it.second.toIntOrNull() != null }
                        if (hit != null) return PageSpec(hit.first.last(), false, true, if (hit.second.toInt() <= 0) 0 else 1)
                    }
                }
            } else {
                val form = queryParams("?" + t)
                for (p in PAGE_PARAMS) {
                    val hit = form.entries.firstOrNull { it.key.equals(p, true) && it.value.toIntOrNull() != null }
                    if (hit != null) {
                        val n = hit.value.toIntOrNull() ?: 1
                        return PageSpec(hit.key, false, true, if (n <= 0) 0 else 1)
                    }
                }
            }
        }
        return PageSpec(null, true, false, 1)
    }

    private fun listUrlTemplate(url: String, pageParam: String?, pageInUrl: Boolean): String {
        // No pagination was seen: the API returns everything at once, so the provider slices it.
        if (pageParam == null) return url
        if (!pageInUrl) return url
        // path style: /page/2 or /p/2
        val pathRx = Regex("(/(?:page|p|pg)/)(\\d+)(?=[/?#]|$)", RegexOption.IGNORE_CASE)
        pathRx.find(url)?.let { m ->
            return url.substring(0, m.groups[2]!!.range.first) + "{page}" + url.substring(m.groups[2]!!.range.last + 1)
        }
        // query style: ?page=2 or &p=2
        val qIdx = url.indexOf('?')
        if (qIdx >= 0) {
            val head = url.substring(0, qIdx)
            val hashIdx = url.indexOf('#', qIdx)
            val query = if (hashIdx >= 0) url.substring(qIdx + 1, hashIdx) else url.substring(qIdx + 1)
            val tail = if (hashIdx >= 0) url.substring(hashIdx) else ""
            val parts = query.split('&').map { part ->
                val k = part.substringBefore('=')
                if (decode(k).equals(pageParam, true) && part.contains('=')) "$k={page}" else part
            }
            return head + "?" + parts.joinToString("&") + tail
        }
        return url
    }

    // =================================================================== items / fields

    private fun objectsOf(arr: JsonArray): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        for (i in 0 until minOf(arr.size(), 25)) {
            val e = arr.get(i)
            if (e.isJsonObject) out += e.asJsonObject
        }
        return out
    }

    private fun fieldTypes(objs: List<JsonObject>): Pair<LinkedHashMap<String, String>, LinkedHashMap<String, String>> {
        val fields = LinkedHashMap<String, String>()
        val sample = LinkedHashMap<String, String>()
        for (o in objs) {
            for ((k, v) in o.entrySet()) {
                val t = typeOf(v)
                val prev = fields[k]
                fields[k] = when {
                    prev == null || prev == "Any" -> t
                    prev != t && t != "Any" -> when {
                        setOf(prev, t) == setOf("Int", "Long") -> "Long"
                        setOf(prev, t).all { it in setOf("Int", "Long", "Double") } -> "Double"
                        else -> "String"
                    }
                    else -> prev
                }
                if (k !in sample) {
                    if (v.isJsonPrimitive) sample[k] = v.asJsonPrimitive.asString.take(80)
                    else if (v.isJsonArray) sample[k] = "[array ${v.asJsonArray.size()}]"
                    else if (v.isJsonObject) sample[k] = "{object}"
                }
            }
        }
        addNested(objs, fields, sample)
        return fields to sample
    }

    private fun typeOf(v: JsonElement): String = when {
        v.isJsonNull -> "Any"
        v.isJsonArray -> "Array"
        v.isJsonObject -> "Object"
        v.asJsonPrimitive.isBoolean -> "Boolean"
        v.asJsonPrimitive.isNumber -> {
            val s = v.asJsonPrimitive.asString
            when {
                s.contains('.') || s.contains('e', true) -> "Double"
                (s.toLongOrNull() ?: 0L) > Int.MAX_VALUE || (s.toLongOrNull() ?: 0L) < Int.MIN_VALUE -> "Long"
                else -> "Int"
            }
        }
        else -> "String"
    }

    private fun keyOrder(keys: Collection<String>, prefs: List<String>): List<String> {
        val out = ArrayList<String>()
        for (p in prefs) {
            keys.firstOrNull { it.equals(p, true) && it !in out }?.let { out += it }
        }
        return out
    }

    private fun pickKey(keys: Collection<String>, prefs: List<String>): String? = keyOrder(keys, prefs).firstOrNull()

    /** Exact names first, then names that end in one ("routeId" for "id") - some APIs only have those. */
    private fun keyOrderLoose(keys: Collection<String>, prefs: List<String>): List<String> {
        val out = ArrayList(keyOrder(keys, prefs))
        for (p in prefs) {
            keys.filter { it.lowercase().endsWith(p.lowercase()) && it !in out }.forEach { out += it }
        }
        return out
    }

    private fun titleKeysOf(fields: Map<String, String>, prefs: List<String>): List<String> =
        keyOrder(fields.keys, prefs).filter { fields[it] == "String" }.ifEmpty {
            // {"title": {"english": ..., "romaji": ...}}, {"attributes": {"title": ...}}
            val nested = fields.keys.filter { it.contains('.') && fields[it] == "String" && Regex("(?i)(^|\\.)(titles?|names?)(\\.|$)").containsMatchIn(it) }
            if (nested.isNotEmpty()) return@ifEmpty listOf("english", "en", "title", "name", "userpreferred", "romaji", "original").mapNotNull { w -> nested.firstOrNull { it.substringAfterLast('.').equals(w, true) } }.ifEmpty { nested }.distinct()
            // "shortPlayName", "bookTitle" - but not whose or which name it is
            fields.keys.filter { k ->
                fields[k] == "String" && (k.endsWith("title", true) || k.endsWith("name", true)) &&
                    !Regex("(user|author|categ|genre|channel|studio|country|lang|type|tag|file|actor|nick|class|sub|season|episode|chapter|server|quality)", RegexOption.IGNORE_CASE).containsMatchIn(k)
            }
        }

    /**
     * Values one level down that matter for a list: `title: {english, romaji}`, `images: [{filename}]`,
     * `attributes: {title, slug}`. They are added as "title.english"; the generated code reads such keys too.
     */
    private fun addNested(objs: List<JsonObject>, fields: LinkedHashMap<String, String>, sample: LinkedHashMap<String, String>) {
        fun note(key: String, v: JsonElement) {
            if (!v.isJsonPrimitive || fields.containsKey(key) || fields.size > 120) return
            fields[key] = typeOf(v); sample[key] = v.asString.take(80)
        }
        for (o in objs.take(6)) for ((k, v) in o.entrySet().toList()) {
            val kl = k.lowercase()
            val holder = kl in setOf("title", "titles", "name", "names", "attributes", "images", "image", "poster", "posters", "cover", "covers", "coverimage", "thumbnail", "thumbnails", "artwork", "media", "movie", "series", "show", "anime", "node")
            if (!holder) continue
            if (v.isJsonObject) for ((n, x) in v.asJsonObject.entrySet()) {
                note("$k.$n", x)
                if (x.isJsonObject && Regex("(?i)(title|name|image|poster|cover|jpg|webp)").containsMatchIn(n)) x.asJsonObject.entrySet().take(6).forEach { (m, y) -> note("$k.$n.$m", y) }
            }
            if (v.isJsonArray) v.asJsonArray.firstOrNull { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (n, x) -> note("$k.0.$n", x) }
        }
    }

    private fun posterKeyOf(fields: Map<String, String>, sample: Map<String, String>): String? =
        pickKey(fields.keys, POSTER_PREFS)?.takeIf { fields[it] == "String" } ?: fields.keys.firstOrNull { k ->
            fields[k] == "String" && (Regex("\\.(jpe?g|png|webp|avif)([?!#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(sample[k].orEmpty()) ||
                Regex("(cover|poster|image|thumb)", RegexOption.IGNORE_CASE).containsMatchIn(k) && sample[k]?.contains('/') == true)
        }

    private fun objectSpec(obj: JsonObject, path: List<String>, lookup: Boolean): ApiItemSpec {
        val (fields, sample) = fieldTypes(listOf(obj))
        val titleKeys = titleKeysOf(fields, if (lookup) LOOKUP_TITLE_PREFS else TITLE_PREFS)
        val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
        val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
        val urlField = rootUrlField(fields, sample)
        val posterKey = posterKeyOf(fields, sample)
        val yearKey = pickKey(fields.keys, YEAR_PREFS)?.takeIf { fields[it] in setOf("Int", "Long", "String") }
        return ApiItemSpec(path, fields, sample, titleKeys, idKeys, slugKey, urlField, posterKey, yearKey)
    }

    private fun rootUrlField(fields: LinkedHashMap<String, String>, sample: LinkedHashMap<String, String>): String? =
        URL_FIELDS.firstOrNull { f -> fields[f] == "String" && sample[f]?.let { it.startsWith("http") || it.startsWith("/") } == true }

    private fun looksLikeUrls(root: JsonElement, spec: ApiItemSpec, field: String): Boolean {
        val vals = itemValues(root, spec, field, 8).filter { it.isNotBlank() }
        if (vals.isEmpty()) return false
        return vals.count { it.startsWith("http") || (it.startsWith("/") && it.length > 1) } >= (vals.size + 1) / 2
    }

    private fun objectCandidates(root: JsonElement): List<Pair<List<String>, JsonObject>> {
        val out = ArrayList<Pair<List<String>, JsonObject>>()
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (!el.isJsonObject || depth > 2) return
            val o = el.asJsonObject
            out += path to o
            if (depth == 2) return
            for ((k, v) in o.entrySet()) {
                val kl = k.lowercase()
                if (kl in setOf("related", "recommendations", "comments", "servers", "resolutions", "pagination", "meta", "config", "episodes", "episode", "playlist", "sources", "tracks", "seasons",
                        "qualities", "audio_tracks", "audiotracks", "languages", "subtitles", "captions", "streams", "links", "genres", "tags", "cast", "actors", "user", "similar")) continue
                if (JsonShape.URL_KEY.containsMatchIn(k)) continue
                if (v.isJsonObject) visit(v, path + k, depth + 1)
                // wrapper arrays: {"data":[{"id":...}]} - the first object is the detail object
                if (v.isJsonArray) {
                    val first = v.asJsonArray.firstOrNull { it.isJsonObject } ?: continue
                    val idx = (0 until v.asJsonArray.size()).first { v.asJsonArray.get(it) === first }
                    visit(first, path + k + idx.toString(), depth + 1)
                }
            }
        }
        visit(root, emptyList(), 0)
        return out
    }

    private fun itemValues(root: JsonElement, spec: ApiItemSpec, field: String, limit: Int): List<String> {
        val arr = getAt(root, spec.itemsPath)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until minOf(arr.size(), limit)) {
            val o = arr.get(i).takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val v = o.get(field) ?: (if (field.contains('.')) getAt(o, field.split('.')) else null) ?: continue
            stringOf(v)?.takeIf { it.isNotBlank() }?.let { out += it }
        }
        return out.toList()
    }

    private fun itemIdValues(root: JsonElement, spec: ApiItemSpec, limit: Int): List<String> {
        val out = LinkedHashSet<String>()
        for (k in spec.idKeys) {
            out += itemValues(root, spec, k, limit).filter { it.length >= 2 }
        }
        if (spec.slugKey != null) out += itemValues(root, spec, spec.slugKey, limit).filter { it.length >= 2 }
        return out.toList()
    }

    /** Long id-ish values from every string field of list items (catches latest_episode_id etc.). */
    private fun allItemValueTokens(root: JsonElement, spec: ApiItemSpec, limit: Int): List<String> {
        val arr = getAt(root, spec.itemsPath)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until minOf(arr.size(), limit)) {
            val o = arr.get(i).takeIf { it.isJsonObject }?.asJsonObject ?: continue
            for ((k, v) in o.entrySet()) {
                val s = stringOf(v) ?: continue
                if (s.length >= 8 && s.length <= 128 && s.none { it.isWhitespace() } && (s.count { it.isDigit() } >= 3 || s.contains('-')) && !s.contains('/') && !s.contains(':')) {
                    if (k.lowercase().let { it.contains("id") || it.contains("hash") || it == "uuid" || it.contains("slug") }) out += s
                }
            }
        }
        return out.toList()
    }

    // =================================================================== episodes

    /**
     * The objects at [path]. "*" stands for every element of an array or object, which is how
     * episodes grouped by season are addressed: seasons, *, episodes.
     */
    private fun collect(root: JsonElement, path: List<String>): List<JsonObject> {
        var level = listOf(root)
        for (key in path) level = level.flatMap { e ->
            when {
                key == "*" && e.isJsonArray -> e.asJsonArray.toList()
                key == "*" && e.isJsonObject -> e.asJsonObject.entrySet().map { it.value }
                else -> listOfNotNull(getAt(e, listOf(key)))
            }
        }
        return level.flatMap { if (it.isJsonArray) it.asJsonArray.toList() else listOf(it) }.filter { it.isJsonObject }.map { it.asJsonObject }
    }

    private fun findEpisodeArray(root: JsonElement): EpArray? {
        var best: EpArray? = null
        var bestScore = -1.0
        fun consider(path: List<String>, name: String) {
            val objs = collect(root, path).take(60)
            if (objs.isEmpty()) return
            val total = collect(root, path).size
            val (fields, _) = fieldTypes(objs)
            val last = name.lowercase()
            val nameHint = last.contains("episode") || last.contains("playlist") || last.contains("chapter") || last == "ep_list" || last == "eplist" || last == "eps"
            val idKeys = keyOrderLoose(fields.keys, EPISODE_ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
            val numKeys = keyOrder(fields.keys, EPISODE_NUMBER_PREFS).filter { fields[it] in setOf("String", "Int", "Long", "Double") }
            val titleKeys = keyOrder(fields.keys, EPISODE_TITLE_PREFS).filter { fields[it] == "String" }
            val thumbKey = pickKey(fields.keys, EPISODE_THUMB_PREFS)?.takeIf { fields[it] == "String" }
            val looksEp = nameHint || numKeys.any { it.contains("ep", true) || it.equals("number", true) || it.contains("chapter", true) } && idKeys.isNotEmpty()
            if (!looksEp || idKeys.isEmpty() && numKeys.isEmpty()) return
            var score = total.toDouble().coerceAtMost(50.0)
            if (nameHint) score += 20.0
            if (numKeys.isNotEmpty()) score += 10.0
            if (path.contains("*")) score += 3.0 // all seasons rather than the first one
            if (score > bestScore) {
                bestScore = score
                val arr = JsonArray().apply { collect(root, path).forEach { add(it) } }
                best = EpArray(path, arr, idKeys, numKeys, titleKeys, thumbKey)
            }
        }
        val skip = setOf("related", "recommendations", "similar", "comments", "servers", "resolutions", "genres", "tags", "cast", "actors")
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (depth > 4 || !el.isJsonObject) return
            for ((k, v) in el.asJsonObject.entrySet()) {
                val kl = k.lowercase()
                if (kl in skip || kl.contains("recommend") || kl.contains("related")) continue
                val p = path + k
                when {
                    v.isJsonArray -> {
                        val objs = objectsOf(v.asJsonArray)
                        // [{season: 1, episodes: [...]}, ...]
                        val inner = objs.firstOrNull()?.entrySet()?.firstOrNull { (n, x) -> x.isJsonArray && x.asJsonArray.any { it.isJsonObject } && n.lowercase().let { it.contains("episode") || it.contains("chapter") || it == "eps" || it == "list" || it == "items" } }?.key
                        if (inner != null) consider(p + "*" + inner, inner)
                        else {
                            if (!kl.contains("season")) consider(p, k)
                            if (objs.size == 1) visit(objs[0], p + "0", depth + 1) // {"data": [{ the title }]}
                        }
                    }
                    v.isJsonObject -> {
                        val o = v.asJsonObject
                        // {"1": [...], "2": [...]} - one array per season
                        if (o.size() > 0 && o.entrySet().all { (n, x) -> Regex("(?i)(season[ _-]?|s)?\\d{1,2}").matches(n) && x.isJsonArray }) consider(p + "*", if (kl.contains("season")) "episodes" else k)
                        else visit(v, p, depth + 1)
                    }
                }
            }
        }
        if (root.isJsonArray) { if (objectsOf(root.asJsonArray).isNotEmpty()) consider(emptyList(), "") }
        else visit(root, emptyList(), 0)
        return best
    }

    // =================================================================== search

    /** What a person types, as opposed to a GraphQL query or a number. */
    private fun isQueryText(v: String) = v.isNotBlank() && v.length < 100 && !v.contains('{') && !v.contains('\n') && v.any { it.isLetter() }

    private fun searchEndpointInfo(l: NetworkLog): Triple<String, String, String>? {
        // (param name, where (url/body), what was searched for)
        val path = pathOf(l.url)
        val params = queryParams(l.url)
        val strong = params.entries.firstOrNull { it.key.lowercase() in SEARCH_PARAMS && isQueryText(it.value) }
        if (strong != null) return Triple(strong.key, "url", strong.value)
        if (l.method == "POST" && !l.requestBody.isNullOrBlank()) {
            val t = l.requestBody.trim()
            if (t.startsWith("{")) {
                // also inside {"params": {"keyword": ...}} and GraphQL's "variables"
                val hit = bodyFields(l).firstOrNull { (k, v) -> k.last().lowercase() in SEARCH_PARAMS && isQueryText(v) }
                if (hit != null) return Triple(hit.first.last(), "json", hit.second)
            } else {
                val form = queryParams("?" + t)
                val hit = form.entries.firstOrNull { it.key.lowercase() in SEARCH_PARAMS && it.value.isNotBlank() }
                if (hit != null) return Triple(hit.key, "form", hit.value)
            }
        }
        if (path.contains("search", true) || path.contains("find", true)) {
            // path-style /search/<term>
            val m = Regex("/(?:search|find)/([^/?#]+)", RegexOption.IGNORE_CASE).find(l.url)
            if (m != null) return Triple("", "path", decode(m.groupValues[1]))
        }
        return null
    }

    private fun detectSearch(logs: List<JsonLog>, host: String, list: ApiList): ApiSearch? {
        var best: Pair<Double, ApiSearch>? = null
        for (jl in logs) {
            val l = jl.log
            if (l.method !in setOf("GET", "POST")) continue
            val info = searchEndpointInfo(l) ?: continue
            val (param, where, words) = info
            val shape = JsonShape.analyze(l.responseBody) ?: continue
            val arr = getAt(jl.root, shape.path)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            val objs = objectsOf(arr)
            if (objs.isEmpty()) continue
            val (fields, sample) = fieldTypes(objs)
            val titleKeys = titleKeysOf(fields, TITLE_PREFS)
            val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
            if (titleKeys.isEmpty() || (idKeys.isEmpty() && fields.keys.none { it.equals("slug", true) })) continue
            val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
            val posterKey = posterKeyOf(fields, sample)
            val yearKey = pickKey(fields.keys, YEAR_PREFS)?.takeIf { fields[it] in setOf("Int", "Long", "String") }
            val spec = ApiItemSpec(shape.path, fields, sample, titleKeys, idKeys, slugKey, null, posterKey, yearKey)
            // Lists next to this one that hold the same kind of objects (or nothing this time)
            val parent = shape.path.dropLast(1).let { getAt(jl.root, it) }?.takeIf { it.isJsonObject && shape.path.isNotEmpty() }?.asJsonObject
            val grouped = parent != null && parent.entrySet().count { (k, v) ->
                v.isJsonArray && !Regex("(?i)(genre|tag|categor|filter|facet|suggest|error|people|person|actor|cast)").containsMatchIn(k) &&
                    (v.asJsonArray.size() == 0 || objectsOf(v.asJsonArray).firstOrNull()?.has(titleKeys.first().substringBefore('.')) == true)
            } >= 2

            var score = minOf(arr.size(), 20).toDouble()
            if (inScope(l, host)) score += 8.0
            if (pathOf(l.url).contains("search", true) || pathOf(l.url).contains("find", true)) score += 5.0
            if (param in SEARCH_PARAMS) score += 4.0
            // Advertisers are told what was searched for as well, but answer with shoes
            val named = objs.count { o -> titleKeys.any { k -> SearchWords.mentions(stringOf(o.get(k) ?: getAt(o, k.split('.'))), words) > 0 } }
            score += if (named > 0) 8.0 * named / objs.size + 2.0 else if (sameFields(fields, list.items.fields)) 0.0 else -10.0
            if (score <= 10.0) continue

            val urlTpl: String
            val bodyTpl: String?
            val bodyIsJson: Boolean
            val jsonTpl = if (where == "json") templateBody(l) { k, v -> if (k == param && isQueryText(v)) "{query}" else null } else null
            if (where == "json" && jsonTpl == null) continue
            when (where) {
                "url" -> {
                    val rawVal = decode(queryParams(l.url).entries.firstOrNull { it.key.equals(param, true) }?.value ?: "")
                    urlTpl = replaceQueryParam(l.url, param, "{query}")
                    bodyTpl = null
                    bodyIsJson = true
                }
                "json" -> {
                    urlTpl = l.url
                    bodyTpl = jsonTpl!!.first
                    bodyIsJson = true
                }
                "form" -> {
                    urlTpl = l.url
                    val body = l.requestBody ?: ""
                    val parts = body.split('&').map { p ->
                        val k = p.substringBefore('=')
                        if (decode(k).equals(param, true)) "$k={query}" else p
                    }
                    bodyTpl = parts.joinToString("&")
                    bodyIsJson = false
                }
                else -> {
                    // path style
                    val m = Regex("/(search|find)/([^/?#]+)", RegexOption.IGNORE_CASE).find(l.url) ?: continue
                    val start = m.groups[2]!!.range.first
                    val end = m.groups[2]!!.range.last + 1
                    urlTpl = l.url.substring(0, start) + "{query}.enc()" + l.url.substring(end) // fixed below
                    // store plain token; codegen URL-encodes {query} automatically
                    val plain = l.url.substring(0, start) + "{query}" + l.url.substring(end)
                    val endpoint = ApiEndpoint(plain, l.method, null, true)
                    val same = sameFields(fields, list.items.fields)
                    val cand = score to ApiSearch(endpoint, spec, same, grouped)
                    if (best == null || score > best.first) best = cand
                    continue
                }
            }
            val endpoint = ApiEndpoint(urlTpl, l.method, bodyTpl, bodyIsJson)
            val same = sameFields(fields, list.items.fields)
            val cand = score to ApiSearch(endpoint, spec, same, grouped)
            if (best == null || score > best.first) best = cand
        }
        return best?.second
    }

    private fun sameFields(a: Map<String, String>, b: Map<String, String>): Boolean {
        val ak = a.keys.filter { it in b.keys }
        return ak.size >= maxOf(3, minOf(a.size, b.size) / 2)
    }

    private fun replaceQueryParam(url: String, param: String, token: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val h = url.indexOf('#', q)
        val query = if (h >= 0) url.substring(q + 1, h) else url.substring(q + 1)
        val tail = if (h >= 0) url.substring(h) else ""
        val parts = query.split('&').map { p ->
            val k = p.substringBefore('=')
            if (decode(k).equals(param, true)) "$k=$token" else p
        }
        return url.substring(0, q) + "?" + parts.joinToString("&") + tail
    }

    // =================================================================== stream pipeline

    // =================================================================== embed chain

    /**
     * Episode object -> embed page URL -> player id in the page -> player JSON.
     * Only follows a page that was actually captured, so nothing is invented.
     */
    private fun detectEmbed(logs: List<NetworkLog>, epRoot: JsonElement, epPath: List<String>): ApiEmbed? {
        val arr = getAt(epRoot, epPath)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val sample = objectsOf(arr).firstOrNull() ?: return null
        val fields = ArrayList<Pair<List<String>, String>>()
        fun add(path: List<String>, v: JsonElement) {
            if (!v.isJsonPrimitive || !v.asJsonPrimitive.isString) return
            val s = v.asString
            if (s.startsWith("http")) fields += path to s
        }
        for ((k, v) in sample.entrySet()) {
            add(listOf(k), v)
            if (v.isJsonObject) for ((k2, v2) in v.asJsonObject.entrySet()) add(listOf(k, k2), v2)
        }
        for ((field, embedUrl) in fields) {
            val pageLog = logs.firstOrNull { l ->
                l.responseBody != null && l.kind == LogKind.DOC &&
                    (l.url == embedUrl || (hostOf(l.url) == hostOf(embedUrl) && pathOf(l.url) == pathOf(embedUrl)))
            } ?: continue
            val body = pageLog.responseBody ?: continue
            val idMatch = Regex("""([\w-]*id[\w-]*)=["'](\d{3,})["']""", RegexOption.IGNORE_CASE).find(body) ?: continue
            val attr = idMatch.groupValues[1]
            val pid = idMatch.groupValues[2]
            val srcLog = logs.firstOrNull { l ->
                l.kind == LogKind.XHR && l.responseBody != null && tokenInUrl(l.url, pid) &&
                    parseJson(l.responseBody)?.let { r ->
                        r.isJsonObject && r.asJsonObject.entrySet().any { (k, _) ->
                            k.lowercase() in setOf("enc", "file", "sources", "tracks")
                        }
                    } == true
            } ?: continue
            val root = parseJson(srcLog.responseBody!!)?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val tracksPath = findPath(root, Regex("^tracks$", RegexOption.IGNORE_CASE))
            val encKey = root.keySet().firstOrNull { it.equals("enc", true) }
            val referer = logs.firstOrNull { l ->
                l.kind == LogKind.STREAM && l.url.lowercase().contains(".m3u8") && l.header("Referer") != null
            }?.header("Referer")
            return ApiEmbed(
                embedField = field,
                playerIdAttr = attr,
                sources = ApiEndpoint(cleanTemplate(srcLog.url, listOf(pid)), srcLog.method),
                tracksPath = tracksPath,
                encKey = encKey,
                referer = referer
            )
        }
        return null
    }

    // =================================================================== stream pipeline

    /** The playback requests, the likeliest first, with the captured calls they were read from. */
    private fun detectStreams(logs: List<NetworkLog>, host: String, idTokens: List<String>, episodeTokens: Set<String>, titleTokens: Set<String>, notes: MutableList<String>): List<Pair<ApiStream, NetworkLog>> {
        val candidates = logs.filter { l ->
            l.method in setOf("POST", "GET") && l.kind == LogKind.XHR && l.responseCode in 200..299 &&
                l.responseBody != null && l.responseBody.length <= MAX_JSON_BODY &&
                inScope(l, host) && !NOISE_PATH.containsMatchIn(pathOf(l.url)) && searchEndpointInfo(l) == null
        }
        val played = logs.filter { it.kind == LogKind.STREAM || it.kind == LogKind.MEDIA }.map { it.url.substringBefore('?') }.toSet() - SiteAnalyzer.adVideos(logs)
        val frames = openedFrames(logs)
        val found = ArrayList<Pair<Double, Pair<ApiStream, NetworkLog>>>()
        for (l in candidates) {
            val root = parseJson(l.responseBody) ?: continue
            val streamPath = findStreamUrlPath(root) ?: findEmbedPath(root, frames) ?: continue
            val streamValue = stringOf(getAt(root, streamPath)) ?: continue
            val real = streamValue.substringBefore('?').let { it in played || it.trimEnd('/') in frames }
            if (!real && !looksPlayable(streamValue)) continue
            val pathLower = pathOf(l.url).lowercase()
            val tokens = requestTokens(l)
            var score = 6.0
            if (real) score += 10.0 // this very address was opened afterwards
            if (Regex("(start|play|resolve|source|stream|link|watch|download|episode|server|video|embed)").containsMatchIn(pathLower)) score += 4.0
            if (streamPath.any { it.lowercase().let { k -> k.contains("stream") || k.contains("url") || k.contains("source") || k.contains("file") || k.contains("playlist") || k.contains("link") || k.contains("m3u8") || k.contains("hls") } }) score += 4.0
            if (l.method == "POST") score += 1.0
            if (tokens.any { it in episodeTokens }) score += 5.0 else if (tokens.any { it in idTokens }) score += 3.0
            // A list or a title page that happens to hold a trailer is not the player
            if (JsonShape.analyze(l.responseBody)?.let { it.itemCount >= 8 && it.posterKey != null } == true) score -= 12.0
            if (tokens.isEmpty()) score -= 6.0
            if (score < 9.0) continue

            val ctxTokens = (contextTokensOf(l) + idTokens).filter { it.length >= 3 }.distinct()
            val bodyInfo = buildStartBody(l, ctxTokens)
            var startUrl = cleanTemplate(l.url, ctxTokens)
            var body = bodyInfo.template
            var byNumber = false
            // "/stream/123/1/5": the title's id, the season and the episode
            if (tokens.none { it in episodeTokens }) {
                val at = startUrl.indexOf("{id}")
                if (at >= 0) numberTail(startUrl.substring(at + 4))?.let { startUrl = startUrl.substring(0, at + 4) + it; byNumber = true }
                else if (body != null) {
                    val t = templateBody(l) { k, v -> numberToken(k, v) ?: if (v in ctxTokens) "{id}" else null }
                    if (t != null && t.first.contains("{e")) { body = t.first; byNumber = true }
                }
            }
            // "/watch/<title>?e=<episode>" names both
            var withTitle = false
            if (!byNumber && startUrl.contains("{id}") && tokens.any { it in episodeTokens }) {
                titleTokens.filter { it.length >= 3 && it in tokens }.sortedByDescending { it.length }.firstOrNull { tokenInUrl(startUrl, it) }?.let { startUrl = startUrl.replaceFirst(it, "{t}"); withTitle = true }
            }
            val meta = if (bodyInfo.server != null || bodyInfo.quality != null) findMetadata(logs, l, host) else null
            found += score to (ApiStream(
                metadata = meta?.let { m -> ApiEndpoint(cleanTemplate(m.log.url, ctxTokens), "GET") },
                metadataServersPath = meta?.serversPath,
                metadataServerUrlKey = meta?.serverUrlKey,
                metadataQualitiesPath = meta?.qualitiesPath,
                metadataQualityKey = meta?.qualityKey,
                start = ApiEndpoint(startUrl, l.method, body, bodyInfo.isJson),
                streamUrlPath = streamPath,
                imageWrapped = isImageWrapped(streamValue, logs),
                defaultQuality = bodyInfo.quality.orEmpty(),
                defaultServer = bodyInfo.server,
                defaultAudioIndex = bodyInfo.audio,
                startBodyTemplate = body,
                startBodyIsJson = bodyInfo.isJson,
                sampleUrl = streamValue,
                subtitlesPath = findSubtitles(root),
                byNumber = byNumber,
                withTitle = withTitle
            ) to l)
        }
        // The request for an episode says more than the one for a movie, whichever came first
        return found.sortedByDescending { it.first + (if (it.second.first.byNumber || it.second.first.withTitle) 1.5 else 0.0) }.map { it.second }
    }

    /** "{s}" or "{e}" for a body field that holds a season or episode number. */
    private fun numberToken(key: String, value: String): String? {
        if ((value.toIntOrNull() ?: return null) !in 0..3000) return null
        val k = key.lowercase()
        return when {
            k == "s" || k.contains("season") -> "{s}"
            k == "e" || k == "ep" || k == "no" || k.contains("episode") && !k.endsWith("id") || k.contains("chapter") && !k.endsWith("id") -> "{e}"
            else -> null
        }
    }

    /** The rest of an address after the id with its season and episode replaced; null without numbers. */
    fun numberTail(tail: String): String? {
        val named = Regex("([?&/])(s|season|season_number)([=/])(\\d{1,3})(.*?[&/?])(e|ep|episode|episode_number)([=/])(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE).find(tail)
        if (named != null) return tail.replaceRange(named.groups[8]!!.range, "{e}").replaceRange(named.groups[4]!!.range, "{s}")
        Regex("([?&/])(e|ep|episode|episode_number)([=/])(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE).find(tail)?.let { return tail.replaceRange(it.groups[4]!!.range, "{e}") }
        val path = tail.substringBefore('?')
        val numbers = Regex("(?<![\\w%])\\d{1,4}(?!\\w)").findAll(path).toList()
        return when (numbers.size) {
            0 -> null
            1 -> tail.replaceRange(numbers[0].range, "{e}")
            else -> tail.replaceRange(numbers[1].range, "{e}").replaceRange(numbers[0].range, "{s}")
        }
    }

    private fun findSubtitles(root: JsonElement): List<String>? {
        var found: List<String>? = null
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (found != null || depth > 5) return
            when {
                el.isJsonObject -> el.asJsonObject.entrySet().forEach { (k, v) -> visit(v, path + k, depth + 1) }
                el.isJsonArray -> {
                    val key = path.lastOrNull { it.toIntOrNull() == null }.orEmpty()
                    val objs = objectsOf(el.asJsonArray)
                    val file = objs.any { o -> o.entrySet().any { (_, v) -> stringOf(v)?.let { s -> s.contains('/') && Regex("\\.(vtt|srt|ass)([?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(s) } == true } }
                    if (file || objs.isNotEmpty() && Regex("(subtitle|caption|^subs?$)", RegexOption.IGNORE_CASE).containsMatchIn(key)) { found = path; return }
                    objs.take(3).forEachIndexed { i, o -> visit(o, path + i.toString(), depth + 1) }
                }
            }
        }
        visit(root, emptyList(), 0)
        return found
    }

    private fun openedFrames(logs: List<NetworkLog>): Set<String> =
        logs.filter { (it.kind == LogKind.DOC || it.kind == LogKind.DOM) && !it.isMainFrame }.map { it.url.substringBefore('?').trimEnd('/') }.toSet()

    /** An address in the answer that was then opened as an embedded page. */
    private fun findEmbedPath(root: JsonElement, frames: Set<String>): List<String>? {
        var found: List<String>? = null
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (found != null || depth > 6) return
            when {
                el.isJsonObject -> el.asJsonObject.entrySet().forEach { (k, v) -> visit(v, path + k, depth + 1) }
                el.isJsonArray -> el.asJsonArray.take(12).forEachIndexed { i, v -> visit(v, path + i.toString(), depth + 1) }
                else -> stringOf(el)?.let { s ->
                    if ((s.startsWith("http") || s.startsWith("//")) && frames.any { it.substringAfter("//") == s.substringAfter("//").substringBefore('?').trimEnd('/') }) found = path
                }
            }
        }
        visit(root, emptyList(), 0)
        return found
    }

    // ------------------------------------------------------------------ requests

    /** Id-like values a request was made with, in its address or its body. */
    private fun requestTokens(l: NetworkLog): List<String> =
        (uriTokens(l.url) + bodyFields(l).filter { (k, v) ->
            looksLikeIdValue(v) && !v.contains(' ') && k.last().lowercase() !in SIZE_PARAMS && k.last().lowercase() !in PAGE_PARAMS
        }.map { it.second }).distinct()

    /** The request as a template: `{id}` where one of [tokens] (or something that looks like an id) was. */
    private fun endpointFor(l: NetworkLog, tokens: List<String>): ApiEndpoint {
        val method = if (l.method == "DOM") "GET" else l.method
        val url = cleanTemplate(l.url, tokens)
        val raw = l.requestBody?.trim()?.takeIf { it.isNotEmpty() && method == "POST" }
        if (raw == null || url.contains("{id}")) return ApiEndpoint(url, method, raw, raw?.startsWith("{") ?: true)
        val known = tokens.toSet()
        val t = templateBody(l) { _, v -> if (v in known && v.length >= 2) "{id}" else null }
            ?: templateBody(l) { k, v -> if ((k.equals("slug", true) || k.endsWith("id", true) || k.equals("key", true)) && looksLikeIdValue(v)) "{id}" else null }
        return ApiEndpoint(url, method, t?.first ?: raw, t?.second ?: raw.startsWith("{"))
    }

    /** The same request with `{s}` for the season, when it asks for one season. */
    private fun seasonTemplate(e: ApiEndpoint): ApiEndpoint? {
        val rx = Regex("(/seasons?/|[?&](?:season|season_number|seasonNumber|s)=)(\\d{1,3})(?=[/?&#]|$)", RegexOption.IGNORE_CASE)
        rx.find(e.urlTemplate)?.let { return e.copy(urlTemplate = e.urlTemplate.replaceRange(it.groups[2]!!.range, "{s}")) }
        val body = e.bodyTemplate ?: return null
        Regex("\"(?:season|season_number|seasonNumber)\"\\s*:\\s*\"?(\\d{1,3})").find(body)?.let { return e.copy(bodyTemplate = body.replaceRange(it.groups[1]!!.range, "{s}")) }
        return null
    }

    private fun findPathTo(root: JsonElement, name: Regex, ok: (JsonElement) -> Boolean): List<String>? {
        if (!root.isJsonObject) return null
        root.asJsonObject.entrySet().firstOrNull { (k, v) -> name.matches(k) && ok(v) }?.let { return listOf(it.key) }
        for ((k, v) in root.asJsonObject.entrySet()) if (v.isJsonObject) v.asJsonObject.entrySet().firstOrNull { (n, x) -> name.matches(n) && ok(x) }?.let { return listOf(k, it.key) }
        return null
    }

    private data class MetaPick(
        val log: NetworkLog,
        val serversPath: List<String>?,
        val serverUrlKey: String?,
        val qualitiesPath: List<String>?,
        val qualityKey: String?
    )

    private fun findMetadata(logs: List<NetworkLog>, start: NetworkLog, host: String): MetaPick? {
        val startPath = pathOf(start.url).trim('/').split('/').filter { it.isNotEmpty() }
        var best: Pair<Double, MetaPick>? = null
        for (l in logs) {
            if (l.method != "GET" || l.kind != LogKind.XHR || l.responseBody == null || l.responseCode !in 200..299) continue
            if (!inScope(l, host)) continue
            val root = parseJson(l.responseBody) as? JsonObject ?: continue
            val servers = findArrayByKey(root, Regex("^(servers?|mirrors?|sources?|hosts?)$", RegexOption.IGNORE_CASE), depth = 2) ?: findArrayByKey(root, Regex("(server|mirror)", RegexOption.IGNORE_CASE), depth = 2)
            val qualities = findArrayByKey(root, Regex("(qualit|resolution)", RegexOption.IGNORE_CASE), depth = 2)
            if (servers == null && qualities == null) continue
            var score = 3.0
            val lp = pathOf(l.url).trim('/').split('/').filter { it.isNotEmpty() }
            val common = startPath.zip(lp).takeWhile { it.first == it.second }.size
            score += common * 2.0
            if (Regex("(metadata|info|config|manifest|options)", RegexOption.IGNORE_CASE).containsMatchIn(pathOf(l.url))) score += 5.0
            if (servers != null) {
                val sample = objectsOf(servers.second)
                val urlKey = sample.firstOrNull()?.let { o ->
                    keyOrder(o.keySet(), listOf("url", "host", "link", "domain", "address", "endpoint", "base_url", "src"))
                        .firstOrNull { k -> o.get(k)?.isJsonPrimitive == true && stringOf(o.get(k))?.startsWith("http") == true }
                }
                if (urlKey != null) score += 4.0
            }
            if (qualities != null) {
                val sample = objectsOf(qualities.second)
                val qKey = sample.firstOrNull()?.let { o ->
                    keyOrder(o.keySet(), listOf("quality", "label", "resolution", "name", "height", "value"))
                        .firstOrNull { k -> o.get(k)?.isJsonPrimitive == true }
                }
                if (qKey != null) score += 3.0
            }
            if (score > (best?.first ?: 0.0)) {
                val serverObjs = servers?.second?.let { objectsOf(it) }
                val urlKey = serverObjs?.firstOrNull()?.let { o ->
                    keyOrder(o.keySet(), listOf("url", "host", "link", "domain", "address", "endpoint", "base_url", "src"))
                        .firstOrNull { k -> o.get(k)?.isJsonPrimitive == true && stringOf(o.get(k))?.startsWith("http") == true }
                }
                val qKey = qualities?.second?.let { objectsOf(it) }?.firstOrNull()?.let { o ->
                    keyOrder(o.keySet(), listOf("quality", "label", "resolution", "name", "height", "value"))
                        .firstOrNull { k -> o.get(k)?.isJsonPrimitive == true }
                }
                best = score to MetaPick(l, servers?.first, urlKey, qualities?.first, qKey)
            }
        }
        return best?.second
    }

    private fun findArrayByKey(obj: JsonObject, keyPattern: Regex, depth: Int): Pair<List<String>, JsonArray>? {
        fun visit(el: JsonElement, path: List<String>, d: Int): Pair<List<String>, JsonArray>? {
            if (d > depth || !el.isJsonObject) return null
            for ((k, v) in el.asJsonObject.entrySet()) {
                val p = path + k
                if (v.isJsonArray) {
                    if (keyPattern.containsMatchIn(k)) {
                        val arr = v.asJsonArray
                        if (arr.size() > 0 && arr.get(0).isJsonObject) return p to arr
                    }
                }
            }
            for ((k, v) in el.asJsonObject.entrySet()) {
                if (v.isJsonObject) visit(v, path + k, d + 1)?.let { return it }
            }
            return null
        }
        return visit(obj, emptyList(), 0)
    }

    private class StartBody(val template: String?, val isJson: Boolean, val quality: String?, val server: String?, val audio: Int)

    /** The body of the playback request with tokens for what changes from title to title. */
    private fun buildStartBody(l: NetworkLog, ctxTokens: List<String>): StartBody {
        val raw = l.requestBody?.trim()?.takeIf { it.isNotEmpty() } ?: return StartBody(null, true, null, null, 0)
        var quality: String? = null
        var server: String? = null
        var audio = 0
        val known = ctxTokens.toSet()
        val t = templateBody(l) { k, v ->
            val kl = k.lowercase()
            when {
                (kl.contains("id") || kl.contains("episode") || kl.contains("hash") || kl.contains("slug") || kl.contains("code") || kl.contains("key")) && v.length >= 3 && v in known -> "{i}"
                kl.contains("quality") || kl.contains("resolution") || kl == "res" || kl == "q" -> { quality = v.ifBlank { "1080p" }; "{q}" }
                kl.contains("audio") || kl.contains("dub") -> { audio = v.toIntOrNull() ?: 0; if (v.toIntOrNull() != null) "{a}" else null }
                kl.contains("server") || kl.contains("mirror") -> { server = v; "{s}" }
                else -> null
            }
        }
        return StartBody(t?.first ?: raw, t?.second ?: raw.startsWith("{"), quality, server, audio)
    }

    private val MEDIA_FILE = Regex("\\.(m3u8|mpd|mp4|mkv|webm)(?![a-z0-9])", RegexOption.IGNORE_CASE)

    /** Path to the most stream-like address. With [strict] only real media files count. */
    private fun findStreamUrlPath(root: JsonElement, strict: Boolean = false): List<String>? {
        var best: Pair<List<String>, Int>? = null
        fun leaf(path: List<String>, value: String) {
            val s = value.trim()
            if (!(s.startsWith("http://") || s.startsWith("https://") || s.startsWith("//") || s.startsWith("/") && MEDIA_FILE.containsMatchIn(s))) return
            if (strict && !MEDIA_FILE.containsMatchIn(s.substringBefore('?'))) return
            if (Regex("\\.(vtt|srt|ass|css|js|json|html?)([?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(s)) return
            val kl = path.lastOrNull { it.toIntOrNull() == null }?.lowercase().orEmpty()
            val all = path.joinToString(".").lowercase()
            var sc = 1
            if (Regex("(stream|playlist|m3u8|hls|dash|mpd)").containsMatchIn(kl)) sc += 6
            else if (Regex("(url|source|file|link|src|video|media|mp4|play)").containsMatchIn(kl)) sc += 4
            if (MEDIA_FILE.containsMatchIn(s)) sc += 5 else if (looksPlayable(s)) sc += 3
            if (Regex("(image|poster|thumb|cover|avatar|icon|logo|banner|still)").containsMatchIn(kl)) sc -= 7
            if (Regex("(trailer|preview|teaser|subtitle|caption|track|intro|outro)").containsMatchIn(all)) sc -= 7
            if (best == null || sc > best!!.second) best = path to sc
        }
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (depth > 6) return
            when {
                el.isJsonObject -> el.asJsonObject.entrySet().forEach { (k, v) -> visit(v, path + k, depth + 1) }
                el.isJsonArray -> el.asJsonArray.take(3).forEachIndexed { i, v -> visit(v, path + i.toString(), depth + 1) }
                el.isJsonPrimitive && el.asJsonPrimitive.isString -> leaf(path, el.asString)
            }
        }
        visit(root, emptyList(), 0)
        return best?.takeIf { it.second >= 4 }?.first
    }

    private fun looksPlayable(url: String): Boolean {
        val u = url.lowercase()
        return u.contains(".m3u8") || u.contains(".mp4") || u.contains(".mkv") || u.contains(".webm") ||
            u.contains(".ts") || u.contains(".m4s") || u.contains(".mpd") ||
            u.contains("/hls/") || u.contains("/streams/") || u.contains("/playlist") || u.contains("/master") ||
            u.contains("/manifest") || u.contains("/dash/") || u.contains("/video/") || u.contains("/stream") ||
            u.contains("index.m3u") || u.contains("video.mp4") || u.contains("/media/") ||
            u.endsWith(".png") || u.endsWith(".jpg") || u.endsWith(".jpeg")
    }

    /** Playlists or segments that pretend to be pictures and so need the localhost proxy. */
    private fun isImageWrapped(streamUrl: String, logs: List<NetworkLog>): Boolean {
        fun picture(url: String) = Regex("\\.(png|jpe?g|webp|gif|bmp)$", RegexOption.IGNORE_CASE).containsMatchIn(url.substringBefore('?').substringBefore('#'))
        if (picture(streamUrl)) return true
        return logs.any { l ->
            val b = l.responseBody ?: return@any false
            if (!sameHost(l.url, streamUrl)) return@any false
            // A playlist with a PNG header in front, or a normal one whose pieces are named .png/.jpg
            b.startsWith("\u0089PNG") && b.contains("#EXTM3U") || b.contains("#EXTINF") && b.lines().any { !it.startsWith("#") && it.isNotBlank() && picture(it.trim()) }
        }
    }

    // =================================================================== URL / page helpers

    private fun pageUrls(logs: List<NetworkLog>, host: String): List<String> {
        val out = LinkedHashSet<String>()
        for (l in logs.sortedBy { it.timestamp }) {
            if (!sameSite(l.url, host)) continue
            if (l.kind == LogKind.DOC && l.responseBody != null && !l.responseBody.startsWith("[bot challenge")) out += l.url
            if (l.kind == LogKind.DOM) out += l.url
            if (!l.pageUrl.isNullOrBlank() && sameSite(l.pageUrl, host)) out += l.pageUrl
        }
        return out.toList()
    }

    /**
     * The page that triggered an API request (captured `pageUrl`) is the most reliable source for
     * the card link: replace the id token seen in the API call with `{id}`.
     */
    private fun templateFromPageUrl(pageUrl: String?, tokens: List<String>, host: String): String? {
        if (pageUrl.isNullOrBlank() || !sameSite(pageUrl, host)) return null
        var t = pageUrl.substringBefore('#')
        val path = pathOf(t).lowercase()
        if (path.trim('/').isEmpty()) return null
        if (Regex("(login|register|signin|signup|search|genre|genres|category|categories|filter|tag|tags|about|contact|dmca|privacy|terms|rss|sitemap)").containsMatchIn(path)) return null
        val sorted = tokens.filter { it.length >= 3 && !it.contains('/') && !it.contains(':') }.distinct().sortedByDescending { it.length }
        for (tok in sorted) {
            if (tokenInUrl(t, tok)) return t.replaceFirst(tok, "{id}")
        }
        return null
    }

    private data class PageTpl(val template: String, val idField: String?, val slugField: String?)

    /** Picks a captured page URL containing an item token and turns the token into {id}/{slug}. */
    private fun pageTemplateMatch(
        pages: List<String>,
        tokenFields: List<Pair<String, String>>,
        slugFields: List<Pair<String, String>>
    ): PageTpl? {
        var best: Pair<Double, PageTpl>? = null
        val toks = tokenFields.filter { it.first.length >= 3 }.distinctBy { it.first }.sortedByDescending { it.first.length }
        val slugs = slugFields.filter { it.first.length >= 2 && it.first.none { c -> c.isWhitespace() } }
            .distinctBy { it.first }.sortedByDescending { it.first.length }
        for (p in pages) {
            var t = p.substringBefore('#')
            val path = pathOf(t).lowercase()
            if (path.trim('/').isEmpty()) continue
            if (Regex("(login|register|signin|signup|search|genre|genres|category|categories|filter|tag|tags|about|contact|dmca|privacy|terms|rss|sitemap)").containsMatchIn(path)) continue
            var matchedField: String? = null
            for ((tok, field) in toks) {
                if (tok.length >= 3 && t.contains(tok)) {
                    t = t.replaceFirst(tok, "{id}")
                    matchedField = field
                    break
                }
            }
            if (matchedField == null) continue
            var matchedSlug: String? = null
            for ((slug, field) in slugs) {
                if (slug.length >= 2 && t.contains(slug)) {
                    t = t.replaceFirst(slug, "{slug}")
                    matchedSlug = field
                }
            }
            var score = 1.0
            if (Regex("(anime|movie|series|show|film|title|detail|info|watch|player|episode|video)").containsMatchIn(path)) score += 4.0
            if (t.contains("?id=") || t.contains("&id=")) score += 3.0
            if (path.contains("player") || path.contains("watch")) score += 1.0
            if (Regex("(anime|movie|series|show|film|title)").containsMatchIn(path)) score += 2.0
            if (score > (best?.first ?: 0.0)) best = score to PageTpl(t, matchedField, matchedSlug)
        }
        return best?.second
    }

    private fun pageTemplate(pages: List<String>, tokens: List<String>, slugTokens: List<String>): String? =
        pageTemplateMatch(pages, tokens.map { it to "" }, slugTokens.map { it to "" })?.template

    /** `/api/anime/{id}` -> `/anime?id={id}` (or keeps the page path if it is guessable). */
    private fun inferPageTemplate(apiUrlTemplate: String, notes: MutableList<String>): String? {
        val abs = apiUrlTemplate
        val schemeEnd = abs.indexOf("://")
        if (schemeEnd < 0) return null
        val hostEnd = abs.indexOf('/', schemeEnd + 3)
        val origin = if (hostEnd < 0) abs else abs.substring(0, hostEnd)
        val pathAndQuery = if (hostEnd < 0) "/" else abs.substring(hostEnd)
        val path = pathAndQuery.substringBefore('?')
        val query = pathAndQuery.substringAfter('?', "")
        val segs = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (query.contains("{id}") && segs.none { it.contains("{id}") }) {
            val trimmed = segs.filterIndexed { i, s -> !(i == 0 && s in setOf("api", "rest", "public")) && !(i == 0 && s.matches(Regex("v\\d+", RegexOption.IGNORE_CASE))) }
            val p = "/" + trimmed.joinToString("/")
            notes += "Detail page URL was inferred from the API path ($p?…={id}) — verify it on a title that was not captured."
            return origin + p + "?" + query
        }
        // find a segment containing {id}
        val idSegIdx = segs.indexOfFirst { it.contains("{id}") }
        if (idSegIdx < 0) return null
        // strip leading api/version segments
        var startIdx = 0
        while (startIdx < segs.size && (segs[startIdx] in setOf("api", "rest", "public", "ajax") || segs[startIdx].matches(Regex("v\\d+", RegexOption.IGNORE_CASE)))) startIdx++
        val kept = segs.drop(startIdx)
        val candidatePath = "/" + kept.joinToString("/")
        val guessed = if (kept.last() == "{id}" || kept.last().startsWith("{id}")) {
            val base = "/" + kept.dropLast(1).joinToString("/")
            if (base == "/" || base.isBlank()) null else base + "?id={id}"
        } else null
        val result = if (guessed != null) origin + guessed else origin + candidatePath
        notes += "Detail page URL was inferred from the API path (${result.substring(origin.length).take(80)}) — verify it on a title that was not captured."
        return result
    }

    /** Replaces context id tokens in an API URL with `{id}`. */
    private fun cleanTemplate(url: String, tokens: List<String>): String {
        var t = url
        val sorted = tokens.filter { it.length >= 3 && !it.contains('/') && !it.contains(':') }.distinct().sortedByDescending { it.length }
        for (tok in sorted) {
            if (tokenInUrl(t, tok)) {
                return t.replaceFirst(tok, "{id}")
            }
        }
        // Path/query heuristics: query params named id/episode/hash/uuid, or a hash-looking last segment
        val qIdx = t.indexOf('?')
        if (qIdx >= 0) {
            val head = t.substring(0, qIdx)
            val hashIdx = t.indexOf('#', qIdx)
            val query = if (hashIdx >= 0) t.substring(qIdx + 1, hashIdx) else t.substring(qIdx + 1)
            val tail = if (hashIdx >= 0) t.substring(hashIdx) else ""
            val parts = query.split('&').map { p ->
                val k = p.substringBefore('=')
                val v = p.substringAfter('=', "")
                if (v.isNotBlank() && k.lowercase() in setOf("id", "ep", "episode", "episode_id", "episodeid", "hash", "uuid", "anime_id", "series_id", "movie_id", "vid", "v") && looksLikeIdValue(v)) "$k={id}" else p
            }
            val q2 = parts.joinToString("&")
            if (q2 != query) return head + "?" + q2 + tail
        }
        val base = t.substringBefore('?').substringBefore('#')
        val suffix = t.substring(base.length)
        val slash = base.lastIndexOf('/')
        if (slash > 0) {
            val last = base.substring(slash + 1)
            if (looksLikeIdValue(last)) return base.substring(0, slash + 1) + "{id}" + suffix
        }
        return t
    }

    private fun looksLikeIdValue(s: String): Boolean {
        if (s.length < 3 || s.contains('/')) return false
        if (s.matches(Regex("[0-9a-fA-F]{8,}"))) return true
        if (s.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F-]{8,}"))) return true
        if (s.matches(Regex("\\d{1,}"))) return true
        if (s.matches(Regex("[A-Za-z0-9_-]{10,}"))) return true
        return false
    }

    /** Id-like values visible on the page that triggered a request (page URL query/path). */
    private fun contextTokensOf(log: NetworkLog): List<String> {
        val out = ArrayList<String>()
        val page = log.pageUrl
        if (!page.isNullOrBlank()) {
            val q = queryParams(page)
            for ((k, v) in q) {
                if (k.lowercase() in setOf("id", "ep", "episode", "episode_id", "hash", "uuid", "anime_id", "series_id", "movie_id", "vid", "v", "slug") &&
                    v.isNotBlank() && looksLikeIdValue(v)
                ) out += v
            }
            val segs = pathOf(page).trim('/').split('/').filter { it.isNotEmpty() }
            for (s in segs) if (looksLikeIdValue(s) && s.length >= 4) out += s
        }
        return out.distinct()
    }

    private fun uriTokens(url: String): List<String> {
        val out = ArrayList<String>()
        out += queryParams(url).values.filter { it.isNotBlank() && looksLikeIdValue(it) }
        val segs = pathOf(url).trim('/').split('/').filter { it.isNotEmpty() }
        for (s in segs) if (looksLikeIdValue(s)) out += s
        return out.distinct()
    }

    private fun tokenInUrl(url: String, token: String): Boolean {
        if (token.length < 3) return false
        val idx = url.indexOf(token)
        if (idx < 0) return false
        // For short tokens require boundaries; long ids/hashes rarely collide.
        if (token.length >= 10) return true
        val before = if (idx == 0) ' ' else url[idx - 1]
        val afterIdx = idx + token.length
        val after = if (afterIdx >= url.length) ' ' else url[afterIdx]
        val boundary = "/?&=#_-.:"
        return (before in boundary || before == ' ') && (after in boundary || after == ' ')
    }

    private fun similarHost(a: String, b: String): Boolean {
        val ha = hostOf(a)?.removePrefix("www.") ?: return false
        val hb = hostOf(b)?.removePrefix("www.") ?: return false
        return ha == hb || ha.endsWith(".$hb") || hb.endsWith(".$ha")
    }

    // =================================================================== primitives

    private fun parseJson(body: String?): JsonElement? {
        if (body.isNullOrBlank()) return null
        val t = body.trim()
        if (!(t.startsWith("{") || t.startsWith("["))) return null
        if (t.length > MAX_JSON_BODY * 2) return null
        return JsonShape.parse(body)
    }

    private fun stringOf(el: JsonElement?): String? {
        if (el == null || el.isJsonNull) return null
        if (!el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        return if (p.isString) p.asString else p.asString
    }

    private fun getAt(root: JsonElement, path: List<String>): JsonElement? {
        var cur: JsonElement = root
        for (key in path) {
            cur = when {
                cur.isJsonObject -> cur.asJsonObject.get(key) ?: return null
                cur.isJsonArray -> key.toIntOrNull()?.takeIf { it < cur.asJsonArray.size() }?.let { cur.asJsonArray.get(it) } ?: return null
                else -> return null
            }
        }
        return cur
    }

    private fun findPath(root: JsonElement, keyPattern: Regex): List<String>? {
        fun visit(el: JsonElement, path: List<String>, depth: Int): List<String>? {
            if (depth > 3 || !el.isJsonObject) return null
            val o = el.asJsonObject
            for ((k, v) in o.entrySet()) {
                if (keyPattern.matches(k) && v.isJsonPrimitive) return path + k
            }
            for ((k, v) in o.entrySet()) {
                if (v.isJsonObject) visit(v, path + k, depth + 1)?.let { return it }
            }
            return null
        }
        return visit(root, emptyList(), 0)
    }

    private fun sameFields2(a: Map<String, String>, b: Map<String, String>): Boolean = sameFields(a, b)

    private fun pathOf(url: String): String = try { java.net.URI(url).rawPath ?: "" } catch (_: Exception) { url.substringAfter("://").substringAfter('/', "") }

    private fun queryParams(url: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val q = url.substringAfter('?', "").substringBefore('#')
        if (q.isEmpty()) return out
        for (p in q.split('&')) {
            if (p.isEmpty()) continue
            out[decode(p.substringBefore('='))] = decode(p.substringAfter('=', ""))
        }
        return out
    }

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun sameSite(url: String, host: String): Boolean = HtmlAnalyzer.sameSite(url, host)

    private fun sameHost(a: String, b: String): Boolean = similarHost(a, b)

    private fun hostOf(url: String): String? = try { java.net.URI(url).host } catch (_: Exception) { null }
}
