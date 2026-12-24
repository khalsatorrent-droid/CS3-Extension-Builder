package com.khalsatorrent.cs3builder

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.gson.Gson
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.LogRepository
import com.khalsatorrent.cs3builder.utils.Prefs
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Everything the device tests need to drive the real app: taps, waiting, pictures, page scripts. */
object Phone {
    val instr: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ctx: Context get() = instr.targetContext
    val device: UiDevice by lazy { UiDevice.getInstance(instr) }
    const val PKG = "com.khalsatorrent.cs3builder"
    val out: File get() = File(ctx.filesDir, "out").apply { mkdirs() }

    fun note(line: String) { File(out, "notes.txt").appendText(line + "\n"); android.util.Log.i("DeviceTest", line) }

    fun <T> ui(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        var value: Result<T>? = null
        instr.runOnMainSync { value = runCatching(block) }
        return value!!.getOrThrow()
    }

    fun waitFor(what: String, seconds: Int = 20, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (SystemClock.uptimeMillis() < end) { if (runCatching(check).getOrDefault(false)) return; quiet(); SystemClock.sleep(150) }
        shot("timeout"); fail("Waited $seconds s for: $what")
    }

    /** Another app of a slow machine "isn't responding": that dialog covers ours. Ours is never waved away. */
    fun quiet() {
        val d = device.findObject(By.textContains("isn't responding")) ?: return
        note("dialog: ${d.text}")
        if (d.text.contains(ctx.applicationInfo.loadLabel(ctx.packageManager))) { shot("frozen"); fail(d.text) }
        device.findObject(By.text("Wait"))?.click(); SystemClock.sleep(800)
    }

    /** A real finger on something in the page: the browser treats pages nobody touched differently. */
    fun tap(css: String) {
        val r = js("(function(){var e=document.querySelector('$css').getBoundingClientRect(),k=visualViewport.scale;return [(e.left+e.width/2-visualViewport.offsetLeft)*k*devicePixelRatio,(e.top+e.height/2-visualViewport.offsetTop)*k*devicePixelRatio].join(',')})()").trim('"').split(",").map { it.toFloat() }
        val at = IntArray(2); val w = web(); ui { w.getLocationOnScreen(at) }
        device.click(at[0] + r[0].toInt(), at[1] + r[1].toInt())
    }

    fun start(fresh: Boolean = true): MainActivity {
        if (fresh) {
            ui { LogRepository.clearLogs(); LogRepository.setPaused(false) }
        }
        Prefs(ctx).lastUpdateCheck = System.currentTimeMillis()
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        waitFor("the app to open") { activity<MainActivity>() != null }
        SystemClock.sleep(1500)
        // The last session is read back when the app starts; every test begins empty
        if (fresh) ui { LogRepository.clearLogs() }
        return main()
    }

    inline fun <reified T> activity(): T? = ui {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull { it is T } as T?
    }

    fun main(): MainActivity { waitFor("the main screen") { activity<MainActivity>() != null }; return activity<MainActivity>()!! }

    fun tab(id: Int) { val a = main(); ui { a.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav).selectedItemId = id }; SystemClock.sleep(400) }

    fun shot(name: String) {
        try {
            val b = instr.uiAutomation.takeScreenshot() ?: return
            val small = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
            File(out, "$name.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (t: Throwable) { note("no screenshot $name: $t") }
    }

    fun views(root: View): List<View> = if (root is ViewGroup) listOf(root) + (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else listOf(root)

    fun web(): WebView { val a = main(); return ui { views(a.window.decorView).filterIsInstance<WebView>().first { it.visibility == View.VISIBLE } } }

    fun webs(): List<WebView> { val a = main(); return ui { views(a.window.decorView).filterIsInstance<WebView>() } }

    fun js(code: String, seconds: Long = 10): String {
        val w = web(); val latch = CountDownLatch(1); var r = "(no answer)"
        ui { w.evaluateJavascript(code) { r = it; latch.countDown() } }
        latch.await(seconds, TimeUnit.SECONDS)
        return r
    }

    fun open(url: String, wait: Boolean = true) {
        val a = main()
        ui { a.navigateToBrowser(url) }
        if (wait) { SystemClock.sleep(300); waitFor("$url to load", 40) { js("document.readyState") == "\"complete\"" && js("location.href").trim('"').startsWith(url.substringBefore('?').trimEnd('/')) } }
    }

    fun logs(): List<NetworkLog> = LogRepository.getSnapshot()

    fun find(text: String, seconds: Long = 8): UiObject2 {
        quiet()
        val o = device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile(".*" + java.util.regex.Pattern.quote(text) + ".*", java.util.regex.Pattern.CASE_INSENSITIVE or java.util.regex.Pattern.DOTALL))), seconds * 1000)
        if (o == null) { shot("missing"); fail("Not on screen: $text") }
        return o!!
    }

    fun seen(text: String, seconds: Long = 2): Boolean = device.wait(Until.hasObject(By.textContains(text)), seconds * 1000) == true

    fun byId(id: String, seconds: Long = 8): UiObject2 {
        quiet()
        val o = device.wait(Until.findObject(By.res(PKG, id)), seconds * 1000)
        if (o == null) { shot("missing"); fail("No view on screen with id $id") }
        return o!!
    }

    /** Taps an entry of the browser's ⋮ menu, scrolling to it when needed. */
    fun menu(label: String) {
        byId("btnMenu").click(); SystemClock.sleep(500)
        repeat(8) {
            device.findObject(By.textContains(label))?.let { it.click(); SystemClock.sleep(600); return }
            val list = device.findObject(By.clazz("android.widget.ListView")) ?: return@repeat
            list.setGestureMargin(list.visibleBounds.height() / 6)
            list.scroll(androidx.test.uiautomator.Direction.DOWN, 0.6f); SystemClock.sleep(200)
        }
        shot("menu-missing"); fail("No menu entry: $label")
    }

    fun save(name: String) = File(out, "$name.json").bufferedWriter().use { Gson().toJson(logs(), it) }

    fun text(id: Int): String { val a = main(); return ui { a.findViewById<TextView>(id)?.text?.toString().orEmpty() } }

    fun alive() { quiet(); assertTrue("the app is no longer in front", device.currentPackageName == PKG) }
}
