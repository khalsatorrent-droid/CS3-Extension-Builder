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
    val hasNextPath: List<String>?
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
    val sampleUrl: String = ""
)

data class ApiSearch(
    val endpoint: ApiEndpoint,
    val items: ApiItemSpec,
    val sameShapeAsList: Boolean
)

/** The separate endpoint that lists a title's episodes (e.g. /api/video/{id} next to /api/anime?id={id}). */
data class ApiEpisodeList(
    val endpoint: ApiEndpoint,
    val path: List<String>,
    val idKeys: List<String>,
    val numberKeys: List<String>,
    val titleKeys: List<String>,
    val thumbKey: String?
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
        "romaji_title", "original_title", "original_name", "native_title", "label", "display_name"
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
        "id", "uuid", "episode_id", "episode_uuid", "hash", "episode_hash", "code", "key", "file", "url", "link", "slug"
    )
    private val EPISODE_NUMBER_PREFS = listOf("episode_number", "episode", "number", "ep", "index", "episodeNumber", "ep_num")
    private val EPISODE_TITLE_PREFS = listOf("title", "name", "episode_title", "episode_name")
    private val EPISODE_THUMB_PREFS = listOf("thumbnail", "thumb", "image", "poster", "still", "cover")
    private val POSTER_PREFS = listOf(
        "cover_image", "poster_image", "poster_path", "poster_url", "poster", "posterurl", "image_url",
        "image", "display_image", "backdrop_image", "backdrop_path", "banner_image", "banner", "cover",
        "thumbnail", "thumb", "picture"
    )
    private val PLOT_PREFS = listOf("description", "synopsis", "overview", "plot", "summary", "desc", "story")
    private val YEAR_PREFS = listOf("season_year", "release_year", "year", "aired_year", "start_year", "premiered_year")
    private val SCORE_PREFS = listOf("anilist_score", "score", "rating", "mal_score", "vote_average", "imdb_rating")
    private val GENRE_PREFS = listOf("genre", "genres", "categories", "tags", "category")
    private val SEARCH_PARAMS = setOf("q", "query", "s", "search", "keyword", "keywords", "term", "k", "search_query", "searchterm", "title", "name")
    private val PAGE_PARAMS = listOf("page", "p", "pg", "pageno", "page_no", "pagenumber", "page_number", "currentpage", "current_page", "offset", "start")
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
        return "${l.method.uppercase()} /$path?$keys"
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
            if (!sameSite(l.url, host)) continue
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

        val listPick = pickList(jsonLogs, host) ?: return null
        val list = listPick.list

        val listTokens = itemIdValues(listPick.root, list.items, limit = 24)
        val allItemTokens = allItemValueTokens(listPick.root, list.items, limit = 24)
        val listSlugTokens = if (list.items.slugKey != null) itemValues(listPick.root, list.items, list.items.slugKey, 24) else emptyList()

        // ---- detail / episode lookup
        val detailPicks = mutableListOf<DetailPick>()
        val lookupPicks = mutableListOf<DetailPick>()
        val listEndpointKey = canonicalEndpoint(listPick.log)
        for (jl in jsonLogs) {
            // the catalogue endpoint (even a repeated request of it) is never the detail
            if (jl.log === listPick.log || canonicalEndpoint(jl.log) == listEndpointKey) continue
            // neither is the site's search endpoint - its items are the same catalogue again
            if (searchEndpointInfo(jl.log) != null) continue
            val epArr = findEpisodeArray(jl.root)
            val candidates = objectCandidates(jl.root)
            var bestForLog: DetailPick? = null
            for ((path, obj) in candidates) {
                val spec = objectSpec(obj, path, lookup = false)
                if (spec.titleKeys.isEmpty()) continue
                val isLookupLog = pathOf(jl.log.url).contains("episode", true) &&
                    (epArr != null || spec.titleKeys.any { it.equals("series_name", true) })
                val titleKeys = if (isLookupLog) titleKeysOf(spec.fields, LOOKUP_TITLE_PREFS) else spec.titleKeys
                if (titleKeys.isEmpty()) continue
                val fieldsLower = spec.fields.keys.map { it.lowercase() }.toSet()
                val plotKeys = keyOrder(spec.fields.keys, PLOT_PREFS).filter { spec.fields[it] == "String" }
                val posterKey = pickKey(spec.fields.keys, POSTER_PREFS)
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
                if (sameSite(jl.log.url, host)) score += 4.0
                if (uriTokens(jl.log.url).any { it in listTokens || it in allItemTokens }) score += 8.0
                if (contextTokensOf(jl.log).any { tokenInUrl(jl.log.url, it) }) score += 4.0
                if (epArr != null) score += 6.0
                val pathLower = pathOf(jl.log.url).lowercase()
                if (Regex("(detail|anime|movie|series|show|info|title|media)").containsMatchIn(pathLower)) score += 2.5
                if (Regex("(episode|player|watch)").containsMatchIn(pathLower)) score += if (isLookupLog) 4.0 else 1.0
                if (Regex("(comments?|reviews?|related|recommend|health)").containsMatchIn(pathLower)) score -= 14.0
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
                    endpoint = ApiEndpoint(cleanTemplate(jl.log.url, list.items.idKeys + listTokens + contextTokensOf(jl.log)), if (jl.log.method == "DOM") "GET" else jl.log.method),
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
        val detailPick = detailPicks.filter { it.detail.episodesPath != null }.maxByOrNull { it.score }
            ?: detailPicks.maxByOrNull { it.score }
        val lookupPick = lookupPicks.filter { it.detail.episodesPath != null }.maxByOrNull { it.score }
            ?: lookupPicks.maxByOrNull { it.score }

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

        if (detailPick != null) {
            val dp = detailPick.detail
            val fromDetailPage = templateFromPageUrl(
                detailPick.log.pageUrl,
                uriTokens(detailPick.log.url) + contextTokensOf(detailPick.log) + listTokens + allItemTokens,
                host
            )
            val m = pageTemplateMatch(pageCandidates, idTokenFields, slugTokenFields)
            if (detailUrlTemplate == null) detailUrlTemplate = fromDetailPage ?: m?.template
            idField = if (fromDetailPage != null && detailUrlTemplate == fromDetailPage) null else m?.idField
            slugField = if (fromDetailPage != null && detailUrlTemplate == fromDetailPage) null else m?.slugField
            if (dp.endpoint.urlTemplate.contains("{id}")) {
                if (detailUrlTemplate == null) detailUrlTemplate = inferPageTemplate(dp.endpoint.urlTemplate, notes)
            }
            if (idField == null) idField = listSpec.idKeys.firstOrNull() ?: listSpec.slugKey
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
        if (detailPick != null && detailPick.detail.episodesPath == null && !detailPick.detail.isEpisodeLookup) {
            val detailTokens = (uriTokens(detailPick.log.url) + contextTokensOf(detailPick.log)).toSet()
            for (jl in jsonLogs) {
                if (jl.log === listPick.log || jl.log === detailPick.log) continue
                if (jl.log.method !in setOf("GET", "POST")) continue
                val epArr = findEpisodeArray(jl.root) ?: continue
                if (uriTokens(jl.log.url).none { it in detailTokens }) continue
                episodeList = ApiEpisodeList(
                    endpoint = ApiEndpoint(cleanTemplate(jl.log.url, detailTokens.toList()), jl.log.method),
                    path = epArr.path,
                    idKeys = epArr.idKeys,
                    numberKeys = epArr.numberKeys,
                    titleKeys = epArr.titleKeys,
                    thumbKey = epArr.thumbKey
                )
                episodeSrc = jl.root to epArr.path
                notes += "Episodes come from a second request (${pathOf(jl.log.url)}) - the module fetches it after the detail."
                break
            }
        }
        if (episodeSrc == null && detailPick?.detail?.episodesPath != null) {
            val root = parseJson(detailPick.log.responseBody)
            if (root != null) episodeSrc = root to detailPick.detail.episodesPath
        }

        // ---- embed player chain (page -> player id -> sources JSON)
        val embed = episodeSrc?.let { (root, path) -> detectEmbed(logs, root, path) }
        if (embed != null) {
            notes += "Embed player captured: the module opens the episode embed page, reads the player id and calls the player JSON for the stream and subtitles."
        }

        // ---- search
        val search = detectSearch(jsonLogs, host, list)

        // ---- streams
        val stream = detectStream(logs, host, listTokens + allItemTokens, notes)
        if (stream != null && stream.imageWrapped) {
            notes += "The stream URLs are image-wrapped HLS (playlists/segments disguised as images). The module will include a small localhost proxy that strips the image headers."
        }

        if (search == null) notes += "No search request was captured — search fallback will filter the first catalogue page. Search once on the site to get a real search endpoint."

        return ApiFlow(
            list = list,
            detail = detailPick?.detail,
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
            notes = notes
        )
    }

    // =================================================================== list detection

    private fun pickList(logs: List<JsonLog>, host: String): ListPick? {
        var best: ListPick? = null
        var bestScore = 0.0
        for (jl in logs) {
            val shape = JsonShape.analyze(jl.log.responseBody) ?: continue
            val arr = getAt(jl.root, shape.path)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            if (arr.size() < 2) continue
            val objs = objectsOf(arr)
            if (objs.isEmpty()) continue
            val (fields, sample) = fieldTypes(objs)
            if (fields.isEmpty()) continue
            val titleKeys = keyOrder(fields.keys, TITLE_PREFS).filter { fields[it] == "String" }
            val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
            if (titleKeys.isEmpty()) continue
            val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
            val posterKey = pickKey(fields.keys, POSTER_PREFS)?.takeIf { fields[it] == "String" }
            val yearKey = pickKey(fields.keys, YEAR_PREFS)?.takeIf { fields[it] in setOf("Int", "Long", "String") }
            val urlField = URL_FIELDS.firstOrNull { f ->
                fields[f] == "String" && looksLikeUrls(jl.root, ApiItemSpec(shape.path, fields, sample, titleKeys, idKeys, slugKey, null, posterKey, yearKey), f)
            }
            if (idKeys.isEmpty() && slugKey == null && urlField == null) continue

            val pathLower = pathOf(jl.log.url).lowercase()
            var score = minOf(arr.size(), 30).toDouble()
            if (sameSite(jl.log.url, host)) score += 10.0
            if (jl.log.method == "GET") score += 2.0
            if (Regex("(anime|movie|series|show|film|catalog|explore|list|popular|latest|trending|discover|home|browse|media)").containsMatchIn(pathLower)) score += 4.0
            if (Regex("(comments?|episode|detail|info|metadata|servers?|resolutions?|health)").containsMatchIn(pathLower)) score -= 12.0
            // an episode/playlist array is not the catalogue
            val arrayKey = shape.path.lastOrNull()?.lowercase().orEmpty()
            if (arrayKey in setOf("episodes", "episode", "eps", "playlist", "servers", "sources", "resolutions", "seasons", "tracks")) score -= 15.0
            if (fields.keys.any { it.lowercase() in setOf("embed_url", "episode_embed_id", "embed_id", "episode_number", "season_number") }) score -= 10.0
            if (titleKeys.any { it.lowercase() in setOf("english_title", "title", "name", "title_english") }) score += 2.0
            if (posterKey != null) score += 2.0
            val pageInfo = pageParamOf(jl.log, pathLower)
            if (pageInfo.second != null) score += 6.0
            if (findPath(jl.root, Regex("^(total_pages|totalPages|last_page|lastPage|total_page|pages)$", RegexOption.IGNORE_CASE)) != null) score += 5.0
            if (findPath(jl.root, Regex("^(total_results|totalItems|total_count|totalCount|count|total)$", RegexOption.IGNORE_CASE)) != null) score += 4.0
            if (searchEndpointInfo(jl.log) != null) score -= if (pageInfo.second != null) 0.0 else 6.0

            if (score < 14.0) continue
            if (score > bestScore) {
                val ps = pageParamOfFull(jl.log)
                val pageParam = ps.param
                val pageInUrl = ps.inUrl
                val pageInBody = ps.inBody
                val pageStart = ps.start
                val totalPath = findPath(jl.root, Regex("^(total_pages|totalPages|last_page|lastPage|total_page|totalPage|pages)$", RegexOption.IGNORE_CASE))
                val hasNextPath = findPath(jl.root, Regex("^(has_next|hasNext|has_more|hasMore)$", RegexOption.IGNORE_CASE))
                val urlTpl = listUrlTemplate(jl.log.url, pageParam, pageInUrl)
                val bodyTpl = if (pageInBody && pageParam != null) templateJsonValue(jl.log.requestBody, pageParam, "{page}", isNumber = true) else null
                val endpoint = ApiEndpoint(
                    urlTemplate = urlTpl,
                    method = if (jl.log.method == "DOM") "GET" else jl.log.method,
                    bodyTemplate = bodyTpl?.first,
                    bodyIsJson = bodyTpl?.second ?: true
                )
                val spec = ApiItemSpec(
                    itemsPath = shape.path, fields = fields, sample = sample, titleKeys = titleKeys,
                    idKeys = idKeys, slugKey = slugKey, urlField = urlField, posterKey = posterKey, yearKey = yearKey
                )
                val apiList = ApiList(
                    endpoint = endpoint, items = spec, itemCount = arr.size(), pageStart = pageStart,
                    pageInUrl = pageInUrl, pageInBody = pageInBody, pageParam = pageParam,
                    totalPagesPath = totalPath, hasNextPath = hasNextPath
                )
                bestScore = score
                best = ListPick(apiList, jl.log, jl.root, arr)
            }
        }
        return best
    }

    private data class PageSpec(val param: String?, val inUrl: Boolean, val inBody: Boolean, val start: Int)

    private fun pageParamOf(log: NetworkLog, pathLower: String): Pair<String?, Int?> {
        val p = pageParamOfFull(log)
        return p.param to if (p.param != null) p.start else null
    }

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
                        val hit = obj.entrySet().firstOrNull { it.key.equals(p, true) && it.value.isJsonPrimitive }
                        if (hit != null) {
                            val n = hit.value.asString.toIntOrNull()
                            if (n != null) return PageSpec(hit.key, false, true, if (n <= 0) 0 else 1)
                        }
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

    private fun templateJsonValue(body: String?, key: String, token: String, isNumber: Boolean): Pair<String, Boolean>? {
        if (body.isNullOrBlank()) return null
        val t = body.trim()
        if (t.startsWith("{")) {
            val obj = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { return null }
            val entry = obj.entrySet().firstOrNull { it.key.equals(key, true) } ?: return null
            val valText = entry.value.toString()
            val quoted = if (entry.value.isJsonPrimitive && entry.value.asJsonPrimitive.isString) "\"$valText\"" else valText
            val rawVal = if (entry.value.isJsonPrimitive && entry.value.asJsonPrimitive.isString) entry.value.asString else valText
            val needle = if (entry.value.isJsonPrimitive && entry.value.asJsonPrimitive.isString) "\"" + escapeJson(rawVal) + "\"" else rawVal
            val idx = t.indexOf(needle)
            if (idx >= 0) return (t.substring(0, idx) + token + t.substring(idx + needle.length)) to true
            val idx2 = t.indexOf(quoted)
            if (idx2 >= 0) return (t.substring(0, idx2) + token + t.substring(idx2 + quoted.length)) to true
            return null
        }
        // form body
        val parts = t.split('&').map { part ->
            val k = part.substringBefore('=')
            if (decode(k).equals(key, true)) "$k=$token" else part
        }
        return parts.joinToString("&") to false
    }

    private fun escapeJson(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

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
        keyOrder(fields.keys, prefs).filter { fields[it] == "String" }

    private fun objectSpec(obj: JsonObject, path: List<String>, lookup: Boolean): ApiItemSpec {
        val (fields, sample) = fieldTypes(listOf(obj))
        val titleKeys = titleKeysOf(fields, if (lookup) LOOKUP_TITLE_PREFS else TITLE_PREFS)
        val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
        val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
        val urlField = rootUrlField(fields, sample)
        val posterKey = pickKey(fields.keys, POSTER_PREFS)?.takeIf { fields[it] == "String" }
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
                if (kl in setOf("related", "recommendations", "comments", "servers", "resolutions", "pagination", "meta", "config", "episodes", "episode", "playlist", "sources", "tracks", "seasons")) continue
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
            val v = o.get(field) ?: continue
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

    private fun findEpisodeArray(root: JsonElement): EpArray? {
        var best: EpArray? = null
        var bestScore = -1.0
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (depth > 4) return
            if (el.isJsonObject) {
                for ((k, v) in el.asJsonObject.entrySet()) {
                    val kl = k.lowercase()
                    if (kl in setOf("related", "recommendations", "comments", "seasons", "servers", "resolutions")) continue
                    visit(v, path + k, depth + 1)
                }
            } else if (el.isJsonArray) {
                val arr = el.asJsonArray
                if (arr.size() > 0) {
                    val objs = objectsOf(arr)
                    if (objs.size >= maxOf(1, arr.size() / 2)) {
                        val (fields, _) = fieldTypes(objs)
                        val lastKey = path.lastOrNull()?.lowercase().orEmpty()
                        val nameHint = lastKey.contains("episode") || lastKey.contains("playlist") || lastKey == "ep_list" || lastKey == "eps"
                        val idKeys = keyOrderLoose(fields.keys, EPISODE_ID_PREFS).filter { fields[it] == "String" || fields[it] in setOf("Int", "Long") }
                        val numKeys = keyOrder(fields.keys, EPISODE_NUMBER_PREFS)
                        val titleKeys = keyOrder(fields.keys, EPISODE_TITLE_PREFS).filter { fields[it] == "String" }
                        val thumbKey = pickKey(fields.keys, EPISODE_THUMB_PREFS)?.takeIf { fields[it] == "String" }
                        val looksEp = nameHint || (numKeys.isNotEmpty() && idKeys.isNotEmpty() && lastKey != "seasons" && lastKey != "related")
                        if (looksEp && idKeys.isNotEmpty()) {
                            var score = arr.size().toDouble().coerceAtMost(50.0)
                            if (nameHint) score += 20.0
                            if (numKeys.isNotEmpty()) score += 10.0
                            if (path.contains("related")) score -= 30.0
                            if (score > bestScore) {
                                bestScore = score
                                best = EpArray(path, arr, idKeys, numKeys, titleKeys, thumbKey)
                            }
                        }
                    }
                }
                // do not recurse into array elements: episode arrays are the leaves we want
            }
        }
        visit(root, emptyList(), 0)
        return best
    }

    // =================================================================== search

    private fun searchEndpointInfo(l: NetworkLog): Triple<String, String, Boolean>? {
        // (param name, where (url/body), isJson)
        val path = pathOf(l.url)
        val params = queryParams(l.url)
        val strong = params.entries.firstOrNull { it.key.lowercase() in SEARCH_PARAMS && it.value.isNotBlank() }
        if (strong != null) return Triple(strong.key, "url", false)
        if (l.method == "POST" && !l.requestBody.isNullOrBlank()) {
            val t = l.requestBody.trim()
            if (t.startsWith("{")) {
                val obj = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { null }
                val hit = obj?.entrySet()?.firstOrNull { (k, v) ->
                    k.lowercase() in SEARCH_PARAMS && v.isJsonPrimitive && v.asJsonPrimitive.isString && v.asString.isNotBlank()
                }
                if (hit != null) return Triple(hit.key, "json", true)
            } else {
                val form = queryParams("?" + t)
                val hit = form.entries.firstOrNull { it.key.lowercase() in SEARCH_PARAMS && it.value.isNotBlank() }
                if (hit != null) return Triple(hit.key, "form", false)
            }
        }
        if (path.contains("search", true) || path.contains("find", true)) {
            // path-style /search/<term>
            val m = Regex("/(?:search|find)/([^/?#]+)", RegexOption.IGNORE_CASE).find(l.url)
            if (m != null) return Triple("", "path", false)
        }
        return null
    }

    private fun detectSearch(logs: List<JsonLog>, host: String, list: ApiList): ApiSearch? {
        var best: Pair<Double, ApiSearch>? = null
        for (jl in logs) {
            val l = jl.log
            if (l.method !in setOf("GET", "POST")) continue
            val info = searchEndpointInfo(l) ?: continue
            val (param, where, _) = info
            val shape = JsonShape.analyze(l.responseBody) ?: continue
            val arr = getAt(jl.root, shape.path)?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            val objs = objectsOf(arr)
            if (objs.isEmpty()) continue
            val (fields, sample) = fieldTypes(objs)
            val titleKeys = titleKeysOf(fields, TITLE_PREFS)
            val idKeys = keyOrderLoose(fields.keys, ID_PREFS).filter { fields[it] in setOf("String", "Int", "Long") }
            if (titleKeys.isEmpty() || (idKeys.isEmpty() && fields.keys.none { it.equals("slug", true) })) continue
            val slugKey = fields.keys.firstOrNull { it.equals("slug", true) && fields[it] == "String" }
            val posterKey = pickKey(fields.keys, POSTER_PREFS)?.takeIf { fields[it] == "String" }
            val yearKey = pickKey(fields.keys, YEAR_PREFS)?.takeIf { fields[it] in setOf("Int", "Long", "String") }
            val spec = ApiItemSpec(shape.path, fields, sample, titleKeys, idKeys, slugKey, null, posterKey, yearKey)

            var score = minOf(arr.size(), 20).toDouble()
            if (sameSite(l.url, host)) score += 8.0
            if (pathOf(l.url).contains("search", true) || pathOf(l.url).contains("find", true)) score += 5.0
            if (param in SEARCH_PARAMS) score += 4.0
            if (score <= 10.0) continue

            val urlTpl: String
            val bodyTpl: String?
            val bodyIsJson: Boolean
            val jsonTpl = if (where == "json") templateJsonValue(l.requestBody, param, "{query}", isNumber = false) else null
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
                    val cand = score to ApiSearch(endpoint, spec, same)
                    if (best == null || score > best.first) best = cand
                    continue
                }
            }
            val endpoint = ApiEndpoint(urlTpl, l.method, bodyTpl, bodyIsJson)
            val same = sameFields(fields, list.items.fields)
            val cand = score to ApiSearch(endpoint, spec, same)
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

    private fun detectStream(logs: List<NetworkLog>, host: String, idTokens: List<String>, notes: MutableList<String>): ApiStream? {
        val candidates = logs.filter { l ->
            l.method in setOf("POST", "GET") && l.kind == LogKind.XHR && l.responseCode in 200..299 &&
                l.responseBody != null && l.responseBody.length <= MAX_JSON_BODY &&
                sameSite(l.url, host) && !NOISE_PATH.containsMatchIn(pathOf(l.url))
        }
        var best: ApiStream? = null
        var bestScore = 0.0
        for (l in candidates) {
            if (l.method == "GET") continue // GET resolution is handled as direct/link below; POST is the common start call
            val root = parseJson(l.responseBody) ?: continue
            val streamPath = findStreamUrlPath(root) ?: continue
            val streamValue = stringOf(getAt(root, streamPath)) ?: continue
            if (!looksPlayable(streamValue)) continue
            val pathLower = pathOf(l.url).lowercase()
            var score = 6.0
            if (sameSite(l.url, host)) score += 5.0
            if (Regex("(start|play|resolve|source|stream|link|watch|download|episode)").containsMatchIn(pathLower)) score += 4.0
            if (streamPath.any { it.lowercase().let { k -> k.contains("stream") || k.contains("url") || k.contains("source") || k.contains("file") || k.contains("playlist") || k.contains("link") || k.contains("m3u8") || k.contains("hls") } }) score += 4.0
            if (l.requestBody?.trimStart()?.startsWith("{") == true) score += 2.0
            if (score <= bestScore) continue

            val ctxTokens = (contextTokensOf(l) + idTokens).filter { it.length >= 4 }.distinct()
            val startUrl = cleanTemplate(l.url, ctxTokens)

            // Request body -> template with tokens
            val bodyInfo = buildStartBody(l.requestBody, ctxTokens)
            val defaultQuality = bodyInfo.defaultQuality
            val defaultServer = bodyInfo.defaultServer
            val defaultAudio = bodyInfo.defaultAudio

            // Metadata GET: shares a path prefix and lists servers / qualities
            val meta = findMetadata(logs, l, host)
            val metaEndpoint = meta?.let { m ->
                ApiEndpoint(cleanTemplate(m.log.url, ctxTokens), "GET")
            }

            val imageWrapped = isImageWrapped(streamValue, logs)
            val startEndpoint = ApiEndpoint(
                urlTemplate = startUrl,
                method = l.method,
                bodyTemplate = bodyInfo.template,
                bodyIsJson = bodyInfo.isJson
            )
            bestScore = score
            best = ApiStream(
                metadata = metaEndpoint,
                metadataServersPath = meta?.serversPath,
                metadataServerUrlKey = meta?.serverUrlKey,
                metadataQualitiesPath = meta?.qualitiesPath,
                metadataQualityKey = meta?.qualityKey,
                start = startEndpoint,
                streamUrlPath = streamPath,
                imageWrapped = imageWrapped,
                defaultQuality = defaultQuality,
                defaultServer = defaultServer,
                defaultAudioIndex = defaultAudio,
                startBodyTemplate = bodyInfo.template,
                startBodyIsJson = bodyInfo.isJson,
                sampleUrl = streamValue
            )
        }
        if (best != null) return best

        // No start POST. Maybe a GET XHR already returned the stream URL (resolution API).
        for (l in candidates) {
            val root = parseJson(l.responseBody ?: continue) ?: continue
            val streamPath = findStreamUrlPath(root) ?: continue
            val streamValue = stringOf(getAt(root, streamPath)) ?: continue
            if (!looksPlayable(streamValue)) continue
            val pathLower = pathOf(l.url).lowercase()
            if (!Regex("(stream|source|resolve|play|video|watch|episode|file|m3u8|hls|embed|player|media|link|load|fetch|get|api)").containsMatchIn(pathLower)) continue
            val startUrl = cleanTemplate(l.url, contextTokensOf(l) + idTokens)
            val bodyInfo = buildStartBody(l.requestBody, contextTokensOf(l) + idTokens)
            return ApiStream(
                metadata = null, metadataServersPath = null, metadataServerUrlKey = null,
                metadataQualitiesPath = null, metadataQualityKey = null,
                start = ApiEndpoint(startUrl, l.method, bodyInfo.template, bodyInfo.isJson),
                streamUrlPath = streamPath,
                imageWrapped = isImageWrapped(streamValue, logs),
                defaultQuality = bodyInfo.defaultQuality,
                defaultServer = bodyInfo.defaultServer,
                defaultAudioIndex = bodyInfo.defaultAudio,
                startBodyTemplate = bodyInfo.template,
                startBodyIsJson = bodyInfo.isJson,
                sampleUrl = streamValue
            )
        }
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
            if (!sameSite(l.url, host)) continue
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

    private data class StartBody(
        val template: String?,
        val isJson: Boolean,
        val defaultQuality: String,
        val defaultServer: String?,
        val defaultAudio: Int
    )

    private fun buildStartBody(body: String?, ctxTokens: List<String>): StartBody {
        if (body.isNullOrBlank()) return StartBody(null, true, "1080p", null, 0)
        val t = body.trim()
        if (t.startsWith("{")) {
            val obj = try { com.google.gson.JsonParser.parseString(t).asJsonObject } catch (_: Exception) { return StartBody(t, true, "1080p", null, 0) }
            var template = t
            var quality = "1080p"
            var server: String? = null
            var audio = 0
            // Replace values by literal range in the original text (preserves formatting/order).
            data class Repl(val value: String, val token: String, val quote: Boolean)
            val repls = ArrayList<Repl>()
            for ((k, v) in obj.entrySet()) {
                if (!v.isJsonPrimitive) continue
                val kl = k.lowercase()
                val s = stringOf(v) ?: continue
                val isString = v.asJsonPrimitive.isString
                val quotedLiteral = if (isString) "\"" + escapeJson(s) + "\"" else s
                when {
                    kl.contains("quality") || kl.contains("resolution") || kl == "res" || kl == "q" -> {
                        quality = s.ifBlank { "1080p" }
                        repls += Repl(quotedLiteral, if (isString) "{q}" else "{qraw}", isString)
                    }
                    kl.contains("audio") || kl.contains("dub") || kl.contains("language") || kl.contains("lang") -> {
                        audio = s.toIntOrNull() ?: 0
                        repls += Repl(quotedLiteral, if (isString) "{a}" else "{araw}", isString)
                    }
                    kl.contains("server") || kl.contains("mirror") || kl.contains("host") -> {
                        server = s
                        repls += Repl(quotedLiteral, if (isString) "{s}" else "{sraw}", isString)
                    }
                    (kl.contains("id") || kl.contains("episode") || kl.contains("hash")) && isString && ctxTokens.any { s.contains(it) && it.length >= 4 } -> {
                        val tok = ctxTokens.filter { s.contains(it) }.maxByOrNull { it.length }!!
                        val exact = s == tok
                        if (exact) repls += Repl(quotedLiteral, "{i}", true)
                    }
                }
            }
            // Apply longest literals first so a token is not clobbered by a later shorter match.
            for (r in repls.sortedByDescending { it.value.length }) {
                val idx = t.indexOf(r.value)
                if (idx < 0) continue
                template = template.replaceFirst(r.value, r.token)
            }
            return StartBody(template, true, quality, server, audio)
        }
        // form body
        val parts = t.split('&').map { p ->
            val k = decode(p.substringBefore('='))
            val kl = k.lowercase()
            val v = decode(p.substringAfter('=', ""))
            when {
                kl.contains("quality") || kl.contains("resolution") -> {
                    val tok = "{q}"
                    "$k=$tok"
                }
                kl.contains("audio") || kl.contains("dub") || kl.contains("lang") -> "$k={a}"
                kl.contains("server") || kl.contains("mirror") || kl.contains("host") -> "$k={s}"
                (kl.contains("id") || kl.contains("episode")) && ctxTokens.any { v.contains(it) && it.length >= 4 } -> "$k={i}"
                else -> p
            }
        }
        // defaults from captured form
        val form = queryParams("?" + t)
        val quality = form.entries.firstOrNull { it.key.lowercase().contains("quality") || it.key.lowercase().contains("resolution") }?.value ?: "1080p"
        val server = form.entries.firstOrNull { it.key.lowercase().let { k -> k.contains("server") || k.contains("mirror") || k.contains("host") } }?.value
        val audio = form.entries.firstOrNull { it.key.lowercase().let { k -> k.contains("audio") || k.contains("dub") || k.contains("lang") } }?.value?.toIntOrNull() ?: 0
        return StartBody(parts.joinToString("&"), false, quality, server, audio)
    }

    private fun findStreamUrlPath(root: JsonElement): List<String>? {
        data class Hit(val path: List<String>, val score: Int)
        var best: Hit? = null
        fun visit(el: JsonElement, path: List<String>, depth: Int) {
            if (depth > 5) return
            if (el.isJsonObject) {
                for ((k, v) in el.asJsonObject.entrySet()) {
                    if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                        val s = v.asString.trim()
                        if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("//")) {
                            val kl = k.lowercase()
                            var sc = 1
                            if (kl.contains("stream") || kl.contains("playlist") || kl.contains("m3u8") || kl.contains("hls") || kl.contains("dash") || kl.contains("mpd")) sc += 6
                            else if (kl.contains("url") || kl.contains("source") || kl.contains("file") || kl.contains("link") || kl.contains("src") || kl.contains("video") || kl.contains("media") || kl.contains("mp4") || kl.contains("play")) sc += 4
                            if (looksPlayable(s)) sc += 4
                            if (Regex("(image|poster|thumb|cover|avatar|icon)", RegexOption.IGNORE_CASE).containsMatchIn(kl)) sc -= 5
                            if (best == null || sc > best!!.score) best = Hit(path + k, sc)
                        }
                    } else if (v.isJsonObject) visit(v, path + k, depth + 1)
                }
            }
        }
        visit(root, emptyList(), 0)
        return best?.takeIf { it.score >= 4 }?.path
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

    private fun isImageWrapped(streamUrl: String, logs: List<NetworkLog>): Boolean {
        val path = streamUrl.substringBefore('?').lowercase()
        val imageExt = path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp")
        if (imageExt) return true
        return logs.any { l ->
            val b = l.responseBody ?: return@any false
            (l.kind == LogKind.STREAM || l.kind == LogKind.IMAGE || l.kind == LogKind.MEDIA || l.kind == LogKind.XHR) &&
                (b.contains("#EXTM3U") || b.contains("\u0089PNG")) &&
                (l.url.substringBefore('?').equals(streamUrl.substringBefore('?'), true) || sameHost(l.url, streamUrl))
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
            if (!cur.isJsonObject) return null
            cur = cur.asJsonObject.get(key) ?: return null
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
