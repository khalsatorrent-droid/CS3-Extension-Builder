package com.khalsatorrent.cs3builder

import com.khalsatorrent.cs3builder.codegen.ApiProviderGenerator
import com.khalsatorrent.cs3builder.codegen.CS3CodeGenerator
import com.khalsatorrent.cs3builder.codegen.CaptureProgress
import com.khalsatorrent.cs3builder.codegen.HtmlAnalyzer
import com.khalsatorrent.cs3builder.codegen.SiteAnalysis
import com.khalsatorrent.cs3builder.codegen.SiteAnalyzer
import com.khalsatorrent.cs3builder.export.LogImporter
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

    /** Rough check that braces close: strings, characters and comments are skipped. */
    private fun balance(code: String): Int {
        val plain = code.replace(Regex("\"\"\"[\\s\\S]*?\"\"\""), "").replace(Regex("(?m)^\\s*(//|\\*|/\\*).*$"), "")
            .replace(Regex("\\\\."), "").replace(Regex("'.'"), "")
        var n = 0
        // "${...}" opens and closes inside a string, so counting everything still ends at zero
        for (c in plain) if (c == '{') n++ else if (c == '}') n--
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
    }

    @Test fun episodeNumbers() {
        assertEquals(2 to 5, HtmlAnalyzer.episodeNumbers("https://x/watch/show-s02e05/", ""))
        assertEquals(1 to 12, HtmlAnalyzer.episodeNumbers("https://x/episode/show-1x12/", "Chapter 12"))
        assertEquals(3 to 7, HtmlAnalyzer.episodeNumbers("https://x/show/season-3/episode-7", ""))
        assertEquals(null to 9, HtmlAnalyzer.episodeNumbers("https://x/show?ep=1009", "Episode 9"))
        assertEquals(null, HtmlAnalyzer.episodeNumbers("https://x/movie/1917", "10:20 minutes").second)
    }
}
