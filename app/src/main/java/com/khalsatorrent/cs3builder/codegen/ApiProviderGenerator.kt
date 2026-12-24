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
        val hasEpisodesList = detail?.episodesPath != null || flow.episodeList != null
        val seriesType = when {
            anime -> "TvType.Anime"
            "NSFW" in typeList -> "TvType.NSFW"
            "AsianDrama" in typeList -> "TvType.AsianDrama"
            else -> "TvType.TvSeries"
        }
        val movieType = when {
            anime -> "TvType.AnimeMovie"
            "NSFW" in typeList -> "TvType.NSFW"
            else -> "TvType.Movie"
        }
        val primaryType = if (anime || hasEpisodesList || "TvSeries" in typeList) seriesType else movieType
        val searchCtor = if (primaryType == movieType) "newMovieSearchResponse" else "newTvSeriesSearchResponse"

        // ---- card link + id fields
        val listSpec = flow.list.items
        val cardTpl = if (useDetail) detailTpl!! else (flow.cardUrlTemplate ?: lookupTpl!!)
        val cardSlugKeys = (listOfNotNull(flow.slugField, listSpec.slugKey)).distinct()
        val cardIdKeys: List<String> = if (useDetail) {
            (listOfNotNull(flow.idField) + listSpec.idKeys + listOfNotNull(listSpec.slugKey) + listOfNotNull(flow.slugField)).distinct()
        } else {
            listOfNotNull(flow.cardField, flow.lookupIdField).ifEmpty { listSpec.idKeys }.distinct()
        }

        // ---- mappers
        val posterKeys = flow.lists.mapNotNull { it.items.posterKey }.distinct()
        val movieTpl = flow.movie?.pageTemplate?.takeIf { useDetail && it != detailTpl }
        val listMapper = buildMapper("toSearch", listSpec, cardIdKeys, cardSlugKeys, cardTpl, baseUrl, searchCtor, primaryType, movieType, posterKeys, movieTpl)
        val search = flow.search
        var searchFnName = "toSearch"
        val extraMappers = StringBuilder()
        if (search != null && !search.sameShapeAsList) {
            searchFnName = "searchItemToSearch"
            val sSpec = search.items
            val sIdKeys = cardIdKeys.filter { it in sSpec.fields.keys }
                .ifEmpty { (sSpec.idKeys + listOfNotNull(sSpec.slugKey)).ifEmpty { cardIdKeys } }
            val sSlugKeys = cardSlugKeys.filter { it in sSpec.fields.keys }.ifEmpty { listOfNotNull(sSpec.slugKey) }
            extraMappers.append(buildMapper(searchFnName, sSpec, sIdKeys, sSlugKeys, cardTpl, baseUrl, searchCtor, primaryType, movieType, listOfNotNull(sSpec.posterKey), movieTpl))
        }

        // ---- URL regexes for load()
        val detailRx = if (useDetail) urlRegex(detailTpl!!) else null
        val lookupRx = if (lookupReady) urlRegex(lookupTpl!!) else null
        val urlRxs = StringBuilder()
        if (detailRx != null) urlRxs.append("    private val detailUrlRx = ${detailRx.expr}\n")
        if (movieTpl != null) urlRxs.append("    private val movieUrlRx = ${urlRegex(movieTpl).expr}\n")
        if (lookupRx != null) urlRxs.append("    private val lookupUrlRx = ${lookupRx.expr}\n")

        // ---- request headers
        val extraHeaders = StringBuilder()
        val capturedHeaders = ArrayList<Pair<String, String>>()
        a.headers.forEach { (k, v) ->
            val lk = k.lowercase()
            if (lk in setOf("referer", "origin", "user-agent", "accept", "x-requested-with", "content-type", "accept-language", "accept-encoding", "connection", "cookie", "host", "content-length")) return@forEach
            if (a.auth?.header.equals(k, true)) return@forEach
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

        val imageWrapped = stream?.imageWrapped == true
        val proxyName = if (imageWrapped) "${name}Proxy" else null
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
            "extraHeaders" to extraHeaders.toString(),
            "posterFn" to posterFunction(flow),
            "mappers" to (listMapper + extraMappers.toString()),
            "urlRxs" to urlRxs.toString(),
            "sections" to flow.lists.mapIndexed { i, l -> "        \"$i\" to ${lit(l.label)}" }.joinToString(",\n"),
            "listCases" to flow.lists.mapIndexed { i, l -> listCase(i, l, baseUrl) }.joinToString("\n"),
            "searchFn" to buildSearchFn(flow, baseUrl, searchFnName),
            "enrich" to (if (HelperTemplates.wantsMeta(typeList)) "loadPage(url)?.let { ${name}Meta.enrich(it) }" else "loadPage(url)"),
            "loadFn" to buildLoadFn(flow, baseUrl, useDetail, lookupReady, detailRx, lookupRx, seriesType, movieType),
            "lookupFn" to (if (lookupReady) buildLookupFn(lookup!!, baseUrl, movieType, seriesType, flow.stream?.byNumber == true) else ""),
            "loadLinksFn" to buildLoadLinks(a, flow, baseUrl, proxyName),
            "ua" to esc(ua),
            "auth" to (a.auth?.let { authFunction(it, baseUrl, name) } ?: ""),
            "get" to (if (a.auth == null) "app.get(url, headers = defaultHeaders + extra, " else "keyed { key -> app.get(url, headers = defaultHeaders + extra + key, "),
            "post" to (if (a.auth == null) "app.post(" else "keyed { key -> app.post("),
            "key" to (if (a.auth == null) "" else " + key"), "end" to (if (a.auth == null) "" else " }"),
            "accept" to (if (a.embeddedJson) "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8\"" else "application/json, text/plain, */*\""),
            "ajaxHeader" to (if (a.embeddedJson) "" else ",\n        \"X-Requested-With\" to \"XMLHttpRequest\""),
            "getJson" to (if (a.embeddedJson) "getText(url, extra)?.let { parse(it) ?: embedded(it) }" else "parse(getText(url, extra))"),
            "embedded" to (if (a.embeddedJson) EmbeddedJson.KOTLIN else "")
        )
        return ApiGeneration(
            provider = provider,
            proxyFileName = proxyName?.let { "$it.kt" },
            proxy = proxyName?.let { buildProxy(a, pkg, baseUrl, ua, it) }
        )
    }

    // =========================================================================== requests

    /** Asks for the key every request needs, keeps it for a while and renews it when it is refused. */
    private fun authFunction(f: AuthFlow, baseUrl: String, name: String): String {
        val url = interp(f.url, baseUrl, emptyMap())
        val json = f.body?.trimStart()?.startsWith("{") != false
        val request = if (f.method == "POST") "app.post(\n                    $url, headers = defaultHeaders, timeout = 30L, interceptor = if (${name}Settings.useCloudflare) cf else null,\n" +
            "                    requestBody = ${lit(f.body.orEmpty())}.toByteArray().toRequestBody(\"${if (json) "application/json" else "application/x-www-form-urlencoded"}\".toMediaType())\n                )"
            else "app.get($url, headers = defaultHeaders, timeout = 30L, interceptor = if (${name}Settings.useCloudflare) cf else null)"
        return """
    // The site gives every visitor a key that works for a while
    @Volatile private var visitorKey: Pair<String, Long>? = null
    private val keyLock = Mutex()

    private suspend fun key(refused: String? = null): Map<String, String> {
        val value = keyLock.withLock {
            visitorKey?.takeIf { (k, time) -> k != refused && System.currentTimeMillis() - time < 15 * 60_000 }?.first ?: runCatching {
                val res = $request
                log("new key: " + res.code)
                at(parse(res.text), ${qargs(f.path)})?.toString()
            }.getOrNull()?.also { visitorKey = it to System.currentTimeMillis() }
        } ?: return emptyMap()
        return mapOf(${lit(f.header)} to ${lit(f.prefix)} + value)
    }

    /** Sends a request with the key; when the key is refused, once more with a new one. */
    private suspend fun keyed(request: suspend (Map<String, String>) -> NiceResponse): NiceResponse {
        val first = key()
        val res = request(first)
        if (res.code != 401 && res.code != 403) return res
        val again = key(refused = visitorKey?.first)
        return if (again.isEmpty() || again == first) res else request(again)
    }
"""
    }

    /** The generated call for a captured request: `getJson("...")` or `postJson("...", "...")`. */
    private fun call(ep: ApiEndpoint, baseUrl: String, subs: Map<String, String>): String {
        // In a JSON body {id} is a quoted text and {idraw} a bare number; elsewhere values are URL-encoded
        val inUrl = subs.mapValues { (k, v) -> if (k == "page" || v == "id" || v.endsWith(".enc()") || v.startsWith("(")) v else v }
        val url = interp(ep.urlTemplate, baseUrl, inUrl)
        if (ep.method != "POST" && ep.bodyTemplate == null) return "getJson($url)"
        val body = ep.bodyTemplate ?: "{}"
        val inBody = LinkedHashMap<String, String>()
        subs.forEach { (k, v) ->
            val plain = v.removeSuffix(".enc()").removeSuffix(".encPath()")
            if (ep.bodyIsJson) {
                if (k == "page") inBody[k] = plain else { inBody[k] = "JSONObject.quote($plain)"; inBody[k + "raw"] = if (k == "s" || k == "e") "$plain" else "$plain.ifBlank { \"0\" }" }
            } else inBody[k] = if (k == "page") plain else "$plain.enc()"
        }
        return "postJson($url, " + interp(body, null, inBody) + (if (ep.bodyIsJson) "" else ", \"application/x-www-form-urlencoded\"") + ")"
    }

    private fun listCase(i: Int, l: ApiList, baseUrl: String): String {
        val page = when {
            l.pageStep > 1 -> "(page - 1) * ${l.pageStep}"
            l.pageStart == 0 -> "page - 1"
            else -> "page"
        }
        val more = when {
            l.pageParam == null -> "0"
            l.totalPagesPath != null -> "at(root, ${qargs(l.totalPagesPath)})"
            l.hasNextPath != null -> "at(root, ${qargs(l.hasNextPath)})"
            else -> "null"
        }
        val path = if (l.items.itemsPath.isEmpty()) "" else ", " + qargs(l.items.itemsPath)
        // "movies", "?kind=show": says what is in the list when the titles themselves do not
        val hint = (l.items.itemsPath.filter { it.toIntOrNull() == null } + Regex("(?i)(movies?|films?|tv|shows?|series|anime)").findAll(l.endpoint.urlTemplate.substringAfter("://").substringAfter('/')).map { it.value }).joinToString(" ")
            .takeIf { h -> Regex("(?i)movie|film").containsMatchIn(h) != Regex("(?i)tv|show|series").containsMatchIn(h) }.orEmpty()
        return "            $i -> {\n                val root = ${call(l.endpoint, baseUrl, mapOf("page" to page))}\n                rows(root, ${lit(hint)}, page, ${l.pageParam != null}, $more$path)\n            }"
    }

    private fun buildSearchFn(flow: ApiFlow, baseUrl: String, mapper: String): String {
        val s = flow.search ?: return """    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        // No search was captured: look through the first pages of every list instead
        return coroutineScope {
            mainPage.indices.flatMap { section -> (1..3).map { page -> async { fetchList(section, page).first } } }.awaitAll().flatten()
        }.filter { it.name.contains(q, true) }.distinctBy { it.url }
    }
"""
        val inPath = Regex("/[^?]*\\{query}").containsMatchIn(s.endpoint.urlTemplate.substringAfter("://").substringBefore('?'))
        val path = if (s.items.itemsPath.isEmpty()) "" else ", " + qargs(s.items.itemsPath)
        return """    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val root = ${call(s.endpoint, baseUrl, mapOf("query" to if (inPath) "q.encPath()" else "q.enc()"))}
        return ${if (s.grouped) "groupsAt(root" + (if (s.items.itemsPath.size > 1) ", " + qargs(s.items.itemsPath.dropLast(1)) else "") + ")" else "listAt(root$path)"}.mapNotNull { $mapper(it) }.distinctBy { it.url }
    }
"""
    }

    // =========================================================================== title page

    private fun buildLoadFn(
        flow: ApiFlow, baseUrl: String, useDetail: Boolean, lookupReady: Boolean, detailRx: UrlRx?, lookupRx: UrlRx?, seriesType: String, movieType: String
    ): String {
        val sb = StringBuilder()
        val detail = flow.detail
        val detailTpl = flow.detailUrlTemplate
        val byNumber = flow.stream?.byNumber == true
        val withTitle = flow.stream?.withTitle == true
        sb.append("    private suspend fun loadPage(url: String): LoadResponse? {\n")
        if (useDetail && detail != null && detailTpl != null) {
            // Always declare `id` (a slug is used as the id when the page URL has no {id} token)
            val idGroup = detailRx!!.groupFor["id"] ?: detailRx.groupFor["slug"] ?: 1
            val slugGroup = detailRx.groupFor["slug"] ?: idGroup
            val movie = flow.movie
            val ownPage = movie != null && movie.pageTemplate != detailTpl
            if (ownPage) sb.append("        val mm = movieUrlRx.find(url)\n        var movie = mm != null\n        val dm = mm ?: detailUrlRx.find(url)\n")
            else sb.append("        val dm = detailUrlRx.find(url)\n")
            sb.append("        if (dm != null) {\n")
            sb.append("            val id = dm.groupValues[$idGroup].dec()\n")
            if (slugGroup != idGroup) sb.append("            val slug = dm.groupValues[$slugGroup].dec()\n")
            val slugVar = if (slugGroup != idGroup) "slug" else "id"
            val object0 = if (detail.rootPath.isEmpty()) "root as? JSONObject" else "at(root, ${qargs(detail.rootPath)}) as? JSONObject"
            val ids = mapOf("id" to "id.enc()", "slug" to "$slugVar.enc()")
            if (ownPage && movie != null) {
                sb.append("            suspend fun ask(movie: Boolean) = if (movie) ").append(call(movie.endpoint, baseUrl, ids)).append(" else ").append(call(detail.endpoint, baseUrl, ids)).append("\n")
                sb.append("            var root = ask(movie)\n            var s = ").append(object0).append("\n")
                sb.append("            // A list does not always tell a movie from a series\n")
                sb.append("            if (s?.strOf(").append(qargs(detail.spec.titleKeys.ifEmpty { listOf("title", "name") })).append(") == null) {\n                movie = !movie\n                root = ask(movie)\n                s = ").append(object0).append("\n            }\n")
            } else {
                sb.append("            val root = ").append(call(detail.endpoint, baseUrl, ids)).append("\n")
                sb.append("            val s = ").append(object0).append("\n")
            }
            sb.append("            if (s == null) return ").append(if (lookupReady) "loadEpisode(id, url)" else "null").append("\n")
            sb.append("            val title = s.strOf(").append(qargs(detail.spec.titleKeys.ifEmpty { listOf("title", "name") })).append(") ?: return null\n")

            val props = ArrayList<String>()
            fun prop(name: String, expr: String) {
                sb.append("            val ").append(name).append(" = ").append(expr).append("\n")
                props += when (name) { "poster" -> "this.posterUrl = poster"; "banner" -> "this.backgroundPosterUrl = banner"; else -> "this.$name = $name" }
            }
            if (detail.plotKeys.isNotEmpty()) prop("plot", "cleanText(s.strOf(${qargs(detail.plotKeys)}))")
            detail.spec.posterKey?.let { prop("poster", "poster(s.strOf(${lit(it)}))") }
            detail.bannerKey?.takeIf { it != detail.spec.posterKey }?.let { prop("banner", "poster(s.strOf(${lit(it)}))") }
            detail.genreKey?.let { prop("tags", "names(s.opt(${lit(it)}))") }
            detail.spec.yearKey?.let { prop("year", "yearOf(s.strOf(${lit(it)}))") }
            detail.scoreKey?.let { prop("score", "s.strOf(${lit(it)})?.toDoubleOrNull()?.takeIf { it > 0 }?.let { if (it > 10) Score.from10(it / 10.0) else Score.from10(it) }") }

            val el = flow.episodeList
            val hasEpisodes = detail.episodesPath != null || el != null
            if (hasEpisodes) {
                val idKeys = (el?.idKeys ?: detail.episodeIdKeys)
                val numKeys = (el?.numberKeys ?: detail.episodeNumberKeys)
                val titleKeys = (el?.titleKeys ?: detail.episodeTitleKeys)
                val thumb = if (el != null) el.thumbKey else detail.episodeThumbKey
                val items = when {
                    el == null -> "listAt(root, ${qargs(detail.episodesPath!!)})"
                    el.perSeason -> "coroutineScope {\n                seasonsOf(${flow.seasonsPath?.let { "at(root, ${qargs(it)})" } ?: "null"}).map { season ->\n" +
                        "                    async { listAt(${call(el.endpoint, baseUrl, mapOf("id" to "id.enc()", "slug" to "$slugVar.enc()", "s" to "season"))}${if (el.path.isEmpty()) "" else ", " + qargs(el.path)}).onEach { if (!it.has(SEASON)) it.put(SEASON, season) } }\n" +
                        "                }.awaitAll().flatten()\n            }"
                    else -> "listAt(${call(el.endpoint, baseUrl, mapOf("id" to "id.enc()", "slug" to "$slugVar.enc()"))}${if (el.path.isEmpty()) "" else ", " + qargs(el.path)})"
                }
                sb.append("            val items = ").append(items).append("\n")
                sb.append("            val perSeason = HashMap<Int?, Int>()\n")
                sb.append("            val episodes = items.mapNotNull { e ->\n")
                sb.append("                val season = e.intOf(SEASON, \"season_number\", \"seasonNumber\", \"season\", \"season_no\")\n")
                sb.append("                val count = (perSeason[season] ?: 0) + 1\n")
                sb.append("                perSeason[season] = count\n")
                sb.append("                val number = ").append(if (numKeys.isNotEmpty()) "e.intOf(${qargs(numKeys)}) ?: count" else "count").append("\n")
                val fallbackData = if (withTitle) "e.strOf(${qargs(idKeys.ifEmpty { listOf("id") })})?.let { \"§id|§it\" }" else if (byNumber) "\"§id|§{season ?: 1}|§number\"" else "e.strOf(${qargs(idKeys.ifEmpty { listOf("id") })})"
                val embedData = embedDataExpr(flow.embed?.embedField)
                val streamData = flow.episodeStream?.let { "directOf(e, ${qargs(it)})" }
                sb.append("                val data = ").append(listOfNotNull(streamData, embedData, fallbackData).joinToString(" ?: ")).append(if (byNumber) "\n" else " ?: return@mapNotNull null\n")
                sb.append("                newEpisode(data, {\n")
                sb.append("                    this.name = ").append(if (titleKeys.isNotEmpty()) "e.strOf(${qargs(titleKeys)})" else "null").append("\n")
                sb.append("                    this.season = season\n                    this.episode = number\n")
                thumb?.let { sb.append("                    this.posterUrl = poster(e.strOf(").append(lit(it)).append("))\n") }
                sb.append("                    this.description = cleanText(e.strOf(\"description\", \"overview\", \"synopsis\", \"plot\"))\n")
                sb.append("                }, fix = false)\n            }\n")
                sb.append("            if (episodes.isNotEmpty()) return newTvSeriesLoadResponse(title, url, ").append(seriesType).append(", episodes) {\n")
                props.forEach { sb.append("                ").append(it).append("\n") }
                sb.append("            }\n")
            }
            val movieData = listOfNotNull(flow.detailStream?.let { "directOf(s, ${qargs(it)})" }, if (flow.movie?.stream != null) "\"movie:§id\"" else if (withTitle) "\"§id|\"" else if (byNumber) "\"§id|1|1\"" else "id").joinToString(" ?: ")
            sb.append("            return newMovieLoadResponse(title, url, ").append(movieType).append(", ").append(movieData).append(") {\n")
            props.forEach { sb.append("                ").append(it).append("\n") }
            sb.append("            }\n        }\n")
        }
        if (lookupReady && lookupRx != null) {
            val g = lookupRx.groupFor["id"] ?: lookupRx.groupFor["slug"] ?: 1
            sb.append("        lookupUrlRx.find(url)?.let { m -> loadEpisode(m.groupValues[").append(g).append("].dec(), url)?.let { return it } }\n")
        }
        sb.append("        return null\n    }\n")
        return sb.toString()
    }

    /** Episode / player page: its API names the series and usually lists all of its episodes. */
    private fun buildLookupFn(lookup: ApiDetail, baseUrl: String, type: String, seriesType: String, byNumber: Boolean): String {
        val sb = StringBuilder("\n    /** Episode / player page: its API names the series and lists the episodes. */\n")
        sb.append("    private suspend fun loadEpisode(epId: String, url: String): LoadResponse? {\n")
        sb.append("        val root = ").append(call(lookup.endpoint, baseUrl, mapOf("id" to "epId.enc()", "slug" to "epId.enc()"))).append("\n")
        sb.append("        val cur = ").append(if (lookup.rootPath.isEmpty()) "root as? JSONObject" else "at(root, ${qargs(lookup.rootPath)}) as? JSONObject").append(" ?: return null\n")
        sb.append("        val series = cur.strOf(").append(qargs(lookup.spec.titleKeys.ifEmpty { listOf("title", "name") })).append(")\n")
        sb.append("        val number = cur.strOf(").append(qargs(lookup.episodeNumberKeys.ifEmpty { listOf("episode_number", "episode", "number") })).append(")\n")
        val props = StringBuilder()
        lookup.spec.posterKey?.let { props.append("            this.posterUrl = poster(cur.strOf(").append(lit(it)).append("))\n") }
        if (lookup.plotKeys.isNotEmpty()) props.append("            this.plot = cleanText(cur.strOf(").append(qargs(lookup.plotKeys)).append("))\n")
        lookup.spec.yearKey?.let { props.append("            this.year = yearOf(cur.strOf(").append(lit(it)).append("))\n") }
        lookup.genreKey?.let { props.append("            this.tags = names(cur.opt(").append(lit(it)).append("))\n") }
        if (lookup.episodesPath != null && lookup.episodeIdKeys.isNotEmpty() && !byNumber) {
            sb.append("        val episodes = listAt(root, ").append(qargs(lookup.episodesPath)).append(").mapIndexedNotNull { index, e ->\n")
            sb.append("            newEpisode(e.strOf(").append(qargs(lookup.episodeIdKeys)).append(") ?: return@mapIndexedNotNull null, {\n")
            sb.append("                this.name = ").append(if (lookup.episodeTitleKeys.isNotEmpty()) "e.strOf(${qargs(lookup.episodeTitleKeys)})" else "null").append("\n")
            sb.append("                this.season = e.intOf(SEASON, \"season_number\", \"seasonNumber\", \"season\")\n")
            sb.append("                this.episode = ").append(if (lookup.episodeNumberKeys.isNotEmpty()) "e.intOf(${qargs(lookup.episodeNumberKeys)}) ?: " else "").append("(index + 1)\n")
            lookup.episodeThumbKey?.let { sb.append("                this.posterUrl = poster(e.strOf(").append(lit(it)).append("))\n") }
            sb.append("            }, fix = false)\n        }\n")
            sb.append("        if (series != null && episodes.size > 1) return newTvSeriesLoadResponse(series, url, ").append(seriesType).append(", episodes) {\n").append(props).append("        }\n")
        }
        sb.append("        val title = listOfNotNull(series, number?.takeIf { it != \"1\" }?.let { \"Episode §it\" }).joinToString(\" - \").ifBlank { return null }\n")
        sb.append("        return newMovieLoadResponse(title, url, ").append(type).append(", epId) {\n").append(props).append("        }\n    }\n")
        return sb.toString()
    }

    // =========================================================================== playback

    private fun buildLoadLinks(a: SiteAnalysis, flow: ApiFlow, baseUrl: String, proxyName: String?): String {
        val stream = flow.stream
        val embed = flow.embed
        val name = a.providerName
        val sb = StringBuilder()
        sb.append("""    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = ${name}Links.process(data, subtitleCallback, callback) { links -> findLinks(data.trim(), subtitleCallback, links) }

    private suspend fun findLinks(data: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        if (data.isBlank()) return false
""")
        if (flow.episodeStream != null || flow.detailStream != null) sb.append("""        // The addresses came with the title itself: "direct:" and one per line, "label<tab>address"
        if (data.startsWith("direct:")) {
            var found = false
            data.removePrefix("direct:").lines().forEach { line ->
                if (${name}Player.open(line.substringAfter('\t'), name, "§mainUrl/", subtitleCallback, callback, line.substringBefore('\t', "").ifBlank { null })) found = true
            }
            return found
        }
""")
        flow.movie?.stream?.let { sb.append("        if (data.startsWith(\"movie:\")) return movieLinks(data.removePrefix(\"movie:\"), subtitleCallback, callback)\n") }
        when {
            stream != null -> {
                sb.append(streamBody(stream, baseUrl, name, proxyName))
                flow.movie?.stream?.let {
                    sb.append("\n    /** Movies are played through a request of their own. */\n    private suspend fun movieLinks(data: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {\n")
                    sb.append(streamBody(it, baseUrl, name, proxyName))
                }
            }
            embed != null -> sb.append(embedBody(embed, baseUrl, name))
            else -> sb.append("""        // TODO: no playback was captured - play a video while capturing, then regenerate.
        // Until then the page itself is searched for players and streams.
        val pageUrl = if (data.startsWith("http")) data else ${interp((flow.lookupUrlTemplate ?: flow.detailUrlTemplate ?: "$baseUrl/{id}"), baseUrl, mapOf("id" to "data.enc()", "slug" to "data.enc()"))}
        val html = getText(pageUrl) ?: return false
        return ${name}Player.scan(html, pageUrl, name, subtitleCallback, callback)
    }
""")
        }
        return sb.toString()
    }

    private fun streamBody(stream: ApiStream, baseUrl: String, name: String, proxyName: String?): String {
        val sb = StringBuilder()
        val body = stream.start.bodyTemplate.orEmpty()
        val usesQuality = body.contains("{q}") || body.contains("{qraw}")
        val usesServer = body.contains("{s}") && !stream.byNumber || body.contains("{sraw}") && !stream.byNumber
        if (stream.byNumber) {
            sb.append("        // title id | season | episode\n")
            sb.append("        val (id, season, episode) = data.split(\"|\").let { p -> Triple(p[0], p.getOrElse(1) { \"1\" }, p.getOrElse(2) { \"1\" }) }\n")
        } else if (stream.withTitle) {
            sb.append("        // title id | episode id\n")
            sb.append("        val title = data.substringBefore(\"|\")\n        val id = data.substringAfter(\"|\")\n")
        } else sb.append("        val id = data\n")
        val defaults = (listOf(stream.defaultQuality.ifBlank { "1080p" }) + listOf("1080p", "720p", "480p", "360p")).distinct()
        if (usesQuality) sb.append("        val qualities = ArrayList<String>()\n")
        if (usesServer) sb.append("        var server = \"\"\n")
        stream.metadata?.let { m ->
            sb.append("        val meta = ").append(call(m, baseUrl, mapOf("id" to "id.enc()", "slug" to "id.enc()"))).append("\n")
            if (usesServer) stream.metadataServersPath?.let { path ->
                val keys = listOfNotNull(stream.metadataServerUrlKey).ifEmpty { listOf("url", "host", "link", "domain", "address", "endpoint", "base_url", "src", "id", "name") }
                sb.append("        listAt(meta, ").append(qargs(path)).append(").firstNotNullOfOrNull { it.strOf(").append(qargs(keys)).append(") }?.let { server = it }\n")
            }
            if (usesQuality) stream.metadataQualitiesPath?.let { path ->
                val keys = listOfNotNull(stream.metadataQualityKey).ifEmpty { listOf("quality", "label", "resolution", "name", "height", "value") }
                sb.append("        listAt(meta, ").append(qargs(path)).append(").forEach { q -> q.strOf(").append(qargs(keys)).append(")?.let { qualities.add(it) } }\n")
            }
        }
        if (usesServer) sb.append("        if (server.isBlank()) server = ").append(lit(stream.defaultServer.orEmpty())).append("\n")
        if (usesQuality) sb.append("        if (qualities.isEmpty()) qualities.addAll(listOf(").append(defaults.joinToString(", ") { lit(it) }).append("))\n")

        val subs = LinkedHashMap<String, String>()
        if (stream.byNumber) { subs["s"] = "season"; subs["e"] = "episode" } else subs["s"] = "server"
        subs["q"] = "quality"; subs["a"] = lit(stream.defaultAudioIndex.toString()); subs["i"] = "id"; subs["id"] = "id"; subs["slug"] = "id"
        if (stream.withTitle) subs["t"] = "title"
        val request = startCall(stream, baseUrl, subs)
        sb.append("        var found = false\n")
        val pad = if (usesQuality) "            " else "        "
        if (usesQuality) sb.append("        for (quality in qualities.distinct()) {\n")
        sb.append(pad).append("val root = ").append(request).append(if (usesQuality) " ?: continue\n" else " ?: return false\n")

        stream.subtitlesPath?.let { p ->
            sb.append(pad).append("listAt(root, ").append(qargs(p)).append(").forEach { t ->\n")
            sb.append(pad).append("    val file = t.strOf(\"file\", \"url\", \"src\", \"link\", \"path\", \"uri\")?.let { ${name}Player.absolute(it, \"§mainUrl/\") } ?: return@forEach\n")
            sb.append(pad).append("    if (t.strOf(\"kind\")?.contains(\"thumb\", true) == true) return@forEach\n")
            sb.append(pad).append("    subtitleCallback(newSubtitleFile(t.strOf(\"label\", \"language\", \"lang\", \"name\", \"title\", \"srclang\") ?: \"Subtitle\", file))\n")
            sb.append(pad).append("}\n")
        }
        val label = if (usesQuality) "quality" else "null"
        sb.append(pad).append("addresses(root, ").append(qargs(stream.streamUrlPath)).append(").forEach { (text, address) ->\n")
        if (proxyName != null) {
            sb.append(pad).append("    // Every file of this stream is dressed up as a picture; the local proxy removes that\n")
            sb.append(pad).append("    val url = ${name}Player.absolute(address, \"§mainUrl/\") ?: return@forEach\n")
            sb.append(pad).append("    ${name}Player.emit(").append(proxyName).append(".playlist(url), name, \"§mainUrl/\", text ?: ").append(label).append(", callback)\n")
            sb.append(pad).append("    found = true\n")
        } else sb.append(pad).append("    if (${name}Player.open(address, name, \"§mainUrl/\", subtitleCallback, callback, text ?: ").append(label).append(")) found = true\n")
        sb.append(pad).append("}\n")
        if (usesQuality) sb.append("        }\n")
        sb.append("        return found\n    }\n")
        return sb.toString()
    }

    /** Playback request: the quality, server, audio and id tokens are quoted in JSON, encoded elsewhere. */
    private fun startCall(stream: ApiStream, baseUrl: String, subs: Map<String, String>): String {
        val url = interp(stream.start.urlTemplate, baseUrl, subs.mapValues { "${it.value}.enc()" })
        val body = stream.start.bodyTemplate
        if (stream.start.method != "POST" && body == null) return "getJson($url)"
        val inBody = LinkedHashMap<String, String>()
        subs.forEach { (k, v) ->
            if (stream.startBodyIsJson) { inBody[k] = "JSONObject.quote($v)"; inBody[k + "raw"] = "$v.filter { it.isDigit() }.ifEmpty { \"0\" }" }
            else { inBody[k] = "$v.enc()"; inBody[k + "raw"] = "$v.enc()" }
        }
        return "postJson($url, " + interp(body ?: "{}", null, inBody) + (if (stream.startBodyIsJson) "" else ", \"application/x-www-form-urlencoded\"") + ")"
    }

    /** A captured embed chain: page -> player id -> source JSON (+ subtitles). */
    private fun embedBody(embed: ApiEmbed, baseUrl: String, name: String): String {
        val url = interp(embed.sources.urlTemplate, baseUrl, mapOf("id" to "playerId"))
        val idRx = "Regex(" + lit(Regex.escape(embed.playerIdAttr).removePrefix("\\Q").removeSuffix("\\E") + "=[\"'](\\d+)[\"']") + ")"
        val tracks = embed.tracksPath?.let { qargs(it) } ?: "\"tracks\""
        val referer = embed.referer?.takeIf { it.isNotBlank() } ?: "$baseUrl/"
        return """        val embedUrl = data
        if (!embedUrl.startsWith("http")) return false
        val page = getText(embedUrl) ?: return false
        val playerId = $idRx.find(page)?.groupValues?.get(1)
        if (playerId == null) return ${name}Player.scan(page, embedUrl, name, subtitleCallback, callback)
        val j = ${if (embed.sources.method == "POST") "postJson($url, \"{}\", extra = mapOf(\"Referer\" to embedUrl))" else "getJson($url, mapOf(\"Referer\" to embedUrl))"} as? JSONObject ?: return false
        listAt(j, $tracks).forEach { t ->
            val kind = t.strOf("kind")
            if (kind != null && kind != "captions" && kind != "subtitles") return@forEach
            subtitleCallback(newSubtitleFile(t.strOf("label") ?: "Subtitle", t.strOf("file", "url") ?: return@forEach))
        }
        val file = j.strOf("file") ?: listAt(j, "sources").firstNotNullOfOrNull { it.strOf("file", "url", "src") }
""" + (if (embed.encKey != null) "        // TODO: the player encrypts the video url in \"${esc(embed.encKey)}\" - decrypt it here (the key is in the player's javascript)\n" else "") + """        if (file == null) return false
        ${name}Player.emit(file, name, ${lit(referer)}, null, callback)
        return true
    }
"""
    }

    // =========================================================================== mappers / regex

    private fun posterFunction(flow: ApiFlow): String {
        val prefix = flow.posterPrefix
        return if (prefix == null) "    private fun poster(path: String?): String? = path?.let { fixUrlNull(it) }\n"
        else "    /** Pictures are named by path only; this is where the site loads them from. */\n" +
            "    private fun poster(path: String?): String? = path?.let { if (it.startsWith(\"http\") || it.startsWith(\"//\")) fixUrlNull(it) else ${lit(prefix.trimEnd('/'))} + \"/\" + it.trimStart('/') }\n"
    }

    private fun buildMapper(
        fnName: String, spec: ApiItemSpec, idKeys: List<String>, slugKeys: List<String>, cardTpl: String, baseUrl: String,
        ctor: String, tvType: String, movieType: String, posterKeys: List<String>, movieTpl: String? = null
    ): String {
        val subs = LinkedHashMap<String, String>()
        subs["id"] = "id.enc()"
        val usesSlug = cardTpl.contains("{slug}")
        if (usesSlug) subs["slug"] = "slug.enc()"
        val sb = StringBuilder()
        sb.append("    private fun $fnName(o: JSONObject): SearchResponse? {\n")
        sb.append("        val id = o.strOf(").append(qargs(idKeys.ifEmpty { listOf("id") })).append(") ?: return null\n")
        if (usesSlug) sb.append("        val slug = o.strOf(").append(qargs(slugKeys.ifEmpty { listOf("slug") })).append(") ?: id\n")
        sb.append("        val title = o.strOf(").append(qargs(spec.titleKeys.ifEmpty { listOf("title", "name") })).append(") ?: return null\n")
        // The list may say which titles are movies
        val kind = spec.fields.keys.firstOrNull { k -> k.lowercase() in setOf("type", "media_type", "mediatype", "kind", "content_type", "contenttype", "category") && spec.sample[k]?.let { Regex("(?i)movie|film|series|tv|show").containsMatchIn(it) } == true }
        val isMovie = "o.strOf(${kind?.let { lit(it) + ", " }.orEmpty()}GROUP)?.contains(Regex(\"(?i)movie|film\")) == true"
        if (movieTpl != null) {
            sb.append("        // Movies and series have addresses of their own\n        val movie = ").append(isMovie).append("\n")
            sb.append("        val href = if (movie) ").append(interp(movieTpl, baseUrl, subs)).append(" else ").append(interp(cardTpl, baseUrl, subs)).append("\n")
        } else sb.append("        val href = ").append(interp(cardTpl, baseUrl, subs)).append("\n")
        val typeExpr = if (movieTpl != null) "if (movie) $movieType else $tvType" else if (kind != null && tvType != movieType) "if ($isMovie) $movieType else $tvType" else tvType
        sb.append("        return ").append(ctor).append("(title, href, ").append(typeExpr).append(") {\n")
        if (posterKeys.isNotEmpty()) sb.append("            this.posterUrl = poster(o.strOf(").append(qargs(posterKeys)).append("))\n")
        spec.yearKey?.let { sb.append("            this.year = yearOf(o.strOf(").append(lit(it)).append("))\n") }
        sb.append("        }\n    }\n\n")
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
            // "1234-the-name": the id ends at the first dash, a name may hold more of them
            parts += lit(if (token == "id" && tpl.startsWith("-", m.range.last + 1)) "([^/?#&-]+)" else "([^/?#&]+)")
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

    /** Reads the embed page url out of an episode object, e.g. at(e, "embed_url", "sub"). */
    private fun embedDataExpr(field: List<String>?): String? = field?.let { "at(e, ${qargs(it)})?.toString()" }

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

    private val PROVIDER_TEMPLATE = """// Generated by CS3 Extension Builder on {{date}}
// Site: {{baseUrl}}
// Talks to the site's own JSON API: lists, details and playback were reconstructed from the capture.
package {{pkg}}

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.net.URLEncoder
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class {{name}}Provider : MainAPI() {
    override var mainUrl = {{baseUrlLit}}
    override var name = {{nameLit}}
    override var lang = {{langLit}}
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf({{types}})

    // the Cloudflare bypass is always available; the settings screen turns it on or off
    private val cf by lazy { CloudflareKiller() }

    private val defaultHeaders get() = mapOf(
        "User-Agent" to UA,
        "Accept" to "{{accept}},
        "Referer" to "§mainUrl/",
        "Origin" to mainUrl{{ajaxHeader}}{{extraHeaders}}
    )

    override val mainPage = mainPageOf(
{{sections}}
    )

    // ---------------------------------------------------------------- HTTP

    private fun log(message: String) = {{name}}Settings.log(message)
{{auth}}
    /** Several home sections often come from one answer; it is asked for once. */
    @Volatile private var lastGet: Triple<String, Long, String>? = null

    private suspend fun getText(url: String, extra: Map<String, String> = emptyMap()): String? {
        lastGet?.let { (u, time, text) -> if (u == url && System.currentTimeMillis() - time < 30_000) return text }
        return runCatching {
            val res = {{get}}timeout = 60L, interceptor = if ({{name}}Settings.useCloudflare) cf else null){{end}}
            log("GET " + url + " -> " + res.code + " (" + res.text.length + " chars)")
            if (res.code !in 200..299) null else res.text.also { lastGet = Triple(url, System.currentTimeMillis(), it) }
        }.onFailure { log("GET " + url + " failed: " + it.message) }.getOrNull()
    }

    private suspend fun getJson(url: String, extra: Map<String, String> = emptyMap()): Any? = {{getJson}}

    private suspend fun postJson(url: String, body: String, contentType: String = "application/json", extra: Map<String, String> = emptyMap()): Any? = runCatching {
        val res = {{post}}
            url,
            headers = defaultHeaders + extra{{key}},
            // as bytes: the text version adds "; charset=utf-8", which strict servers refuse
            requestBody = body.toByteArray().toRequestBody(contentType.toMediaType()),
            timeout = 60L, interceptor = if ({{name}}Settings.useCloudflare) cf else null
        ){{end}}
        log("POST " + url + " " + body.take(300) + " -> " + res.code + " (" + res.text.length + " chars)")
        if (res.code !in 200..299) null else parse(res.text)
    }.onFailure { log("POST " + url + " failed: " + it.message) }.getOrNull()

    // ---------------------------------------------------------------- catalogue

{{posterFn}}
{{mappers}}    private suspend fun fetchList(section: Int, page: Int): Pair<List<SearchResponse>, Boolean> =
        when (section) {
{{listCases}}
            else -> emptyList<SearchResponse>() to false
        }

    /** [more]: the number of pages, or whether there is a next one, when the answer says so. */
    private fun rows(root: Any?, hint: String, page: Int, paged: Boolean, more: Any?, vararg path: String): Pair<List<SearchResponse>, Boolean> {
        val items = listAt(root, *path).onEach { if (hint.isNotEmpty()) it.put(GROUP, hint) }.mapNotNull { toSearch(it) }.distinctBy { it.url }
        // The answer is the whole list: it is cut into pages here
        if (!paged) return items.drop((page - 1) * 30).take(30) to (items.size > page * 30)
        val next = when (more) {
            null -> true
            is Boolean -> more
            else -> more.toString().toIntOrNull()?.let { page < it } ?: true
        }
        return items to (items.isNotEmpty() && next && page < 500)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (items, more) = fetchList(request.data.toIntOrNull() ?: 0, page)
        return newHomePageResponse(request.name, items, hasNext = more)
    }

{{searchFn}}
    // ---------------------------------------------------------------- details

{{urlRxs}}
    override suspend fun load(url: String): LoadResponse? = {{enrich}}

{{loadFn}}{{lookupFn}}
    // ---------------------------------------------------------------- playback

{{loadLinksFn}}
    // ---------------------------------------------------------------- JSON helpers

    private fun parse(text: String?): Any? {
        val t = text?.trim() ?: return null
        return runCatching { if (t.startsWith("[")) JSONArray(t) else JSONObject(t) }.getOrNull()
    }
{{embedded}}
    /** Walks an answer: at(root, "data", "items", "0", "url"). */
    private fun at(root: Any?, vararg path: String): Any? {
        var cur: Any? = root
        for (k in path) cur = when (val c = cur) {
            is JSONObject -> c.opt(k)
            is JSONArray -> k.toIntOrNull()?.let { c.opt(it) }
            else -> null
        }
        return cur?.takeIf { it != JSONObject.NULL }
    }

    private fun objects(v: Any?): List<JSONObject> = when (v) {
        is JSONArray -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }
        is JSONObject -> listOf(v)
        else -> emptyList()
    }

    /** The objects at a path; "*" stands for every element, for episodes grouped by season. */
    private fun listAt(root: Any?, vararg path: String): List<JSONObject> {
        var level: List<Pair<Any?, Int?>> = listOf(root to null)
        for (key in path) level = level.flatMap { (v, season) ->
            when {
                key != "*" -> listOfNotNull(at(v, key)?.let { it to season })
                v is JSONArray -> objects(v).mapIndexed { i, o -> o to (o.intOf("season_number", "seasonNumber", "season", "season_no", "number") ?: (i + 1)) }
                v is JSONObject -> v.keys().asSequence().map { k -> v.opt(k) to k.filter { it.isDigit() }.toIntOrNull() }.toList()
                else -> emptyList()
            }
        }
        return level.flatMap { (v, season) -> objects(v).onEach { if (season != null && !it.has(SEASON)) it.put(SEASON, season) } }
    }

    /** The objects of every list at a path: {"movies": [...], "shows": [...]}, each marked with the name of its list. */
    private fun groupsAt(root: Any?, vararg path: String): List<JSONObject> {
        val o = at(root, *path) as? JSONObject ?: return listAt(root, *path)
        return o.keys().asSequence().toList().flatMap { k -> if (o.opt(k) is JSONArray) objects(o.opt(k)).onEach { it.put(GROUP, k) } else emptyList() }
    }

    /** Season numbers from a list of seasons or from their count. */
    private fun seasonsOf(v: Any?): List<String> = when (v) {
        is JSONArray -> objects(v).mapNotNull { it.intOf("season_number", "seasonNumber", "season", "season_no", "number") }.filter { it > 0 }.ifEmpty { (1..v.length()).toList() }
        null -> listOf(1)
        else -> (1..(v.toString().toIntOrNull() ?: 1).coerceIn(1, 60)).toList()
    }.map { it.toString() }

    /** Addresses with their labels. An index in the path means a list of sources: all of them are read. */
    private fun addresses(root: Any?, vararg path: String): List<Pair<String?, String>> {
        val i = path.indexOfLast { it.toIntOrNull() != null }
        if (i < 0) return listOfNotNull(at(root, *path)?.toString()?.let { null to it })
        val list = at(root, *path.copyOfRange(0, i)) as? JSONArray ?: return emptyList()
        val rest = path.copyOfRange(i + 1, path.size)
        return (0 until list.length()).mapNotNull { n ->
            val item = list.opt(n)
            val address = (if (rest.isEmpty()) item else at(item, *rest))?.toString()?.takeIf { it.contains("/") } ?: return@mapNotNull null
            (item as? JSONObject)?.strOf("label", "quality", "resolution", "res", "server", "name", "lang", "type") to address
        }.distinctBy { it.second }
    }

    private fun directOf(o: JSONObject, vararg path: String): String? =
        addresses(o, *path).ifEmpty { return null }.joinToString("\n", "direct:") { (label, url) -> label.orEmpty().replace("\n", " ").replace("\t", " ") + "\t" + url }

    private fun JSONObject.strOf(vararg keys: String): String? {
        for (k in keys) {
            // "images.0.file" is a value further down
            val s = when (val v = opt(k) ?: if (k.contains('.')) at(this, *k.split('.').toTypedArray()) else null) {
                is String -> v.trim()
                is Number, is Boolean -> v.toString()
                else -> null
            }
            if (!s.isNullOrBlank() && s != "null") return s
        }
        return null
    }

    private fun JSONObject.intOf(vararg keys: String): Int? = keys.firstNotNullOfOrNull { k ->
        when (val v = opt(k)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: v.trim().toDoubleOrNull()?.toInt()
            else -> null
        }
    }

    /** Genres come as "a, b", ["a", "b"] or [{"id": 1, "name": "a"}]. */
    private fun names(v: Any?): List<String> = when (v) {
        is JSONArray -> (0 until v.length()).mapNotNull { i -> (v.opt(i) as? JSONObject)?.strOf("name", "title", "label", "genre", "value") ?: (v.opt(i) as? String) }
        is String -> v.split(',', '|', '/')
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun yearOf(s: String?): Int? = s?.let { Regex("(?<!\\d)(19|20)\\d{2}(?!\\d)").find(it)?.value?.toIntOrNull() }

    private fun cleanText(s: String?): String? {
        val v = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (v.contains('<') || v.contains('&')) Jsoup.parse(v).text().trim().ifEmpty { null } else v
    }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

    private fun String.encPath(): String = enc().replace("+", "%20")

    private fun String.dec(): String = runCatching { URLDecoder.decode(this, "UTF-8") }.getOrDefault(this)

    companion object {
        const val UA = "{{ua}}"
        private const val SEASON = "_season"
        private const val GROUP = "_group"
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
 * The site serves HLS with its files disguised as pictures: a PNG or JPEG in front of the
 * playlist text or of the video data. ExoPlayer cannot skip that, so this localhost server
 * rewrites the playlist and strips the pictures on the fly, serving plain HLS to the player.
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

    /** Removes the picture in front of the real data, like the site's own loader does. */
    private fun decode(data: ByteArray): ByteArray {
        fun at(i: Int) = data[i].toInt() and 0xff
        val jpeg = data.size > 20 && at(0) == 255 && at(1) == 216 && at(2) == 255
        val png = data.size > 8 && at(0) == 137 && at(1) == 80 && at(2) == 78 && at(3) == 71
        val other = data.size > 12 && (at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 || at(0) == 0x42 && at(1) == 0x4d || at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46)
        if (!jpeg && !png && !other) return data
        val limit = minOf(data.size, 512 * 1024)
        // a playlist behind the picture
        val head = String(data, 0, limit, Charsets.ISO_8859_1)
        head.indexOf("#EXTM3U").takeIf { it >= 0 }?.let { return data.copyOfRange(it, data.size) }
        // MPEG-TS: the byte 0x47 repeats every 188 bytes
        for (i in 0 until limit - 2 * 188) if (at(i) == 0x47 && at(i + 188) == 0x47 && at(i + 376) == 0x47) return data.copyOfRange(i, data.size)
        // fragmented MP4: a box named ftyp, styp or moof, with its length in front
        for (box in listOf("styp", "ftyp", "moof", "sidx")) head.indexOf(box).takeIf { it >= 4 }?.let { return data.copyOfRange(it - 4, data.size) }
        return if (jpeg) data.copyOfRange(20, data.size) else if (png) data.copyOfRange(8, data.size) else data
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
        var streamInf = false
        val rewritten = text.lines().joinToString("\n") { raw ->
            val line = raw.trimEnd('\r')
            when {
                line.isBlank() -> line
                line.startsWith("#") -> {
                    streamInf = line.startsWith("#EXT-X-STREAM-INF")
                    val media = line.startsWith("#EXT-X-MEDIA") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF")
                    uriRegex.replace(line) { m ->
                        val abs = resolve(base, m.groupValues[1])
                        "URI=\"" + (if (isPlaylist(abs, media)) playlist(abs) else segment(abs)) + "\""
                    }
                }
                else -> {
                    val abs = resolve(base, line)
                    (if (isPlaylist(abs, streamInf)) playlist(abs) else segment(abs)).also { streamInf = false }
                }
            }
        }
        respond(out, 200, "application/vnd.apple.mpegurl", rewritten.toByteArray(Charsets.UTF_8))
    }

    /** Only the lines after #EXT-X-STREAM-INF are playlists again; pieces can have any name. */
    private fun isPlaylist(url: String, afterStreamInf: Boolean) = afterStreamInf || url.substringBefore("?").endsWith(".m3u8")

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
