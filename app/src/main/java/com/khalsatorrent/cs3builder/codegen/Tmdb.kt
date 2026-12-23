package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.codegen.KotlinText.esc
import com.khalsatorrent.cs3builder.codegen.KotlinText.lit
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.utils.Urls
import java.net.URLDecoder

/**
 * A site whose catalogue is themoviedb.org (directly or through the site's own copy of that API)
 * and whose videos come from players addressed by the TMDB id. A very common kind of site.
 */
data class TmdbFlow(
    /** Address in front of "/movie/550", without a trailing slash. */
    val api: String,
    /** Parameters every request carries (api_key, language). */
    val params: List<Pair<String, String>>,
    val headers: Map<String, String>,
    /** Player addresses with {id}, {imdb}, {s}, {e}. */
    val movie: List<String>,
    val tv: List<String>,
    /** Extra lists the site shows: address part and label. */
    val lists: List<Pair<String, String>>,
    val notes: List<String>
)

object TmdbAnalyzer {

    private val PATH = Regex("^(.*?)/(?:(movie|tv)/(\\d+|popular|top_rated|now_playing|upcoming|airing_today|on_the_air)|search/(?:multi|movie|tv)|trending/\\w+/\\w+|discover/(?:movie|tv))(?:/|$)")

    fun analyze(logs: List<NetworkLog>, host: String): TmdbFlow? {
        val calls = logs.filter { l ->
            l.method == "GET" && l.kind != LogKind.DOM && l.responseCode in 200..299 && PATH.containsMatchIn(l.url.substringBefore('?')) &&
                l.responseBody?.trimStart()?.startsWith("{") == true && l.responseBody.contains("\"poster_path\"") && l.responseBody.contains("\"vote_average\"")
        }
        if (calls.isEmpty()) return null
        val api = calls.groupingBy { PATH.find(it.url.substringBefore('?'))!!.groupValues[1] }.eachCount().maxByOrNull { it.value }!!.key
        val mine = calls.filter { it.url.startsWith("$api/") }
        val official = Urls.host(api).endsWith("themoviedb.org") || Urls.host(api).endsWith("tmdb.org")
        if (!official && !HtmlAnalyzer.sameSite(api, host) && mine.size < 2) return null

        val queries = mine.map { params(it.url) }
        val common = queries.reduce { a, b -> a.filter { (k, v) -> b[k] == v } }.filterKeys { it.lowercase() !in setOf("page", "query", "append_to_response", "with_genres", "sort_by") }
        val auth = mine.firstNotNullOfOrNull { it.header("Authorization") }
        if (official && common.keys.none { it.equals("api_key", true) } && auth == null) return null

        val notes = mutableListOf("This site gets its catalogue from TMDB: the module uses the same API for lists, search, details and episodes.")
        val ids = LinkedHashMap<String, Boolean>() // id -> is a series
        mine.forEach { l -> PATH.find(l.url.substringBefore('?'))?.let { m -> if (m.groupValues[3].any { it.isDigit() }) ids[m.groupValues[3]] = m.groupValues[2] == "tv" } }
        val imdb = mine.mapNotNull { Regex("\"imdb_id\"\\s*:\\s*\"(tt\\d+)\"").find(it.responseBody!!)?.groupValues?.get(1) }.toSet()

        val movie = LinkedHashSet<String>()
        val tv = LinkedHashSet<String>()
        // Frames, and JSON answers of the site's own player API, that name the title
        val candidates = logs.asSequence().filter { l ->
            !l.url.startsWith("$api/") && l.url.startsWith("http") && !SiteAnalyzer.isNoise(l.url) &&
                (l.kind == LogKind.DOC && !l.isMainFrame || l.kind == LogKind.DOM && !l.isMainFrame || l.kind == LogKind.XHR && l.responseBody?.let { Regex("\\.(m3u8|mp4|mpd)|embed", RegexOption.IGNORE_CASE).containsMatchIn(it) } == true)
        }.map { it.url } + logs.asSequence().filter { it.kind == LogKind.DOM && it.isMainFrame && it.responseBody != null }.flatMap { l ->
            Regex("<iframe[^>]+?src=[\"']([^\"']+)", RegexOption.IGNORE_CASE).findAll(l.responseBody!!).map { it.groupValues[1].replace("&amp;", "&") }
                .map { if (it.startsWith("//")) "https:$it" else it }.filter { it.startsWith("http") && !SiteAnalyzer.isNoise(it) }
        }
        for (url in candidates.distinct().take(400)) {
            if (Regex("\\.(m3u8|mp4|mpd|ts|js|css|json|vtt|srt)([?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) continue
            val from = url.indexOf('/', url.indexOf("://") + 3).takeIf { it > 0 } ?: continue
            val head = url.substring(0, from); var rest = url.substring(from)
            var series: Boolean? = null
            val id = ids.keys.firstOrNull { Regex("(?<!\\d)$it(?!\\d)").containsMatchIn(rest) }
            if (id != null) { rest = rest.replaceFirst(Regex("(?<!\\d)$id(?!\\d)"), "{id}"); series = ids[id] }
            else {
                val tt = imdb.firstOrNull { rest.contains(it) } ?: continue
                rest = rest.replaceFirst(tt, "{imdb}")
            }
            val cut = rest.indexOf('}') + 1
            var tail = rest.substring(cut)
            val numbers = Regex("(?<![\\w%])\\d{1,3}(?!\\w)").findAll(tail).toList()
            val named = Regex("[?&/](?:s|season)[=/](\\d{1,3})(.*?)[&/?](?:e|ep|episode)[=/](\\d{1,3})", RegexOption.IGNORE_CASE).find(tail)
            when {
                named != null -> tail = tail.replaceRange(named.groups[3]!!.range, "{e}").replaceRange(named.groups[1]!!.range, "{s}")
                series != false && numbers.size >= 2 && !tail.startsWith("?") -> tail = tail.replaceRange(numbers[1].range, "{e}").replaceRange(numbers[0].range, "{s}")
            }
            val tpl = head + rest.substring(0, cut) + tail.substringBefore('#')
            if (tail.contains("{e}")) tv += tpl else if (series != true) movie += tpl
        }
        // "/embed/movie/{id}" and "/embed/tv/{id}/{s}/{e}" come in pairs
        if (movie.isEmpty()) tv.mapNotNull { guessMovie(it) }.forEach { movie += it; notes += "The movie player address was derived from the series one (${it.substringAfter("://").take(60)}) - play a movie to confirm it." }
        else if (tv.isEmpty()) movie.mapNotNull { guessTv(it) }.forEach { tv += it; notes += "The series player address was derived from the movie one (${it.substringAfter("://").take(60)}) - play an episode to confirm it." }
        if (movie.isEmpty() && tv.isEmpty()) notes += "No player was captured. Press play on a title, let the video start, then regenerate."

        val lists = mine.mapNotNull { l ->
            val path = l.url.substringBefore('?').removePrefix("$api/").trim('/')
            if (path.startsWith("search") || Regex("^(movie|tv)/\\d+").containsMatchIn(path)) return@mapNotNull null
            val extra = params(l.url).filterKeys { k -> k !in common.keys && k.lowercase() !in setOf("page", "append_to_response") }
            path + (if (extra.isEmpty()) "" else "?" + extra.entries.joinToString("&") { "${it.key}=${java.net.URLEncoder.encode(it.value, "UTF-8")}" }) to labelOf(path, extra)
        }.distinctBy { it.first }.take(12)
        return TmdbFlow(api, common.toList(), if (auth != null) mapOf("Authorization" to auth) else emptyMap(), movie.toList().take(8), tv.toList().take(8), lists, notes)
    }

    private fun guessMovie(tv: String): String? {
        val t = tv.replace(Regex("[?&](s|season)=\\{s\\}", RegexOption.IGNORE_CASE), "").replace(Regex("[?&](e|ep|episode)=\\{e\\}", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[/_-]\\{s\\}[/_x-]\\{e\\}"), "")
        if (t.contains("{s}") || t.contains("{e}")) return null
        val m = t.replaceFirst(Regex("(?<=[/=])(tv|series|show)(?=[/&?-]|$)"), "movie")
        return m.takeIf { it != tv }
    }

    private fun guessTv(movie: String): String? {
        if (!Regex("(?<=[/=])movie(?=[/&?-]|$)").containsMatchIn(movie)) return null
        val t = movie.replaceFirst(Regex("(?<=[/=])movie(?=[/&?-]|$)"), "tv")
        val q = t.indexOf('?')
        return if (t.endsWith("}")) (if (q >= 0) "$t&s={s}&e={e}" else "$t/{s}/{e}")
            else if (q > 0 && t[q - 1] == '}') t.substring(0, q) + "/{s}/{e}" + t.substring(q) else null
    }

    private fun labelOf(path: String, extra: Map<String, String>): String {
        val kind = if (Regex("(^|/)tv(/|$)").containsMatchIn(path)) "Series" else if (path.contains("movie")) "Movies" else ""
        val what = when {
            path.startsWith("trending") -> "Trending"
            path.contains("top_rated") -> "Top Rated"
            path.contains("now_playing") -> "In Cinemas"
            path.contains("upcoming") -> "Upcoming"
            path.contains("airing_today") -> "Airing Today"
            path.contains("on_the_air") -> "On The Air"
            path.contains("popular") -> "Popular"
            extra["with_genres"] != null -> GENRES[extra["with_genres"]?.split(',', '|')?.firstOrNull()?.toIntOrNull()] ?: "Discover"
            else -> "Discover"
        }
        return "$what $kind".trim()
    }

    private val GENRES = mapOf(28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary", 18 to "Drama", 10751 to "Family",
        14 to "Fantasy", 36 to "History", 27 to "Horror", 9648 to "Mystery", 10749 to "Romance", 878 to "Sci-Fi", 53 to "Thriller", 10752 to "War", 37 to "Western",
        10759 to "Action & Adventure", 10765 to "Sci-Fi & Fantasy")

    private fun params(url: String): Map<String, String> = url.substringAfter('?', "").substringBefore('#').split('&').filter { it.contains('=') }
        .associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=')) }

    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }
}

internal object TmdbProviderGenerator {

    fun build(a: SiteAnalysis, f: TmdbFlow, pkg: String, date: String): String {
        val defaults = listOf("trending/all/week" to "Trending", "movie/popular" to "Popular Movies", "tv/popular" to "Popular Series", "movie/top_rated" to "Top Rated Movies", "tv/top_rated" to "Top Rated Series")
        val lists = (f.lists + defaults).distinctBy { it.first }.distinctBy { it.second }
        fun players(l: List<String>) = l.joinToString(",\n") { "        " + lit(it) }.let { if (it.isEmpty()) "        // TODO: none was captured - press play on the site, then regenerate" else it }
        val api = if (f.api.startsWith(a.baseUrl)) "§mainUrl" + esc(f.api.removePrefix(a.baseUrl)) else esc(f.api)
        return KotlinText.fill(
            TEMPLATE,
            "date" to date, "baseUrl" to a.baseUrl, "pkg" to pkg, "name" to a.providerName, "baseUrlLit" to lit(a.baseUrl), "nameLit" to lit(a.providerName),
            "lang" to lit(a.language), "api" to api,
            "params" to f.params.joinToString("") { (k, v) -> "&" + esc(java.net.URLEncoder.encode(k, "UTF-8")) + "=" + esc(java.net.URLEncoder.encode(v, "UTF-8")) },
            "headers" to (listOf("\"Accept\" to \"application/json\"", "\"Referer\" to \"§mainUrl/\"") + f.headers.map { (k, v) -> "${lit(k)} to ${lit(v)}" }).joinToString(", "),
            "lists" to lists.joinToString(",\n") { (p, l) -> "        ${lit(p)} to ${lit(l)}" },
            "movie" to players(f.movie), "tv" to players(f.tv)
        )
    }

    private val TEMPLATE = """
// Generated by CS3 Extension Builder on {{date}}
// Site: {{baseUrl}} - catalogue from TMDB, videos from players addressed by the TMDB id.
package {{pkg}}

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class {{name}}Provider : MainAPI() {
    override var mainUrl = {{baseUrlLit}}
    override var name = {{nameLit}}
    override var lang = {{lang}}
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.AsianDrama)

    private val api get() = "{{api}}"
    private val images = "https://image.tmdb.org/t/p"

    /** {id} = TMDB id, {imdb} = IMDb id, {s} = season, {e} = episode */
    private val moviePlayers = listOf<String>(
{{movie}}
    )
    private val seriesPlayers = listOf<String>(
{{tv}}
    )

    private suspend fun json(path: String): JSONObject? {
        val url = "§api/§path" + (if (path.contains("?")) "" else "?") + "{{params}}"
        {{name}}Settings.log("GET §url")
        return runCatching { JSONObject(app.get(url, headers = mapOf({{headers}}), timeout = 30L).text) }
            .onFailure { {{name}}Settings.log("  failed: §{it.message}") }.getOrNull()
    }

    override val mainPage = mainPageOf(
{{lists}}
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val root = json(request.data + (if (request.data.contains("?")) "&" else "?") + "page=§page")
        val items = root?.optJSONArray("results").objects().mapNotNull { card(it, request.data) }
        return newHomePageResponse(request.name, items, hasNext = page < (root?.optInt("total_pages") ?: 0))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val both = json("search/multi?query=§q&page=1")?.optJSONArray("results").objects()
            // a copy of the API may only know the separate searches
            .ifEmpty { listOf("movie", "tv").flatMap { t -> json("search/§t?query=§q&page=1")?.optJSONArray("results").objects().onEach { it.put("media_type", t) } } }
        return both.mapNotNull { card(it, "") }
    }

    private fun card(o: JSONObject, list: String): SearchResponse? {
        val kind = o.text("media_type") ?: if (Regex("(^|/)tv(/|\\?|$)").containsMatchIn(list) || !o.has("title")) "tv" else "movie"
        if (kind != "movie" && kind != "tv") return null // people
        val title = o.text("title") ?: o.text("name") ?: return null
        val url = "§mainUrl/§kind/§{o.optInt("id")}"
        val poster = o.text("poster_path")?.let { "§images/w500§it" }
        val year = (o.text("release_date") ?: o.text("first_air_date"))?.take(4)?.toIntOrNull()
        return if (kind == "tv") newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster; this.year = year }
        else newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster; this.year = year }
    }

    override suspend fun load(url: String): LoadResponse? {
        val (kind, id) = Regex("/(movie|tv)/(\\d+)").find(url)?.destructured ?: return null
        val d = json("§kind/§id?append_to_response=external_ids,credits,videos,recommendations") ?: return null
        val title = d.text("title") ?: d.text("name") ?: return null
        val imdb = d.text("imdb_id") ?: d.optJSONObject("external_ids")?.text("imdb_id")
        val genres = d.optJSONArray("genres").objects().mapNotNull { it.text("name") }
        val language = d.text("original_language")
        val animated = genres.any { it == "Animation" }
        val year = (d.text("release_date") ?: d.text("first_air_date"))?.take(4)?.toIntOrNull()
        val actors = d.optJSONObject("credits")?.optJSONArray("cast").objects().take(20).mapNotNull { c ->
            c.text("name")?.let { Actor(it, c.text("profile_path")?.let { p -> "§images/w185§p" }) to c.text("character") }
        }
        val trailer = d.optJSONObject("videos")?.optJSONArray("results").objects()
            .firstOrNull { it.text("site") == "YouTube" && it.text("type") == "Trailer" }?.text("key")
        val more = d.optJSONObject("recommendations")?.optJSONArray("results").objects().mapNotNull { card(it, kind) }

        if (kind == "movie") {
            return newMovieLoadResponse(title, url, if (animated && language == "ja") TvType.AnimeMovie else TvType.Movie, "movie|§id|§{imdb.orEmpty()}") {
                fill(d, genres, year)
                this.duration = d.optInt("runtime").takeIf { it > 0 }
                this.recommendations = more
                addActors(actors)
                addImdbId(imdb)
                if (trailer != null) addTrailer("https://www.youtube.com/watch?v=§trailer")
            }
        }
        val seasons = d.optJSONArray("seasons").objects().map { it.optInt("season_number") }.ifEmpty { listOf(1) }
            .let { all -> all.filter { it > 0 }.ifEmpty { all } }
        val episodes = coroutineScope {
            seasons.chunked(8).flatMap { part ->
                part.map { s -> async { s to json("tv/§id/season/§s")?.optJSONArray("episodes").objects() } }.awaitAll()
            }
        }.flatMap { (s, list) ->
            list.map { e ->
                val number = e.optInt("episode_number")
                newEpisode("tv|§id|§{imdb.orEmpty()}|§s|§number", {
                    this.name = e.text("name")
                    this.season = s
                    this.episode = number
                    this.description = e.text("overview")
                    this.posterUrl = e.text("still_path")?.let { "§images/w300§it" }
                    this.runTime = e.optInt("runtime").takeIf { it > 0 }
                    addDate(e.text("air_date"))
                }, fix = false)
            }
        }
        val type = when {
            animated && language == "ja" -> TvType.Anime
            language in setOf("ko", "zh", "ja", "th") -> TvType.AsianDrama
            else -> TvType.TvSeries
        }
        return newTvSeriesLoadResponse(title, url, type, episodes) {
            fill(d, genres, year)
            this.recommendations = more
            addActors(actors)
            addImdbId(imdb)
            if (trailer != null) addTrailer("https://www.youtube.com/watch?v=§trailer")
        }
    }

    private fun LoadResponse.fill(d: JSONObject, genres: List<String>, year: Int?) {
        this.posterUrl = d.text("poster_path")?.let { "§images/w500§it" }
        this.backgroundPosterUrl = d.text("backdrop_path")?.let { "§images/w1280§it" }
        this.plot = d.text("overview")
        this.tags = genres
        this.year = year
        d.optDouble("vote_average").takeIf { it > 0 }?.let { this.score = Score.from10(it) }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = {{name}}Links.process(data, subtitleCallback, callback) { links ->
        val p = data.split("|")
        val players = if (p[0] == "tv") seriesPlayers else moviePlayers
        coroutineScope {
            players.filterNot { it.contains("{imdb}") && p.getOrNull(2).isNullOrEmpty() }.map { player ->
                async {
                    val url = player.replace("{id}", p[1]).replace("{imdb}", p.getOrElse(2) { "" }).replace("{s}", p.getOrElse(3) { "1" }).replace("{e}", p.getOrElse(4) { "1" })
                    {{name}}Player.open(url, name, "§mainUrl/", subtitleCallback, links, if (players.size > 1) url.substringAfter("://").substringBefore("/") else null)
                }
            }.awaitAll().any { it }
        }
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).trim().ifEmpty { null }
}
""".trimStart()
}
