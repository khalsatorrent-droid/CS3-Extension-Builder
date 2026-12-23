package com.khalsatorrent.cs3builder.utils

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import com.khalsatorrent.cs3builder.model.CS3Template
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ShareUtils {

    /** Android's clipboard binder transaction fails around 1 MB; stay well below it. */
    private const val CLIPBOARD_MAX_CHARS = 150_000

    fun copyToClipboard(context: Context, text: String, label: String = "CS3 Code") {
        // Huge captured bodies can exceed the binder limit and crash the app if put on the clipboard.
        // Fall back to sharing them as a file instead.
        if (text.length > CLIPBOARD_MAX_CHARS) {
            try {
                val safe = (label.ifBlank { "clipboard" }.replace(Regex("[^A-Za-z0-9._-]"), "_")) + ".txt"
                val f = writeExport(context, safe, text)
                Toast.makeText(context, "Too large for the clipboard (${text.length} chars) — sharing as a file", Toast.LENGTH_LONG).show()
                shareFiles(context, listOf(f), null, label)
            } catch (t: Throwable) {
                Toast.makeText(context, "Too large to copy (${t.javaClass.simpleName})", Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            // Android 13+ shows its own clipboard confirmation
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not copy: ${t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    fun shareAsText(context: Context, text: String, title: String = "CS3 Extension Code") {
        // Binder transactions fail above ~1MB; send big text as a file instead
        if (text.length > 400_000) {
            shareFiles(context, listOf(writeExport(context, "shared_text.txt", text)), null, title)
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(intent, "Share via"))
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not share: ${t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    /** Returns a file path inside the shareable exports folder (does not create the file on disk). */
    fun exportFile(context: Context, fileName: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        // Shared captures are tens of megabytes each; nobody needs yesterday's copies
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles()?.forEach { if (it.isFile && it.lastModified() < old) it.delete() }
        return File(dir, fileName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    }

    /** Writes [content] into the shareable exports folder and returns the file. */
    fun writeExport(context: Context, fileName: String, content: String): File {
        val file = exportFile(context, fileName)
        file.writeText(content)
        return file
    }

    /** Zips [entries] (path inside zip -> content) into the exports folder. */
    fun writeZip(context: Context, fileName: String, entries: Map<String, String>): File {
        val file = exportFile(context, fileName)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (path, content) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun shareAsFile(context: Context, content: String, fileName: String) {
        shareFiles(context, listOf(writeExport(context, fileName, content)), null, fileName)
    }

    fun shareFiles(context: Context, files: List<File>, text: String?, subject: String) {
        try {
            val uris = ArrayList(files.map { uriFor(context, it) })
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeFor(files.first())
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }
            intent.putExtra(Intent.EXTRA_SUBJECT, subject)
            if (text != null) intent.putExtra(Intent.EXTRA_TEXT, text)
            intent.clipData = ClipData.newUri(context.contentResolver, subject, uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(Intent.createChooser(intent, "Share"))
        } catch (t: Throwable) {
            Toast.makeText(context, "Could not share: ${t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun mimeFor(f: File): String = when (f.extension.lowercase()) {
        "zip" -> "application/zip"
        "json", "har" -> "application/json"
        else -> "text/plain"
    }

    /** Zip of the generated plugin module: <Name>/build.gradle.kts, <Name>/src/main/... */
    fun moduleZip(context: Context, template: CS3Template, extra: Map<String, String> = emptyMap()): File {
        val root = template.providerName
        val entries = LinkedHashMap<String, String>()
        template.files.forEach { entries["$root/${it.path}"] = it.content }
        extra.forEach { (k, v) -> entries["$root/$k"] = v }
        return writeZip(context, "${root}_cs3_module.zip", entries)
    }

    fun buildClaudePrompt(template: CS3Template): String = buildString {
        appendLine("I captured this site's traffic with CS3 Extension Builder and generated a starting CloudStream 3 extension (${template.providerName}, ${template.baseUrl}).")
        appendLine("The attached files are the full network log and the generated plugin module.")
        appendLine()
        appendLine("Please turn it into a working CloudStream extension:")
        appendLine("1. Check every selector, endpoint and JSON field against the captured responses in the log.")
        appendLine("2. Make search(), getMainPage(), load() and loadLinks() work end-to-end, including the Referer/Origin/cookie requirements for the streams.")
        appendLine("3. Use CloudStream's built-in extractors (loadExtractor) for known embed hosts; write custom extraction where needed.")
        appendLine("4. Return the complete corrected files.")
        appendLine()
        appendLine("Capture analysis:")
        appendLine(template.logSummary.lines().take(40).joinToString("\n"))
    }

    /** Files + prompt for a Claude share; safe to call from a background thread. */
    class ClaudeShare(val files: List<File>, val prompt: String)

    fun prepareClaudeShare(context: Context, template: CS3Template, claudeLog: String): ClaudeShare {
        val prompt = buildClaudePrompt(template)
        val log = writeExport(context, "${template.providerName}_network_log.txt", claudeLog)
        val provider = writeExport(context, "${template.providerName}Provider.kt", template.generatedCode)
        val zip = moduleZip(context, template)
        return ClaudeShare(listOf(log, provider, zip), prompt)
    }

    /** Sends the prompt plus the log + module to Claude (or any app). The prompt is also copied. */
    fun shareWithClaude(context: Context, template: CS3Template, claudeLog: String) {
        val prep = prepareClaudeShare(context, template, claudeLog)
        copyToClipboard(context, prep.prompt, "Claude prompt")
        shareFiles(context, prep.files, prep.prompt, "CS3 extension — ${template.providerName}")
    }
}
