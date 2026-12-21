package com.khalsatorrent.cs3builder.updates

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.khalsatorrent.cs3builder.BuildConfig
import com.khalsatorrent.cs3builder.utils.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * In-app updater: asks the GitHub Releases API for the newest CS3 Extension Builder release,
 * compares it with [BuildConfig.VERSION_NAME] and offers to download + install the APK.
 *
 * The build workflow publishes releases tagged `v<version>` with an asset named
 * `CS3-Extension-Builder-v<version>.apk`, which is what [fetchLatest] looks for.
 */
object UpdateChecker {

    private const val REPO = "khalsatorrent-droid/CS3-Extension-Builder"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val NOTES_MAX_CHARS = 4000

    data class ReleaseInfo(
        val version: String,
        val tag: String,
        val notes: String,
        val apkUrl: String?,
        val pageUrl: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun userAgent() = "CS3-Extension-Builder-Android/${BuildConfig.VERSION_NAME}"

    /** Numeric x.y.z comparison; returns false if either version cannot be parsed. */
    fun isNewer(current: String, latest: String): Boolean {
        val a = semver(current) ?: return false
        val b = semver(latest) ?: return false
        for (i in 0..2) {
            if (b[i] != a[i]) return b[i] > a[i]
        }
        return false
    }

    private fun semver(v: String): IntArray? {
        val m = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(v) ?: return null
        return intArrayOf(
            m.groupValues[1].toIntOrNull() ?: return null,
            m.groupValues[2].toIntOrNull() ?: return null,
            m.groupValues[3].toIntOrNull() ?: return null
        )
    }

    /** Blocking GitHub API call — run on a background thread. */
    fun fetchLatest(): ReleaseInfo? {
        val req = Request.Builder()
            .url(LATEST_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", userAgent())
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("GitHub returned HTTP ${res.code}")
            val body = res.body?.string() ?: return null
            val o = JSONObject(body)
            val tag = o.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val version = tag.removePrefix("v").removePrefix("V")
            val notes = o.optString("body").trim().take(NOTES_MAX_CHARS)
            var apk: String? = null
            val assets = o.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    val url = a.optString("browser_download_url")
                    if (!name.endsWith(".apk", true) || !url.startsWith("https://")) continue
                    if (apk == null) apk = url
                    if (name.contains("CS3-Extension-Builder", true)) { apk = url; break }
                }
            }
            val page = o.optString("html_url").ifBlank { RELEASES_PAGE }
            return ReleaseInfo(version, tag, notes, apk, page)
        }
    }

    /**
     * Checks for an update and offers it. With [manual] = false this respects the check cooldown and
     * skipped versions, and stays silent on network errors; with [manual] = true it always checks
     * and reports the outcome with a toast.
     */
    fun check(activity: ComponentActivity, manual: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) return
        val prefs = Prefs(activity.applicationContext)
        activity.lifecycleScope.launch {
            val now = System.currentTimeMillis()
            if (!manual && now - prefs.lastUpdateCheck in 0 until AUTO_CHECK_INTERVAL_MS) return@launch
            val latest = try {
                withContext(Dispatchers.IO) { fetchLatest() }
            } catch (t: Throwable) {
                if (manual && !activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, "Update check failed: ${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            if (latest == null) {
                if (manual && !activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, "No releases found on GitHub", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            prefs.lastUpdateCheck = now
            if (!isNewer(BuildConfig.VERSION_NAME, latest.version)) {
                if (manual && !activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, "You're on the latest version (${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            if (!manual && prefs.skippedUpdateVersion == latest.version) return@launch
            if (activity.isFinishing || activity.isDestroyed) return@launch
            showUpdateDialog(activity, prefs, latest)
        }
    }

    /** Turns the release body's Markdown into something readable in a plain dialog. */
    private fun prettyNotes(raw: String): String {
        val out = StringBuilder()
        var blanks = 0
        for (line in raw.lineSequence()) {
            var l = line.trimEnd()
            if (l.trim() == "---") continue
            l = when {
                l.startsWith("### ") -> l.removePrefix("### ").uppercase()
                l.startsWith("## ") -> l.removePrefix("## ")
                l.startsWith("# ") -> l.removePrefix("# ")
                else -> l
            }
            if (l.isBlank()) {
                blanks++
                if (blanks > 1) continue
            } else {
                blanks = 0
            }
            out.appendLine(l)
        }
        return out.toString().trim()
    }

    private fun showUpdateDialog(activity: ComponentActivity, prefs: Prefs, latest: ReleaseInfo) {
        val notes = prettyNotes(latest.notes).ifBlank { "Bug fixes and improvements." }
        val message = buildString {
            appendLine("A new version is available: v${latest.version} (installed: v${BuildConfig.VERSION_NAME}).")
            appendLine()
            append(notes)
        }.take(5000)
        val builder = AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage(message)
        if (latest.apkUrl != null) {
            builder.setPositiveButton("Update") { _, _ -> startDownload(activity, prefs, latest) }
            builder.setNeutralButton("Skip this version") { _, _ -> prefs.skippedUpdateVersion = latest.version }
        } else {
            builder.setPositiveButton("Open release page") { _, _ -> openUrl(activity, latest.pageUrl) }
        }
        builder.setNegativeButton("Later", null)
        builder.show()
    }

    private fun startDownload(activity: ComponentActivity, prefs: Prefs, latest: ReleaseInfo) {
        val url = latest.apkUrl ?: return
        val ctx = activity.applicationContext
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val progress = ProgressBar(activity).apply {
            isIndeterminate = true
            setPadding(pad, pad, pad, pad)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading update v${latest.version}…")
            .setView(progress)
            .setCancelable(false)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
        val call = client.newCall(
            Request.Builder().url(url).header("User-Agent", userAgent()).build()
        )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
            call.cancel()
            dialog.dismiss()
        }
        activity.lifecycleScope.launch {
            val result: Result<File> = withContext(Dispatchers.IO) {
                try {
                    Result.success(download(ctx, call, latest.version, progress, activity))
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            if (!activity.isFinishing && !activity.isDestroyed) {
                try { dialog.dismiss() } catch (_: Throwable) { }
            }
            result.onSuccess { file ->
                if (activity.isFinishing || activity.isDestroyed) return@launch
                prefs.pendingUpdateApk = file.absolutePath
                installApk(activity, prefs, file)
            }.onFailure { t ->
                val msg = if (call.isCanceled()) "Download cancelled" else "Update download failed: ${t.message ?: t.javaClass.simpleName}"
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun download(ctx: Context, call: okhttp3.Call, version: String, progress: ProgressBar, activity: Activity): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.isFile && (it.name.endsWith(".apk") || it.name.endsWith(".part"))) it.delete() }
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(dir, "CS3-Extension-Builder-v$safeVersion.apk")
        val part = File(dir, outFile.name + ".part")
        call.execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val body = res.body ?: throw IllegalStateException("Empty response")
            val total = body.contentLength()
            var lastPct = -1
            body.byteStream().use { input ->
                part.outputStream().buffered().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        written += n
                        if (total > 0) {
                            val pct = ((written * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                activity.runOnUiThread {
                                    if (!activity.isFinishing && !activity.isDestroyed) {
                                        progress.isIndeterminate = false
                                        progress.max = 100
                                        progress.progress = pct
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (part.length() < 1024) {
            part.delete()
            throw IllegalStateException("Downloaded file is empty")
        }
        if (outFile.exists()) outFile.delete()
        if (!part.renameTo(outFile)) {
            part.copyTo(outFile, overwrite = true)
            part.delete()
        }
        return outFile
    }

    /** Opens the package installer, asking for the "install unknown apps" permission first when needed. */
    fun installApk(activity: Activity, prefs: Prefs, file: File) {
        if (!file.exists()) {
            prefs.pendingUpdateApk = null
            Toast.makeText(activity, "Update file is missing — download it again", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            prefs.pendingUpdateApk = file.absolutePath
            Toast.makeText(activity, "Allow \"Install unknown apps\" for CS3 Extension Builder, then come back to finish the update", Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            } catch (_: Throwable) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (t: Throwable) {
                    Toast.makeText(activity, "Could not open settings: ${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            prefs.pendingUpdateApk = null
        } catch (t: Throwable) {
            try {
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                prefs.pendingUpdateApk = null
            } catch (t2: Throwable) {
                Toast.makeText(activity, "Could not open the installer: ${t2.message ?: t2.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openUrl(activity: Activity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (t: Throwable) {
            Toast.makeText(activity, "Could not open browser: ${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }
}
