package com.khalsatorrent.cs3builder

import com.khalsatorrent.cs3builder.codegen.ApiProviderGenerator
import com.khalsatorrent.cs3builder.codegen.CS3CodeGenerator
import com.khalsatorrent.cs3builder.codegen.CaptureProgress
import com.khalsatorrent.cs3builder.codegen.HtmlAnalyzer
import com.khalsatorrent.cs3builder.codegen.SiteAnalysis
import com.khalsatorrent.cs3builder.codegen.SiteAnalyzer
import com.khalsatorrent.cs3builder.export.LogImporter
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream

/**
 * Generates extensions from recorded visits to made-up sites (resources/recordings), one per kind of
 * site the generator knows. The addresses end in ".test" and exist nowhere.
 */
class GeneratorTest {

    private fun capture(name: String): List<NetworkLog> =
        GZIPInputStream(javaClass.getResourceAsStream("/recordings/$name.json.gz")!!).use { LogImporter.importStream(it).logs }

    private fun analyze(name: String): SiteAnalysis = SiteAnalyzer.analyze(capture(name), "Demo")

    private fun code(name: String): String {
        val t = CS3CodeGenerator.generate(capture(name), "Demo")
        // Every module brings its helpers, and no placeholder of a template is left over
        assertTrue(t.files.map { it.name }.containsAll(listOf("DemoProvider.kt", "DemoPlugin.kt", "DemoLinks.kt", "DemoPlayer.kt", "DemoMeta.kt", "build.gradle.kts")))
        t.files.forEach { f ->
            assertFalse("${f.name} of $name has an unfilled placeholder", Regex("\\{\\{\\w+}}").containsMatchIn(f.content))
            assertFalse("${f.name} of $name", f.content.contains('§'))
            if (f.name in setOf("DemoProvider.kt", "DemoSettings.kt", "DemoPlugin.kt")) assertEquals("brackets in ${f.name} of $name", 0, balance(f.content))
        }
        return t.generatedCode
    }

    /** Braces that stay open; strings (with their `${...}` parts), characters and comments are read as Kotlin does. */
    private fun balance(code: String): Int {
        var i = 0
        fun string(raw: Boolean) {
            i += if (raw) 3 else 1
            while (i < code.length) {
                if (raw && code.startsWith("\"\"\"", i)) { i += 3; return }
                if (!raw && code[i] == '\\') { i += 2; continue }
                if (!raw && code[i] == '"') { i++; return }
                if (code.startsWith("\${", i)) {
                    i += 2
                    var open = 1
                    while (i < code.length && open > 0) when (code[i]) {
                        '"' -> string(code.startsWith("\"\"\"", i))
                        '\'' -> i = code.indexOf('\'', if (code[i + 1] == '\\') i + 3 else i + 2) + 1
                        '{' -> { open++; i++ }
                        '}' -> { open--; i++ }
                        else -> i++
                    }
                    continue
                }
                i++
            }
        }
        var n = 0
        while (i < code.length) when {
            code.startsWith("//", i) -> i = code.indexOf('\n', i).let { if (it < 0) code.length else it }
            code.startsWith("/*", i) -> i = code.indexOf("*/", i) + 2
            code[i] == '"' -> string(code.startsWith("\"\"\"", i))
            code[i] == '\'' -> i = code.indexOf('\'', if (code[i + 1] == '\\') i + 3 else i + 2) + 1
            else -> { if (code[i] == '{') n++ else if (code[i] == '}') n--; i++ }
        }
        return n
    }

    @Test fun wordpressPages() {
        val a = analyze("wpmovies")
        assertEquals("path:/page/{n}/", a.pagination)
        assertEquals(listOf("http://wpmovies.test/", "http://wpmovies.test/genre/action/", "http://wpmovies.test/genre/comedy/", "http://wpmovies.test/series/"), a.sections.map { it.first })
        assertEquals("article.item", a.listingCards!!.container)
        assertNotNull(a.detail!!.episodes)
        assertTrue(code("wpmovies").contains("trimEnd('/') + \"/page/\$page/\""))
    }

    @Test fun dooplay() {
        assertTrue(analyze("dooplay").detail!!.isDooPlay)
        assertTrue(code("dooplay").contains("doo_player_ajax"))
    }

    @Test fun pagesNumberedWithoutAWord() {
        val a = analyze("tubesim")
        assertEquals("path:/{n}/", a.pagination)
        assertNull("related videos are not episodes", a.detail!!.episodes)
        // The home page itself has no page 2; the list behind it does
        assertEquals("http://tubesim.test/latest-updates/", a.sections.first().first)
        assertTrue(code("tubesim").contains("encPath()"))
    }

    @Test fun playerOpenedInSteps() {
        val a = analyze("animesim")
        val f = a.ajax!!
        assertEquals("http://animesim.test/ajax/v2/episode/list/{id}", f.steps[0].url)
        assertEquals(0, f.episodeStep)
        assertEquals("http://animesim.test/ajax/v2/episode/sources?id={id}", f.finalUrl)
        assertTrue(code("animesim").contains("ajaxEpisodes(url, doc)"))
    }

    @Test fun seasonsEpisodesServersAndMoviesApart() {
        val a = analyze("flixhqs")
        assertEquals(1, a.ajax!!.episodeStep)
        assertEquals(3, a.ajax!!.steps.size)
        assertEquals("http://flixhqs.test/ajax/movie/episodes/{id}", a.ajaxMovie!!.steps.single().url)
        code("flixhqs")
    }

    @Test fun postedSearchAndHiddenPlayers() {
        val a = analyze("dlesim")
        val s = a.search!!
        assertEquals("POST", s.method)
        assertEquals("golden", s.query)
        assertEquals(listOf("do" to "search", "subaction" to "search", "story" to null), s.formBody)
        assertNotNull("the home page must not be replaced by the search results", a.listingCards)
        assertEquals("data-link", a.detail!!.serverAttr)
        code("dlesim")
    }

    @Test fun nextJs() {
        val a = analyze("nextsim")
        assertEquals("query:page", a.pagination)
        assertNotNull(a.detail!!.serverSelector)
        code("nextsim")
    }

    @Test fun tmdbSite() {
        val t = analyze("flixtmdb").tmdb!!
        assertEquals(listOf("http://vidplayer9.test/embed/movie/{id}"), t.movie)
        assertEquals(listOf("http://vidplayer9.test/embed/tv/{id}/{s}/{e}"), t.tv)
        assertTrue(t.params.contains("api_key" to "abcd1234"))
        assertTrue(code("flixtmdb").contains("seriesPlayers"))
    }

    @Test fun apiOnAnotherDomain() {
        val f = analyze("crossapi").apiFlow!!
        assertTrue(ApiProviderGenerator.canGenerate(f))
        assertEquals("http://api.crossback.test/v1/catalog/latest?limit=20&offset={page}", f.list.endpoint.urlTemplate)
        assertEquals(20, f.list.pageStep)
        assertEquals("{\"term\":{query},\"limit\":30}", f.search!!.endpoint.bodyTemplate)
        assertEquals(listOf("seasons", "*", "episodes"), f.detail!!.episodesPath)
        assertEquals(listOf("sources", "0", "file"), f.stream!!.streamUrlPath)
        assertEquals(listOf("captions"), f.stream!!.subtitlesPath)
        assertFalse("a normal stream needs no proxy", f.stream!!.imageWrapped)
        assertTrue(code("crossapi").contains("\"x-api-key\" to \"pub_9f8e7d6c5b\""))
    }

    @Test fun postOnlyApiWithVideosInTheList() {
        val f = analyze("dramashort").apiFlow!!
        assertEquals("{\"pageNo\":{page},\"pageSize\":20,\"typeId\":0}", f.list.endpoint.bodyTemplate)
        assertEquals("{\"bookId\":{id}}", f.detail!!.endpoint.bodyTemplate)
        assertEquals(listOf("videoUrl"), f.episodeStream)
        assertNull(f.stream)
        code("dramashort")
    }

    @Test fun graphQl() {
        val f = analyze("graphsim").apiFlow!!
        assertTrue(f.search!!.endpoint.bodyTemplate!!.contains("\"variables\":{\"query\":{query}}"))
        assertTrue(f.list.endpoint.bodyTemplate!!.contains("\"variables\":{\"page\":{page}}"))
        assertEquals(listOf("data", "playback", "hls"), f.stream!!.streamUrlPath)
        code("graphsim")
    }

    @Test fun homePageRowsSeasonsAndPlaybackByNumber() {
        val f = analyze("rowsapi").apiFlow!!
        assertEquals(listOf("Trending Now", "New Series", "Action"), f.lists.map { it.label })
        assertTrue(f.episodeList!!.perSeason)
        assertEquals("http://rowsapi.test/api/v2/watch/{id}/{s}/{e}", f.stream!!.start.urlTemplate)
        assertEquals("http://imgs.rowsapi.test/w300", f.posterPrefix)
        code("rowsapi")
    }

    @Test fun plainRestApi() {
        val f = analyze("spaapi").apiFlow!!
        assertEquals(1, f.list.pageStep)
        assertFalse(f.stream!!.imageWrapped)
        val c = code("spaapi")
        assertFalse("one request, not one per invented quality", c.contains("qualities"))
    }

    @Test fun pictureWrappedStreamGetsTheProxy() {
        val t = CS3CodeGenerator.generate(capture("wrapsim"), "Demo")
        assertTrue(t.files.any { it.name == "DemoProxy.kt" })
        val f = analyze("wrapsim").apiFlow!!
        assertEquals("http://wrapsim.test/api/stream/{id}/metadata", f.stream!!.metadata!!.urlTemplate)
        code("wrapsim")
    }

    @Test fun embedChain() {
        val f = analyze("embsim").apiFlow!!
        assertEquals("data-id", f.embed!!.playerIdAttr)
        assertEquals("http://megaplay9.test/stream/getSources?id={id}", f.embed!!.sources.urlTemplate)
        assertNull(f.stream)
        code("embsim")
    }

    // ---- pages that a script draws from JSON inside them

    @Test fun dataInsideThePage() {
        for ((name, path) in listOf("csr" to "results", "inertia" to "titles.data", "nuxt" to "items")) {
            val a = analyze(name)
            assertTrue(name, a.embeddedJson)
            assertEquals(name, path, a.apiFlow!!.list.items.itemsPath.joinToString("."))
            assertTrue(name, code(name).contains("private fun embedded("))
        }
        assertEquals("rows need names of their own", listOf("Latest", "All"), analyze("nuxt").apiFlow!!.lists.map { it.label })
    }

    /** Chrome and proxy apps save what the server sent, never the drawn page. */
    @Test fun dataInsideThePageWithoutTheDrawnPage() {
        for (name in listOf("csr", "inertia", "nuxt"))
            assertTrue(name, SiteAnalyzer.analyze(capture(name).filter { it.kind != LogKind.DOM }, "Demo").embeddedJson)
    }

    // ---- keys, cookies and codes

    @Test fun keyFromAnEarlierAnswer() = assertTrue(code("token").contains("Bearer "))

    @Test fun searchOnAnotherServer() {
        val s = analyze("algo").search!!
        assertTrue(s.urlTemplate, s.urlTemplate.contains("algolia.test"))
        code("algo")
    }

    @Test fun formKeyOfThePage() {
        val a = analyze("lara")
        assertTrue(a.pageHeaders.any { it.first.equals("X-CSRF-TOKEN", true) })
        assertEquals(listOf("Latest", "Movies", "TV Shows"), a.sections.map { it.second })
        code("lara")
    }

    @Test fun listsThatLoadMore() { assertNotNull(analyze("more").more); code("more") }

    @Test fun playerAddressMadeByAScript() {
        val a = analyze("built")
        assertEquals(listOf("http://vidfast9.test/embed-{id}.html", "http://altplay9.test/v/{id}"), a.builtEmbeds.map { it.template })
        code("built")
    }

    @Test fun moviesAndSeriesInGroups() = assertTrue(analyze("grouped").apiFlow!!.lists.size >= 3).also { code("grouped") }

    @Test fun otherLanguages() {
        assertTrue(analyze("turk").detail!!.episodes!!.count >= 5)
        assertTrue(analyze("halim").detail!!.episodes!!.count >= 5)
        assertEquals("the search page is no home section", listOf("Latest", "Series", "Movies"), analyze("halim").sections.map { it.second })
        for (n in listOf("turk", "halim", "bolly", "live", "oldphp", "twostep")) code(n)
    }

    // ---- what real visits look like

    private fun NetworkLog.other(url: String, kind: String, body: String?, main: Boolean = false, after: Long = 1) = copy(id = "$id$url", timestamp = timestamp + after, url = url, method = "GET",
        requestHeaders = mapOf("Referer" to this.url), requestBody = null, responseHeaders = emptyMap(), responseBody = body, kind = kind, isXHR = kind == LogKind.XHR, isMainFrame = main, pageUrl = if (main) url else this.url)

    /** The parts of an analysis that decide whether the module works. */
    private fun core(logs: List<NetworkLog>): String = SiteAnalyzer.analyze(logs, "Demo").let { a ->
        listOf(a.baseUrl, a.search?.urlTemplate, a.search?.formBody, a.listingCards?.container, a.sections.map { it.second }.toSet(), a.detail?.episodes?.selector, a.watchSelector,
            a.apiFlow?.let { f -> listOf(f.list.endpoint, f.search?.endpoint, f.detail?.endpoint, f.episodeList?.endpoint, f.stream?.start, f.stream?.streamUrlPath) }).joinToString("\n")
    }

    private fun visits(name: String) = capture(name).sortedBy { it.timestamp }
    private fun NetworkLog.opened() = kind == LogKind.DOC && isMainFrame
    private val some = listOf("wpmovies", "spaapi", "crossapi", "rowsapi", "twostep", "oldphp", "bolly", "dlesim", "csr", "halim")

    @Test fun adsAndTrailersChangeNothing() {
        val shoes = "{\"items\":[" + (1..12).joinToString(",") { "{\"id\":$it,\"title\":\"Shoes $it\",\"image\":\"https://ads.example/$it.jpg\"}" } + "]}"
        for (name in some) {
            val all = visits(name)
            assertEquals(name, core(all), core(all.flatMap { l ->
                if (!l.opened()) listOf(l) else listOf(l, l.other("https://api.adnet.example/v1/items?q=golden", LogKind.XHR, shoes), l.other("https://cdn.adnet.example/vast/preroll.mp4", LogKind.MEDIA, null),
                    l.other("https://ads.adnet.example/frame?id=9", LogKind.DOC, "<html><body><a href=/x>x</a></body></html>"))
            }))
        }
    }

    @Test fun popupPagesChangeNothing() {
        val prize = "<html><body>" + (1..14).joinToString("") { "<div class=card><a href=/go/$it><img src=/$it.jpg></a><h3>Offer $it</h3></div>" } + "</body></html>"
        for (name in some) {
            val all = visits(name)
            assertEquals(name, core(all), core(all.flatMap { l -> if (l.opened()) listOf(l, l.other("https://prize.example/landing?c=${l.timestamp}", LogKind.DOC, prize, main = true, after = 300)) else listOf(l) }))
        }
    }

    @Test fun suggestionsWhileTypingAreNotTheSearch() {
        for (name in listOf("wpmovies", "oldphp", "turk", "live")) {
            val all = visits(name)
            assertEquals(name, core(all), core(all.flatMap { l ->
                if (l.opened() && l.url.contains("golden")) listOf(l.other("http://$name.test/api/suggest?q=golden", LogKind.XHR, "{\"suggestions\":[{\"text\":\"Golden River\"},{\"text\":\"Golden Empire\"}]}"), l) else listOf(l)
            }))
        }
    }

    @Test fun menusAndCommentsAreNoTitles() {
        val menu = "{\"menu\":[" + listOf("Home", "Movies", "Series", "Login").mapIndexed { i, n -> "{\"id\":$i,\"name\":\"$n\",\"icon\":\"/i/$n.svg\",\"slug\":\"$n\"}" }.joinToString(",") + "],\"version\":3}"
        for (name in listOf("wrapsim", "spaapi", "rowsapi")) {
            val all = capture(name).sortedBy { it.timestamp }
            assertEquals(name, core(all), core(all.flatMap { l -> if (l.opened()) listOf(l, l.other("http://$name.test/api/menu", LogKind.XHR, menu)) else listOf(l) }))
        }
    }

    /** Movie first, home page last. */
    @Test fun theOrderOfTheVisitDoesNotMatter() {
        for (name in listOf("rowsapi", "csr", "spaapi")) {
            val all = capture(name)
            val last = all.maxOf { it.timestamp }
            val page = HashMap<String, Long>()
            all.sortedBy { it.timestamp }.forEach { l -> page.getOrPut(l.pageUrl ?: l.url) { l.timestamp } }
            val turned = all.map { l -> val p = page.getValue(l.pageUrl ?: l.url); l.copy(timestamp = 2 * last - p + (l.timestamp - p)) }
            val a = SiteAnalyzer.analyze(all, "Demo").apiFlow!!; val b = SiteAnalyzer.analyze(turned, "Demo").apiFlow!!
            assertEquals(name, a.stream!!.start.urlTemplate, b.stream!!.start.urlTemplate)
            assertEquals(name, a.episodeList?.endpoint, b.episodeList?.endpoint)
            assertEquals(name, a.detail!!.endpoint, b.detail!!.endpoint)
        }
    }

    /** What a site is called says nothing about its links. */
    @Test fun theNameOfTheSiteDoesNotMatter() {
        for (name in listOf("wpmovies", "tubesim", "flixhqs", "dlesim")) {
            val a = analyze(name)
            val b = SiteAnalyzer.analyze(capture(name).map { l ->
                fun String.renamed() = replace("$name.test", "download-season-tv.app")
                l.copy(url = l.url.renamed(), pageUrl = l.pageUrl?.renamed(), requestBody = l.requestBody?.renamed(), responseBody = l.responseBody?.renamed(), requestHeaders = l.requestHeaders.mapValues { it.value.renamed() })
            }, "Demo")
            assertEquals(name, a.sections.map { it.second }, b.sections.map { it.second })
            assertEquals(name, a.detail?.episodes?.selector, b.detail?.episodes?.selector)
        }
    }

    @Test fun halfFinishedCapturesNeverFail() {
        for (name in listOf("wpmovies", "crossapi", "flixhqs", "flixtmdb", "rowsapi", "graphsim", "dlesim")) {
            val all = capture(name)
            for (n in 1..all.size step 3) CS3CodeGenerator.generate(all.take(n), "Demo")
            CS3CodeGenerator.generate(all.map { it.copy(responseBody = it.responseBody?.let { b -> b.take(b.length / 2) }) }, "Demo")
            CS3CodeGenerator.generate(all.map { it.copy(responseBody = null) }, "Demo")
        }
    }

    @Test fun checklist() {
        assertTrue(CaptureProgress.compute(capture("wpmovies")).complete)
        assertTrue("search on another domain counts", CaptureProgress.compute(capture("crossapi")).complete)
        assertFalse("a search is not the home page", CaptureProgress.compute(capture("wpmovies").filter { it.url.contains("?s=") }).steps.first { it.name == "Home" }.done)
    }

    @Test fun episodeNumbers() {
        assertEquals(2 to 5, HtmlAnalyzer.episodeNumbers("https://x/watch/show-s02e05/", ""))
        assertEquals(1 to 12, HtmlAnalyzer.episodeNumbers("https://x/episode/show-1x12/", "Chapter 12"))
        assertEquals(3 to 7, HtmlAnalyzer.episodeNumbers("https://x/show/season-3/episode-7", ""))
        assertEquals(null to 9, HtmlAnalyzer.episodeNumbers("https://x/show?ep=1009", "Episode 9"))
        assertEquals(null, HtmlAnalyzer.episodeNumbers("https://x/movie/1917", "10:20 minutes").second)
    }
}
