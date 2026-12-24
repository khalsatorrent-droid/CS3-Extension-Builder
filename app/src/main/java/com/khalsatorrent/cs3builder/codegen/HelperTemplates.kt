package com.khalsatorrent.cs3builder.codegen

/**
 * Helper files that go into every generated module.
 *
 * Player: turns the address of a player page into playable links and subtitles.
 * Links: opens each HLS playlist once, keeps the best working quality, labels it with its real
 * resolution and never offers the same address twice.
 * Meta: fills in what the site leaves empty (plot, cast, rating, episode names…) from IMDb or
 * AniList and adds English subtitles - only on an exact title match.
 *
 * As in the other templates `§` stands for `$` and `{{key}}` is filled in by [KotlinText.fill].
 */
internal object HelperTemplates {

    fun links(pkg: String, name: String) = KotlinText.fill(LINKS, "pkg" to pkg, "name" to name)

    /**
     * [originOnly]: the captured video requests named only the site as referer, not the whole page.
     * [sendOrigin]: they carried an Origin header too, so the host may check it.
     */
    fun player(pkg: String, name: String, originOnly: Boolean, sendOrigin: Boolean) = KotlinText.fill(
        PLAYER, "pkg" to pkg, "name" to name,
        "referer" to (if (originOnly) "origin(page) + \"/\"" else "page"),
        "origin" to sendOrigin.toString()
    )

    fun meta(pkg: String, name: String) = KotlinText.fill(META, "pkg" to pkg, "name" to name)

    /** Titles of these types can be looked up; clips, channels and songs cannot. */
    fun wantsMeta(types: List<String>) =
        types.none { it == "NSFW" } && types.any { it in setOf("Movie", "TvSeries", "Anime", "AnimeMovie", "OVA", "AsianDrama", "Cartoon", "Documentary") }

    private val LINKS = """package {{pkg}}

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks and tidies the links the provider finds, before CloudStream shows them.
 *
 *  - HLS master playlists are opened once and collapsed to their best variant, and the link is
 *    labelled with the variant's real resolution (no more "4K" on a 400p stream). When the master
 *    keeps its audio in separate renditions it is left as-is and only relabelled, so audio is never lost.
 *  - The same URL is never offered twice.
 *  - English subtitles from OpenSubtitles are added when [{{name}}Meta] matched the title to IMDb.
 *  - If the provider throws after some links were found, those links still count as success.
 */
object {{name}}Links {
    private const val TAG = "{{name}}Links"
    private const val PROBE_TIMEOUT_MS = 6_000L
    private const val MAX_PLAYLIST_BYTES = 1_000_000L

    suspend fun process(
        data: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        block: suspend (callback: (ExtractorLink) -> Unit) -> Boolean,
    ): Boolean = coroutineScope {
        val seen: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
        val emitted = AtomicInteger(0)
        val jobs: MutableList<Job> = Collections.synchronizedList(ArrayList())

        fun deliver(link: ExtractorLink) {
            // the same address with other headers is a different source, so both stay
            val headers = link.headers.entries.sortedBy { it.key }.joinToString("&") { "§{it.key}=§{it.value}" }
            if (!seen.add(link.url + "|" + link.referer + "|" + headers)) return
            emitted.incrementAndGet()
            try {
                callback(link)
            } catch (e: Throwable) {
                Log.w(TAG, "callback failed: §{e.message}")
            }
        }

        {{name}}Meta.subtitleKey(data)?.let { key ->
            jobs += launch { {{name}}Meta.loadSubtitles(key, subtitleCallback) }
        }

        val wrapped: (ExtractorLink) -> Unit = { link ->
            // isActive: a link that arrives after loadLinks has ended can't start a check, only be passed on
            if (this@coroutineScope.isActive && shouldProbe(link)) {
                jobs += this@coroutineScope.launch {
                    val verified = try {
                        withTimeoutOrNull(PROBE_TIMEOUT_MS) { verify(link) }
                    } catch (e: Throwable) {
                        null // cancelled or failed: the link itself is still good
                    }
                    deliver(verified ?: link)
                }
            } else {
                deliver(link)
            }
        }

        var result = false
        var error: Throwable? = null
        try {
            result = block(wrapped)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            error = e
        }
        synchronized(jobs) { jobs.toList() }.joinAll()

        if (emitted.get() > 0) {
            if (error != null) Log.w(TAG, "provider failed after §{emitted.get()} link(s): §{error.message}")
            return@coroutineScope true
        }
        if (error != null) throw error
        result
    }

    private fun shouldProbe(link: ExtractorLink): Boolean = try {
        canProbe(link)
    } catch (_: Throwable) {
        false
    }

    private fun canProbe(link: ExtractorLink): Boolean {
        if (link::class != ExtractorLink::class) return false // DRM and other special links stay untouched
        if (link.type != ExtractorLinkType.M3U8) return false
        val host = link.url.toHttpUrlOrNull()?.host ?: return false
        return host != "127.0.0.1" && host != "localhost" && host != "0.0.0.0"
    }

    private class Variant(val width: Int, val height: Int, val bandwidth: Long, val url: String) {
        val quality: Int get() = qualityClass(width, height)
    }

    /** Height class for a frame size; uses width too so 1920x800 (cinema crop) counts as 1080p. */
    fun qualityClass(width: Int, height: Int): Int = when {
        width >= 3600 || height >= 2000 -> 2160
        width >= 2400 || height >= 1350 -> 1440
        width >= 1800 || height >= 1000 -> 1080
        width >= 1200 || height >= 680 -> 720
        width >= 800 || height >= 450 -> 480
        width >= 600 || height >= 330 -> 360
        width >= 400 || height >= 220 -> 240
        else -> 144
    }

    private val BANDWIDTH = Regex("(?:^|,)BANDWIDTH=(\\d+)")
    private val RESOLUTION = Regex("RESOLUTION=(\\d+)x(\\d+)")
    private val QUALITY_WORDS = Regex(
        "(?i)(?<![A-Za-z0-9])(2160p|1440p|1080p|720p|540p|480p|360p|240p|4k|8k|uhd|qhd|fhd|full ?hd|hd)(?![A-Za-z0-9])"
    )

    /** The playlist at [url] and the address it was finally served from; null when it isn't one. */
    private suspend fun playlist(url: String, headers: Map<String, String>): Pair<String, HttpUrl>? {
        val res = app.get(url, headers = headers, timeout = 5L)
        val raw = res.okhttpResponse
        return try {
            // Some links are typed as HLS but are the video itself: never download that.
            val type = raw.header("Content-Type").orEmpty().lowercase()
            if (!raw.isSuccessful || (type.startsWith("video/") && !type.contains("mpegurl"))) return null
            val text = withContext(Dispatchers.IO) { raw.peekBody(MAX_PLAYLIST_BYTES).string() }
            if (text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) text to raw.request.url else null
        } finally {
            raw.close()
        }
    }

    private suspend fun verify(link: ExtractorLink): ExtractorLink? {
        val (text, base) = playlist(link.url, link.getAllHeaders()) ?: return null
        if (!text.contains("#EXT-X-STREAM-INF")) return null

        val lines = text.lines()
        var separateTracks = false
        val variants = ArrayList<Variant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("URI=")) {
                separateTracks = true
            }
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = line.substringAfter(':')
                val size = RESOLUTION.find(attrs)
                val bw = BANDWIDTH.find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) j++
                val uri = lines.getOrNull(j)?.trim()
                val abs = uri?.let { base.resolve(it)?.toString() }
                if (size != null && abs != null) {
                    variants += Variant(
                        size.groupValues[1].toIntOrNull() ?: 0,
                        size.groupValues[2].toIntOrNull() ?: 0,
                        bw,
                        abs,
                    )
                }
                i = j
            }
            i++
        }
        val best = variants.filter { it.height > 0 }
            .maxWithOrNull(compareBy<Variant> { it.quality }.thenBy { it.bandwidth }) ?: return null

        val keepMaster = separateTracks || playlist(best.url, link.getAllHeaders()) == null
        val url = if (keepMaster) link.url else best.url
        val name = link.name.replace(QUALITY_WORDS, " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim(' ', '-', '|', '·', ':', '(', ')', '[', ']')
            .ifBlank { link.source }
        Log.d(TAG, "§{link.name}: §{variants.size} variants -> §{best.width}x§{best.height} (§{best.quality}p)")
        return newExtractorLink(link.source, name, url, ExtractorLinkType.M3U8) {
            this.referer = link.referer
            this.quality = best.quality
            this.headers = link.headers
            this.extractorData = link.extractorData
            this.audioTracks = link.audioTracks
        }
    }
}
"""

    private val META = """package {{pkg}}

import android.util.Log
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.LoadResponse.Companion.getAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.getImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * Links a title to IMDb (movies, series, dramas — via Stremio's free Cinemeta catalogue) or to
 * AniList/MAL (anime), then fills in whatever the site left empty: plot, genres, cast, rating,
 * background, logo, trailer and generic episode names/thumbnails. Nothing the site provided is
 * overwritten, and a title is only linked on an exact name match (plus year when known), so a
 * wrong match is far less likely than no match.
 *
 * The ids turn on CloudStream's tracking/sync (AniList, MAL, Simkl) and let [{{name}}Links] add
 * English subtitles from OpenSubtitles.
 */
private object {{name}}MetaImpl {
    private const val TAG = "{{name}}Meta"
    private const val CINEMETA = "https://v3-cinemeta.strem.io"
    private const val OPENSUBS = "https://opensubtitles-v3.strem.io"

    private val subKeys = ConcurrentHashMap<String, {{name}}SubKey>()
    private val lookupCache = ConcurrentHashMap<String, String>() // key -> id ("" = no match)

    private val ANIME = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)
    private val VIDEO = setOf(TvType.Movie, TvType.TvSeries, TvType.AsianDrama, TvType.Cartoon, TvType.Documentary)

    /** Never throws and never takes longer than ~7 s; returns [resp] (enriched in place). */
    suspend fun enrich(resp: LoadResponse): LoadResponse {
        try {
            withTimeoutOrNull(7_000L) {
                when (resp.type) {
                    in ANIME -> anime(resp)
                    in VIDEO -> video(resp)
                    else -> Unit
                }
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Log.w(TAG, "enrich '§{resp.name}' failed: §{e.message}")
        }
        try {
            registerSubtitles(resp)
        } catch (_: Throwable) {
        }
        return resp
    }

    // ------------------------------------------------------------------ titles

    private val BRACKETS = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\{[^}]*\\}")
    private val YEAR = Regex("(?<!\\d)(19[3-9]\\d|20[0-4]\\d)(?!\\d)")
    private val NOISE = Regex(
        "(?i)(?<![a-z0-9])(" +
            "(hindi|tamil|telugu|malayalam|kannada|bengali|marathi|punjabi|english|korean|japanese|chinese)\\s+(dubbed|dub)|" +
            "dual[ -]?audio|multi[ -]?audio|org(inal)? audio|esubs?|hdrip|hd-?rip|web-?rip|web-?dl|webdl|bluray|blu-ray|brrip|" +
            "dvdrip|dvdscr|hdtc|hdts|pre-?dvd|camrip|hdcam|full movie|watch online|online free|free download|download|" +
            "uncut|unrated|complete series|all episodes|\\d{3,4}p|4k|x26[45]|hevc|10bit|" +
            "season\\s*\\d+|s\\d{1,2}(\\s*e\\d{1,3})?|episode\\s*\\d+" +
            ")(?![a-z0-9])"
    )

    // A year counts as the release year only when it is bracketed ("Title (2019)") or set off by a
    // separator at the end ("Title - 2019"); "Blade Runner 2049" keeps its number.
    private val YEAR_TAG = Regex("[(\\[](19[3-9]\\d|20[0-4]\\d)[)\\]]|\\s[-|–—]\\s*(19[3-9]\\d|20[0-4]\\d)\\s*§")

    private fun cleanTitle(raw: String): Pair<String, Int?> {
        val tag = YEAR_TAG.findAll(raw).lastOrNull()
        val year = tag?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()
        var t = raw.replace(YEAR_TAG, " ").replace(BRACKETS, " ").replace(NOISE, " ")
        t = t.replace(Regex("\\s{2,}"), " ").trim(' ', '-', '|', ':', '–', '—', '.', ',')
        t = t.replace(Regex("(?i)\\s+complete§"), "").trim()
        return t to year
    }

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace("&", "and")
            .replace(Regex("[^a-z0-9]+"), "")

    private fun firstYear(s: String?): Int? = s?.let { YEAR.find(it)?.value?.toIntOrNull() }

    // ------------------------------------------------------------------ IMDb via Cinemeta

    private suspend fun video(resp: LoadResponse) {
        val isMovie = resp is MovieLoadResponse || resp.type == TvType.Movie
        val kind = if (isMovie) "movie" else "series"
        val imdb = resp.getImdbId()?.takeIf { it.startsWith("tt") } ?: run {
            val (title, titleYear) = cleanTitle(resp.name)
            if (title.length < 2) return
            val year = resp.year ?: titleYear
            // Dramas share many generic names; only link them when the year confirms it.
            if (year == null && resp.type == TvType.AsianDrama) return
            findImdb(kind, title, year)?.also { resp.addImdbId(it) }
        } ?: return

        val meta = getJson("§CINEMETA/meta/§kind/§imdb.json")?.optJSONObject("meta") ?: return
        fillVideoMeta(resp, meta)
    }

    private suspend fun findImdb(kind: String, title: String, year: Int?): String? {
        val key = "§kind|§{norm(title)}|§year"
        lookupCache[key]?.let { return it.ifBlank { null } }
        val q = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
        val metas = getJson("§CINEMETA/catalog/§kind/top/search=§q.json")?.optJSONArray("metas")
        val target = norm(title)
        val exact = ArrayList<JSONObject>()
        if (metas != null) for (i in 0 until metas.length()) {
            val m = metas.optJSONObject(i) ?: continue
            if (!m.optString("id").startsWith("tt")) continue
            if (norm(m.optString("name")) == target) exact += m
        }
        val pick = if (year != null) {
            exact.firstOrNull { m ->
                val info = m.optString("releaseInfo")
                val start = firstYear(info) ?: return@firstOrNull false
                if (kind == "movie") kotlin.math.abs(start - year) <= 1
                else {
                    val end = YEAR.findAll(info).drop(1).firstOrNull()?.value?.toIntOrNull()
                        ?: Calendar.getInstance().get(Calendar.YEAR)
                    year in (start - 1)..(end + 1)
                }
            }
        } else {
            exact.singleOrNull()
        }
        val id = pick?.optString("id")
        lookupCache[key] = id ?: ""
        Log.d(TAG, "imdb '§title' (§year) -> §{id ?: "no confident match"} from §{exact.size} exact names")
        return id
    }

    private suspend fun fillVideoMeta(resp: LoadResponse, meta: JSONObject) {
        if (resp.plot.isNullOrBlank()) meta.optString("description").ifBlank { null }?.let { resp.plot = it }
        if (resp.tags.isNullOrEmpty()) meta.optJSONArray("genres").strings().ifEmpty { null }?.let { resp.tags = it }
        if (resp.actors.isNullOrEmpty()) {
            meta.optJSONArray("cast").strings().take(15).ifEmpty { null }
                ?.let { names -> resp.actors = names.map { ActorData(Actor(it)) } }
        }
        if (resp.score == null) meta.optString("imdbRating").toDoubleOrNull()?.let { resp.score = Score.from10(it) }
        if (resp.posterUrl.isNullOrBlank()) meta.optString("poster").ifBlank { null }?.let { resp.posterUrl = it }
        if (resp.backgroundPosterUrl.isNullOrBlank()) meta.optString("background").ifBlank { null }?.let { resp.backgroundPosterUrl = it }
        if (resp.logoUrl.isNullOrBlank()) meta.optString("logo").ifBlank { null }?.let { resp.logoUrl = it }
        if (resp.year == null) firstYear(meta.optString("releaseInfo").ifBlank { meta.optString("year") })?.let { resp.year = it }
        if (resp.duration == null) Regex("(\\d+)\\s*min").find(meta.optString("runtime"))?.groupValues?.get(1)?.toIntOrNull()?.let { resp.duration = it }
        if (resp.trailers.isEmpty()) {
            val yt = meta.optJSONArray("trailers")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("source")?.ifBlank { null } }.firstOrNull()
            }
            if (yt != null) resp.addTrailer("https://www.youtube.com/watch?v=§yt")
        }

        val videos = meta.optJSONArray("videos") ?: return
        val bySe = HashMap<Pair<Int, Int>, JSONObject>()
        for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            val s = v.optInt("season", -1)
            val e = v.optInt("episode", v.optInt("number", -1))
            if (s >= 0 && e > 0) bySe[s to e] = v
        }
        episodesOf(resp).forEach { ep ->
            val v = bySe[(ep.season ?: 1) to (ep.episode ?: return@forEach)] ?: return@forEach
            fillEpisode(
                ep,
                v.optString("name").ifBlank { v.optString("title") },
                v.optString("overview").ifBlank { v.optString("description") },
                v.optString("thumbnail"),
                v.optString("released").take(10),
                null,
            )
        }
    }

    // ------------------------------------------------------------------ AniList / MAL

    private const val ANILIST_QUERY =
        "query (\§s: String) { Page(perPage: 8) { media(search: \§s, type: ANIME) { " +
            "id idMal format seasonYear startDate { year } synonyms " +
            "title { romaji english native } description(asHtml: false) genres averageScore bannerImage } } }"

    private suspend fun anime(resp: LoadResponse) {
        var anilist = resp.getAniListId()?.toIntOrNull()
        if (anilist == null) {
            val (title, titleYear) = cleanTitle(resp.name)
            if (title.length < 2) return
            val media = findAniList(title, resp.year ?: titleYear, resp.type == TvType.AnimeMovie) ?: return
            anilist = media.optInt("id").takeIf { it > 0 } ?: return
            resp.addAniListId(anilist)
            if (resp.getMalId() == null) media.optInt("idMal").takeIf { it > 0 }?.let { resp.addMalId(it) }
            if (resp.plot.isNullOrBlank()) media.optString("description").ifBlank { null }
                ?.let { resp.plot = it.replace(Regex("<[^>]+>"), "").trim() }
            if (resp.tags.isNullOrEmpty()) media.optJSONArray("genres").strings().ifEmpty { null }?.let { resp.tags = it }
            if (resp.score == null) media.optInt("averageScore").takeIf { it > 0 }?.let { resp.score = Score.from100(it) }
            if (resp.backgroundPosterUrl.isNullOrBlank()) media.optString("bannerImage").ifBlank { null }?.let { resp.backgroundPosterUrl = it }
        }

        // An anime movie has no episodes; ani.zip is still fetched for the IMDb mapping, which
        // tracking and the English subtitles rely on.
        val eps = episodesOf(resp)
        if (resp.type == TvType.AnimeMovie) {
            if (resp.getImdbId() == null) {
                val zip = getJson("https://api.ani.zip/mappings?anilist_id=§anilist") ?: return
                zip.optJSONObject("mappings")?.optString("imdb_id")?.takeIf { it.startsWith("tt") }?.let { resp.addImdbId(it) }
            }
            return
        }
        // Episode titles, synopses and thumbnails from ani.zip (only for single-season listings,
        // because an AniList entry is one season).
        if (eps.isEmpty() || eps.mapNotNull { it.season }.distinct().size > 1) return
        val zip = getJson("https://api.ani.zip/mappings?anilist_id=§anilist") ?: return
        val list = zip.optJSONObject("episodes") ?: return
        eps.forEach { ep ->
            val e = list.optJSONObject((ep.episode ?: return@forEach).toString()) ?: return@forEach
            val title = e.optJSONObject("title")
            fillEpisode(
                ep,
                title?.optString("en")?.ifBlank { null } ?: title?.optString("x-jat").orEmpty(),
                e.optString("overview").ifBlank { e.optString("summary") },
                e.optString("image"),
                e.optString("airDate").ifBlank { e.optString("airdate") }.take(10),
                e.optInt("runtime").takeIf { it > 0 } ?: e.optInt("length").takeIf { it > 0 },
            )
        }
    }

    private suspend fun findAniList(title: String, year: Int?, movie: Boolean): JSONObject? {
        val key = "anilist|§{norm(title)}|§year|§movie"
        lookupCache[key]?.let { cached -> return if (cached.isBlank()) null else JSONObject(cached) }
        val body = JSONObject().put("query", ANILIST_QUERY).put("variables", JSONObject().put("s", title)).toString()
        val res = try {
            app.post(
                "https://graphql.anilist.co",
                headers = mapOf("Accept" to "application/json"),
                requestBody = body.toRequestBody("application/json".toMediaType()),
                timeout = 5L,
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            null
        }
        val media = res?.text?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media")
        val target = norm(title)
        val exact = ArrayList<JSONObject>()
        if (media != null) for (i in 0 until media.length()) {
            val m = media.optJSONObject(i) ?: continue
            val t = m.optJSONObject("title")
            val names = listOfNotNull(t?.optString("english"), t?.optString("romaji")) + m.optJSONArray("synonyms").strings()
            if (names.any { it.isNotBlank() && norm(it) == target }) exact += m
        }
        val typed = exact.filter { (it.optString("format") == "MOVIE") == movie }.ifEmpty { exact }
        val pick = if (year != null) {
            typed.firstOrNull { m ->
                val y = m.optInt("seasonYear").takeIf { it > 0 } ?: m.optJSONObject("startDate")?.optInt("year")
                y != null && y > 0 && kotlin.math.abs(y - year) <= 1
            }
        } else typed.singleOrNull()
        lookupCache[key] = pick?.toString() ?: ""
        Log.d(TAG, "anilist '§title' (§year) -> §{pick?.optInt("id") ?: "no confident match"}")
        return pick
    }

    // ------------------------------------------------------------------ episodes

    private val GENERIC_EPISODE = Regex("(?i)^\\s*(episode|ep\\.?|e)\\s*0*\\d+\\s*§")

    private fun episodesOf(resp: LoadResponse): List<Episode> = when (resp) {
        is TvSeriesLoadResponse -> resp.episodes
        is AnimeLoadResponse -> resp.episodes.values.flatten()
        else -> emptyList()
    }

    private fun fillEpisode(ep: Episode, name: String?, overview: String?, thumb: String?, date: String?, runtime: Int?) {
        if (!name.isNullOrBlank() && (ep.name.isNullOrBlank() || GENERIC_EPISODE.matches(ep.name!!))) ep.name = name.trim()
        if (ep.description.isNullOrBlank() && !overview.isNullOrBlank()) ep.description = overview.trim()
        if (ep.posterUrl.isNullOrBlank() && !thumb.isNullOrBlank()) ep.posterUrl = thumb
        if (ep.date == null && !date.isNullOrBlank() && date.length == 10) runCatching { ep.addDate(date) }
        if (ep.runTime == null && runtime != null) ep.runTime = runtime
    }

    // ------------------------------------------------------------------ subtitles

    private fun registerSubtitles(resp: LoadResponse) {
        val imdb = resp.getImdbId()?.takeIf { it.startsWith("tt") } ?: return
        if (resp.type in ANIME && resp.type != TvType.AnimeMovie) return // anime seasons don't map to IMDb seasons
        if (subKeys.size > 4000) subKeys.clear()
        when (resp) {
            is MovieLoadResponse -> subKeys[resp.dataUrl] = {{name}}SubKey(imdb, null, null)
            is TvSeriesLoadResponse -> resp.episodes.forEach { ep ->
                subKeys[ep.data] = {{name}}SubKey(imdb, ep.season ?: 1, ep.episode ?: return@forEach)
            }
            else -> Unit
        }
    }

    fun subtitleKey(data: String): {{name}}SubKey? = subKeys[data]

    suspend fun loadSubtitles(key: {{name}}SubKey, subtitleCallback: (SubtitleFile) -> Unit) {
        try {
            val path = if (key.season == null) "movie/§{key.imdb}" else "series/§{key.imdb}:§{key.season}:§{key.episode}"
            val subs = withTimeoutOrNull(6_000L) { getJson("§OPENSUBS/subtitles/§path.json") }
                ?.optJSONArray("subtitles") ?: return
            var sent = 0
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val lang = s.optString("lang").lowercase()
                if (lang != "eng" && lang != "en") continue
                val url = s.optString("url").ifBlank { continue }
                subtitleCallback(newSubtitleFile("English", url))
                if (++sent >= 5) break
            }
            Log.d(TAG, "subtitles §path -> §sent")
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Log.w(TAG, "subtitles failed: §{e.message}")
        }
    }

    // ------------------------------------------------------------------ util

    private suspend fun getJson(url: String): JSONObject? = try {
        val res = app.get(url, headers = mapOf("Accept" to "application/json"), timeout = 5L)
        if (res.isSuccessful) JSONObject(res.text) else null
    } catch (e: Throwable) {
        if (e is CancellationException) throw e
        null
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).trim().ifBlank { null } }
    }
}

data class {{name}}SubKey(val imdb: String, val season: Int?, val episode: Int?)

/**
 * What the provider calls. Metadata and subtitles are extras: whatever goes wrong in [{{name}}MetaImpl]
 * (including failing to load at all) the title page and the links must still work, so every
 * failure ends here.
 */
object {{name}}Meta {
    suspend fun enrich(resp: LoadResponse): LoadResponse {
        try {
            {{name}}MetaImpl.enrich(resp)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Log.w("{{name}}Meta", "metadata skipped: §e")
        }
        return resp
    }

    fun subtitleKey(data: String): {{name}}SubKey? = try {
        {{name}}MetaImpl.subtitleKey(data)
    } catch (e: Throwable) {
        Log.w("{{name}}Meta", "subtitles skipped: §e")
        null
    }

    suspend fun loadSubtitles(key: {{name}}SubKey, subtitleCallback: (SubtitleFile) -> Unit) {
        try {
            {{name}}MetaImpl.loadSubtitles(key, subtitleCallback)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Log.w("{{name}}Meta", "subtitles failed: §e")
        }
    }
}
"""

    private val PLAYER = """package {{pkg}}

import android.util.Base64
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.net.URLDecoder

/**
 * Turns the address of a player page (or of a video) into links CloudStream can play:
 * known hosts go to CloudStream's own extractors, any other page is searched for its streams,
 * subtitles and inner players.
 */
object {{name}}Player {
    private const val SEND_ORIGIN = {{origin}}

    private val MEDIA = Regex("(?i)\\.(m3u8|mpd|mp4|mkv|webm)(?![a-z0-9])")
    private val NOT_MEDIA = Regex("(?i)\\.(jpe?g|png|webp|gif|svg|css|js|vtt|srt|html?|php|json|ts|zip)§")
    private val SKIP = Regex("(?i)//([^/]*\\.)?(youtube(-nocookie)?\\.com|youtu\\.be|facebook\\.com|twitter\\.com|x\\.com|t\\.me|google\\.[a-z.]+|doubleclick\\.net|googlesyndication\\.com|disqus\\.com)(/|§)")

    fun origin(url: String): String = Regex("^(https?://[^/?#]+)").find(url)?.value ?: url

    fun isMedia(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?')
        return url.startsWith("http") && !NOT_MEDIA.containsMatchIn(path) && MEDIA.containsMatchIn(url.substringBefore('#'))
    }

    /** "Movie.720p.mp4", "/1080/index.m3u8", "HD 720" -> the quality; digits inside an id do not count. */
    fun qualityOf(vararg texts: String?): Int {
        for (t in texts) {
            if (t.isNullOrBlank()) continue
            Regex("(?i)(?<![a-z0-9])(2160|1440|1080|720|576|540|480|360|240|144)(?=p|[^a-z0-9]|§)").find(t)?.let { return it.groupValues[1].toInt() }
            if (Regex("(?i)(?<![a-z0-9])(4k|uhd)(?![a-z0-9])").containsMatchIn(t)) return Qualities.P2160.value
        }
        return Qualities.Unknown.value
    }

    suspend fun emit(url: String, source: String, page: String, label: String?, callback: (ExtractorLink) -> Unit, known: ExtractorLinkType? = null) {
        val lower = url.lowercase()
        val type = known ?: when {
            lower.contains(".m3u8") -> ExtractorLinkType.M3U8
            lower.contains(".mpd") -> ExtractorLinkType.DASH
            MEDIA.containsMatchIn(lower) -> ExtractorLinkType.VIDEO
            else -> ExtractorLinkType.M3U8
        }
        val from = {{referer}}
        val title = label?.trim()?.takeIf { it.isNotEmpty() && it.length < 40 && !it.equals("auto", true) }
        callback(
            newExtractorLink(source, if (title == null) source else source + " " + title, url, type) {
                this.referer = from
                this.quality = qualityOf(label, url)
                if (SEND_ORIGIN) this.headers = mapOf("Origin" to origin(from))
            }
        )
    }

    /** The address behind a button: plain, without "https:", as an iframe tag, or base64 encoded. */
    fun decode(raw: String?, base: String): String? {
        var s = raw?.trim()?.replace("\\/", "/")?.replace("&amp;", "&") ?: return null
        if (s.length < 4) return null
        if (!s.contains('/') && !s.contains('<') && s.length >= 16 && s.matches(Regex("[A-Za-z0-9+_=-]+"))) s = unbase64(s) ?: return null
        else if (!s.startsWith("http") && !s.startsWith("/") && !s.contains('<') && s.length >= 16 && s.matches(Regex("[A-Za-z0-9+/_=-]+"))) unbase64(s)?.let { s = it }
        if (s.contains("<iframe", true)) s = Regex("(?i)<iframe[^>]+?src\\s*=\\s*[\"']([^\"']+)").find(s)?.groupValues?.get(1) ?: return null
        if (s.startsWith("%") || s.startsWith("http%3A", true)) s = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { return null }
        if (s.startsWith("javascript", true) || s.startsWith("#") || s.startsWith("about:")) return null
        return absolute(s, base)
    }

    private fun unbase64(s: String): String? = try {
        String(Base64.decode(s.replace('-', '+').replace('_', '/'), Base64.DEFAULT), Charsets.UTF_8).trim()
            .takeIf { it.startsWith("http") || it.startsWith("//") || it.contains("<iframe", true) }
    } catch (_: Exception) { null }

    fun absolute(url: String, base: String): String? = when {
        url.startsWith("http://") || url.startsWith("https://") -> url
        url.startsWith("//") -> base.substringBefore("//").ifEmpty { "https:" } + url
        else -> try { URI(base.replace(" ", "%20")).resolve(url.replace(" ", "%20")).toString() } catch (_: Exception) { null }
    }?.takeIf { it.startsWith("http") }

    /** Returns true when at least one link was found behind [raw]. */
    suspend fun open(
        raw: String?,
        source: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        label: String? = null,
        depth: Int = 0
    ): Boolean {
        val url = decode(raw, referer) ?: return false
        if (SKIP.containsMatchIn(url)) return false
        // player.html?file=https://cdn/video.m3u8 - the stream is in the address itself
        val query = url.substringAfter('?', "")
        if (query.isNotEmpty() && !MEDIA.containsMatchIn(url.substringBefore('?')) && Regex("(?i)(\\.html?|\\.php|/player|/embed|/iframe)").containsMatchIn(url.substringBefore('?'))) {
            for (p in query.split('&')) {
                val v = try { URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") } catch (_: Exception) { continue }
                if (v.startsWith("http") && isMedia(v)) { emit(v, source, url, label, callback); return true }
            }
        }
        if (isMedia(url)) { emit(url, source, referer, label, callback); return true }
        var found = false
        val counting: (ExtractorLink) -> Unit = { found = true; callback(it) }
        try { loadExtractor(url, referer, subtitleCallback, counting) } catch (e: CancellationException) { throw e } catch (_: Throwable) { }
        if (found) return true
        val text = try {
            val res = app.get(url, referer = referer, timeout = 20L)
            // Links without a telling name: the answer itself shows what it is
            val type = res.headers["Content-Type"].orEmpty().lowercase()
            if (type.startsWith("video/") && !type.contains("mpegurl")) { res.okhttpResponse.close(); emit(url, source, referer, label, callback, ExtractorLinkType.VIDEO); return true }
            res.text
        } catch (e: CancellationException) { throw e } catch (_: Throwable) { return false }
        if (text.trimStart().startsWith("#EXTM3U")) { emit(url, source, referer, label, callback, ExtractorLinkType.M3U8); return true }
        return scan(text, url, source, subtitleCallback, callback, label, depth)
    }

    private val STREAM_URL = Regex("(?i)(?:https?:)?//[^\\s\"'<>\\\\|,;()]+?\\.(?:m3u8|mpd|mp4|mkv|webm)(?:[?/][^\\s\"'<>\\\\]*)?")
    private val RELATIVE_URL = Regex("(?i)(?:file|src|source|url|hls|stream)[\"']?\\s*[:=]\\s*[\"'](/[^/\"'\\s][^\"'\\s]*\\.(?:m3u8|mpd|mp4)[^\"'\\s]*)[\"']")
    private val NAMED_URL = Regex("(?i)[\"']?(?:file|hls|stream|source|video|playlist|manifest)(?:_?url)?[\"']?\\s*[:=]\\s*[\"']((?:https?:)?/[^\"'\\s<>]{4,400})[\"']")
    private val SUBTITLE_URL = Regex("(?i)[\"']((?:https?:)?/[^\"'\\s]+\\.(?:vtt|srt|ass)(?:\\?[^\"'\\s]*)?)[\"']")

    /** Finds streams, subtitles and inner players in a page, a script or a JSON answer. */
    suspend fun scan(
        html: String,
        page: String,
        source: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        label: String? = null,
        depth: Int = 0
    ): Boolean {
        val sb = StringBuilder(html)
        if (html.contains("eval(function(p,a,c,k")) try { sb.append('\n').append(getAndUnpack(html)) } catch (_: Throwable) { }
        Regex("atob\\(\\s*[\"']([A-Za-z0-9+/=]{16,})[\"']").findAll(html).take(20).forEach { m ->
            try { sb.append('\n').append(String(Base64.decode(m.groupValues[1], Base64.DEFAULT), Charsets.UTF_8)) } catch (_: Exception) { }
        }
        val text = sb.toString().replace("\\/", "/").replace("\\u002F", "/").replace("\\u0026", "&").replace("&amp;", "&")

        SUBTITLE_URL.findAll(text).distinctBy { it.groupValues[1] }.take(40).forEach { m ->
            if (Regex("(?i)(thumb|sprite|preview|storyboard)").containsMatchIn(m.groupValues[1])) return@forEach
            val sub = absolute(m.groupValues[1], page) ?: return@forEach
            val around = text.substring(maxOf(0, m.range.first - 120), minOf(text.length, m.range.last + 160))
            val before = around.substring(0, minOf(around.length, m.range.first - maxOf(0, m.range.first - 120)))
            val after = around.substring(minOf(around.length, before.length + m.value.length)).substringBefore('}')
            val name = LABEL.find(after)?.groupValues?.get(1) ?: LABEL.findAll(before.substringAfterLast('{')).lastOrNull()?.groupValues?.get(1)
            subtitleCallback(newSubtitleFile(name ?: "Subtitle", sub))
        }

        val links = LinkedHashMap<String, String?>()
        STREAM_URL.findAll(text).forEach { m ->
            val link = absolute(m.value, page) ?: return@forEach
            if (!isMedia(link) || Regex("(?i)(trailer|preview|sprite|thumb)").containsMatchIn(link.substringAfterLast('/'))) return@forEach
            val after = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 100)).substringBefore('}').substringBefore('>')
            if (link !in links) links[link] = LABEL.find(after)?.groupValues?.get(1) ?: Regex("(?i)(?:res|size|title)\\s*=\\s*[\"']?(\\d{3,4}p?)").find(after)?.groupValues?.get(1)
        }
        RELATIVE_URL.findAll(text).forEach { m -> absolute(m.groupValues[1], page)?.let { if (it !in links) links[it] = null } }
        links.entries.take(30).forEach { (link, l) -> emit(link, source, page, l ?: label, callback) }
        if (links.isNotEmpty()) return true

        if (depth >= 2 && depth != 9) return false
        var found = false
        // "file": "/stream/123" - an address without a file ending; opening it shows whether it is a video
        NAMED_URL.findAll(text).map { it.groupValues[1] }.filter { !NOT_MEDIA.containsMatchIn(it.substringBefore('?')) }.distinct().take(4).toList().forEach { u ->
            if (!found && open(u, source, page, subtitleCallback, callback, label, 2)) found = true
        }
        if (found || depth == 9) return found
        Regex("(?i)<iframe[^>]+?(?:data-(?:lazy-)?src|src)\\s*=\\s*[\"']([^\"']+)").findAll(text).map { it.groupValues[1] }.distinct().take(4).toList().forEach { inner ->
            if (open(inner, source, page, subtitleCallback, callback, label, depth + 1)) found = true
        }
        return found
    }

    private val LABEL = Regex("(?i)[\"']?(?:label|lang|language|quality|name)[\"']?\\s*[:=]\\s*[\"']([^\"']{1,40})[\"']")
}
"""
}
