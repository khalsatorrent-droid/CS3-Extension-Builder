package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.codegen.KotlinText.esc
import com.khalsatorrent.cs3builder.codegen.KotlinText.fill
import com.khalsatorrent.cs3builder.codegen.KotlinText.ident
import com.khalsatorrent.cs3builder.codegen.KotlinText.indent
import com.khalsatorrent.cs3builder.codegen.KotlinText.lit

/**
 * Provider for sites that deliver finished HTML pages: lists, search results and title pages are
 * read with the selectors found in the capture.
 */
internal object HtmlProviderGenerator {

    private const val GENERIC_CARDS = "article, .item, .movie, .post, .card, .flw-item, .ml-item, .film-poster, .TPostMv, .result-item, .items .item"
    private const val GENERIC_EPISODES = "a[href*=episode], a[href*=/ep-], .episodes a, [class*=episode] a, .eplister a, ul.episodios a"

    fun build(a: SiteAnalysis, pkg: String, date: String): String {
        val cardSel = a.listingCards?.container ?: GENERIC_CARDS
        val searchCardSel = a.search?.cards?.container ?: cardSel

        val captured = ArrayList<Pair<String, String>>()
        val headers = (a.headers.entries.mapNotNull { (k, v) ->
            if (k.equals("Referer", true)) return@mapNotNull "\"Referer\" to \"§mainUrl/\""
            if (ApiProviderGenerator.looksEphemeralHeader(k, v)) { captured += k to v; return@mapNotNull null }
            "${lit(k)} to ${lit(v)}"
        }).joinToString(",\n") + captured.joinToString("") { (k, v) -> "\n// captured once, may expire: ${lit(k)} = ${lit(v.take(120))}" }
        val cookies = if (a.cookies.isEmpty()) "" else
            "\n    // Cookie names seen while capturing (values are intentionally not embedded): " +
                a.cookies.map { it.substringBefore('=') }.distinct().take(10).joinToString(", ") { it.take(40).replace("\n", " ") } + "\n"

        val sections = a.sections.ifEmpty { listOf(a.baseUrl + "/" to "Latest") }.joinToString(",\n") { (u, t) ->
            val path = if (u.startsWith(a.baseUrl)) "§mainUrl" + esc(u.removePrefix(a.baseUrl)) else esc(u)
            "\"$path\" to ${lit(t)}"
        }

        return fill(
            TEMPLATE,
            "date" to date, "baseUrl" to a.baseUrl, "pkg" to pkg, "name" to a.providerName,
            "baseUrlLit" to lit(a.baseUrl), "displayName" to lit(a.providerName), "lang" to lit(a.language),
            "types" to a.tvTypes.joinToString(", ") { "TvType.$it" },
            "headers" to indent(headers, 8), "cookies" to cookies, "sections" to indent(sections, 8),
            "cards" to lit(cardSel), "searchCards" to lit(searchCardSel),
            "pageUrl" to pageUrl(a), "hasNext" to (if (a.pagination == null) "false" else "items.isNotEmpty()"),
            "search" to indent(search(a), 8),
            "details" to indent(details(a), 8),
            "enrich" to (if (HelperTemplates.wantsMeta(a.tvTypes)) "loadPage(url)?.let { ${a.providerName}Meta.enrich(it) }" else "loadPage(url)"),
            "streamComment" to streamComment(a),
            "linkSteps" to indent(linkSteps(a), 8),
            "ajax" to ajaxFunctions(a),
            "cardFn" to indent(cardFunction(a), 4),
            "posterAttrs" to posterAttrs(a),
            "ajaxData" to ajaxData(a),
            "linkAttrs" to HtmlAnalyzer.LINK_ATTRS.joinToString(", ") { lit(it) },
            "siteWord" to a.providerName.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "site" },
            "episodeType" to episodeType(a), "movieType" to movieType(a)
        )
    }

    private fun episodeType(a: SiteAnalysis) = when {
        "Anime" in a.tvTypes -> "TvType.Anime"
        "NSFW" in a.tvTypes -> "TvType.NSFW"
        "AsianDrama" in a.tvTypes -> "TvType.AsianDrama"
        else -> "TvType.TvSeries"
    }

    private fun movieType(a: SiteAnalysis) = when {
        "NSFW" in a.tvTypes -> "TvType.NSFW"
        a.tvTypes.firstOrNull() == "Anime" -> "TvType.AnimeMovie"
        else -> "TvType.Movie"
    }

    // ------------------------------------------------------------------ lists

    private fun pageUrl(a: SiteAnalysis): String {
        val p = a.pagination ?: return "base"
        if (p.startsWith("query:")) {
            val name = esc(p.removePrefix("query:"))
            return "base + (if (base.contains(\"?\")) \"&\" else \"?\") + \"$name=§page\""
        }
        val tpl = p.removePrefix("path:")
        // Filters stay behind the page number: /movies/page/2/?genre=action
        return "base.substringBefore(\"?\").trimEnd('/') + \"" + esc(tpl.substringBefore("{n}")) + "§page" + esc(tpl.substringAfter("{n}")) +
            "\" + base.substringAfter(\"?\", \"\").let { if (it.isEmpty()) \"\" else \"?§it\" }"
    }

    private fun search(a: SiteAnalysis): String {
        val s = a.search ?: return """
// No search was captured: try the usual addresses until one gives results
for (address in listOf("§mainUrl/?s=§{query.enc()}", "§mainUrl/search?q=§{query.enc()}", "§mainUrl/search/§{query.encPath()}/")) {
    val doc = runCatching { page(address) }.getOrNull() ?: continue
    val hits = doc.select(SEARCH_CARDS).mapNotNull { it.toSearchResult() }.distinctBy { it.url }
        .filter { r -> query.split(" ").any { w -> w.length > 2 && r.name.contains(w, true) } }
    if (hits.isNotEmpty()) return hits
}
return emptyList()
""".trim()
        val extra = s.extraHeaders.filter { (k, v) ->
            a.headers.entries.none { it.key.equals(k, true) && it.value == v } && !ApiProviderGenerator.looksEphemeralHeader(k, v)
        }
        val headerExpr = if (extra.isEmpty()) "defaultHeaders" else
            "defaultHeaders + mapOf(" + extra.entries.joinToString(", ") { (k, v) -> "${lit(k)} to ${lit(v)}" } + ")"
        val base = esc(a.baseUrl)
        val tpl = if (s.urlTemplate.startsWith("$base/") || s.urlTemplate == base) "§mainUrl" + s.urlTemplate.removePrefix(base) else s.urlTemplate
        val request = when {
            s.jsonBody != null ->
                "app.post(\"$tpl\", headers = $headerExpr, requestBody = (${s.jsonBody.substringBefore(" // TODO")}).toRequestBody(\"application/json\".toMediaType()), interceptor = httpInterceptor)"
            s.formBody != null ->
                "app.post(\"$tpl\", headers = $headerExpr, data = mapOf(" + s.formBody.joinToString(", ") { (k, v) -> "${lit(k)} to " + (v?.let { lit(it) } ?: "query") } + "), interceptor = httpInterceptor)"
            else -> "app.get(\"$tpl\", headers = $headerExpr, interceptor = httpInterceptor)"
        }
        val note = "// Captured: ${s.method} ${s.sampleUrl.take(150)}  (searched for \"${s.query.take(40).replace("\n", " ")}\")"
        if (s.htmlPath != null) {
            return """
$note
// The answer is JSON with the results as ready-made HTML
val html = at(runCatching { JSONObject($request.text) }.getOrNull(), ${s.htmlPath.joinToString(", ") { lit(it) }})?.toString() ?: return emptyList()
return Jsoup.parse(html, mainUrl).select(SEARCH_CARDS).mapNotNull { it.toSearchResult() }.distinctBy { it.url }
""".trim()
        }
        val json = s.json
        if (json != null) return note + "\n" + jsonSearch(a, json, request)
        if (tpl.contains("{query.encPath()}")) {
            // The capture shows one word only; sites differ in how they join several
            return """
$note
for (words in listOf(query.trim().encPath(), query.trim().replace(Regex("\\s+"), "-").encPath(), query.trim().enc()).distinct()) {
    val hits = runCatching { ${request.replace("{query.encPath()}", "words")} }.getOrNull()?.document
        ?.select(SEARCH_CARDS)?.mapNotNull { it.toSearchResult() }?.distinctBy { it.url }
    if (!hits.isNullOrEmpty()) return hits
}
return emptyList()
""".trim()
        }
        return """
$note
val doc = $request.document
return doc.select(SEARCH_CARDS).mapNotNull { it.toSearchResult() }.distinctBy { it.url }
""".trim()
    }

    private fun jsonSearch(a: SiteAnalysis, json: JsonShape, request: String): String {
        val list = if (json.path.isEmpty()) "runCatching { JSONArray(text) }.getOrNull()"
            else "at(runCatching { JSONObject(text) }.getOrNull(), ${json.path.joinToString(", ") { lit(it) }}) as? JSONArray"
        // Without a known title field: the first text that is not an address or a code
        val titleKey = json.titleKey ?: json.fields.entries.firstOrNull { (k, t) ->
            t == "String" && json.sample[k]?.let { v -> v.length in 2..120 && v.any { it.isLetter() } && !v.startsWith("http") && !v.startsWith("/") && (v.contains(' ') || k.contains("name", true) || k.contains("title", true)) } == true
        }?.key ?: json.fields.keys.first()
        val url = json.urlKey
        val sampleUrl = url?.let { json.sample[it] }.orEmpty()
        val href = when {
            url != null && (sampleUrl.startsWith("http") || sampleUrl.startsWith("/")) -> "o.text(${lit(url)})"
            else -> {
                val key = url ?: json.idKey ?: titleKey
                val template = cardTemplate(a, json.sample[key].orEmpty())
                "o.text(${lit(key)})?.let { \"$template\" }"
            }
        }
        val poster = json.posterKey?.let { k ->
            if (k.contains("_path")) "o.text(${lit(k)})?.let { if (it.startsWith(\"/\")) \"https://image.tmdb.org/t/p/w500§it\" else it }" else "o.text(${lit(k)})"
        } ?: "null"
        return """
val text = $request.text
val list = $list ?: return emptyList()
return (0 until list.length()).mapNotNull { i ->
    val o = list.optJSONObject(i) ?: return@mapNotNull null
    val title = o.text(${lit(titleKey)}) ?: return@mapNotNull null
    val href = $href ?: return@mapNotNull null
    newMovieSearchResponse(Jsoup.parse(title).text(), fixUrl(href), typeOf(href)) { this.posterUrl = fixUrlNull($poster) }
}.distinctBy { it.url }
""".trim()
    }

    /** The page address of a title, from a captured page that contains the sample id. */
    private fun cardTemplate(a: SiteAnalysis, sample: String): String {
        val seen = (a.listingCards?.hrefs.orEmpty() + listOfNotNull(a.detailUrl)).firstOrNull { sample.length >= 2 && it.contains(sample) }
        if (seen != null) return seen.let { if (it.startsWith(a.baseUrl)) "§mainUrl" + esc(it.removePrefix(a.baseUrl).replaceFirst(sample, "\u0001")) else esc(it.replaceFirst(sample, "\u0001")) }.replace("\\u0001", "§it")
        val shape = a.detailUrl?.removePrefix(a.baseUrl)?.trim('/')?.split('/').orEmpty()
        return if (shape.size >= 2) "§mainUrl/" + esc(shape.dropLast(1).joinToString("/")) + "/§it" else "§mainUrl/§it"
    }

    private fun posterAttrs(a: SiteAnalysis): String =
        (listOfNotNull(a.listingCards?.posterAttr, a.search?.cards?.posterAttr) +
            listOf("data-src", "data-lazy-src", "data-original", "data-lazy", "data-img", "data-image", "data-srcset", "srcset", "src")).distinct().joinToString(", ") { lit(it) }

    private fun cardFunction(a: SiteAnalysis): String {
        val cards = listOfNotNull(a.listingCards, a.search?.cards)
        val titles = buildList {
            cards.forEach { c ->
                c.titleSelector?.let { add("selectFirst(${lit(it)})?.text().clean()") }
                if (c.titleAttr != null) add("selectFirst(\"a[title]\")?.attr(\"title\").clean()")
            }
            add("attr(\"title\").clean()")
            add("selectFirst(\"h1, h2, h3, h4, .title, [class*=title], .name, [class*=name]\")?.text().clean()")
            add("selectFirst(\"a[title]\")?.attr(\"title\").clean()")
            add("selectFirst(\"img[alt]\")?.attr(\"alt\").clean()")
        }.distinct()
        // The picture's text was the title on every captured card: try it before guessing
        val ordered = if (cards.firstOrNull()?.titleFromImgAlt == true) listOf(titles.last()) + titles.dropLast(1) else titles
        val note = a.listingCards?.let { "// Cards: \"${it.container}\" ×${it.count}, e.g. ${it.sampleTitles.take(3).joinToString(" | ") { t -> t.take(30).replace("\n", " ") }}" }
            ?: "// TODO: no card layout was found in the capture - check these selectors"
        return """
$note
private fun Element.toSearchResult(): SearchResponse? {
    val link = if (tagName() == "a") this else selectFirst("a[href]") ?: return null
    val href = fixUrlNull(link.attr("href"))?.takeIf { it.startsWith("http") } ?: return null
    val text = ${ordered.joinToString("\n        ?: ")}
        ?: return null
    // "Title (2020)": the year has its own place
    val year = Regex("\\s*[(\\[]((?:19|20)\\d{2})[)\\]]\\s*$").find(text)
    return newMovieSearchResponse(if (year == null) text else text.removeSuffix(year.value).trim(), href, typeOf(href)) {
        this.posterUrl = posterOf(this@toSearchResult)
        this.year = year?.groupValues?.get(1)?.toIntOrNull()
    }
}
""".trim()
    }

    // ------------------------------------------------------------------ title page

    private fun details(a: SiteAnalysis): String {
        val d = a.detail
        val title = buildList {
            d?.title?.let { add("doc.selectFirst(${lit(it)})?.text().clean()") }
            add("doc.selectFirst(\"meta[property=og:title]\")?.attr(\"content\").clean()?.let { cleanTitle(it) }")
            if (d?.title == null) add("doc.selectFirst(\"h1, .entry-title, [itemprop=name]\")?.text().clean()")
        }.joinToString("\n    ?: ") + "\n    ?: return null"
        val plot = buildList {
            d?.plotSelector?.let { add("doc.selectFirst(${lit(it)})?.text().clean()") }
            add("doc.selectFirst(\"meta[property=og:description], meta[name=description]\")?.attr(\"content\").clean()")
        }.joinToString("\n    ?: ")
        val tags = d?.tagsSelector ?: "a[rel=tag], [class*=genre] a"
        val epSel = d?.episodes?.selector ?: GENERIC_EPISODES
        val epNote = d?.episodes?.let { "// Episodes: \"${it.selector}\" (${it.count} links, e.g. ${it.sample.joinToString(" | ").replace("\n", " ")})" }
            ?: "// TODO: no episode list was captured - check this selector on a series page"
        val note = a.detailUrl?.let { "// Title page analysed: ${it.take(140)}" } ?: "// TODO: no title page was captured; these selectors are guesses"
        val ajaxEpisodes = if (a.ajax == null) "" else "\n// The episode list comes with a separate request\nif (episodes.isEmpty()) episodes = ajaxEpisodes(url, doc)\n"
        return """
$note
val doc = page(url)
val title = $title
val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content").clean())
    ?: doc.selectFirst(${lit(d?.posterSelector ?: ".poster img, [class*=poster] img, .thumb img, [class*=cover] img")})?.let { posterOf(it) }
val plot = $plot
val tags = doc.select(${lit(tags)}).filterNot { it.inMenu() }.map { it.text().trim() }.filter { it.isNotEmpty() }.distinct().take(12)
val year = yearOf(doc)
val recommendations = doc.select(CARDS).mapNotNull { it.toSearchResult() }.distinctBy { it.url }.filter { it.url != url }

$epNote
var episodes = episodesOf(doc.select(${lit(epSel)}))
if (episodes.isEmpty()) {
    // Some sites keep every season on its own page
    val seasons = doc.select("a[href*=/season]").filterNot { it.inMenu() }.mapNotNull { fixUrlNull(it.attr("href")) }.distinct().filter { it != url }.take(20)
    for (season in seasons) {
        val number = (Regex("(?i)season[-_/=]*(\\d{1,2})(?!\\d)").find(season) ?: Regex("-(\\d{1,2})/?(?:\\.html?)?${'$'}").find(season))?.groupValues?.get(1)?.toIntOrNull()
        val more = runCatching { episodesOf(page(season).select(${lit(epSel)})) }.getOrNull().orEmpty()
        more.forEach { if (it.season == null) it.season = number }
        episodes = episodes + more
    }
    episodes = episodes.distinctBy { it.data }
}
$ajaxEpisodes
return if (episodes.isNotEmpty()) {
    newTvSeriesLoadResponse(title, url, {{episodeType}}, episodes) {
        this.posterUrl = poster
        this.plot = plot
        this.tags = tags
        this.year = year
        this.recommendations = recommendations
    }
} else {
    newMovieLoadResponse(title, url, {{movieType}}, url) {
        this.posterUrl = poster
        this.plot = plot
        this.tags = tags
        this.year = year
        this.recommendations = recommendations
    }
}
""".trim()
    }

    // ------------------------------------------------------------------ playback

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
            a.embeds.take(8).forEach { e -> lines += "  ${e.host}" + (e.knownAs?.let { " (CloudStream extractor: $it)" } ?: " (no built-in extractor known: ${a.providerName}Player reads the page)") }
        }
        if (lines.isEmpty()) return "    // TODO: no streams were captured - play a video while capturing, then regenerate."
        return lines.joinToString("\n") { "    // " + it.replace("\n", " ").replace("\r", " ") }
    }

    private fun linkSteps(a: SiteAnalysis): String {
        val d = a.detail
        val sb = StringBuilder()
        if (d?.isDooPlay == true || a.frameworks.contains("DooPlay")) sb.append("""
// DooPlay (WordPress): every player option is asked for at admin-ajax.php
val options = doc.select("li.dooplay_player_option, [data-post][data-nume]").toList().filter { it.attr("data-post").isNotBlank() && it.attr("data-nume") != "trailer" }
val embeds = coroutineScope {
    options.map { opt ->
        async {
            runCatching {
                val answer = app.post(
                    "§mainUrl/wp-admin/admin-ajax.php",
                    headers = defaultHeaders + mapOf("X-Requested-With" to "XMLHttpRequest", "Referer" to data),
                    data = mapOf("action" to "doo_player_ajax", "post" to opt.attr("data-post"), "nume" to opt.attr("data-nume"), "type" to opt.attr("data-type").ifBlank { "movie" }),
                    interceptor = httpInterceptor
                ).text
                opt.text().trim().take(30) to (runCatching { JSONObject(answer).optString("embed_url") }.getOrNull()?.ifBlank { null } ?: answer)
            }.getOrNull()
        }
    }.awaitAll().filterNotNull()
}
embeds.forEach { (label, embed) -> add(embed, label) }
""")
        if (a.ajaxMovie != null) sb.append("\n// The player address comes from separate requests\najaxMovieLinks(data, doc).forEach { add(it, null) }\n")
        return sb.toString().trim()
    }

    private fun ajaxData(a: SiteAnalysis): String {
        if (a.ajax == null) return ""
        return """        // An episode from the separate list: "<page>#ajax=<id>"
        if (data.contains("#ajax=")) {
            val referer = data.substringBefore("#ajax=")
            ajaxLinks(referer, data.substringAfter("#ajax=")).forEach { add(it, null, referer) }
            return openAll(players, referer, subtitleCallback, callback)
        }
"""
    }

    private fun ajaxFunctions(a: SiteAnalysis): String {
        if (a.ajax == null && a.ajaxMovie == null) return ""
        val sb = StringBuilder("\n    // ---------------------------------------------------------------- player opened in steps\n\n")
        fun address(url: String) = esc(url).let { u -> val b = esc(a.baseUrl); if (u.startsWith(b)) "§mainUrl" + u.removePrefix(b) else u }.replace("{id}", "§{id.enc()}")
        fun call(url: String, method: String, body: String?): String =
            if (method == "POST") "ajaxPost(\"${address(url)}\", \"${esc(body.orEmpty()).replace("{id}", "§{id.enc()}")}\", referer)" else "ajaxGet(\"${address(url)}\", referer)"
        /** Elements of one step's answer. */
        fun step(st: AjaxStep) = "piece(" + call(st.url, st.method, st.body) + (st.htmlPath?.joinToString("") { ", " + lit(it) } ?: "") + ")?.select(${lit(st.selector)}).orEmpty()"
        fun firstId(s: IdSource) = when {
            s.urlRegex != null -> "Regex(${lit(s.urlRegex)}).find(referer)?.groupValues?.get(1)"
            s.selector != null && s.attr != null -> "doc.selectFirst(${lit(s.selector)})?.attr(${lit(s.attr)})?.ifBlank { null }"
            else -> "Regex(${lit(s.textRegex.orEmpty())}).find(doc.html())?.groupValues?.get(1)"
        }

        sb.append("""    private val ajaxHeaders get() = defaultHeaders + mapOf("X-Requested-With" to "XMLHttpRequest")

    private suspend fun ajaxGet(url: String, referer: String): String? =
        runCatching { app.get(url, headers = ajaxHeaders + mapOf("Referer" to referer), interceptor = httpInterceptor).text }.getOrNull()

    private suspend fun ajaxPost(url: String, form: String, referer: String): String? = runCatching {
        app.post(
            url, headers = ajaxHeaders + mapOf("Referer" to referer), interceptor = httpInterceptor,
            requestBody = form.toByteArray().toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())
        ).text
    }.getOrNull()

    /** The HTML piece in an answer (packed in JSON or as it is). */
    private fun piece(text: String?, vararg path: String): Element? {
        if (text == null) return null
        val html = if (path.isEmpty()) text else at(runCatching { JSONObject(text) }.getOrNull(), *path)?.toString() ?: return null
        return Jsoup.parse(html, mainUrl)
    }
""")

        /** The steps after the ids are known, down to the player addresses. */
        fun links(f: AjaxFlow, from: Int): String {
            val b = StringBuilder()
            for (i in from until f.steps.size) {
                b.append("        ids = ids.flatMap { id -> ").append(step(f.steps[i])).append(".map { it.attr(").append(lit(f.steps[i].attr)).append(") } }.filter { it.isNotBlank() }.distinct()\n")
            }
            b.append("        return coroutineScope {\n            ids.take(20).map { id ->\n                async {\n")
            b.append("                    val text = ").append(call(f.finalUrl, f.finalMethod, f.finalBody)).append(" ?: return@async null\n")
            if (f.linkPath != null) b.append("                    at(runCatching { JSONObject(text) }.getOrNull(), ").append(f.linkPath.joinToString(", ") { lit(it) }).append(")?.toString()\n")
            else b.append("                    text.replace(\"\\\\/\", \"/\").replace(\"\\\\\\\"\", \"\\\"\")\n")
            b.append("                }\n            }.awaitAll().filterNotNull()\n        }\n    }\n")
            return b.toString()
        }

        a.ajax?.let { f ->
            val st = f.steps[f.episodeStep]
            sb.append("\n    private suspend fun ajaxEpisodes(referer: String, doc: Element): List<Episode> {\n")
            sb.append("        val first = ").append(firstId(f.start)).append(" ?: return emptyList()\n")
            sb.append("        // id for the next request, with the season it belongs to\n")
            sb.append("        var ids: List<Pair<String, Int?>> = listOf(first to null)\n")
            for (i in 0 until f.episodeStep) {
                sb.append("        ids = ids.flatMap { (id, _) ->\n            ").append(step(f.steps[i])).append(".mapIndexed { i, el ->\n")
                sb.append("                el.attr(").append(lit(f.steps[i].attr)).append(") to (Regex(\"\\\\d{1,3}\").find(el.text())?.value?.toIntOrNull() ?: (i + 1))\n            }\n        }\n")
            }
            sb.append("        return coroutineScope {\n            ids.take(40).map { (id, season) ->\n                async {\n")
            sb.append("                    ").append(step(st)).append(".mapIndexed { index, el ->\n")
            sb.append("                        val label = el.attr(\"title\").ifBlank { el.text() }.trim()\n")
            sb.append("                        val (s, e) = numbersOf(el.attr(\"href\"), label)\n")
            sb.append("                        newEpisode(\"§referer#ajax=\" + el.attr(").append(lit(st.attr)).append("), {\n")
            sb.append("                            this.name = label.replace(Regex(\"(?i)^(eps?|episode)\\\\s*\\\\d+\\\\s*[:.-]\\\\s*\"), \"\").ifBlank { null }\n")
            sb.append("                            this.episode = ").append(st.numberAttr?.let { "el.attr(${lit(it)}).toIntOrNull() ?: " } ?: "").append("e ?: (index + 1)\n")
            sb.append("                            this.season = season ?: s\n")
            sb.append("                        }, fix = false)\n                    }\n                }\n            }.awaitAll().flatten()\n        }.distinctBy { it.data }\n    }\n")
            sb.append("\n    /** Player addresses of one episode. */\n")
            sb.append("    private suspend fun ajaxLinks(referer: String, episode: String): List<String> {\n        var ids = listOf(episode)\n")
            sb.append(links(f, f.episodeStep + 1))
        }
        a.ajaxMovie?.let { f ->
            sb.append("\n    /** Player addresses of a title without an episode list. */\n")
            sb.append("    private suspend fun ajaxMovieLinks(referer: String, doc: Element): List<String> {\n")
            sb.append("        var ids = listOf(").append(firstId(f.start)).append(" ?: return emptyList())\n")
            sb.append(links(f, 0))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ template

    private val TEMPLATE = """
// Generated by CS3 Extension Builder on {{date}}
// Site: {{baseUrl}}
// Selectors and addresses were worked out from captured traffic - search for TODO and check them.
package {{pkg}}

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

class {{name}}Provider : MainAPI() {
    override var mainUrl = {{baseUrlLit}}
    override var name = {{displayName}}
    override var lang = {{lang}}
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf({{types}})

    private val defaultHeaders get() = mapOf(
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

    private suspend fun page(url: String): Document = app.get(url, headers = defaultHeaders, interceptor = httpInterceptor).document

    // ---------------------------------------------------------------- lists

    override val mainPage = mainPageOf(
{{sections}}
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data
        val url = if (page <= 1) base else {{pageUrl}}
        val items = if (page > 1 && url == base) emptyList() else
            page(url).select(CARDS).mapNotNull { it.toSearchResult() }.distinctBy { it.url }
        return newHomePageResponse(request.name, items, hasNext = {{hasNext}})
    }

    override suspend fun search(query: String): List<SearchResponse> {
{{search}}
    }

{{cardFn}}

    // ---------------------------------------------------------------- title page

    override suspend fun load(url: String): LoadResponse? = {{enrich}}

    private suspend fun loadPage(url: String): LoadResponse? {
{{details}}
    }

    private fun episodesOf(links: List<Element>): List<Episode> {
        val seen = HashSet<String>()
        val out = ArrayList<Episode>()
        links.forEach { el ->
            val href = fixUrlNull(el.attr("href"))?.takeIf { it.startsWith("http") && seen.add(it) } ?: return@forEach
            val label = el.text().trim().ifBlank { el.attr("title").trim() }
            // "1 - 5" or "Season 1" is often written next to the link, not in it
            val row = el.parents().firstOrNull { p -> p.tagName() in setOf("li", "tr", "article") }?.takeIf { it.select("a[href]").size <= 3 }?.text().orEmpty()
            var (season, episode) = numbersOf(href, label)
            if (season == null || episode == null) Regex("(?<!\\d)(\\d{1,2})\\s*[-x]\\s*(\\d{1,4})(?!\\d)").find(row)?.let { m ->
                if (season == null) season = m.groupValues[1].toInt()
                if (episode == null) episode = m.groupValues[2].toInt()
            }
            out += newEpisode(href) {
                this.name = label.takeIf { it.isNotBlank() }
                this.season = season
                this.episode = episode ?: (out.count { it.season == season } + 1)
                this.posterUrl = el.selectFirst("img")?.let { posterOf(it) }
            }
        }
        return out.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
    }

    /** Season and episode number from an episode's address and text. */
    private fun numbersOf(href: String, label: String): Pair<Int?, Int?> {
        val path = href.substringAfter("://").substringAfter('/')
        for (t in listOf(path, label)) {
            Regex("(?i)s(?:eason)?[-_ ./]*(\\d{1,2})[-_ ./:,]*(?:e|ep|episode|x)[-_ ./]*(\\d{1,4})").find(t)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            Regex("(?<![\\da-zA-Z])(\\d{1,2})x(\\d{1,4})(?!\\d)").find(t)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        }
        val season = Regex("(?i)season[-_ /]*(\\d{1,2})").find("§path §label")?.groupValues?.get(1)?.toInt()
        for (t in listOf(label, path)) {
            Regex("(?i)(?:episode|episodio|folge|chapter|ep|eps)[-_ ./=#]*(\\d{1,4})(?!\\d)").find(t)?.let { return season to it.groupValues[1].toInt() }
        }
        return season to Regex("^#?(\\d{1,4})\\b").find(label)?.groupValues?.get(1)?.toInt()
    }

    private fun yearOf(doc: Document): Int? {
        val rx = Regex("(?<!\\d)(19[3-9]\\d|20[0-4]\\d)(?!\\d)")
        val places = listOf("[class*=year], [itemprop=dateCreated], [itemprop=datePublished], a[href*=/year/], a[href*=/release/]", "[class*=date], [class*=release], [class*=meta], [class*=info], [class*=detail]")
        for (sel in places) {
            doc.select(sel).filterNot { it.inMenu() }.firstNotNullOfOrNull { el -> rx.find(el.ownText().ifBlank { el.text().take(300) })?.value?.toIntOrNull() }?.let { return it }
        }
        return Regex("\\((19[3-9]\\d|20[0-4]\\d)\\)").find(doc.title() + " " + doc.selectFirst("meta[property=og:title]")?.attr("content"))?.groupValues?.get(1)?.toIntOrNull()
    }

    // ---------------------------------------------------------------- playback

{{streamComment}}
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = {{name}}Links.process(data, subtitleCallback, callback) { links -> findLinks(data, subtitleCallback, links) }

    private suspend fun findLinks(data: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val players = LinkedHashMap<String, String?>()
        fun add(raw: String?, label: String?, base: String = data) {
            {{name}}Player.decode(raw, base)?.let { if (it != data && it !in players) players[it] = label }
        }
{{ajaxData}}        val doc = page(data)

{{linkSteps}}

        // Server buttons that carry the player's address
        doc.select(LINK_ATTRS.joinToString(", ") { "[§it]" }).toList().filter { it.tagName() !in setOf("img", "script", "link", "source", "video") }.forEach { el ->
            LINK_ATTRS.forEach { attr -> el.attr(attr).takeIf { it.isNotBlank() }?.let { add(it, el.text().trim().take(30).ifBlank { null }) } }
        }
        doc.select("[onclick*=http]").forEach { el -> Regex("https?://[^'\"\\s)]+").find(el.attr("onclick"))?.let { add(it.value, el.text().trim().take(30)) } }
        doc.select("option[value*=//], option[value*=iframe]").forEach { add(it.attr("value"), it.text().trim().take(30)) }
        doc.select("iframe").forEach { f -> add(listOf("data-lazy-src", "data-src", "src").map { f.attr(it) }.firstOrNull { it.isNotBlank() && !it.startsWith("about") }, null) }
        doc.select("a[href*=download], a[href*=.mp4], a[href*=.mkv], [class*=download] a[href]").filterNot { it.inMenu() }.forEach { el ->
            fixUrlNull(el.attr("href"))?.takeIf { it.startsWith("http") && ({{name}}Player.isMedia(it) || !it.startsWith(mainUrl)) }?.let { add(it, el.text().trim().take(30)) }
        }

        // Streams written into the page itself (video tags and scripts)
        val direct = {{name}}Player.scan(
            doc.select("video, source, track, script").joinToString("\n") { it.outerHtml() }, data, name, subtitleCallback, callback, depth = 9
        )
        return openAll(players, data, subtitleCallback, callback) || direct
    }

    /** All servers at once: one slow host must not hold up the others. */
    private suspend fun openAll(players: Map<String, String?>, referer: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean = coroutineScope {
        players.entries.take(25).map { (url, label) ->
            async { {{name}}Player.open(url, name, referer, subtitleCallback, callback, label) }
        }.awaitAll().any { it }
    }
{{ajax}}
    // ---------------------------------------------------------------- helpers

    private fun posterOf(el: Element): String? {
        val img = if (el.tagName() == "img") el else el.selectFirst("img")
        val candidates = POSTER_ATTRS.map { img?.attr(it).orEmpty() } +
            listOf(el, el.selectFirst("[style*=background], [data-bg], [data-background]")).flatMap { b ->
                listOf(b?.attr("data-bg").orEmpty(), b?.attr("data-background").orEmpty(), Regex("url\\(['\"]?([^'\")]+)").find(b?.attr("style").orEmpty())?.groupValues?.get(1).orEmpty())
            }
        val raw = candidates.map { it.trim().substringBefore(" ").removeSuffix(",") }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("data:") && !Regex("(?i)(blank|placeholder|loading|loader|lazy)[^/]*$").containsMatchIn(it) } ?: return null
        // Next.js serves pictures through its own resizer; the real address is inside
        val url = if (raw.contains("/_next/image?url=")) URLDecoder.decode(raw.substringAfter("url=").substringBefore("&"), "UTF-8") else raw
        return fixUrlNull(url)
    }

    private fun typeOf(href: String): TvType = when {
        Regex("(?i)/(tv|series|tvshows?|show|season|serie|webseries)[-/]").containsMatchIn(href) -> {{episodeType}}
        else -> supportedTypes.firstOrNull { it != TvType.TvSeries } ?: TvType.Movie
    }

    /** "Watch Title (2020) Full Movie Online - SiteName" -> "Title" */
    private fun cleanTitle(s: String): String = s
        .replace(Regex("(?i)^\\s*(watch|download)\\s+"), "")
        .replace(Regex("(?i)\\s*[-|–—»:]\\s*[^-|–—»:]*{{siteWord}}[^-|–—»:]*$"), "")
        .replace(Regex("(?i)\\s+[(\\[]?(19|20)\\d{2}[)\\]]?\\s+(full|hd|online|watch|streaming|movie|season|free)\\b.*$"), "")
        .replace(Regex("(?i)\\s+(full movie|full hd|online free|free online|watch online|online|hd)\\b.*$"), "")
        .replace(Regex("\\s*\\((19|20)\\d{2}\\).*$"), "")
        .trim().ifEmpty { s }

    private fun Element.inMenu(): Boolean = parents().any { p ->
        p.tagName() in setOf("nav", "header", "footer", "aside") || Regex("(?i)(^|[-_ ])(menu|navbar|sidebar|footer)([-_ ]|$)").containsMatchIn(p.className() + " " + p.id())
    }

    /** Walks a JSON answer: at(root, "data", "items", "0", "url"). */
    private fun at(root: Any?, vararg path: String): Any? {
        var cur: Any? = root
        for (k in path) cur = when (val c = cur) {
            is JSONObject -> c.opt(k)
            is JSONArray -> k.toIntOrNull()?.let { c.opt(it) }
            else -> null
        }
        return cur?.takeIf { it != JSONObject.NULL }
    }

    private fun JSONObject.text(key: String): String? = opt(key)?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.ifEmpty { null }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotBlank() }

    private fun String.enc(): String = URLEncoder.encode(this, "UTF-8")

    /** For the path of an address, where a space is %20 and not +. */
    private fun String.encPath(): String = enc().replace("+", "%20")

    companion object {
        private const val CARDS = {{cards}}
        private const val SEARCH_CARDS = {{searchCards}}
        private val POSTER_ATTRS = listOf({{posterAttrs}})
        private val LINK_ATTRS = listOf({{linkAttrs}})
    }
}
""".trimStart()
}
