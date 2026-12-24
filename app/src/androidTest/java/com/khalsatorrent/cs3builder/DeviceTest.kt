package com.khalsatorrent.cs3builder

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.khalsatorrent.cs3builder.Phone.alive
import com.khalsatorrent.cs3builder.Phone.byId
import com.khalsatorrent.cs3builder.Phone.ctx
import com.khalsatorrent.cs3builder.Phone.device
import com.khalsatorrent.cs3builder.Phone.find
import com.khalsatorrent.cs3builder.Phone.js
import com.khalsatorrent.cs3builder.Phone.logs
import com.khalsatorrent.cs3builder.Phone.main
import com.khalsatorrent.cs3builder.Phone.menu
import com.khalsatorrent.cs3builder.Phone.note
import com.khalsatorrent.cs3builder.Phone.open
import com.khalsatorrent.cs3builder.Phone.seen
import com.khalsatorrent.cs3builder.Phone.shot
import com.khalsatorrent.cs3builder.Phone.start
import com.khalsatorrent.cs3builder.Phone.tab
import com.khalsatorrent.cs3builder.Phone.text
import com.khalsatorrent.cs3builder.Phone.ui
import com.khalsatorrent.cs3builder.Phone.waitFor
import com.khalsatorrent.cs3builder.Phone.web
import com.khalsatorrent.cs3builder.Phone.webs
import com.khalsatorrent.cs3builder.codegen.CS3CodeGenerator
import com.khalsatorrent.cs3builder.codegen.CaptureProgress
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.monitor.AppMonitorService
import com.khalsatorrent.cs3builder.network.LogRepository
import com.khalsatorrent.cs3builder.ui.PlayerActivity
import com.khalsatorrent.cs3builder.utils.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Drives the installed app against the made-up sites in tools/testsites. See tools/device/run.sh. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {

    private fun button(label: String) = device.wait(Until.findObject(By.clazz("android.widget.Button").text(java.util.regex.Pattern.compile("(?i)" + label))), 6000) ?: throw AssertionError("no button $label")

    // ---- screens

    @Test fun a1_everyScreen() {
        start(); shot("a1-browser")
        tab(R.id.nav_apps); SystemClock.sleep(3000); shot("a1-apps")
        tab(R.id.nav_logs); shot("a1-logs")
        tab(R.id.nav_code); shot("a1-code")
        device.setOrientationLeft(); SystemClock.sleep(1500); shot("a1-code-wide")
        tab(R.id.nav_browser); shot("a1-browser-wide")
        tab(R.id.nav_apps); shot("a1-apps-wide")
        tab(R.id.nav_logs); shot("a1-logs-wide")
        device.setOrientationNatural(); SystemClock.sleep(1000); device.unfreezeRotation()
        alive()
    }

    @Test fun a2_captureAndGenerate() {
        start()
        open("http://wpmovies.test/"); SystemClock.sleep(1000); shot("a2-home")
        open("http://wpmovies.test/?s=golden"); open("http://wpmovies.test/movie/silent-river/"); SystemClock.sleep(3000)
        shot("a2-title")
        note("a2 status: " + text(R.id.tvCaptureStatus))
        val p = CaptureProgress.compute(logs()); assertTrue(p.compact(), p.complete)
        byId("captureBar").click(); SystemClock.sleep(700); shot("a2-checklist")
        button("Generate").click()
        waitFor("the code", 40) { text(R.id.tvPath).isNotBlank() }
        SystemClock.sleep(1000); shot("a2-code")
        byId("btnShare").click(); SystemClock.sleep(2500); shot("a2-share"); device.pressBack(); SystemClock.sleep(500)
        byId("btnCopy").click(); SystemClock.sleep(1000)
        byId("btnShareClaude").click(); SystemClock.sleep(3000); shot("a2-claude"); device.pressBack(); SystemClock.sleep(500)
        tab(R.id.nav_logs); SystemClock.sleep(500); shot("a2-logs")
        alive()
    }

    /** Both looks; the settings come from the system. */
    @Test fun a5_darkMode() {
        start(); open("http://wpmovies.test/"); open("http://wpmovies.test/?s=golden"); js("window.open('/movie/silent-river/')"); SystemClock.sleep(3000)
        val before = text(R.id.btnTabs)
        device.executeShellCommand("cmd uimode night yes"); SystemClock.sleep(5000); shot("a5-browser")
        note("a5 tabs before $before after ${text(R.id.btnTabs)}, page ${js("location.href")}")
        assertEquals("tabs were lost when the look changed", before, text(R.id.btnTabs))
        tab(R.id.nav_apps); SystemClock.sleep(3000); shot("a5-apps"); tab(R.id.nav_logs); SystemClock.sleep(600); shot("a5-logs")
        device.findObject(By.res(Phone.PKG, "tvUrl"))?.click(); SystemClock.sleep(1500); shot("a5-detail"); device.pressBack(); SystemClock.sleep(500)
        byId("btnExport").click(); SystemClock.sleep(700); shot("a5-dialog"); device.pressBack(); SystemClock.sleep(400)
        ui { main0().generateAndShowCode() }; waitFor("the code", 40) { text(R.id.tvPath).isNotBlank() }; SystemClock.sleep(800); shot("a5-code")
        tab(R.id.nav_browser); menu("Find in page"); shot("a5-find"); device.pressBack()
        device.executeShellCommand("cmd uimode night no"); SystemClock.sleep(3000); alive()
    }

    @Test fun a6_bigText() {
        device.executeShellCommand("settings put system font_scale 1.5"); SystemClock.sleep(1500)
        try { start(); open("http://lab.test/play"); SystemClock.sleep(2000); shot("a6-browser"); tab(R.id.nav_apps); SystemClock.sleep(2500); shot("a6-apps"); tab(R.id.nav_logs); shot("a6-logs"); tab(R.id.nav_code); shot("a6-code"); alive() }
        finally { device.executeShellCommand("settings put system font_scale 1.0") }
    }

    @Test fun a3_typedAddressAndBack() {
        start()
        val a = main()
        ui { a.findViewById<TextView>(R.id.etUrl).requestFocus() }
        byId("etUrl").click(); SystemClock.sleep(1000); shot("a3-keyboard")
        ui { a.findViewById<TextView>(R.id.etUrl).text = "http://lab.test" }
        device.pressEnter(); waitFor("lab page") { js("document.title") == "\"Lab\"" }
        assertEquals("http://lab.test/", text(R.id.etUrl)); Phone.tap("#link"); waitFor("second page") { js("document.title") == "\"Second\"" }
        device.pressBack(); waitFor("back to lab") { js("document.title") == "\"Lab\"" }
        SystemClock.sleep(500); assertEquals("http://lab.test/", text(R.id.etUrl))
        device.pressBack(); SystemClock.sleep(1000); shot("a3-after-back")
        note("a3 front after back: ${device.currentPackageName}")
        start(fresh = false); SystemClock.sleep(500); shot("a3-returned")
        alive()
    }

    @Test fun a4_errorPages() {
        start()
        ui { main0().navigateToBrowser("http://nowhere.invalid/") }; SystemClock.sleep(6000); shot("a4-nohost")
        val dom = logs().filter { it.kind == LogKind.DOM }
        note("a4 snapshots of error pages: ${dom.map { it.url + " " + it.responseBody?.take(80)?.replace('\n', ' ') }}")
        note("a4 recents: ${Prefs(ctx).recentSites}")
        assertTrue("Chrome's error page was saved as if it were the site", dom.none { it.url.contains("nowhere.invalid") })
        assertFalse("an address that does not exist became a recent site", Prefs(ctx).recentSites.any { it.contains("nowhere") })
        ui { main0().navigateToBrowser("http://lab.test/loop") }; SystemClock.sleep(6000); shot("a4-loop")
        ui { main0().navigateToBrowser("http://lab.test/auth") }; SystemClock.sleep(4000); shot("a4-auth")
        ui { main0().navigateToBrowser("http://lab.test/redirect") }; SystemClock.sleep(3000)
        assertEquals("\"Second\"", js("document.title"))
        alive()
    }

    private fun main0() = Phone.activity<MainActivity>()!!

    // ---- tabs and life cycle

    @Test fun b1_popupsAndTabs() {
        start(); open("http://lab.test/")
        val b = web(); device.findObject(By.text("Popup"))?.click() ?: js("document.getElementById('pop').click()")
        waitFor("popup tab") { text(R.id.btnTabs) == "2" }; waitFor("popup page") { js("document.title") == "\"Popup\"" }; shot("b1-popup")
        device.pressBack(); waitFor("tab closed") { text(R.id.btnTabs) == "1" }
        assertEquals("\"Lab\"", js("document.title")); assertTrue(b === web())
        open("http://lab.test/popstorm", wait = false); SystemClock.sleep(8000); note("b1 tabs after a popup storm: ${text(R.id.btnTabs)} ${ui { webs().map { it.url + " " + it.progress } }}, in front: ${js("location.href")}"); shot("b1-storm")
        device.findObject(By.text("Storm"))?.click(); SystemClock.sleep(3000); note("b1 tabs after tapping it: ${text(R.id.btnTabs)}"); shot("b1-storm2")
        assertTrue(text(R.id.btnTabs).toInt() <= 6); assertEquals(text(R.id.btnTabs).toInt(), webs().size)
        byId("btnTabs").click(); SystemClock.sleep(600); shot("b1-tablist"); find("Close popups").click()
        waitFor("one tab") { text(R.id.btnTabs) == "1" }
        js("window.open('/selfclose')"); SystemClock.sleep(3000); note("b1 tabs after a self closing popup: ${text(R.id.btnTabs)}")
        alive()
    }

    @Test fun b2_turnAndRecreate() {
        start(); open("http://lab.test/"); open("http://lab.test/second")
        device.setOrientationLeft(); SystemClock.sleep(1500); assertEquals("\"Second\"", js("document.title"))
        device.setOrientationNatural(); SystemClock.sleep(1500); device.unfreezeRotation()
        js("window.open('/popup')"); SystemClock.sleep(2000); note("b2 tabs before: ${text(R.id.btnTabs)}")
        val n = logs().size
        val a = main(); ui { a.recreate() }; SystemClock.sleep(3500); shot("b2-recreated")
        note("b2 tabs after: ${text(R.id.btnTabs)}, page ${js("location.href")}, address ${text(R.id.etUrl)}")
        assertTrue(logs().size >= n)
        tab(R.id.nav_logs); val a2 = main(); ui { a2.recreate() }; SystemClock.sleep(2500); shot("b2-logs-recreated")
        tab(R.id.nav_code); val a3 = main(); ui { a3.recreate() }; SystemClock.sleep(2500); shot("b2-code-recreated")
        assertEquals("Generated Extension", ui { main0().supportActionBar?.title.toString() })
        tab(R.id.nav_browser); SystemClock.sleep(500); shot("b2-browser-again")
        alive()
    }

    @Test fun b3_crashedPage() {
        start(); open("http://lab.test/"); open("http://lab.test/second")
        val w = web(); ui { w.loadUrl("chrome://crash") }
        SystemClock.sleep(4000); shot("b3-crashed")
        alive()
        open("http://lab.test/"); assertEquals("\"Lab\"", js("document.title"))
    }

    @Test fun b4_homeAndReturn() {
        start(); open("http://lab.test/busy"); SystemClock.sleep(4000)
        note("b4 requests: ${logs().size}")
        device.pressHome(); SystemClock.sleep(3000)
        start0(); SystemClock.sleep(1500); shot("b4-returned"); alive()
        note("b4 requests after: ${logs().size}")
    }

    /** Opens the app the way its icon does, keeping what is running. */
    private fun start0() { ctx.startActivity(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(1500) }

    @Test fun b5_hugeCapture() {
        start(); open("http://lab.test/hugepage")
        waitFor("the big answer", 60) { js("document.title").contains("got") }; SystemClock.sleep(1500)
        note("b5 title ${js("document.title")} stored ${logs().firstOrNull { it.url.endsWith("/huge") }?.responseBody?.length}")
        tab(R.id.nav_logs); SystemClock.sleep(1000)
        val row = device.findObject(By.textContains("/huge").res(Phone.PKG, "tvUrl")); row?.click(); SystemClock.sleep(4000); shot("b5-detail")
        device.pressBack(); SystemClock.sleep(500)
        tab(R.id.nav_code); byId("btnRegenerate").click(); waitFor("the code", 90) { text(R.id.tvPath).isNotBlank() || text(R.id.tvCode).contains("failed") }; shot("b5-code")
        device.pressHome(); SystemClock.sleep(4000); start0(); alive()
    }

    /** Links and answers that are not plain pages. */
    @Test fun g1_oddLinks() {
        start(); open("http://lab.test/odd")
        for ((id, title) in listOf("market" to "Odd", "tg" to "Odd", "mail" to "Odd", "blob" to null, "data" to null, "hash" to "Odd", "js" to "Odd", "intent" to "Second")) {
            open("http://lab.test/odd"); Phone.tap("#$id"); SystemClock.sleep(2500)
            note("g1 $id: front ${device.currentPackageName}, page ${js("location.href+' '+document.title")}, tabs ${text(R.id.btnTabs)}")
            if (device.currentPackageName != Phone.PKG) { device.pressBack(); SystemClock.sleep(800) }
            if (seen("Download", 1)) device.pressBack()
            if (title != null) assertEquals(id, "\"$title\"", js("document.title"))
        }
        shot("g1-end"); alive()
    }

    /** A certificate nobody trusts: ask once, then go on, and capture as usual. */
    @Test fun g2_badCertificate() {
        start(); ui { main0().navigateToBrowser("https://lab.test/") }; SystemClock.sleep(5000); shot("g2-asked")
        assertTrue("no question about the certificate", seen("certificate", 3))
        button("(open anyway|continue|open|proceed).*").click(); SystemClock.sleep(4000); shot("g2-open")
        assertEquals("\"Lab\"", js("document.title"))
        note("g2 captured: ${logs().map { it.url + " " + it.responseCode + " " + it.kind }}")
        open("https://lab.test/second"); alive()
    }

    /** Turning the phone and leaving with sheets, dialogs and work in progress on screen. */
    @Test fun g3_turnWithSheets() {
        start(); open("http://wpmovies.test/"); open("http://wpmovies.test/?s=golden"); open("http://wpmovies.test/movie/silent-river/"); SystemClock.sleep(1500)
        fun turn() { device.setOrientationLeft(); SystemClock.sleep(1300); device.setOrientationNatural(); SystemClock.sleep(1300) }
        byId("btnMenu").click(); SystemClock.sleep(500); turn(); shot("g3-menu"); device.pressBack(); SystemClock.sleep(400)
        if (device.currentPackageName != Phone.PKG) start0()
        byId("captureBar").click(); SystemClock.sleep(500); device.setOrientationLeft(); SystemClock.sleep(1500); shot("g3-checklist-wide"); device.setOrientationNatural(); SystemClock.sleep(1200); device.pressBack(); SystemClock.sleep(400)
        if (device.currentPackageName != Phone.PKG) start0()
        tab(R.id.nav_logs); device.findObject(By.res(Phone.PKG, "tvUrl"))?.click(); SystemClock.sleep(1200); device.setOrientationLeft(); SystemClock.sleep(1500); shot("g3-detail-wide"); device.setOrientationNatural(); SystemClock.sleep(1200); device.pressBack(); SystemClock.sleep(400)
        if (device.currentPackageName != Phone.PKG) start0()
        val a = main(); ui { a.generateAndShowCode(); a.recreate() }; SystemClock.sleep(1500)
        waitFor("the code, although the screen was built again", 60) { text(R.id.tvPath).isNotBlank() }; shot("g3-recreated-while-generating")
        ui { val m = main0(); m.generateAndShowCode() }; waitFor("the code", 40) { text(R.id.tvPath).isNotBlank() }
        val m = main(); ui { m.recreate() }; SystemClock.sleep(3500); tab(R.id.nav_code); shot("g3-code-after-recreate"); note("g3 code kept: '${text(R.id.tvPath)}'"); assertTrue("the code was lost", text(R.id.tvPath).isNotBlank())
        device.unfreezeRotation(); alive()
    }

    /** Thousands of requests: read in, filtered, scrolled and generated from. */
    @Test fun g4_hugeImport() {
        start(); open("http://wpmovies.test/"); open("http://wpmovies.test/?s=golden"); open("http://wpmovies.test/movie/silent-river/"); SystemClock.sleep(1500)
        val few = logs(); val many = ArrayList(few)
        for (i in 0 until 6000) many += few[i % few.size].copy(id = java.util.UUID.randomUUID().toString(), url = "http://wpmovies.test/api/thing/$i", responseBody = "{\"n\":$i,\"text\":\"" + "lorem ".repeat(300) + "\"}", mimeType = "application/json", kind = LogKind.XHR, isXHR = true)
        val har = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }.resolve("big.har")
        com.khalsatorrent.cs3builder.export.LogExporter.writeHar(har, many, "1"); note("g4 file: ${har.length() / 1024} KB")
        tab(R.id.nav_logs); ui { LogRepository.clearLogs() }
        val began = SystemClock.uptimeMillis(); import(har); waitFor("the big import", 120) { logs().size > 1000 }; SystemClock.sleep(1500)
        note("g4 imported ${logs().size} in ${SystemClock.uptimeMillis() - began} ms"); shot("g4-list")
        for (word in listOf("lorem", "thing/59", "zzzz", "")) { val t = SystemClock.uptimeMillis(); ui { main0().findViewById<TextView>(R.id.etFilter).text = word }; val free = SystemClock.uptimeMillis(); ui { }; SystemClock.sleep(3000); note("g4 filter '$word': ${text(R.id.tvCount)}, screen busy ${SystemClock.uptimeMillis() - free - 3000} ms after ${free - t}") }
        val list = device.findObject(By.res(Phone.PKG, "recyclerView")); repeat(5) { list?.fling(androidx.test.uiautomator.Direction.DOWN, 6000) }; shot("g4-scrolled")
        val t = SystemClock.uptimeMillis(); ui { main0().generateAndShowCode() }; waitFor("the code", 120) { text(R.id.tvPath).isNotBlank() }; note("g4 generated in ${SystemClock.uptimeMillis() - t} ms"); shot("g4-code")
        alive()
    }

    /** The same page open for long, with thousands of requests: the first pages must stay. */
    @Test fun g5_longSession() {
        start(); open("http://wpmovies.test/"); open("http://wpmovies.test/?s=golden"); open("http://wpmovies.test/movie/silent-river/"); SystemClock.sleep(1500)
        val t = SystemClock.uptimeMillis()
        for (i in 0 until 7000) LogRepository.addLog(logs().first { it.kind == LogKind.DOC }.copy(id = java.util.UUID.randomUUID().toString(), url = "http://wpmovies.test/api/poll/$i", isMainFrame = false, kind = LogKind.XHR, isXHR = true, source = "js", responseBody = "{\"n\":$i}", timestamp = System.currentTimeMillis()))
        note("g5 7000 requests in ${SystemClock.uptimeMillis() - t} ms, kept ${logs().size}")
        assertTrue(CaptureProgress.compute(logs()).compact(), CaptureProgress.compute(logs()).complete)
        tab(R.id.nav_logs); SystemClock.sleep(1500); shot("g5-logs"); alive()
    }

    // ---- browser menu

    @Test fun c1_everyMenuEntry() {
        start(); open("http://lab.test/play"); SystemClock.sleep(3000); shot("c1-page")
        byId("btnMenu").click(); SystemClock.sleep(700); shot("c1-menu"); device.pressBack(); SystemClock.sleep(400)
        fun closeDialog() { SystemClock.sleep(500); device.pressBack(); SystemClock.sleep(500) }
        val problems = ArrayList<String>()
        for ((label, dialog) in listOf(
            "Desktop site" to false, "Desktop site" to false, "Find in page" to true, "Deep capture" to false, "Deep capture" to false,
            "Save rendered" to false, "Save rendered" to false, "Block ads" to false, "Block ads" to false, "Make clipped" to false, "Make clipped" to false,
            "Force scroll" to false, "Full response" to false, "Full response" to false, "Capture JavaScript" to false, "Capture JavaScript" to false,
            "Grab this page" to false, "JS console" to true, "Capture checklist" to true, "User agent" to true, "Play captured media" to true,
            "Snapshot this page" to false, "Copy page URL" to false, "Show cookies" to true, "Saved selector picks" to false, "Forward" to false,
            "Pause capture" to false, "Pause capture" to false, "Clear cookies" to true, "Share page" to true, "New tab" to false, "Close this tab" to false, "Clear captured logs" to false)
        ) try {
            menu(label); if (dialog) { shot("c1-" + label.lowercase().replace(' ', '-')); closeDialog() } else SystemClock.sleep(700)
            if (device.currentPackageName != Phone.PKG) { note("c1 $label left the app: ${device.currentPackageName}"); device.pressBack(); SystemClock.sleep(700) }
            waitFor("browser back after $label", 8) { Phone.activity<MainActivity>() != null }
        } catch (t: Throwable) { problems += "$label: ${t.message}"; note("c1 PROBLEM $label: $t"); start0() }
        assertTrue(problems.toString(), problems.isEmpty())
        alive()
    }

    @Test fun c2_picker() {
        start(); open("http://wpmovies.test/"); SystemClock.sleep(1000)
        menu("Pick element"); SystemClock.sleep(700); shot("c2-bar")
        device.click(device.displayWidth / 4, device.displayHeight / 2); SystemClock.sleep(1500); shot("c2-sheet")
        assertTrue("the picker showed nothing after a tap", seen("similar on this page", 5))
        find("Card title").click(); SystemClock.sleep(700); find("Parent").click(); SystemClock.sleep(1000); shot("c2-parent")
        device.pressBack(); SystemClock.sleep(700); if (seen("Tap any element", 1)) byId("btnPickDone").click()
        SystemClock.sleep(500); menu("Saved selector"); SystemClock.sleep(500); shot("c2-saved"); assertTrue(seen("wpmovies.test", 3)); device.pressBack()
        alive()
    }

    @Test fun c3_console() {
        start(); open("http://lab.test/"); menu("JS console"); SystemClock.sleep(700); shot("c3-console"); find("Snippets").click(); SystemClock.sleep(600); shot("c3-snippets"); device.pressBack(); SystemClock.sleep(500); if (seen("Snippets", 1)) device.pressBack(); alive()
    }

    @Test fun c4_longPressAndDownload() {
        start(); open("http://lab.test/")
        val link = device.wait(Until.findObject(By.textContains("Second page link")), 5000)
        if (link != null) { link.longClick(); SystemClock.sleep(1500); shot("c4-longpress"); assertTrue("no link menu", seen("Copy link", 4)); find("background tab").click(); SystemClock.sleep(2000); assertEquals("2", text(R.id.btnTabs)) }
        else note("c4 link not visible to the tester")
        js("location.href='/file.zip'"); SystemClock.sleep(3000); shot("c4-download"); find("Download file?")
        find("test file").let { }
        device.findObject(By.text(java.util.regex.Pattern.compile("(?i)download")))?.click(); SystemClock.sleep(4000); shot("c4-downloaded")
        assertTrue(logs().any { it.url.endsWith("/file.zip") })
        alive()
    }

    @Test fun c5_fullscreenVideo() {
        start(); open("http://lab.test/play"); SystemClock.sleep(3000)
        note("c5 video time ${js("document.getElementById('v').currentTime")}")
        val full = "!!(document.fullscreenElement||document.webkitFullscreenElement)"
        repeat(3) {
            Phone.tap("#fs"); waitFor("full screen", 8) { js(full) == "true" }; SystemClock.sleep(1500); shot("c5-full")
            device.pressBack(); waitFor("the page again", 8) { js(full) == "false" }; SystemClock.sleep(1000)
        }
        shot("c5-after")
        alive(); assertEquals("\"Play\"", js("document.title"))
    }

    @Test fun c6_pageDialogs() {
        start(); ui { main0().navigateToBrowser("http://lab.test/dialogs") }; SystemClock.sleep(3000); shot("c6-alert")
        assertTrue(seen("hello from page", 3)); device.pressBack(); SystemClock.sleep(500); alive()
        open("http://lab.test/"); js("setTimeout(function(){document.getElementById('file').click()},10)"); SystemClock.sleep(1500); shot("c6-file-js")
        device.findObject(By.clazz("android.widget.Button").textContains("Choose"))?.click(); SystemClock.sleep(2500); shot("c6-file")
        note("c6 after choosing a file: ${device.currentPackageName}")
        if (device.currentPackageName != Phone.PKG) device.pressBack()
    }

    // ---- logs tab

    @Test fun d1_logsScreen() {
        start(); open("http://spaapi.test/"); open("http://spaapi.test/search?q=golden"); SystemClock.sleep(1500)
        tab(R.id.nav_logs); shot("d1-logs")
        for (c in listOf("chipApi", "chipMedia", "chipPages", "chipSite", "chipErrors", "chipAll")) { val o = device.findObject(By.res(Phone.PKG, c)); if (o == null) { note("d1 chip off screen: $c"); val a = main(); ui { a.findViewById<android.view.View>(a.resources.getIdentifier(c, "id", Phone.PKG)).performClick() } } else o.click(); SystemClock.sleep(500); note("d1 $c: ${text(R.id.tvCount)}") }
        ui { main0().findViewById<TextView>(R.id.etFilter).text = "golden" }; SystemClock.sleep(900); note("d1 filter: ${text(R.id.tvCount)}"); shot("d1-filter")
        ui { main0().findViewById<TextView>(R.id.etFilter).text = "" }; SystemClock.sleep(900)
        device.findObject(By.res(Phone.PKG, "tvUrl"))?.click(); SystemClock.sleep(1500); shot("d1-detail")
        find("Edit & resend").click(); SystemClock.sleep(1000); shot("d1-resend"); find("Send").let { }
        device.findObject(By.text(java.util.regex.Pattern.compile("(?i)send")))?.click(); assertTrue("no answer to the resent request", seen("HTTP 200", 10)); shot("d1-answer")
        assertTrue(logs().any { it.source == "replay" })
        device.pressBack(); SystemClock.sleep(400); device.pressBack(); SystemClock.sleep(400)
        alive()
    }

    @Test fun d2_everyExport() {
        start(); open("http://wpmovies.test/"); open("http://wpmovies.test/?s=golden"); SystemClock.sleep(1000)
        tab(R.id.nav_logs)
        for (o in listOf("Send to Claude", "Claude-ready log", "HAR file", "Session", "Copy log text")) {
            byId("btnExport").click(); SystemClock.sleep(600); if (o == "Send to Claude") shot("d2-menu")
            find(o).click(); SystemClock.sleep(3500); shot("d2-" + o.lowercase().replace(' ', '-').replace('/', '-'))
            var tries = 0; while (Phone.activity<MainActivity>() == null && tries++ < 4) { device.pressBack(); SystemClock.sleep(800) }
        }
        val files = java.io.File(ctx.cacheDir, "exports").listFiles().orEmpty().map { it.name to it.length() }
        note("d2 exports: $files"); assertTrue(files.toString(), files.count { it.second > 100 } >= 5)
        alive()
    }

    @Test fun d3_importBack() {
        start(); open("http://spaapi.test/"); SystemClock.sleep(1500)
        val before = logs().size
        val har = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }.resolve("t.har")
        com.khalsatorrent.cs3builder.export.LogExporter.writeHar(har, logs(), "1")
        tab(R.id.nav_logs); ui { LogRepository.clearLogs() }; SystemClock.sleep(500)
        import(har); waitFor("the import", 20) { logs().size >= before - 2 }; note("d3 before $before after ${logs().size}")
        assertTrue(kotlin.math.abs(logs().size - before) <= 2)
        val junk = har.resolveSibling("junk.bin").apply { writeBytes(ByteArray(5000) { (it * 31).toByte() }) }
        import(junk); SystemClock.sleep(2000); shot("d3-junk"); device.pressBack(); SystemClock.sleep(400)
        byId("btnImport").click(); SystemClock.sleep(3000); shot("d3-chooser"); note("d3 chooser: ${device.currentPackageName}")
        device.pressBack(); SystemClock.sleep(1000); alive()
    }

    private fun import(f: java.io.File) {
        val a = main(); val fragment = ui { a.supportFragmentManager.findFragmentByTag("log")!! }
        val m = fragment.javaClass.getDeclaredMethod("importFrom", Uri::class.java).apply { isAccessible = true }
        ui { m.invoke(fragment, Uri.fromFile(f)) }
    }

    @Test fun d4_logsMenu() {
        start(); open("http://lab.test/"); tab(R.id.nav_logs)
        device.pressMenu(); SystemClock.sleep(500)
        val more = device.findObject(By.desc("More options")); if (more != null) more.click() ; SystemClock.sleep(600); shot("d4-menu")
        find("Pause capture").click(); SystemClock.sleep(500); assertTrue(LogRepository.isPaused)
        device.findObject(By.desc("More options"))?.click(); SystemClock.sleep(600); find("Resume capture").click(); SystemClock.sleep(400); assertFalse(LogRepository.isPaused)
        device.findObject(By.desc("More options"))?.click(); SystemClock.sleep(600); find("Check for updates").click(); SystemClock.sleep(5000); shot("d4-update")
        if (Phone.activity<MainActivity>() == null || seen("Later", 1)) device.pressBack()
        device.findObject(By.desc("More options"))?.click(); SystemClock.sleep(600); find("Clear").click(); SystemClock.sleep(600); shot("d4-clear")
        device.findObject(By.text(java.util.regex.Pattern.compile("(?i)clear")))?.click(); SystemClock.sleep(600); assertEquals(0, logs().size)
        alive()
    }

    // ---- player

    private fun play(url: String, name: String, expect: Boolean, kind: String? = null) {
        val a = main(); ui { PlayerActivity.start(a, url, "http://media.test/", emptyMap(), kind) }
        waitFor("the player screen") { Phone.activity<PlayerActivity>() != null }
        val p = Phone.activity<PlayerActivity>()!!
        val field = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
        var played = false
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end && !played) { SystemClock.sleep(300); played = ui { ((field.get(p) as? androidx.media3.common.Player)?.currentPosition ?: 0L) > 400 }; if (!expect && SystemClock.uptimeMillis() > end - 14_000) break }
        shot("e-$name"); note("e1 $name played=$played"); device.pressBack(); waitFor("back from the player") { Phone.activity<MainActivity>() != null }
        assertEquals(name, expect, played)
    }

    @Test fun e1_playerHls() { start(); play("http://media.test/hls/master.m3u8", "hls", true) }
    @Test fun e2_playerFile() { start(); play("http://media.test/video.mp4", "mp4", true) }
    @Test fun e3_playerDash() { start(); play("http://media.test/dash/manifest.mpd", "dash", true) }
    @Test fun e4_playerUnnamedPlaylist() { start(); play("http://media.test/plain/hls/master", "unnamed-hls", true) }
    @Test fun e5_playerKindStream() { start(); play("http://media.test/plain/hls/master", "kind-hls", true, LogKind.STREAM) }
    @Test fun e6_playerRefused() { start(); play("http://media.test/403/video.mp4", "refused", false) }
    @Test fun e7_playerWrongName() { start(); play("http://media.test/plain/video.mp4", "octet", true) }

    // ---- app monitor

    @Test fun f1_monitor() {
        start(); tab(R.id.nav_apps); SystemClock.sleep(4000)
        val pm = ctx.packageManager
        val pkg = listOf("com.android.chrome", "org.chromium.webview_shell", "com.google.android.youtube", "com.google.android.apps.maps", "com.android.browser").firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: "com.android.settings"
        note("f1 app: $pkg")
        val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        ui { main0().findViewById<TextView>(R.id.etSearch).text = pkg }; SystemClock.sleep(700); shot("f1-search")
        device.wait(Until.findObject(By.res(Phone.PKG, "tvPackage").text(pkg)), 5000)?.click() ?: find(label).click(); SystemClock.sleep(800); shot("f1-actions")
        device.findObject(By.text(java.util.regex.Pattern.compile("(?i)monitor")))!!.click(); SystemClock.sleep(2000); shot("f1-consent")
        device.findObject(By.text(java.util.regex.Pattern.compile("(?i)ok|allow")))?.click()
        waitFor("the monitor to run", 15) { AppMonitorService.session.value != null }
        SystemClock.sleep(6000); shot("f1-app"); note("f1 front: ${device.currentPackageName}")
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://lab.test/")).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).takeIf { pm.queryIntentActivities(it, 0).isNotEmpty() } ?: pm.getLaunchIntentForPackage(pkg)!!)
        SystemClock.sleep(8000); shot("f1-app2")
        start0(); SystemClock.sleep(1500); tab(R.id.nav_apps); shot("f1-running")
        note("f1 hosts: ${AppMonitorService.hosts.value?.map { it.host + " " + it.kind }}")
        byId("btnMonitorStop").click(); waitFor("the monitor to stop", 5) { AppMonitorService.session.value == null }
        SystemClock.sleep(1000); shot("f1-stopped"); note("f1 after stop: ${AppMonitorService.hosts.value?.size} hosts, $label")
        assertTrue("no lookups were seen", !AppMonitorService.hosts.value.isNullOrEmpty())
        byId("btnMonitorHosts").click(); SystemClock.sleep(700); shot("f1-hosts"); device.pressBack()
        alive()
    }

    // ---- every made-up site, captured by the real app

    private fun site(name: String) {
        start()
        val flows: Map<String, List<String>> = Gson().fromJson(Phone.instr.context.assets.open("flows.json").reader(), object : TypeToken<Map<String, List<String>>>() {}.type)
        for (u in flows.getValue(name)) {
            if (u.startsWith("POST ")) {
                val (_, to, body) = u.split(" ")
                js("(function(){var f=document.createElement('form');f.method='post';f.action='$to';'$body'.split('&').forEach(function(p){var i=document.createElement('input');i.name=p.split('=')[0];i.value=p.split('=')[1];f.appendChild(i)});document.body.appendChild(f);HTMLFormElement.prototype.submit.call(f)})()")
                SystemClock.sleep(2500)
            } else if (u.startsWith("GET ")) { js("location.href='" + u.removePrefix("GET ") + "'"); SystemClock.sleep(2500); if (seen("Download file?", 2)) device.pressBack() }
            else open(u)
            SystemClock.sleep(1500)
        }
        SystemClock.sleep(3500); shot("s-$name"); Phone.save("site-$name")
        note("s $name: ${logs().size} requests, ${CaptureProgress.compute(logs()).compact()}")
        val t = CS3CodeGenerator.generate(logs(), null, "")
        assertTrue(t.files.any { it.name.endsWith("Provider.kt") })
        alive()
    }

    @Test fun s01() = site("wpmovies")
    @Test fun s02() = site("dooplay")
    @Test fun s03() = site("spaapi")
    @Test fun s04() = site("crossapi")
    @Test fun s05() = site("flixtmdb")
    @Test fun s06() = site("tubesim")
    @Test fun s07() = site("animesim")
    @Test fun s08() = site("dramashort")
    @Test fun s09() = site("nextsim")
    @Test fun s10() = site("rowsapi")
    @Test fun s11() = site("graphsim")
    @Test fun s12() = site("dlesim")
    @Test fun s13() = site("flixhqs")
    @Test fun s14() = site("wrapsim")
    @Test fun s15() = site("embsim")
    @Test fun s16() = site("bolly")
    @Test fun s17() = site("turk")
    @Test fun s18() = site("csr")
    @Test fun s19() = site("inertia")
    @Test fun s20() = site("token")
    @Test fun s21() = site("algo")
    @Test fun s22() = site("live")
    @Test fun s23() = site("halim")
    @Test fun s24() = site("oldphp")
    @Test fun s25() = site("lara")
    @Test fun s26() = site("more")
    @Test fun s27() = site("grouped")
    @Test fun s28() = site("built")
    @Test fun s29() = site("twostep")
    @Test fun s30() = site("nuxt")
}
