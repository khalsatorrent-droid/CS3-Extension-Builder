package com.khalsatorrent.cs3builder.codegen

import com.khalsatorrent.cs3builder.codegen.KotlinText.fill
import com.khalsatorrent.cs3builder.codegen.KotlinText.ident
import com.khalsatorrent.cs3builder.codegen.KotlinText.lit
import com.khalsatorrent.cs3builder.model.CS3Template
import com.khalsatorrent.cs3builder.model.GeneratedFile
import com.khalsatorrent.cs3builder.model.NetworkLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns captured traffic into a complete CloudStream 3 plugin module:
 * `<Name>/build.gradle.kts`, `<Name>Provider.kt`, `<Name>Plugin.kt`, models and capture notes.
 *
 * Templates below are raw strings: `§` stands for `$` in the generated code and `{{key}}`
 * placeholders are filled by [KotlinText.fill].
 */
object CS3CodeGenerator {

    fun generate(logs: List<NetworkLog>, nameOverride: String? = null, author: String = ""): CS3Template {
        val a = SiteAnalyzer.analyze(logs, nameOverride)
        val pkg = "com." + a.providerName.lowercase().replace(Regex("[^a-z0-9]"), "")
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        // When a full JSON API flow (list -> detail/episode -> stream) was captured, generate the
        // API-driven provider; otherwise keep the HTML/selector template as the fallback.
        val tmdb = a.tmdb
        val flow = a.apiFlow?.takeIf { tmdb == null && ApiProviderGenerator.canGenerate(it) }
        val apiGen = flow?.let { runCatching { ApiProviderGenerator.generate(a, it, pkg, date) }.getOrNull() }
        val provider = if (tmdb != null) TmdbProviderGenerator.build(a, tmdb, pkg, date) else apiGen?.provider ?: HtmlProviderGenerator.build(a, pkg, date)
        val plugin = buildPlugin(a, pkg)
        val settings = buildSettings(a, pkg)
        val gradleTypes = if (tmdb != null) listOf("Movie", "TvSeries", "Anime", "AsianDrama") else if (apiGen != null && flow != null) ApiProviderGenerator.resolveTypes(a, flow) else a.tvTypes
        val gradle = buildGradle(a, author, gradleTypes)
        val models = if (apiGen != null || tmdb != null) null else buildApiModels(a, pkg)
        val summary = buildSummary(logs, a)

        val dir = "src/main/kotlin/" + pkg.replace('.', '/')
        val files = mutableListOf(
            GeneratedFile("${a.providerName}Provider.kt", "$dir/${a.providerName}Provider.kt", provider),
            GeneratedFile("${a.providerName}Plugin.kt", "$dir/${a.providerName}Plugin.kt", plugin),
            GeneratedFile("${a.providerName}Settings.kt", "$dir/${a.providerName}Settings.kt", settings),
            GeneratedFile("${a.providerName}Player.kt", "$dir/${a.providerName}Player.kt", HelperTemplates.player(pkg, a.providerName, originOnlyReferer(a), a.streams.any { it.origin != null })),
            GeneratedFile("${a.providerName}Links.kt", "$dir/${a.providerName}Links.kt", HelperTemplates.links(pkg, a.providerName)),
            GeneratedFile("${a.providerName}Meta.kt", "$dir/${a.providerName}Meta.kt", HelperTemplates.meta(pkg, a.providerName)),
            GeneratedFile("build.gradle.kts", "build.gradle.kts", gradle),
            GeneratedFile("AndroidManifest.xml", "src/main/AndroidManifest.xml",
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<manifest package=\"$pkg\" />\n")
        )
        if (models != null) files += GeneratedFile("${a.providerName}Models.kt", "$dir/${a.providerName}Models.kt", models)
        if (apiGen?.proxy != null && apiGen.proxyFileName != null) {
            files += GeneratedFile(apiGen.proxyFileName, "$dir/${apiGen.proxyFileName}", apiGen.proxy)
        }
        files += GeneratedFile("CAPTURE_NOTES.md", "CAPTURE_NOTES.md", summary)

        return CS3Template(
            baseUrl = a.baseUrl,
            providerName = a.providerName,
            detectedHeaders = a.headers,
            detectedCookies = a.cookies,
            searchEndpoint = a.search?.sampleUrl,
            searchQueryParam = a.search?.query,
            mediaUrls = a.streams.map { it.url },
            apiEndpoints = a.apis.map { it.url },
            generatedCode = provider,
            logSummary = summary,
            files = files
        )
    }

    /** Browsers send only the site as referer to other hosts unless told otherwise. */
    private fun originOnlyReferer(a: SiteAnalysis): Boolean {
        val refs = a.streams.mapNotNull { it.referer }.filter { it.startsWith("http") }
        return refs.isNotEmpty() && refs.count { it.substringAfter("://").trimEnd('/').none { c -> c == '/' } } * 2 >= refs.size
    }

    private fun dataClass(name: String, shape: JsonShape, indentBy: Int): String {
        val pad = " ".repeat(indentBy)
        val used = HashSet<String>()
        val fields = shape.fields.entries.take(40).joinToString("\n") { (k, t) ->
            var id = ident(k)
            while (!used.add(id)) id += "_"
            val sample = shape.sample[k]?.let { "  // e.g. ${it.replace("\n", " ").replace("\r", " ").replace("*/", "").take(40)}" } ?: ""
            "$pad    @JsonProperty(${lit(k)}) val $id: $t? = null,$sample"
        }
        return "${pad}data class $name(\n$fields\n$pad)\n"
    }

    // =========================================================================== other files

    private fun buildApiModels(a: SiteAnalysis, pkg: String): String? {
        val apis = a.apis.filter { it.shape != null && it.url != a.search?.sampleUrl }.take(4)
        if (apis.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("// Models for JSON APIs captured on ${a.host}. Not wired up — use them in load()/loadLinks() if useful.\n")
        sb.append("package $pkg\n\nimport com.fasterxml.jackson.annotation.JsonProperty\n\n")
        apis.forEachIndexed { i, api ->
            val shape = api.shape!!
            val base = KotlinText.typeName(api.url.substringBefore('?').trimEnd('/').substringAfterLast('/'), "Api${i + 1}") + "Item"
            sb.append("// ${api.method} ${api.url.take(160)}  →  list at ${if (shape.path.isEmpty()) "root" else shape.path.joinToString(".")} (${shape.itemCount} items)\n")
            if (!api.requestBody.isNullOrBlank()) sb.append("// body: ${api.requestBody.take(160).replace("\n", " ")}\n")
            sb.append(dataClass(if (i == 0) base else base.removeSuffix("Item") + "${i + 1}Item", shape, 0)).append('\n')
        }
        return sb.toString()
    }

    private fun buildPlugin(a: SiteAnalysis, pkg: String): String = fill(
        """
package {{pkg}}

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class {{name}}Plugin : Plugin() {
    override fun load(context: Context) {
        {{name}}Settings.init(context)
        registerMainAPI({{name}}Provider())
        openSettings = { ctx -> {{name}}Settings.show(ctx) }
    }
}
""".trimStart(),
        "pkg" to pkg, "name" to a.providerName
    )

    /**
     * The extension's own settings screen: the Cloudflare bypass switch, a connection test and a
     * debug log. Shown from the gear icon (Plugin.openSettings).
     */
    private fun buildSettings(a: SiteAnalysis, pkg: String): String = fill(
        """
package {{pkg}}

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.text.method.ScrollingMovementMethod
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.app
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings of the {{name}} extension: the Cloudflare bypass, a connection test and a debug log.
 * Open it from Extensions -> {{name}} -> the gear icon.
 */
object {{name}}Settings {
    private const val SITE = {{baseUrlLit}}
    private const val MAX_LINES = 400
    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lines = ArrayDeque<String>()

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences("{{prefs}}", Context.MODE_PRIVATE)
        }
    }

    private fun get(key: String, def: Boolean): Boolean = prefs?.getBoolean(key, def) ?: def
    private fun set(key: String, value: Boolean) {
        prefs?.edit()?.putBoolean(key, value)?.apply()
    }

    /** Send the requests through CloudflareKiller. On when the capture showed a challenge. */
    var useCloudflare: Boolean
        get() = get("use_cloudflare", {{cfDefault}})
        set(value) = set("use_cloudflare", value)

    /** Keep a log of the requests, answers and errors. */
    var debugLog: Boolean
        get() = get("debug_log", false)
        set(value) = set("debug_log", value)

    fun log(message: String) {
        if (!debugLog) return
        synchronized(lines) {
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + message)
        }
    }

    fun logs(): String = synchronized(lines) {
        if (lines.isEmpty()) "Nothing logged yet. Turn the debug log on and use the extension."
        else lines.joinToString("\n")
    }

    fun clearLogs() = synchronized(lines) { lines.clear() }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun show(context: Context) {
        val act = (context as? Activity)
            ?: try { CommonActivity.activity } catch (_: Throwable) { null }
            ?: return
        init(act)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(act, 16), dp(act, 16), dp(act, 16), dp(act, 16))
        }
        fun header(text: String) = TextView(act).apply {
            this.text = text
            setTypeface(typeface, Typeface.BOLD)
            textSize = 15f
            setPadding(0, dp(act, 12), 0, dp(act, 4))
        }
        fun button(text: String, onClick: () -> Unit) = Button(act).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        root.addView(TextView(act).apply {
            text = "{{name}} settings"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })

        root.addView(header("Cloudflare"))
        val cbCf = CheckBox(act).apply {
            text = "Use the Cloudflare bypass (CloudflareKiller)"
            isChecked = useCloudflare
        }
        root.addView(cbCf)
        val cfStatus = TextView(act).apply {
            text = "When the site shows a challenge, the bypass solves it in a hidden web view."
            textSize = 12f
        }
        root.addView(cfStatus)
        root.addView(button("Test the site connection") {
            cfStatus.text = "Testing..."
            scope.launch {
                val message = try {
                    val res = app.get(SITE, timeout = 25L)
                    "HTTP " + res.code + " - " + res.text.length + " chars" +
                        if (res.code in 200..299) "" else " (blocked?)"
                } catch (e: Throwable) {
                    "Failed: " + (e.message ?: e.javaClass.simpleName)
                }
                withContext(Dispatchers.Main) { cfStatus.text = message }
            }
        })

        root.addView(header("Debug log"))
        val cbLog = CheckBox(act).apply {
            text = "Keep a debug log (requests, answers, errors)"
            isChecked = debugLog
        }
        root.addView(cbLog)
        root.addView(button("View the log") {
            val view = TextView(act).apply {
                text = logs()
                textSize = 10f
                setTypeface(Typeface.MONOSPACE)
                setTextIsSelectable(true)
                movementMethod = ScrollingMovementMethod()
            }
            AlertDialog.Builder(act)
                .setTitle("Debug log")
                .setView(ScrollView(act).apply { addView(view) })
                .setPositiveButton("Close", null)
                .setNeutralButton("Clear") { _, _ -> clearLogs() }
                .show()
        })

        AlertDialog.Builder(act)
            .setView(root)
            .setPositiveButton("Save") { _, _ ->
                useCloudflare = cbCf.isChecked
                debugLog = cbLog.isChecked
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
""".trimStart(),
        "pkg" to pkg,
        "name" to a.providerName,
        "baseUrlLit" to lit(a.baseUrl),
        "prefs" to (a.providerName.lowercase().replace(Regex("[^a-z0-9]"), "") + "_settings"),
        "cfDefault" to a.usesCloudflare.toString()
    )

    private fun buildGradle(a: SiteAnalysis, author: String, types: List<String>): String = fill(
        """
// use an integer for version numbers
version = 1

cloudstream {
    language = {{lang}}
    description = {{desc}}
    authors = listOf({{author}})

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     */
    status = 3 // generated — mark 1 once tested

    tvTypes = listOf({{types}})

    iconUrl = {{icon}}
}
""".trimStart(),
        "lang" to lit(a.language),
        "desc" to lit("${a.providerName} (${a.host}) — generated with CS3 Extension Builder"),
        "author" to lit(author.ifBlank { "CS3 Extension Builder" }),
        "types" to types.joinToString(", ") { lit(it) },
        "icon" to lit("https://www.google.com/s2/favicons?domain=${a.host}&sz=%size%")
    )

    // =========================================================================== summary

    private fun buildSummary(all: List<NetworkLog>, a: SiteAnalysis): String = buildString {
        fun ok(b: Boolean) = if (b) "✓" else "✗"
        appendLine("# ${a.providerName} — capture analysis")
        appendLine()
        appendLine("Site: ${a.baseUrl}")
        appendLine("Requests captured: ${all.size}  ·  pages analysed: ${a.pagesAnalyzed}  ·  language: ${a.language}")
        if (a.frameworks.isNotEmpty()) appendLine("Looks like: ${a.frameworks.joinToString()}")
        appendLine("Types: ${a.tvTypes.joinToString()}")
        appendLine()
        appendLine("## Detected")
        appendLine("${ok(a.listingCards != null)} Listing cards: ${a.listingCards?.let { "${it.container} ×${it.count} (title: ${it.titleSelector ?: it.titleAttr ?: if (it.titleFromImgAlt) "img alt" else "?"}, poster: img[${it.posterAttr ?: "?"}])" } ?: "not found"}")
        appendLine("${ok(a.search != null)} Search: ${a.search?.let { "${it.method} ${it.sampleUrl.take(110)} — ${if (it.isJson) "JSON (${it.json?.itemCount} items at ${it.json?.path?.joinToString(".")?.ifBlank { "root" }})" else "HTML (${it.cards?.container ?: "generic cards"})"}" } ?: "not captured"}")
        appendLine("${ok(a.sections.isNotEmpty())} Home sections: ${a.sections.joinToString { it.second }.ifBlank { "none (uses home page)" }}")
        appendLine("${ok(a.pagination != null)} Pagination: ${a.pagination ?: "not seen"}")
        appendLine("${ok(a.detail != null)} Detail page: ${a.detailUrl?.take(110) ?: "not captured"}")
        a.detail?.let { d ->
            appendLine("    title=${d.title ?: "og:title"} · poster=${if (d.hasOgImage) "og:image" else d.posterSelector ?: "?"} · plot=${d.plotSelector ?: if (d.hasOgDescription) "meta description" else "?"} · tags=${d.tagsSelector ?: "?"}")
            appendLine("    episodes=${d.episodes?.let { "${it.selector} ×${it.count}" } ?: "none"} · iframes=${d.iframeCount}${if (d.isDooPlay) " · DooPlay player" else ""}${d.serverSelector?.let { " · servers=$it" } ?: ""}")
        }
        appendLine("${ok(a.streams.isNotEmpty())} Streams: ${a.streams.size}")
        a.streams.take(4).forEach { appendLine("    [${it.type}] ${it.url.take(110)}${it.referer?.let { r -> "  (Referer: ${r.take(60)})" } ?: ""}") }
        appendLine("${ok(a.embeds.isNotEmpty())} Embeds: ${a.embeds.joinToString { e -> e.host + (e.knownAs?.let { " ($it)" } ?: "") }.ifBlank { "none" }}")
        appendLine("  JSON APIs: ${a.apis.count { it.shape != null }}")
        a.apis.filter { it.shape != null }.take(6).forEach { appendLine("    ${it.method} ${it.url.take(110)}") }
        a.tmdb?.let { t ->
            appendLine()
            appendLine("## TMDB site ✓ (used for the generated provider)")
            appendLine("- Catalogue: ${t.api}")
            appendLine("- Movie players: ${t.movie.joinToString().ifBlank { "not captured" }}")
            appendLine("- Series players: ${t.tv.joinToString().ifBlank { "not captured" }}")
        }
        listOfNotNull(a.ajax, a.ajaxMovie).filter { a.tmdb == null && a.apiFlow?.let { ApiProviderGenerator.canGenerate(it) } != true }.forEach { f ->
            appendLine("✓ Player opened in steps:")
            f.steps.forEachIndexed { i, s -> appendLine("    ${s.method} ${s.url.take(110)} → ${s.selector} ×${s.count}${if (i == f.episodeStep) "  (episodes)" else ""}") }
            appendLine("    ${f.finalMethod} ${f.finalUrl.take(110)} → ${f.sampleLink.take(80)}")
        }
        a.apiFlow?.takeIf { a.tmdb == null }?.let { f ->
            val used = ApiProviderGenerator.canGenerate(f)
            appendLine()
            appendLine("## JSON API flow " + (if (used) "✓ (used for the generated provider)" else "— incomplete, HTML provider generated"))
            appendLine("- List: ${f.list.endpoint.method} ${f.list.endpoint.urlTemplate}  (${f.list.itemCount} items at ${f.list.items.itemsPath.joinToString(".").ifBlank { "root" }}, page start ${f.list.pageStart})")
            f.detail?.let { d ->
                appendLine("- Detail: ${d.endpoint.method} ${d.endpoint.urlTemplate}  " +
                    (d.episodesPath?.let { "episodes at ${it.joinToString(".")} ×${d.episodeCount}" }
                        ?: f.episodeList?.let { "episodes from ${it.endpoint.method} ${it.endpoint.urlTemplate}" } ?: "no episode list"))
            }
            if (f.lists.size > 1) appendLine("- Home sections: ${f.lists.joinToString { it.label }}")
            f.episodeLookup?.let { d ->
                appendLine("- Episode lookup: ${d.endpoint.method} ${d.endpoint.urlTemplate}  " +
                    (d.episodesPath?.let { "playlist at ${it.joinToString(".")} ×${d.episodeCount}" } ?: "single episode"))
            }
            f.search?.let { s ->
                appendLine("- Search: ${s.endpoint.method} ${s.endpoint.urlTemplate}" + (s.endpoint.bodyTemplate?.let { "  body=$it" } ?: ""))
            } ?: appendLine("- Search: not captured (fallback filters the first catalogue page)")
            if (f.episodeStream != null || f.detailStream != null) appendLine("- Playback: the video addresses are in the ${if (f.episodeStream != null) "episode list" else "title data"} (${(f.episodeStream ?: f.detailStream)!!.joinToString(".")})")
            else if (f.stream == null && f.embed == null) {
                appendLine("- Playback: not captured - loadLinks is a stub. Play an episode while capturing, then regenerate.")
            }
            f.stream?.let { s ->
                appendLine("- Playback: ${s.start.method} ${s.start.urlTemplate}" + (if (s.imageWrapped) "  (image-wrapped HLS → localhost proxy ${a.providerName}Proxy)" else ""))
                s.metadata?.let { m -> appendLine("  · metadata: ${m.method} ${m.urlTemplate}") }
                s.startBodyTemplate?.let { b -> appendLine("  · start body template: ${b.take(160)}") }
            }
            appendLine("- Card link: ${f.detailUrlTemplate ?: f.cardUrlTemplate ?: "not determined"}" +
                (f.idField?.let { "  (id field: $it)" } ?: "") +
                (f.cardField?.let { "  (card field: $it)" } ?: ""))
        }
        if (a.headers.size > 1) appendLine("  Custom headers: ${a.headers.keys.filter { it != "Referer" }.joinToString()}")
        if (a.cookies.isNotEmpty()) appendLine("  Cookies: ${a.cookies.joinToString { it.substringBefore('=') }.take(200)}")
        if (a.notes.isNotEmpty()) {
            appendLine()
            appendLine("## To improve the result")
            a.notes.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("## Using the module")
        appendLine("Copy the `${a.providerName}` folder into your extensions repo (next to the other providers) and build with `./gradlew ${a.providerName}:make`.")
    }
}
