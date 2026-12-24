package com.khalsatorrent.cs3builder.codegen

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import com.khalsatorrent.cs3builder.utils.Urls

/** Repeating "card" structure on a listing / search page. */
data class CardSelectors(
    val container: String,
    val count: Int,
    val containerIsLink: Boolean,
    val titleSelector: String?,     // CSS inside the card whose text is the title
    val titleAttr: String?,         // otherwise: attribute on the link ("title") or img ("alt")
    val titleFromImgAlt: Boolean,
    val posterAttr: String?,        // attribute of the card's <img> holding the poster
    val hrefs: List<String>,
    val sampleTitles: List<String>
)

data class EpisodeSelectors(val selector: String, val count: Int, val sample: List<String>)

data class DetailSelectors(
    val title: String?,
    val hasOgTitle: Boolean,
    val hasOgImage: Boolean,
    val posterSelector: String?,
    val hasOgDescription: Boolean,
    val plotSelector: String?,
    val tagsSelector: String?,
    val episodes: EpisodeSelectors?,
    val iframeAttr: String?,
    val iframeCount: Int,
    val isDooPlay: Boolean,
    val serverSelector: String?,
    val serverAttr: String?,
    val recommendations: CardSelectors?
)

object HtmlAnalyzer {

    private val SKIP_TAGS = setOf("html", "body", "main", "header", "footer", "nav", "form", "table", "tbody", "thead", "select", "option", "script", "style", "noscript")
    private val BAD_CLASS = Regex("^(active|current|selected|show|hide|hidden|open|clearfix|row|col|col-.*|d-.*|p-.*|m-.*|mb-.*|mt-.*|lazy|lazyload(ed)?|loaded|swiper-slide-.*|slick-.*|owl-.*|js-.*)$")
    private val VALID_CLASS = Regex("^-?[_a-zA-Z][_a-zA-Z0-9-]{0,40}$")
    private val EPISODE_RX = Regex("(episode|/ep[-/_.]?\\d|[?&]ep=|-ep-|/eps?/|season|/watch/.+\\d|/e\\d+|cap[ií]tulo|capitulo|/s\\d+e\\d+|temporada|sezon|bolum|staffel|saison|stagione|-tap-\\d|seri[ya]a?-\\d)", RegexOption.IGNORE_CASE)

    /** "Episode" and "season" in the languages streaming sites are written in. Also used in the generated code. */
    const val EPISODE_WORDS = "episode|episodio|\u00e9pisode|episod|folge|cap[i\u00ed]tulo|chapter|b[o\u00f6]l[u\u00fc]m|t[a\u1ead]p|\u0441\u0435\u0440\u0438[\u044f\u0438\u0439]|\u0441\u0435\u0440\u0456\u044f|\u0432\u044b\u043f\u0443\u0441\u043a|\u0627\u0644\u062d\u0644\u0642\u0629|\u062d\u0644\u0642\u0629|odcinek|aflevering|afsnit|eps|ep"
    const val SEASON_WORDS = "season|staffel|temporada|saison|sezon|stagione|seizoen|\u0441\u0435\u0437\u043e\u043d|\u0627\u0644\u0645\u0648\u0633\u0645|\u0645\u0648\u0633\u0645|ph[a\u1ea7]n"

    /** Page links of a list ("2", "3") look like episode links; their address gives them away. */
    private val PAGE_LINK = Regex("(/(page|sayfa|pagina|seite|trang|stranitsa)[/-]?\\d+|/page=\\d+|[?&](page|paged|p|pg|pageno|sayfa|pagina)=\\d+)", RegexOption.IGNORE_CASE)

    fun parse(html: String, baseUrl: String): Document? = try {
        Jsoup.parse(if (html.length > 1_500_000) html.substring(0, 1_500_000) else html, baseUrl)
    } catch (_: Exception) { null }

    fun language(doc: Document): String? =
        doc.selectFirst("html[lang]")?.attr("lang")?.take(2)?.lowercase()?.takeIf { it.matches(Regex("[a-z]{2}")) }

    // ---------------------------------------------------------------- selectors

    private fun cleanClasses(el: Element): List<String> =
        el.classNames().filter { VALID_CLASS.matches(it) && !BAD_CLASS.matches(it) && it.count { c -> c.isDigit() } <= 3 }

    /** Utility and state classes say how an element looks, not what it is. */
    private val WEAK_CLASS = Regex("^(relative|absolute|block|flex|grid|inline|group|container|wrapper|inner|item|box|content|left|right|big|small|text|link|button|btn|rounded|shadow|overflow|cursor|transition|swiper|splide|owl|slick|animate|hover|focus|dark|light|w|h|animation)(-.*)?$")

    /** Every selector that could describe [el], the most specific first. */
    private fun signatures(el: Element): List<String> {
        val classes = cleanClasses(el).take(4)
        val out = LinkedHashSet<String>()
        signature(el)?.let { out += it }
        if (classes.size > 1) classes.filterNot { WEAK_CLASS.matches(it) && !it.equals("item", true) }.forEach { out += el.tagName() + "." + it }
        return out.toList()
    }

    /** "tag.class1.class2" or "parent.class > tag"; null if nothing stable to anchor on. */
    fun signature(el: Element): String? {
        val classes = cleanClasses(el).take(2)
        if (classes.isNotEmpty()) return el.tagName() + classes.joinToString("") { ".$it" }
        val parent = el.parent() ?: return null
        val pClasses = cleanClasses(parent).take(2)
        if (pClasses.isNotEmpty()) return parent.tagName() + pClasses.joinToString("") { ".$it" } + " > " + el.tagName()
        if (parent.id().isNotBlank() && VALID_CLASS.matches(parent.id())) return "#${parent.id()} > ${el.tagName()}"
        return null
    }

    // ---------------------------------------------------------------- cards

    fun detectCards(doc: Document, host: String): CardSelectors? {
        val body = doc.body() ?: return null
        val groups = LinkedHashMap<String, MutableList<Element>>()
        for (el in body.allElements) {
            if (el.tagName() in SKIP_TAGS) continue
            val link = if (el.tagName() == "a" && el.hasAttr("href")) el else el.selectFirst("a[href]") ?: continue
            if (el.selectFirst(IMAGE) == null) continue
            if (el.select("a[href]").size > 4) continue
            if (el.text().length > 400) continue
            val href = link.absUrl("href")
            if (href.isBlank() || !href.startsWith("http")) continue
            // The menu and the footer repeat too, but they are not a catalogue
            if (el.parents().any { it.tagName() == "nav" || it.tagName() == "footer" }) continue
            for (sig in signatures(el)) groups.getOrPut(sig) { mutableListOf() }.add(el)
        }
        var best: CardSelectors? = null
        var bestScore = -1.0
        for ((sig, els) in groups) {
            if (els.size < 2) continue
            val hrefs = els.mapNotNull { e -> linkOf(e)?.absUrl("href") }
            val sameHost = hrefs.count { sameSite(it, host) }
            if (sameHost < hrefs.size * 0.5) continue
            if (hrefs.distinct().size < els.size * 0.6) continue
            val cs = describeCards(sig, els) ?: continue
            val avgText = els.map { it.text().length }.average()
            // A selector that also hits other things on the page is worth less
            val extra = (try { doc.select(sig).size } catch (_: Exception) { els.size } - els.size).coerceAtLeast(0)
            val score = els.size * 10.0 + (if (cs.titleSelector != null || cs.titleAttr != null) 15 else 0) + minOf(avgText, 80.0) / 8 +
                (if (cs.posterAttr != null) 5 else 0) - extra * 4.0
            if (score > bestScore) { bestScore = score; best = cs }
        }
        return best ?: plainCards(doc, host)
    }

    /**
     * Pages without any class names (old table layouts): the links with a picture in them, told
     * apart from banners and buttons by their common address, such as `view.php?id=`.
     */
    private fun plainCards(doc: Document, host: String): CardSelectors? {
        val links = doc.select("a[href]").toList().filter { a -> a.selectFirst(IMAGE) != null && sameSite(a.absUrl("href"), host) && a.parents().none { it.tagName() == "nav" || it.tagName() == "footer" } }
        // "view.php?id=12" -> "view.php?id=", "/movie/12-title.html" -> "/movie/"
        val shape = { a: Element -> Regex("^(?:https?://[^/]+)?/?([^?#]*?[\\w-]+\\.\\w{2,5}\\?[\\w-]+=|(?:[\\w.-]+/)+)").find(a.attr("href"))?.groupValues?.get(1) }
        val (start, els) = links.filter { shape(it) != null }.groupBy { shape(it)!! }.maxByOrNull { it.value.size }?.toPair() ?: return null
        if (els.distinctBy { it.absUrl("href") }.size < 3 || start.contains('"')) return null
        return describeCards("a[href*=\"$start\"]:has(img)", els)
    }

    private fun linkOf(card: Element): Element? =
        if (card.tagName() == "a" && card.hasAttr("href")) card else card.selectFirst("a[href]")

    private fun describeCards(sig: String, els: List<Element>): CardSelectors? {
        val n = els.size.toDouble()
        val titleCands = listOf("h1", "h2", "h3", "h4", "h5", "h6", ".title", ".entry-title", ".film-name", "[class*=title]", ".name", "[class*=name]", "figcaption", "strong", "p")
        // A title is there on most cards and differs from card to card ("HD", "Episode" or a rating do not)
        fun good(texts: List<String?>): Boolean {
            val t = texts.filter { !it.isNullOrBlank() }.map { it!!.trim() }
            return t.size >= n * 0.7 && t.distinct().size >= t.size * 0.6 && t.map { it.length }.average() >= 3 && t.count { x -> x.any { it.isLetter() } } >= t.size * 0.6
        }
        val titleSel = titleCands.firstOrNull { sel -> good(els.map { it.selectFirst(sel)?.text() }) }
        val titleAttr = if (titleSel == null && good(els.map { titleAttrOf(it) })) "title" else null
        val fromAlt = titleSel == null && titleAttr == null &&
            good(els.map { it.selectFirst("img")?.attr("alt") })
        // Names in another language say nothing here; the part whose text differs on every card does
        val byShape = if (titleSel != null || titleAttr != null || fromAlt) null else els.take(3).flatMap { e -> e.allElements.toList().filter { it !== e && it.ownText().isNotBlank() } }
            .mapNotNull { el -> cleanClasses(el).firstOrNull()?.let { el.tagName() + "." + it } }.distinct()
            .filter { sel -> good(els.map { it.selectFirst(sel)?.text() }) }
            .maxByOrNull { sel -> els.mapNotNull { it.selectFirst(sel)?.text() }.map { minOf(it.length, 60) }.average() }
        val imgs = els.mapNotNull { it.selectFirst("img") }
        val posterAttr = listOf("data-src", "data-lazy-src", "data-original", "data-lazy", "data-img", "data-image", "data-srcset", "data-lazy-srcset", "src", "srcset").firstOrNull { a ->
            val vals = imgs.map { it.attr(a) }.filter { v -> v.isNotBlank() && !v.startsWith("data:") }
            // one and the same picture on every card is the loading placeholder
            imgs.isNotEmpty() && vals.size >= imgs.size * 0.6 && (vals.size < 3 || vals.distinct().size > 1)
        }
        val titles = els.take(4).mapNotNull { e ->
            when {
                (titleSel ?: byShape) != null -> e.selectFirst((titleSel ?: byShape)!!)?.text()
                titleAttr != null -> titleAttrOf(e)
                fromAlt -> e.selectFirst("img")?.attr("alt")
                else -> e.text().take(60)
            }?.trim()
        }
        return CardSelectors(
            container = sig,
            count = els.size,
            containerIsLink = els.first().tagName() == "a",
            titleSelector = titleSel ?: byShape,
            titleAttr = titleAttr,
            titleFromImgAlt = fromAlt,
            posterAttr = posterAttr,
            hrefs = els.mapNotNull { linkOf(it)?.absUrl("href") }.distinct(),
            sampleTitles = titles
        )
    }

    private fun titleAttrOf(card: Element): String? =
        (if (card.tagName() == "a") card.attr("title") else "").ifBlank { card.selectFirst("a[title]")?.attr("title") }

    /** Something that shows a picture: an img tag, or a tile with the picture as its background. */
    private const val IMAGE = "img, [style*=background], [data-bg], [data-background], [data-background-image]"

    // ---------------------------------------------------------------- detail page

    fun detectDetail(doc: Document, host: String): DetailSelectors {
        fun has(sel: String) = doc.selectFirst(sel) != null
        val h1 = doc.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
        // Without an h1 (or with the site's name in it) the heading that repeats the page's own title is it
        val page = (doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty() + " " + doc.title()).lowercase()
        fun names(sel: String) = doc.selectFirst(sel)?.text()?.trim()?.lowercase()?.let { it.length >= 2 && page.contains(it) } == true
        val heading = listOf("h1", "h2[class*=title], h2[class*=name], h2[class*=heading]", "h2", "h3[class*=title], h3[class*=name]", "[class*=title] h2, [class*=title] h3", "[itemprop=name]", "[class*=heading-name], [class*=film-name], [class*=movie-title], [class*=entry-title]")
            .firstOrNull { names(it) }
        val titleSel = when {
            heading != null -> heading
            h1 != null -> "h1"
            has(".entry-title") -> ".entry-title"
            has("[itemprop=name]") -> "[itemprop=name]"
            else -> null
        }
        val posterSel = listOf(
            ".poster img", "[class*=poster] img", ".thumb img", ".cover img", "[itemprop=image]",
            ".film-poster img", ".movie-poster img", ".detail-poster img", ".anime-poster img",
            "[class*=thumbnail] img", "[class*=cover] img", ".main-poster img", ".show-poster img",
            ".post-thumbnail img", ".featured-img img", "figure img"
        ).firstOrNull { has(it) }
        val plotSel = listOf(
            "[itemprop=description]", ".description", "[class*=synopsis]", "[class*=description]",
            "[class*=plot]", "[class*=overview]", "[class*=storyline]", "[class*=summary]",
            ".wp-content p", ".entry-content p", ".detail-text", ".anime-desc", ".text-content p",
            "[class*=desc]", "[id*=desc]", "[class*=full-text]", "[class*=storyline]", "[class*=about]", "[class*=intro]", "[class*=ozet]", "[class*=sinopsis]", "[class*=konu]"
        ).firstOrNull { sel -> (doc.selectFirst(sel)?.text()?.length ?: 0) > 40 }
        val tagsSel = listOf(
            "a[rel=tag]", "[class*=genre] a", "a[href*=/genre/]", "a[href*=/genres/]",
            "[class*=categor] a", "a[href*=/category/]", ".genres a", ".tags a",
            "a[href*=/tur/]", "a[href*=/genero/]", "a[href*=/generos/]", "a[href*=/kategori/]", "a[href*=/kategorie/]", "a[href*=/the-loai/]", "a[href*=/zhanr/]", "a[href*=/gatunek/]", "a[href*=genre=]"
        ).firstOrNull { sel -> doc.select(sel).toList().any { a -> a.parents().none { p -> p.tagName() in setOf("nav", "header", "footer") || Regex("menu|navbar|sidebar", RegexOption.IGNORE_CASE).containsMatchIn(p.className()) } } }
        val iframes = doc.select("iframe")
        val iframeAttr = when {
            iframes.any { it.attr("data-src").startsWith("http") || it.attr("data-src").startsWith("//") } -> "data-src"
            iframes.any { it.attr("src").let { s -> s.startsWith("http") || s.startsWith("//") } } -> "src"
            else -> null
        }
        val dooPlay = has("li.dooplay_player_option") || has("[data-post][data-nume]")
        val server = detectServers(doc)
        return DetailSelectors(
            title = titleSel,
            hasOgTitle = has("meta[property=og:title]"),
            hasOgImage = has("meta[property=og:image]"),
            posterSelector = posterSel,
            hasOgDescription = has("meta[property=og:description]") || has("meta[name=description]"),
            plotSelector = plotSel,
            tagsSelector = tagsSel,
            episodes = detectEpisodes(doc, host),
            iframeAttr = iframeAttr,
            iframeCount = iframes.size,
            isDooPlay = dooPlay,
            serverSelector = server?.first,
            serverAttr = server?.second,
            recommendations = null
        )
    }

    /** Attributes that carry a player address (or an encoded one). */
    val LINK_ATTRS = listOf("data-embed", "data-link", "data-video", "data-url", "data-iframe", "data-player", "data-src", "data-href", "data-file",
        "data-lazy-src", "data-load", "data-frame", "data-embed-url", "data-video-url", "data-source", "data-hash")

    /** A button that carries the address of a player: selector and attribute. */
    fun detectServers(doc: Document): Pair<String, String>? {
        for (a in LINK_ATTRS) {
            val els = doc.select("[$a]").toList().filter { it.tagName() !in setOf("img", "iframe", "script", "source", "video", "link", "picture") && looksLikePlayerLink(it.attr(a)) }
            if (els.isEmpty()) continue
            val sig = signature(els.first()) ?: continue
            return "$sig[$a]" to a
        }
        return null
    }

    private fun looksLikePlayerLink(v: String): Boolean {
        val t = v.trim()
        if (Regex("\\.(jpe?g|png|webp|gif|svg|css)([?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(t)) return false
        if (t.startsWith("http") || t.startsWith("//")) return true
        if (!t.matches(Regex("[A-Za-z0-9+/_-]{16,}={0,2}"))) return t.contains("<iframe", true)
        val plain = try { String(java.util.Base64.getDecoder().decode(t.replace('-', '+').replace('_', '/').let { it + "=".repeat((4 - it.length % 4) % 4) })) } catch (_: Exception) { return false }
        return plain.contains("http") || plain.contains("<iframe")
    }

    /** Address without the host: on "season-tv.net" not every link is a season. */
    private fun afterHost(url: String) = if (url.contains("://")) "/" + url.substringAfter("://").substringAfter('/', "") else url

    /** Season and episode number of an episode link, from its address or its text. */
    fun episodeNumbers(address: String, label: String): Pair<Int?, Int?> {
        val href = afterHost(address)
        for (t in listOf(href, label)) {
            Regex("(?i)s(?:eason|taffel)?[-_ ./]*(\\d{1,2})[-_ ./:,–]*(?:e|ep|episode|folge|x)[-_ ./]*(\\d{1,4})").find(t)
                ?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            // "1-sezon-2-bolum", "2 сезон 5 серия"
            Regex("(?i)(?<!\\d)(\\d{1,2})[-_. ]*(?:$SEASON_WORDS)[-_. ,/]*(\\d{1,4})[-_. ]*(?:$EPISODE_WORDS)").find(t)
                ?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            Regex("(?i)(?<![\\da-z])(\\d{1,2})x(\\d{1,4})(?!\\d)").find(t)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        }
        val season = Regex("(?i)(?:$SEASON_WORDS)[-_ /]*(\\d{1,2})").find("$href $label")?.groupValues?.get(1)?.toInt()
        for (t in listOf(label, href)) {
            Regex("(?i)(?:$EPISODE_WORDS)[-_ ./=#]*(\\d{1,4})(?!\\d)").find(t)?.let { return season to it.groupValues[1].toInt() }
            Regex("(?i)(?<!\\d)(\\d{1,4})[-_. ]*(?:$EPISODE_WORDS)(?![a-z])").find(t)?.let { return season to it.groupValues[1].toInt() }
        }
        Regex("^\\s*#?(\\d{1,4})\\b(?!\\s*[:.]\\s*\\d{2})").find(label)?.let { return season to it.groupValues[1].toInt() }
        return season to null
    }

    private val STRONG_EPISODE = Regex("(episode|/ep[-/_.]?\\d|[?&]ep=|-ep-?\\d|/eps?/|cap[ií]tulo|/s\\d+e\\d+|-\\d{1,2}x\\d{1,4}|/\\d{1,2}x\\d{1,4}|season.{1,12}/\\d|folge|-bolum|-tap-\\d)", RegexOption.IGNORE_CASE)

    fun detectEpisodes(doc: Document, host: String): EpisodeSelectors? {
        val groups = LinkedHashMap<String, MutableList<Element>>()
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href")
            if (!sameSite(href, host)) continue
            if (a.parents().any { it.tagName() == "nav" || it.tagName() == "footer" || it.tagName() == "header" }) continue
            if (PAGE_LINK.containsMatchIn(href) && a.text().trim().length < 5) continue
            if (!EPISODE_RX.containsMatchIn(afterHost(href)) && episodeNumbers("", a.text()).second == null) continue
            val sig = signature(a) ?: a.parent()?.let { p -> signature(p)?.let { "$it a" } }
                ?: a.parents().take(6).firstNotNullOfOrNull { p -> if (p.tagName() == "body") null else (if (cleanClasses(p).isNotEmpty()) signature(p) else p.id().takeIf { VALID_CLASS.matches(it) }?.let { "#$it" }) }?.let { "$it a[href]" }
                // Old pages without class names: by the address, or by the word in front of the number
                ?: Regex("[?&](ep|episode|e|eps|folge|bolum)=\\d+", RegexOption.IGNORE_CASE).find(href)?.let { m ->
                    val file = href.substringBefore('?').trimEnd('/').substringAfterLast('/').takeIf { it.contains('.') && !it.contains('"') }
                    (if (file != null) "a[href*=\"$file\"]" else "a") + "[href*=\"${m.value.substring(1).substringBefore('=')}=\"]"
                }
                ?: "a:matches((?i)^\\W*(?:episode|ep)\\W*\\d)".takeIf { Regex("(?i)^\\W*(?:episode|ep)\\W*\\d").containsMatchIn(a.text()) } ?: continue
            groups.getOrPut(sig) { mutableListOf() }.add(a)
        }
        // A row of other titles ("related") can look like a list of episodes; episodes are numbered
        fun quality(els: List<Element>): Int {
            val links = els.distinctBy { it.absUrl("href") }
            if (links.size < 2) return 0
            val numbers = links.map { episodeNumbers(it.absUrl("href"), it.text()) }
            // Every season may start at 1 again, so the same number can come back
            val numbered = numbers.count { it.second != null }.takeIf { numbers.filter { n -> n.second != null }.distinct().size * 2 >= it } ?: 0
            val strong = links.count { STRONG_EPISODE.containsMatchIn(afterHost(it.absUrl("href"))) }
            val titled = links.count { l -> l.selectFirst("img") != null && l.text().split(' ').count { w -> w.length > 2 && w.any { it.isLetter() } } >= 2 && !STRONG_EPISODE.containsMatchIn(afterHost(l.absUrl("href"))) }
            if (titled > links.size / 2) return 0
            if (strong < links.size * 0.5 && numbered < links.size * 0.8) return 0
            // Numbers of a list run on; ids and years do not
            val eps = numbers.mapNotNull { it.second }
            if (strong < links.size * 0.5 && (eps.maxOrNull() ?: 0) - (eps.minOrNull() ?: 0) > links.size * 4 + 10) return 0
            return links.size + strong + numbered
        }
        val (sel, els) = groups.entries.map { it to quality(it.value) }.filter { it.second > 0 }
            .maxByOrNull { it.second }?.first?.let { it.key to it.value } ?: return null
        // The block may hold other links too; then the address has to say "episode" as well
        val exact = if (doc.select(sel).size > els.size * 1.3 && els.count { STRONG_EPISODE.containsMatchIn(afterHost(it.attr("href"))) } > els.size * 0.8) "$sel[href~=(?i)(episode|[/-]ep[-/_.]?\\d|/s\\d+e\\d+|\\d+x\\d+|season|folge|bolum|capitulo|-tap-)]" else sel
        return EpisodeSelectors(exact, els.distinctBy { it.absUrl("href") }.size, els.take(3).map { it.text().trim().take(40) })
    }

    // ---------------------------------------------------------------- home sections

    /** Whole words only, and never the host: "downloadhub.app/design" is as good a list as any. */
    private val NOT_A_LIST = Regex("(?i)(?<![a-z])(log-?in|log-?out|register|registration|sign-?(in|up|out)|sign|my-?account|accounts?|contacts?|contact-?us|dmca|privacy|terms|about|about-?us|faqs?|requests?|donate|donations?|telegram|discord|facebook|twitter|apps?|apk|downloads?|schedule|random)(?![a-z])")

    /** "Next" and "2" of a page list that sits in the navigation. */
    private val STEP = Regex("(?i)(next|prev|previous|older|newer|last|first)( page| posts?)?|[\\d\\s.«»‹›→←…]+")

    /** Category / listing links from the site navigation, as (absolute url, label). */
    fun navSections(doc: Document, host: String): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val links = doc.select("nav a[href], header a[href], [class*=menu] a[href], [class*=nav] a[href], [id*=menu] a[href]")
        for (a in links) {
            val href = a.absUrl("href").substringBefore('#')
            val text = a.text().trim().ifBlank { a.attr("title").trim() }
            if (text.length !in 2..24 || !sameSite(href, host)) continue
            val path = try { java.net.URI(href).path.orEmpty() } catch (_: Exception) { "" }
            val segs = path.trim('/').split('/').filter { it.isNotEmpty() }
            if (segs.isEmpty() || segs.size > 3) continue
            if (NOT_A_LIST.containsMatchIn(path) || NOT_A_LIST.containsMatchIn(text) || STEP.matches(text)) continue
            if (href !in out) out[href] = text
            if (out.size >= 10) break
        }
        return out.entries.map { it.key to it.value }
    }

    fun sameSite(url: String, host: String): Boolean {
        val h = Urls.host(url).removePrefix("www.").ifEmpty { return false }
        val base = host.lowercase().substringBefore(':').removePrefix("www.")
        return h == base || h.endsWith(".$base") || base.endsWith(".$h") && h.contains('.')
    }
}
