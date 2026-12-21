package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.codegen.KotlinText.esc
import com.khalsatorrent.cs3builder.codegen.KotlinText.lit

/** A provider generated straight from a captured JSON API flow, plus its optional localhost proxy. */
data class ApiGeneration(
    val provider: String,
    val proxyFileName: String? = null,
    val proxy: String? = null
)

/**
 * Turns an [ApiFlow] into a CloudStream 3 provider that talks to the site's own JSON API:
 * catalogue list (+ pagination), search, detail / episode lookup, and the
 * metadata -> stream-start POST pipeline. Image-wrapped HLS streams get a localhost proxy that
 * strips the image headers before ExoPlayer sees them.
 *
 * The generated code uses `org.json` directly (no reflection / model classes) so a slightly
 * different field type on another page can never crash deserialisation.
 */
object ApiProviderGenerator {

    private const val D = "$"
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun canGenerate(flow: ApiFlow): Boolean {
        val hasDetail = flow.detail != null && flow.detailUrlTemplate != null
        val hasLookup = flow.episodeLookup != null && flow.cardUrlTemplate != null && flow.cardField != null
        // playback may be missing (a JS-only player): the provider is still worth generating, with a
        // loadLinks that says what to capture next
        return hasDetail || hasLookup
    }

    /** TvTypes the generated provider should advertise (also used for build.gradle.kts). */
    fun resolveTypes(a: SiteAnalysis, flow: ApiFlow): List<String> {
        val out = LinkedHashSet<String>()
        out += a.tvTypes.filter { it in setOf("Movie", "TvSeries", "Anime", "AsianDrama", "Music", "NSFW", "Live", "Others") }
        val anime = "Anime" in out || a.baseUrl.contains("anime", true) || a.host.contains("anime", true)
        val hasEpisodes = flow.detail?.episodesPath != null || flow.episodeLookup != null || flow.episodeList != null
        if (anime) {
            out += "Anime"
            out += "AnimeMovie"
        }
        if (hasEpisodes && !anime) out += "TvSeries"
        if (out.isEmpty()) out += "Movie"
        return out.toList()
    }

    fun generate(a: SiteAnalysis, flow: ApiFlow, pkg: String, date: String): ApiGeneration {
        val stream = flow.stream
        val detail = flow.detail
        val detailTpl = flow.detailUrlTemplate
        val useDetail = detail != null && detailTpl != null
        val lookup = flow.episodeLookup
        val lookupTpl = flow.lookupUrlTemplate ?: flow.cardUrlTemplate
        val lookupReady = lookup != null && lookupTpl != null
        val baseUrl = a.baseUrl.trimEnd('/')
        val name = a.providerName
        val typeList = resolveTypes(a, flow)

        val anime = "Anime" in typeList
        val hasEpisodesList = detail?.episodesPath != null
        val primaryType = when {
            anime -> "TvType.Anime"
            hasEpisodesList || "TvSeries" in typeList -> "TvType.TvSeries"
            else -> "TvType.Movie"
        }
        val searchCtor = if (primaryType == "TvType.Movie") "newMovieSearchResponse" else "newTvSeriesSearchResponse"
        val movieFallbackType = if (anime) "TvType.AnimeMovie" else "TvType.Movie"
        val lookupType = if (anime) "TvType.AnimeMovie" else "TvType.Movie"

        // ---- card link + id fields
        val listSpec = flow.list.items
        val cardTpl = if (useDetail) detailTpl!! else (flow.cardUrlTemplate ?: lookupTpl!!)
        val cardSlugKeys = (listOfNotNull(flow.slugField, listSpec.slugKey)).distinct()
        val cardIdKeys: List<String> = if (useDetail) {
            (listOfNotNull(flow.idField) + listSpec.idKeys + listOfNotNull(listSpec.slugKey) + listOfNotNull(flow.slugField)).distinct()
        } else {
            listOfNotNull(flow.cardField, flow.lookupIdField).ifEmpty { listSpec.idKeys }.distinct()
        }
        val cardUsesSlug = cardTpl.contains("{slug}")

        // ---- mappers
        val listMapper = buildMapper("toSearch", listSpec, cardIdKeys, cardSlugKeys, cardTpl, baseUrl, searchCtor, primaryType)
        val search = flow.search
        var searchFnName = "toSearch"
        val extraMappers = StringBuilder()
        if (search != null && !search.sameShapeAsList) {
            searchFnName = "searchItemToSearch"
            val sSpec = search.items
            val sIdKeys = cardIdKeys.filter { it in sSpec.fields.keys }
                .ifEmpty { (sSpec.idKeys + listOfNotNull(sSpec.slugKey)).ifEmpty { cardIdKeys } }
            val sSlugKeys = cardSlugKeys.filter { it in sSpec.fields.keys }.ifEmpty { listOfNotNull(sSpec.slugKey) }
            extraMappers.append(buildMapper(searchFnName, sSpec, sIdKeys, sSlugKeys, cardTpl, baseUrl, searchCtor, primaryType))
        }

        // ---- URL regexes for load()
        val detailRx = if (useDetail) urlRegex(detailTpl!!) else null
        val lookupRx = if (lookupReady) urlRegex(lookupTpl!!) else null
        val urlRxs = StringBuilder()
        if (detailRx != null) urlRxs.append("    private val detailUrlRx = ${detailRx.expr}\n")
        if (lookupRx != null) urlRxs.append("    private val lookupUrlRx = ${lookupRx.expr}\n")

        // ---- request pieces
        // the Cloudflare bypass is always available; the settings screen turns it on or off
        val cfField = "    private val cf by lazy { CloudflareKiller() }\n\n"
        val cfArg = ", interceptor = if (${name}Settings.useCloudflare) cf else null"
        val extraHeaders = StringBuilder()
        val capturedHeaders = ArrayList<Pair<String, String>>()
        a.headers.forEach { (k, v) ->
            val lk = k.lowercase()
            if (lk in setOf("referer", "origin", "user-agent", "accept", "x-requested-with", "content-type", "accept-language", "accept-encoding", "connection", "cookie", "host", "content-length")) return@forEach
            if (looksEphemeralHeader(k, v)) {
                capturedHeaders += k to v
                return@forEach
            }
            extraHeaders.append(",\n        ").append(lit(k)).append(" to ").append(lit(v))
        }
        // A value made per request (a signature, a session token, a timestamp) must not be frozen into the code:
        // it works once and then silently fails. It is kept as a comment instead.
        capturedHeaders.forEach { (k, v) ->
            extraHeaders.append("\n        // captured once, may expire: ").append(lit(k)).append(" = ").append(lit(v.take(120)))
        }
        // Extra headers with unusual names (x-*) captured in the request are kept above; cookies are
        // intentionally never embedded in generated code.
        val proxies = StringBuilder().append("    private fun String.enc(): String = URLEncoder.encode(this, \"UTF-8\")\n")

        // ---- list / main page
        val listFn = buildListFn(flow, baseUrl, searchFnName)

        // ---- search
        val searchFn = buildSearchFn(flow, baseUrl, searchFnName)

        // ---- load + lookup
        val loadParts = buildLoadFn(flow, baseUrl, useDetail, lookup, lookupReady, detailRx, lookupRx, primaryType, movieFallbackType, lookupType)

        // ---- loadLinks
        val imageWrapped = stream?.imageWrapped == true
        val proxyName = if (imageWrapped) "${name}Proxy" else null
        val loadLinks = buildLoadLinks(a, flow, baseUrl, stream, proxyName, cfArg, lookupReady)

        val ua = a.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value?.takeIf { it.isNotBlank() } ?: DEFAULT_UA

        val provider = fill(
            PROVIDER_TEMPLATE,
            "date" to date,
            "baseUrl" to baseUrl,
            "pkg" to pkg,
            "name" to name,
            "baseUrlLit" to lit(baseUrl),
            "nameLit" to lit(name),
            "langLit" to lit(a.language),
            "types" to typeList.joinToString(", ") { "TvType.$it" },
            "cfField" to cfField,
            "extraHeaders" to extraHeaders.toString(),
            "cfArg" to cfArg,
            "helpers" to JSON_HELPERS,
            "mappers" to (listMapper + extraMappers.toString()),
            "urlRxs" to urlRxs.toString(),
            "listFn" to listFn,
            "searchFn" to searchFn,
            "loadFn" to loadParts.first,
            "lookupFn" to loadParts.second,
            "loadLinksFn" to loadLinks,
            "ua" to esc(ua)
        )

        val proxy = proxyName?.let { buildProxy(a, pkg, baseUrl, ua, it) }
        return ApiGeneration(
            provider = provider,
            proxyFileName = proxyName?.let { "$it.kt" },
            proxy = proxy
        )
    }

    // =========================================================================== list / search

    private fun buildListFn(flow: ApiFlow, baseUrl: String, mapper: String): String {
        val ep = flow.list.endpoint
        val pageExpr = if (flow.list.pageStart == 0) "page - 1" else "page"
        val urlExpr = interp(ep.urlTemplate, baseUrl, mapOf("page" to pageExpr))
        val itemsPath = flow.list.items.itemsPath

        val sb = StringBuilder()
        sb.append("    private suspend fun fetchList(page: Int): Pair<List<SearchResponse>, Boolean>? {\n")
        sb.append("        val url = ").append(urlExpr).append("\n")
        sb.append(buildListFetch(ep, pageExpr))
        val clientPaged = flow.list.pageParam == null

        if (itemsPath.isEmpty()) {
            sb.append("        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return null\n")
            sb.append("        val items = arr.objects().mapNotNull { ").append(mapper).append("(it) }.distinctBy { it.url }\n")
            if (clientPaged) {
                sb.append("        val slice = items.drop((page - 1) * 30).take(30)\n")
                sb.append("        return slice to (items.size > page * 30)\n")
            } else {
                sb.append("        return items to (items.isNotEmpty() && page < 500)\n")
            }
            sb.append("    }\n\n")
        } else {
            sb.append("        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null\n")
            sb.append("        val items = root.arrAt(").append(qargs(itemsPath)).append(")?.objects().orEmpty().mapNotNull { ")
                .append(mapper).append("(it) }.distinctBy { it.url }\n")
            val totalPath = flow.list.totalPagesPath
            if (clientPaged) {
                // the API ignores page params and returns the whole catalogue - page it here
                sb.append("        val slice = items.drop((page - 1) * 30).take(30)\n")
                sb.append("        return slice to (items.size > page * 30)\n")
            } else if (totalPath != null) {
                sb.append("        val totalPages = root.strAt(").append(qargs(totalPath)).append(")?.toIntOrNull()\n")
                sb.append("        return items to (items.isNotEmpty() && (totalPages == null || page < totalPages))\n")
            } else {
                sb.append("        return items to (items.isNotEmpty() && page < 500)\n")
            }
            sb.append("    }\n\n")
        }

        sb.append("    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {\n")
        sb.append("        val res = fetchList(page) ?: return newHomePageResponse(request.name, emptyList(), hasNext = false)\n")
        sb.append("        return newHomePageResponse(request.name, res.first, hasNext = res.second)\n")
        sb.append("    }\n")
        return sb.toString()
    }

    private fun buildListFetch(ep: ApiEndpoint, pageExpr: String): String {
        val bodyTpl = ep.bodyTemplate
        val isPost = ep.method == "POST" || bodyTpl != null
        return when {
            bodyTpl != null -> {
                val bodyExpr = interp(bodyTpl, null, mapOf("page" to pageExpr, "pageNum" to pageExpr))
                val ct = if (ep.bodyIsJson) "" else ", \"application/x-www-form-urlencoded\""
                "        val body = $bodyExpr\n" +
                    "        val text = runCatching { postText(url, body$ct) }.getOrNull() ?: return null\n"
            }
            isPost -> "        val text = runCatching { postText(url, \"{}\") }.getOrNull() ?: return null\n"
            else -> "        val text = runCatching { getText(url) }.getOrNull() ?: return null\n"
        }
    }

    private fun buildSearchFn(flow: ApiFlow, baseUrl: String, mapper: String): String {
        val s = flow.search
        val sb = StringBuilder()
        if (s == null) {
            sb.append("    override suspend fun search(query: String): List<SearchResponse> {\n")
            sb.append("        val q = query.trim().lowercase()\n")
            sb.append("        if (q.isBlank()) return emptyList()\n")
            sb.append("        // No search request was captured — filter the first catalogue page instead.\n")
            sb.append("        val first = runCatching { fetchList(1) }.getOrNull()?.first.orEmpty()\n")
            sb.append("        return first.filter { it.name.lowercase().contains(q) }\n")
            sb.append("    }\n")
            return sb.toString()
        }
        val ep = s.endpoint
        val urlHasQuery = ep.urlTemplate.contains("{query}")
        sb.append("    override suspend fun search(query: String): List<SearchResponse> {\n")
        sb.append("        val q = query.trim()\n")
        sb.append("        if (q.isBlank()) return emptyList()\n")
        if (urlHasQuery) {
            val urlExpr = interp(ep.urlTemplate, baseUrl, mapOf("query" to "q.enc()"))
            sb.append("        val url = ").append(urlExpr).append("\n")
            if (ep.method == "POST") {
                val bodyExpr = ep.bodyTemplate?.let { tpl ->
                    interp(tpl, null, if (ep.bodyIsJson) mapOf("query" to "q.toJson()") else mapOf("query" to "q.enc()"))
                } ?: "\"\""
                sb.append("        val body = ").append(bodyExpr).append("\n")
                if (ep.bodyIsJson) sb.append("        val text = runCatching { postText(url, body) }.getOrNull() ?: return emptyList()\n")
                else sb.append("        val text = runCatching { postText(url, body, \"application/x-www-form-urlencoded\") }.getOrNull() ?: return emptyList()\n")
            } else sb.append("        val text = runCatching { getText(url) }.getOrNull() ?: return emptyList()\n")
        } else if (ep.bodyTemplate != null) {
            val urlExpr = interp(ep.urlTemplate, baseUrl, emptyMap())
            val bodyExpr = if (ep.bodyIsJson) {
                interp(ep.bodyTemplate, null, mapOf("query" to "q.toJson()"))
            } else {
                interp(ep.bodyTemplate, null, mapOf("query" to "q.enc()"))
            }
            sb.append("        val url = ").append(urlExpr).append("\n")
            sb.append("        val body = ").append(bodyExpr).append("\n")
            if (ep.bodyIsJson) sb.append("        val text = runCatching { postText(url, body) }.getOrNull() ?: return emptyList()\n")
            else sb.append("        val text = runCatching { postText(url, body, \"application/x-www-form-urlencoded\") }.getOrNull() ?: return emptyList()\n")
        } else {
            val urlExpr = interp(ep.urlTemplate, baseUrl, mapOf("query" to "q.enc()"))
            sb.append("        val url = ").append(urlExpr).append("\n")
            if (ep.method == "POST") sb.append("        val text = runCatching { postText(url, \"{}\") }.getOrNull() ?: return emptyList()\n")
            else sb.append("        val text = runCatching { getText(url) }.getOrNull() ?: return emptyList()\n")
        }
        val itemsPath = s.items.itemsPath
        if (itemsPath.isEmpty()) {
            sb.append("        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()\n")
            sb.append("        return arr.objects().mapNotNull { ").append(mapper).append("(it) }.distinctBy { it.url }\n")
        } else {
            sb.append("        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()\n")
            sb.append("        return root.arrAt(").append(qargs(itemsPath)).append(")?.objects().orEmpty().mapNotNull { ")
                .append(mapper).append("(it) }.distinctBy { it.url }\n")
        }
        sb.append("    }\n")
        return sb.toString()
    }

    // =========================================================================== load / lookup

    private fun buildLoadFn(
        flow: ApiFlow,
        baseUrl: String,
        useDetail: Boolean,
        lookup: ApiDetail?,
        lookupReady: Boolean,
        detailRx: UrlRx?,
        lookupRx: UrlRx?,
        primaryType: String,
        movieFallbackType: String,
        lookupType: String
    ): Pair<String, String> {
        val sb = StringBuilder()
        val detail = flow.detail
        val detailTpl = flow.detailUrlTemplate
        val lookupTpl = flow.lookupUrlTemplate ?: flow.cardUrlTemplate

        sb.append("    override suspend fun load(url: String): LoadResponse? {\n")
        if (useDetail && detail != null && detailTpl != null) {
            // Always declare `id` (a slug is used as the id when the page URL has no {id} token),
            // and seed `id`/`slug` for the detail API URL even if the page template only uses one of them.
            val idGroup = detailRx!!.groupFor["id"] ?: detailRx.groupFor["slug"] ?: 1
            val slugGroup = detailRx.groupFor["slug"] ?: idGroup
            sb.append("        val dm = detailUrlRx.find(url)\n")
            sb.append("        if (dm != null) {\n")
            sb.append("            val id = dm.groupValues[").append(idGroup).append("]\n")
            if (detailTpl.contains("{slug}")) {
                if (slugGroup == idGroup) sb.append("            val slug = id\n")
                else sb.append("            val slug = dm.groupValues[").append(slugGroup).append("]\n")
            }
            val subs = LinkedHashMap<String, String>()
            subs["id"] = "id"
            subs["slug"] = if (detailTpl.contains("{slug}")) "slug" else "id"
            detailRx.groupFor.forEach { (token, _) -> if (token != "id" && token != "slug") subs[token] = "id" }
            val dUrl = interp(detail.endpoint.urlTemplate, baseUrl, subs)
            val fetchExpr = if (detail.endpoint.method == "POST") {
                val body = detail.endpoint.bodyTemplate?.let { interp(it, null, subs) } ?: "\"{}\""
                "postText($dUrl, $body)"
            } else "getText($dUrl)"
            sb.append("            val text = runCatching { ").append(fetchExpr).append(" }.getOrNull()\n")
            sb.append("            val root = text?.let { runCatching { JSONObject(it) }.getOrNull() }\n")
            val objExpr = if (detail.rootPath.isEmpty()) "root" else "root?.objAt(${qargs(detail.rootPath)})"
            sb.append("            val s = ").append(objExpr).append("\n")
            val fallback = if (lookupReady && lookup != null) "loadEpisode(id, url)" else "null"
            sb.append("            if (s == null) return ").append(fallback).append("\n")

            val titleKeys = detail.spec.titleKeys.ifEmpty { listOf("title", "name") }
            sb.append("            val title = s.strOf(").append(qargs(titleKeys)).append(") ?: return null\n")

            val props = ArrayList<String>()
            if (detail.plotKeys.isNotEmpty()) {
                sb.append("            val plot = cleanText(s.strOf(").append(qargs(detail.plotKeys)).append("))\n")
                props += "                this.plot = plot"
            }
            val posterKey = detail.spec.posterKey
            if (posterKey != null) {
                sb.append("            val poster = s.strOf(").append(lit(posterKey)).append(")?.let { fixUrlNull(it) }\n")
                props += "                this.posterUrl = poster"
            }
            val bannerKey = detail.bannerKey
            if (bannerKey != null) {
                sb.append("            val banner = s.strOf(").append(lit(bannerKey)).append(")?.let { fixUrlNull(it) }\n")
                props += "                this.backgroundPosterUrl = banner"
            }
            val genreKey = detail.genreKey
            if (genreKey != null) {
                if (detail.genreIsArray) {
                    sb.append("            val tags = s.optJSONArray(").append(lit(genreKey)).append(").strings()\n")
                } else {
                    sb.append("            val tags = s.strOf(").append(lit(genreKey))
                        .append(")?.split(\",\")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()\n")
                }
                props += "                this.tags = tags"
            }
            val yearKey = detail.spec.yearKey
            if (yearKey != null) {
                sb.append("            val year = s.intOf(").append(lit(yearKey)).append(")\n")
                props += "                this.year = year"
            }
            val scoreKey = detail.scoreKey
            if (scoreKey != null) {
                sb.append("            val score = s.strOf(").append(lit(scoreKey))
                    .append(")?.toDoubleOrNull()?.let { if (it > 10) Score.from10(it / 10.0) else Score.from10(it) }\n")
                props += "                this.score = score"
            }

            val hasEpisodes = detail.episodesPath != null
            if (hasEpisodes) {
                val epIdKeys = detail.episodeIdKeys.ifEmpty { listOf("id") }
                val epNumKeys = detail.episodeNumberKeys
                val noExpr = if (epNumKeys.isNotEmpty()) "e.intOf(${qargs(epNumKeys)}) ?: (index + 1)" else "(index + 1)"
                val nameExpr = if (detail.episodeTitleKeys.isNotEmpty()) {
                    "e.strOf(${qargs(detail.episodeTitleKeys)}) ?: \"Episode $D" + "no\""
                } else "\"Episode $D" + "no\""
                sb.append("            val episodes = root.arrAt(").append(qargs(detail.episodesPath!!)).append(").objects().mapIndexedNotNull { index, e ->\n")
                sb.append("                val epId = e.strOf(").append(qargs(epIdKeys)).append(") ?: return@mapIndexedNotNull null\n")
                sb.append("                val no = ").append(noExpr).append("\n")
                sb.append("                val ep = newEpisode(").append(embedDataExpr(flow.embed?.embedField)?.let { "$it ?: epId" } ?: "epId").append(", fix = false)\n")
                sb.append("                ep.name = ").append(nameExpr).append("\n")
                sb.append("                ep.episode = no\n")
                sb.append("                ep.season = 1\n")
                detail.episodeThumbKey?.let { tk ->
                    sb.append("                ep.posterUrl = e.strOf(").append(lit(tk)).append(")?.let { fixUrlNull(it) }\n")
                }
                sb.append("                ep\n")
                sb.append("            }\n")
                sb.append("            return if (episodes.isNotEmpty()) {\n")
                sb.append("                newTvSeriesLoadResponse(title, url, ").append(primaryType).append(", episodes) {\n")
                props.forEach { sb.append(it).append("\n") }
                sb.append("                }\n")
                sb.append("            } else {\n")
                sb.append("                newMovieLoadResponse(title, url, ").append(movieFallbackType).append(", id) {\n")
                props.forEach { sb.append(it).append("\n") }
                sb.append("                }\n")
                sb.append("            }\n")
            } else if (flow.episodeList != null) {
                // Episodes live on their own request: detail -> /api/video/{id} -> episodes[]
                val el = flow.episodeList
                val elUrl = interp(el.endpoint.urlTemplate, baseUrl, mapOf("id" to "id", "slug" to "id"))
                sb.append("            val epText = runCatching { getText(").append(elUrl).append(") }.getOrNull()\n")
                sb.append("            val epRoot = epText?.let { runCatching { JSONObject(it) }.getOrNull() }\n")
                val epIdKeys = el.idKeys.ifEmpty { listOf("id") }
                val noExpr = if (el.numberKeys.isNotEmpty()) "e.intOf(${qargs(el.numberKeys)}) ?: (index + 1)" else "(index + 1)"
                val nameExpr = if (el.titleKeys.isNotEmpty()) "e.strOf(${qargs(el.titleKeys)}) ?: \"Episode \$no\"" else "\"Episode \$no\""
                sb.append("            val episodes = epRoot.arrAt(").append(qargs(el.path)).append(").objects().mapIndexedNotNull { index, e ->\n")
                sb.append("                val epId = e.strOf(").append(qargs(epIdKeys)).append(") ?: return@mapIndexedNotNull null\n")
                sb.append("                val no = ").append(noExpr).append("\n")
                sb.append("                val ep = newEpisode(").append(embedDataExpr(flow.embed?.embedField)?.let { "$it ?: epId" } ?: "epId").append(", fix = false)\n")
                sb.append("                ep.name = ").append(nameExpr).append("\n")
                sb.append("                ep.episode = no\n")
                sb.append("                ep.season = 1\n")
                el.thumbKey?.let { tk ->
                    sb.append("                ep.posterUrl = e.strOf(").append(lit(tk)).append(")?.let { fixUrlNull(it) }\n")
                }
                sb.append("                ep\n")
                sb.append("            }\n")
                sb.append("            return if (episodes.isNotEmpty()) {\n")
                sb.append("                newTvSeriesLoadResponse(title, url, ").append(primaryType).append(", episodes) {\n")
                props.forEach { sb.append(it).append("\n") }
                sb.append("                }\n")
                sb.append("            } else {\n")
                sb.append("                newMovieLoadResponse(title, url, ").append(movieFallbackType).append(", id) {\n")
                props.forEach { sb.append(it).append("\n") }
                sb.append("                }\n")
                sb.append("            }\n")
            } else {
                sb.append("            return newMovieLoadResponse(title, url, ").append(movieFallbackType).append(", id) {\n")
                props.forEach { sb.append(it).append("\n") }
                sb.append("            }\n")
            }
            sb.append("        }\n")
        }

        if (lookupReady && lookup != null && lookupRx != null && lookupTpl != null) {
            val epGroup = lookupRx.groupFor["id"] ?: lookupRx.groupFor["slug"] ?: 1
            sb.append("        val lm = lookupUrlRx.find(url)\n")
            sb.append("        if (lm != null) {\n")
            sb.append("            val epId = lm.groupValues[").append(epGroup).append("]\n")
            sb.append("            loadEpisode(epId, url)?.let { return it }\n")
            sb.append("        }\n")
        }
        sb.append("        return null\n")
        sb.append("    }\n")

        // ---- loadEpisode
        val lookupFn = StringBuilder()
        if (lookupReady && lookup != null && lookupTpl != null) {
            val lUrl = interp(lookup.endpoint.urlTemplate, baseUrl, mapOf("id" to "epId", "slug" to "epId"))
            val fetchExpr = if (lookup.endpoint.method == "POST") "postText($lUrl, \"{}\")" else "getText($lUrl)"
            lookupFn.append("    /** Episode / player page: the episode API exposes it as a single playable entry. */\n")
            lookupFn.append("    private suspend fun loadEpisode(epId: String, url: String): LoadResponse? {\n")
            lookupFn.append("        val text = runCatching { ").append(fetchExpr).append(" }.getOrNull() ?: return null\n")
            lookupFn.append("        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null\n")
            if (lookup.rootPath.isEmpty()) {
                lookupFn.append("        val cur = root\n")
            } else {
                lookupFn.append("        val cur = root.objAt(").append(qargs(lookup.rootPath)).append(") ?: return null\n")
            }
            val titleKeys = lookup.spec.titleKeys.ifEmpty { listOf("title", "name") }
            val numKeys = lookup.episodeNumberKeys.ifEmpty { listOf("episode_number", "episode", "number") }
            lookupFn.append("        val series = cur.strOf(").append(qargs(titleKeys)).append(")\n")
            lookupFn.append("        val epNo = cur.strOf(").append(qargs(numKeys)).append(")\n")
            lookupFn.append("        val title = listOfNotNull(series, epNo?.let { \"Episode $D" + "it\" }).joinToString(\" - \").ifBlank { return null }\n")
            val lProps = ArrayList<String>()
            lookup.spec.posterKey?.let { pk ->
                lookupFn.append("        val poster = cur.strOf(").append(lit(pk)).append(")?.let { fixUrlNull(it) }\n")
                lProps += "            this.posterUrl = poster"
            }
            if (lookup.plotKeys.isNotEmpty()) {
                lookupFn.append("        val plot = cleanText(cur.strOf(").append(qargs(lookup.plotKeys)).append("))\n")
                lProps += "            this.plot = plot"
            }
            lookupFn.append("        return newMovieLoadResponse(title, url, ").append(lookupType).append(", epId) {\n")
            lProps.forEach { lookupFn.append(it).append("\n") }
            lookupFn.append("        }\n")
            lookupFn.append("    }\n")
        }
        return sb.toString() to lookupFn.toString()
    }

    // =========================================================================== loadLinks

    private fun buildLoadLinks(
        a: SiteAnalysis,
        flow: ApiFlow,
        baseUrl: String,
        stream: ApiStream?,
        proxyName: String?,
        cfArg: String,
        lookupReady: Boolean
    ): String {
        if (stream == null) {
            val embed = flow.embed
            if (embed != null) return buildEmbedLoadLinks(embed, baseUrl)
            return "    override suspend fun loadLinks(\n" +
                "        data: String,\n" +
                "        isCasting: Boolean,\n" +
                "        subtitleCallback: (SubtitleFile) -> Unit,\n" +
                "        callback: (ExtractorLink) -> Unit\n" +
                "    ): Boolean {\n" +
                "        // No playback was captured - trying to find streams from the page\n" +
                "        log(\"loadLinks: attempting to find streams for \" + data)\n" +
                "        val pageUrl = if (data.startsWith(\"http\")) data else \"$D" + "mainUrl/$D" + "data\"\n" +
                "        val html = runCatching { getText(pageUrl) }.getOrNull() ?: return false\n" +
                "        var found = false\n" +
                "        // Try iframes on the page\n" +
                "        Regex(\"\"\"<iframe[^>]+src=[\"']([^\"']+)[\"']\"\"\").findAll(html).forEach { m ->\n" +
                "            val link = m.groupValues[1].let { if (it.startsWith(\"//\")) \"https:$D" + "it\" else it }\n" +
                "            if (link.startsWith(\"http\")) {\n" +
                "                if (loadExtractor(link, pageUrl, subtitleCallback, callback)) found = true\n" +
                "            }\n" +
                "        }\n" +
                "        // Try direct stream URLs in scripts\n" +
                "        Regex(\"\"\"[\"'](https?://[^\"'\\\\s]+\\\\.(?:m3u8|mp4|mkv|mpd)[^\"'\\\\s]*)[\"']\"\"\").findAll(html).map { it.groupValues[1] }.distinct().forEach { link ->\n" +
                "            val isM3u8 = link.contains(\".m3u8\")\n" +
                "            callback.invoke(newExtractorLink(name, \"$D" + "name \" + if (isM3u8) \"HLS\" else \"Video\", link, if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {\n" +
                "                this.referer = pageUrl\n" +
                "            })\n" +
                "            found = true\n" +
                "        }\n" +
                "        return found\n" +
                "    }\n"
        }
        val meta = stream.metadata
        val defaultQuality = stream.defaultQuality.ifBlank { "1080p" }
        val defaultQualities = (listOf(defaultQuality) + listOf("1080p", "720p", "480p", "360p").filter { it != defaultQuality })
            .joinToString(", ") { lit(it) }

        val sb = StringBuilder()
        sb.append("    override suspend fun loadLinks(\n")
        sb.append("        data: String,\n")
        sb.append("        isCasting: Boolean,\n")
        sb.append("        subtitleCallback: (SubtitleFile) -> Unit,\n")
        sb.append("        callback: (ExtractorLink) -> Unit\n")
        sb.append("    ): Boolean {\n")
        sb.append("        val epId = data.trim()\n")
        sb.append("        if (epId.isBlank()) return false\n")
        sb.append("        val audioIndex = ${stream.defaultAudioIndex}\n")
        sb.append("        val qualities = ArrayList<String>()\n")
        sb.append("        var server: String? = null\n")
        if (meta != null) {
            val mUrl = interp(meta.urlTemplate, baseUrl, mapOf("id" to "epId", "slug" to "epId"))
            sb.append("        val metaText = runCatching { getText(").append(mUrl).append(") }.getOrNull()\n")
            sb.append("        val meta = metaText?.let { runCatching { JSONObject(it) }.getOrNull() }\n")
            stream.metadataServersPath?.let { path ->
                val keys = listOfNotNull(stream.metadataServerUrlKey).ifEmpty {
                    listOf("url", "host", "link", "domain", "address", "endpoint", "base_url", "src")
                }
                sb.append("        meta?.arrAt(").append(qargs(path)).append(")?.objects()?.forEach { s ->\n")
                sb.append("            if (server.isNullOrBlank()) server = s.strOf(").append(qargs(keys)).append(")\n")
                sb.append("        }\n")
            }
            stream.metadataQualitiesPath?.let { path ->
                val keys = listOfNotNull(stream.metadataQualityKey).ifEmpty {
                    listOf("quality", "label", "resolution", "name", "height", "value")
                }
                sb.append("        meta?.arrAt(").append(qargs(path)).append(")?.objects()?.forEach { q ->\n")
                sb.append("            q.strOf(").append(qargs(keys)).append(")?.let { qualities.add(it) }\n")
                sb.append("        }\n")
            }
        }
        val defaultServer = stream.defaultServer?.takeIf { it.isNotBlank() }
        sb.append("        val serverUrl = server ?: ").append(defaultServer?.let { lit(it) } ?: "\"\"").append("\n")
        sb.append("        if (qualities.isEmpty()) qualities.addAll(listOf(").append(defaultQualities).append("))\n")

        val bodyTpl = stream.startBodyTemplate ?: stream.start.bodyTemplate
        val bodyIsJson = stream.startBodyIsJson

        val startSubs = LinkedHashMap<String, String>()
        if (bodyIsJson) {
            startSubs["q"] = "JSONObject.quote(quality)"
            startSubs["qraw"] = "quality.filter { it.isDigit() }.ifEmpty { \"0\" }"
            startSubs["s"] = "JSONObject.quote(serverUrl)"
            startSubs["sraw"] = "serverUrl.filter { it.isDigit() }.ifEmpty { \"0\" }"
            startSubs["a"] = "JSONObject.quote(audioIndex.toString())"
            startSubs["araw"] = "audioIndex.toString()"
            startSubs["i"] = "JSONObject.quote(epId)"
            startSubs["id"] = "JSONObject.quote(epId)"
        } else {
            startSubs["q"] = "quality.enc()"
            startSubs["qraw"] = "quality.filter { it.isDigit() }.ifEmpty { \"0\" }"
            startSubs["s"] = "serverUrl.enc()"
            startSubs["sraw"] = "serverUrl.filter { it.isDigit() }.ifEmpty { \"0\" }"
            startSubs["a"] = "audioIndex.toString()"
            startSubs["araw"] = "audioIndex.toString()"
            startSubs["i"] = "epId.enc()"
            startSubs["id"] = "epId.enc()"
        }

        val startUrl = interp(stream.start.urlTemplate, baseUrl, mapOf("id" to "epId", "slug" to "epId"))
        val startCall = when {
            bodyTpl != null -> {
                val bodyExpr = interp(bodyTpl, null, startSubs)
                val ct = if (bodyIsJson) "" else ", \"application/x-www-form-urlencoded\""
                "val body = $bodyExpr\n                postText($startUrl, body$ct)"
            }
            stream.start.method == "POST" -> "postText($startUrl, \"{}\")"
            else -> "getText($startUrl)"
        }

        val streamPath = stream.streamUrlPath.ifEmpty { listOf("streamUrl") }
        val linkExpr = if (proxyName != null) "$proxyName.playlist(streamUrl)" else "streamUrl"
        val linkType = when {
            proxyName != null -> "ExtractorLinkType.M3U8"
            else -> {
                val su = stream.sampleUrl.lowercase().substringBefore('?')
                when {
                    su.contains(".mp4") || su.contains(".mkv") || su.contains(".webm") -> "ExtractorLinkType.VIDEO"
                    su.contains(".mpd") -> "ExtractorLinkType.DASH"
                    else -> "ExtractorLinkType.M3U8"
                }
            }
        }

        sb.append("        var emitted = 0\n")
        sb.append("        for (quality in qualities.distinct()) {\n")
        sb.append("            val resText = runCatching {\n")
        sb.append("                ").append(startCall.replace("\n", "\n                ")).append("\n")
        sb.append("            }.getOrNull() ?: continue\n")
        sb.append("            val root = runCatching { JSONObject(resText) }.getOrNull() ?: continue\n")
        sb.append("            val raw = root.strAt(").append(qargs(streamPath)).append(") ?: continue\n")
        sb.append("            val streamUrl = fixUrlNull(raw) ?: continue\n")
        sb.append("            val link = ").append(linkExpr).append("\n")
        sb.append("            callback.invoke(\n")
        sb.append("                newExtractorLink(\n")
        sb.append("                    name,\n")
        sb.append("                    \"$D" + "name $D" + "quality\",\n")
        sb.append("                    link,\n")
        sb.append("                    ").append(linkType).append("\n")
        sb.append("                ) {\n")
        sb.append("                    this.quality = qOf(quality)\n")
        sb.append("                    this.referer = \"$D" + "mainUrl/\"\n")
        sb.append("                    this.headers = mapOf(\"Referer\" to \"$D" + "mainUrl/\", \"User-Agent\" to UA)\n")
        sb.append("                }\n")
        sb.append("            )\n")
        sb.append("            emitted++\n")
        sb.append("        }\n")
        sb.append("        return emitted > 0\n")
        sb.append("    }\n")
        return sb.toString()
    }

    /** loadLinks for a captured embed chain: page -> player id -> source JSON (+ subtitles). */
    private fun buildEmbedLoadLinks(embed: ApiEmbed, baseUrl: String): String {
        val srcUrl = interp(embed.sources.urlTemplate, baseUrl, mapOf("id" to "playerId"))
        val srcCall = if (embed.sources.method == "POST") {
            "postText($srcUrl, \"{}\", extra = mapOf(\"Referer\" to embedUrl))"
        } else {
            "getText($srcUrl, mapOf(\"Referer\" to embedUrl))"
        }
        // raw string in the generated code: Regex("""data-id=["'](\d+)["']""")
        val idRx = "Regex(\"\"\"" + embed.playerIdAttr + "=[\"'](\\d+)[\"']\"\"\")"
        val tracks = embed.tracksPath?.let { "j.arrAt(${qargs(it)})" } ?: "j.optJSONArray(\"tracks\")"
        val referer = embed.referer?.takeIf { it.isNotBlank() } ?: "$baseUrl/"

        val sb = StringBuilder()
        sb.append("    override suspend fun loadLinks(\n")
        sb.append("        data: String,\n")
        sb.append("        isCasting: Boolean,\n")
        sb.append("        subtitleCallback: (SubtitleFile) -> Unit,\n")
        sb.append("        callback: (ExtractorLink) -> Unit\n")
        sb.append("    ): Boolean {\n")
        sb.append("        val embedUrl = data.trim()\n")
        sb.append("        if (!embedUrl.startsWith(\"http\")) return false\n")
        sb.append("        val page = runCatching { getText(embedUrl) }.getOrNull() ?: return false\n")
        sb.append("        val playerId = ").append(idRx).append(".find(page)?.groupValues?.get(1) ?: return false\n")
        sb.append("        val srcText = runCatching { ").append(srcCall).append(" }.getOrNull() ?: return false\n")
        sb.append("        val j = runCatching { JSONObject(srcText) }.getOrNull() ?: return false\n")
        sb.append("        ").append(tracks).append("?.objects()?.forEach { t ->\n")
        sb.append("            val kind = t.strOf(\"kind\")\n")
        sb.append("            if (kind != null && kind != \"captions\" && kind != \"subtitles\") return@forEach\n")
        sb.append("            val sub = t.strOf(\"file\", \"url\") ?: return@forEach\n")
        sb.append("            subtitleCallback.invoke(newSubtitleFile(t.strOf(\"label\") ?: \"Subtitle\", sub))\n")
        sb.append("        }\n")
        sb.append("        val file = j.strOf(\"file\")\n")
        sb.append("            ?: j.optJSONArray(\"sources\")?.objects()?.firstNotNullOfOrNull { it.strOf(\"file\") }\n")
        if (embed.encKey != null) {
            sb.append("        // TODO: the player encrypts the video url in \"").append(embed.encKey)
                .append("\" - decrypt it here (the key is in the player's javascript)\n")
        }
        sb.append("        if (file == null) return false\n")
        sb.append("        callback.invoke(\n")
        sb.append("            newExtractorLink(name, name, file, ExtractorLinkType.M3U8) {\n")
        sb.append("                this.referer = ").append(lit(referer)).append("\n")
        sb.append("                this.headers = mapOf(\"Referer\" to ").append(lit(referer)).append(", \"User-Agent\" to UA)\n")
        sb.append("            }\n")
        sb.append("        )\n")
        sb.append("        return true\n")
        sb.append("    }\n")
        return sb.toString()
    }

    // =========================================================================== mappers / regex
    private fun buildMapper(
        fnName: String,
        spec: ApiItemSpec,
        idKeys: List<String>,
        slugKeys: List<String>,
        cardTpl: String,
        baseUrl: String,
        ctor: String,
        tvType: String
    ): String {
        val titleKeys = spec.titleKeys.ifEmpty { listOf("title", "name") }
        val posterKey = spec.posterKey
        val yearKey = spec.yearKey
        val subs = LinkedHashMap<String, String>()
        subs["id"] = "id"
        val usesSlug = cardTpl.contains("{slug}")
        if (usesSlug) subs["slug"] = "slug"
        val hrefExpr = interp(cardTpl, baseUrl, subs)
        val sb = StringBuilder()
        sb.append("    private fun $fnName(o: JSONObject): SearchResponse? {\n")
        sb.append("        val id = o.strOf(").append(qargs(idKeys.ifEmpty { listOf("id") })).append(") ?: return null\n")
        if (usesSlug) {
            sb.append("        val slug = o.strOf(").append(qargs(slugKeys.ifEmpty { listOf("slug") })).append(") ?: id\n")
        }
        sb.append("        val title = o.strOf(").append(qargs(titleKeys)).append(") ?: return null\n")
        if (posterKey != null) sb.append("        val poster = o.strOf(").append(lit(posterKey)).append(")?.let { fixUrlNull(it) }\n")
        if (yearKey != null) sb.append("        val year = o.intOf(").append(lit(yearKey)).append(")\n")
        sb.append("        val href = ").append(hrefExpr).append("\n")
        sb.append("        return ").append(ctor).append("(title, href, ").append(tvType).append(") {\n")
        if (posterKey != null) sb.append("            this.posterUrl = poster\n")
        if (yearKey != null) sb.append("            this.year = year\n")
        sb.append("        }\n")
        sb.append("    }\n\n")
        return sb.toString()
    }

    private data class UrlRx(val expr: String, val groupFor: Map<String, Int>)

    /** Builds a Kotlin `Regex(...)` expression for a URL template with `{id}` / `{slug}` placeholders. */
    private fun urlRegex(tpl: String): UrlRx {
        val rx = Regex("\\{(id|slug)\\}")
        var i = 0
        var group = 0
        val parts = ArrayList<String>()
        val map = LinkedHashMap<String, Int>()
        while (i < tpl.length) {
            val m = rx.find(tpl, i)
            if (m == null) {
                val rest = tpl.substring(i)
                if (rest.isNotEmpty()) parts += "Regex.escape(${lit(rest)})"
                break
            }
            if (m.range.first > i) parts += "Regex.escape(${lit(tpl.substring(i, m.range.first))})"
            group++
            val token = m.groupValues[1]
            if (token !in map) map[token] = group
            parts += lit("([^/?#&]+)")
            i = m.range.last + 1
        }
        val expr = "Regex(" + parts.joinToString(" + ") + ")"
        return UrlRx(expr, map)
    }

    // =========================================================================== templates

    private fun buildProxy(a: SiteAnalysis, pkg: String, baseUrl: String, ua: String, proxyName: String): String =
        fill(
            PROXY_TEMPLATE,
            "pkg" to pkg,
            "proxyName" to proxyName,
            "site" to esc(baseUrl),
            "ua" to esc(ua)
        )

    private fun qargs(keys: List<String>): String = keys.joinToString(", ") { lit(it) }

    /** A header value that was made for one request: a signature, a session token, a timestamp. */
    internal fun looksEphemeralHeader(name: String, value: String): Boolean {
        if (Regex("(sign|signature|token|csrf|xsrf|nonce|auth|session|timestamp|expiry|expires)").containsMatchIn(name.lowercase())) return true
        // a unix time in seconds or milliseconds
        if (Regex("(?<![0-9])(1[6-9][0-9]{8}|1[6-9][0-9]{11})(?![0-9])").containsMatchIn(value)) return true
        // a dotted, long value is a signed payload (v1.xxx.yyy.zzz)
        if (value.length >= 40 && value.count { it == '.' } >= 2) return true
        // a base64 part that decodes to JSON encodes the request itself (ids, timestamps, a signature)
        return value.split('.').any { part -> decodesToJson(part) }
    }

    private fun decodesToJson(part: String): Boolean {
        if (part.length < 12) return false
        return runCatching {
            val n = part.replace('-', '+').replace('_', '/')
            val padded = n.padEnd((n.length + 3) / 4 * 4, '=')
            val text = String(java.util.Base64.getDecoder().decode(padded), Charsets.UTF_8).trimStart()
            text.startsWith("{") || text.startsWith("[")
        }.getOrDefault(false)
    }

    /** Reads the embed page url out of an episode object, e.g. e.optJSONObject("embed_url")?.strOf("sub"). */
    private fun embedDataExpr(field: List<String>?): String? {
        if (field == null) return null
        return when (field.size) {
            1 -> "e.strOf(${lit(field[0])})"
            2 -> "e.optJSONObject(${lit(field[0])})?.strOf(${lit(field[1])})"
            else -> "e.strOf(${lit(field.last())})"
        }
    }

    /** Escapes literal chunks and splices `${expr}` for `{token}` placeholders. */
    private fun interp(tpl: String, baseUrl: String?, subs: Map<String, String>): String {
        val sb = StringBuilder("\"")
        var i = 0
        val base = baseUrl?.trimEnd('/')
        if (!base.isNullOrEmpty() && (tpl == base || tpl.startsWith("$base/") || tpl.startsWith("$base?") || tpl.startsWith("$base#"))) {
            sb.append(D).append("mainUrl")
            i = base.length
        }
        val rx = Regex("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}")
        while (i < tpl.length) {
            val m = rx.find(tpl, i)
            if (m == null) {
                sb.append(esc(tpl.substring(i)))
                break
            }
            if (m.range.first > i) sb.append(esc(tpl.substring(i, m.range.first)))
            val key = m.groupValues[1]
            val expr = subs[key]
            if (expr != null) sb.append(D).append("{").append(expr).append("}")
            else sb.append(esc(m.value))
            i = m.range.last + 1
        }
        sb.append("\"")
        return sb.toString()
    }

    private fun fill(template: String, vararg values: Pair<String, String>): String {
        var out = template
        for ((k, v) in values) out = out.replace("{{$k}}", v)
        return out.replace('§', '$')
    }

    private val JSON_HELPERS = """    private fun JSONObject?.arrAt(vararg path: String): JSONArray? {
        if (path.isEmpty()) return null
        var cur: JSONObject? = this
        for (i in 0 until path.size - 1) cur = cur?.optJSONObject(path[i]) ?: return null
        return cur?.optJSONArray(path.last())
    }

    private fun JSONObject?.objAt(vararg path: String): JSONObject? {
        var cur: Any? = this
        for (k in path) {
            cur = when (val c = cur) {
                is JSONObject -> c.opt(k)
                is JSONArray -> k.toIntOrNull()?.let { c.opt(it) }
                else -> null
            }
            if (cur == null || cur == JSONObject.NULL) return null
        }
        return cur as? JSONObject
    }

    private fun JSONObject?.strAt(vararg path: String): String? {
        if (path.isEmpty()) return null
        var cur: Any? = this
        for (i in 0 until path.size - 1) {
            cur = (cur as? JSONObject)?.opt(path[i]) ?: return null
            if (cur == JSONObject.NULL) return null
        }
        val v = (cur as? JSONObject)?.opt(path.last()) ?: return null
        return when (v) {
            null, JSONObject.NULL -> null
            is String -> v
            is Number, is Boolean -> v.toString()
            else -> null
        }
    }

    private fun JSONObject.strOf(vararg keys: String): String? {
        for (k in keys) {
            if (!has(k) || isNull(k)) continue
            val s = when (val v = opt(k)) {
                is String -> v.trim()
                is Number, is Boolean -> v.toString()
                else -> null
            }
            if (!s.isNullOrBlank()) return s
        }
        return null
    }

    private fun JSONObject.intOf(vararg keys: String): Int? {
        for (k in keys) {
            if (!has(k) || isNull(k)) continue
            val n = when (val v = opt(k)) {
                is Number -> v.toInt()
                is String -> v.trim().toIntOrNull() ?: v.trim().toDoubleOrNull()?.toInt()
                else -> null
            }
            if (n != null) return n
        }
        return null
    }

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until length()) optJSONObject(i)?.let { out.add(it) }
        return out
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until length()) {
            val s = when (val v = opt(i)) {
                is String -> v.trim()
                is Number, is Boolean -> v.toString()
                else -> null
            }
            if (!s.isNullOrBlank()) out.add(s)
        }
        return out
    }

    private fun cleanText(s: String?): String? {
        val v = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (v.contains('<')) runCatching { Jsoup.parse(v).text().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } else v
    }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

"""

    private val PROVIDER_TEMPLATE = """// Generated by CS3 Extension Builder on {{date}}
// Site: {{baseUrl}}
// API-driven provider — catalogue, details and playback were reconstructed from the captured JSON flow.
package {{pkg}}

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

class {{name}}Provider : MainAPI() {
    override var mainUrl = {{baseUrlLit}}
    override var name = {{nameLit}}
    override var lang = {{langLit}}
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf({{types}})

{{cfField}}    private val defaultHeaders = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, text/plain, */*",
        "Referer" to "§mainUrl/",
        "Origin" to mainUrl,
        "X-Requested-With" to "XMLHttpRequest"{{extraHeaders}}
    )

    override val mainPage = mainPageOf(
        "all" to "Latest"
    )

    // ---------------------------------------------------------------- HTTP

    private fun log(message: String) = {{name}}Settings.log(message)

    private suspend fun getText(url: String, extra: Map<String, String> = emptyMap()): String {
        log("GET " + url)
        val res = app.get(url, headers = defaultHeaders + extra, timeout = 60L{{cfArg}})
        log("GET " + url + " -> " + res.code + " (" + res.text.length + " chars)")
        if (res.code !in 200..299) throw ErrorLoadingException("§name §{res.code}: §url")
        return res.text
    }

    private suspend fun postText(url: String, body: String, contentType: String = "application/json", extra: Map<String, String> = emptyMap()): String {
        log("POST " + url + " " + body.take(300))
        val res = app.post(
            url,
            headers = defaultHeaders + ("Content-Type" to contentType) + extra,
            requestBody = body.toRequestBody(contentType.toMediaType()),
            timeout = 60L{{cfArg}}
        )
        log("POST " + url + " -> " + res.code + " (" + res.text.length + " chars)")
        if (res.code !in 200..299) throw ErrorLoadingException("§name §{res.code}: §url")
        return res.text
    }

    // ---------------------------------------------------------------- JSON helpers

{{helpers}}{{mappers}}{{urlRxs}}    // ---------------------------------------------------------------- catalogue

{{listFn}}

{{searchFn}}

    // ---------------------------------------------------------------- details

{{loadFn}}
{{lookupFn}}
    // ---------------------------------------------------------------- playback

{{loadLinksFn}}
    private fun qOf(label: String): Int {
        val l = label.lowercase()
        return when {
            l.contains("2160") || l.contains("4k") -> Qualities.P2160.value
            l.contains("1440") -> Qualities.P1440.value
            l.contains("1080") -> Qualities.P1080.value
            l.contains("720") -> Qualities.P720.value
            l.contains("480") -> Qualities.P480.value
            l.contains("360") || l.contains("sd") -> Qualities.P360.value
            else -> getQualityFromName(label)
        }
    }

    companion object {
        const val UA = "{{ua}}"
    }
}
"""

    private val PROXY_TEMPLATE = """// Generated by CS3 Extension Builder — localhost proxy for image-wrapped HLS.
package {{pkg}}

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * The site serves HLS with every file disguised as an image:
 *   - playlists are PNG files: 8-byte PNG signature followed by the m3u8 text
 *   - segments are JPEG files: 20-byte JPEG/APP0 header followed by the media bytes
 * ExoPlayer has no hook to strip those headers, so this localhost server rewrites the playlist
 * and strips the image headers on the fly, serving plain HLS to the player.
 */
object {{proxyName}} {
    private const val SITE = "{{site}}"

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "cs3-hls-proxy").apply { isDaemon = true }
    }

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    var userAgent: String = "{{ua}}"

    @Synchronized
    private fun port(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = try {
                    s.accept()
                } catch (_: Throwable) {
                    break
                }
                pool.execute { handle(c) }
            }
        }
        return s.localPort
    }

    private fun enc(u: String) = URLEncoder.encode(u, "UTF-8")

    fun playlist(upstream: String): String = "http://127.0.0.1:§{port()}/p.m3u8?u=§{enc(upstream)}"

    private fun segment(upstream: String): String = "http://127.0.0.1:§{port()}/s?u=§{enc(upstream)}"

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Referer", "§SITE/")
        c.setRequestProperty("Origin", SITE)
        return c
    }

    private fun readAll(i: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = i.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun respond(o: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = if (code in 200..299) "OK" else "Error"
        val head = "HTTP/1.1 §code §reason\r\nContent-Type: §type\r\nContent-Length: §{body.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
        o.write(head.toByteArray(Charsets.US_ASCII))
        o.write(body)
        o.flush()
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val lines = ArrayList<String>()
                val sb = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0) break
                    if (b == '\n'.code) {
                        val l = sb.toString().trimEnd('\r')
                        sb.setLength(0)
                        if (l.isEmpty()) break
                        lines.add(l)
                    } else sb.append(b.toChar())
                }
                val req = lines.firstOrNull() ?: return
                val target = req.split(" ").getOrNull(1) ?: return
                val upstream = target.substringAfter("u=", "").substringBefore("&")
                    .let { URLDecoder.decode(it, "UTF-8") }
                if (upstream.isBlank()) return respond(s.getOutputStream(), 400, "text/plain", ByteArray(0))
                val out = s.getOutputStream()
                if (target.startsWith("/p.m3u8")) servePlaylist(out, upstream) else serveSegment(out, upstream)
            } catch (_: Throwable) {
                try {
                    respond(s.getOutputStream(), 502, "text/plain", ByteArray(0))
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** Strips the PNG (8 byte) or JPEG/APP0 (20 byte) wrapper, like the site's own loader. */
    private fun decode(data: ByteArray): ByteArray {
        if (data.size > 20) {
            val jpeg = (data[0].toInt() and 0xff) == 255 && (data[1].toInt() and 0xff) == 216 &&
                (data[2].toInt() and 0xff) == 255 && (data[3].toInt() and 0xff) == 224
            if (jpeg) return data.copyOfRange(20, data.size)
        }
        if (data.size > 8 && (data[0].toInt() and 0xff) == 137 && data[1] == 'P'.code.toByte() &&
            data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()
        ) return data.copyOfRange(8, data.size)
        return data
    }

    private fun resolve(base: String, ref: String): String = try {
        URI(base).resolve(ref.trim()).toString()
    } catch (_: Throwable) {
        ref
    }

    private fun servePlaylist(out: OutputStream, upstream: String) {
        val c = open(upstream)
        val code = c.responseCode
        if (code !in 200..299) return respond(out, code, "text/plain", ByteArray(0))
        val text = String(decode(readAll(c.inputStream)), Charsets.UTF_8)
        val base = c.url.toString()
        val uriRegex = Regex("URI=\"([^\"]+)\"")
        val rewritten = text.lines().joinToString("\n") { raw ->
            val line = raw.trimEnd('\r')
            when {
                line.isBlank() -> line
                line.startsWith("#") -> uriRegex.replace(line) { m ->
                    val abs = resolve(base, m.groupValues[1])
                    val local = if (isPlaylist(abs)) playlist(abs) else segment(abs)
                    "URI=\"§local\""
                }

                else -> {
                    val abs = resolve(base, line)
                    if (isPlaylist(abs)) playlist(abs) else segment(abs)
                }
            }
        }
        respond(out, 200, "application/vnd.apple.mpegurl", rewritten.toByteArray(Charsets.UTF_8))
    }

    private fun isPlaylist(url: String): Boolean {
        val path = url.substringBefore("?")
        return path.endsWith(".m3u8") || path.endsWith(".png")
    }

    private fun serveSegment(out: OutputStream, upstream: String) {
        val c = open(upstream)
        val code = c.responseCode
        if (code !in 200..299) return respond(out, code, "text/plain", ByteArray(0))
        val raw = readAll(c.inputStream)
        val data = decode(raw)
        val type = when {
            data !== raw && data.isNotEmpty() && data[0] == 0x47.toByte() -> "video/mp2t"
            data !== raw -> "video/mp4"
            else -> c.contentType ?: "application/octet-stream"
        }
        respond(out, 200, type, data)
    }
}
"""
}
