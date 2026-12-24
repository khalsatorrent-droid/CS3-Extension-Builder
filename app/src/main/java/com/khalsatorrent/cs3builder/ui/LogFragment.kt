package com.khalsatorrent.cs3builder.ui

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.khalsatorrent.cs3builder.BuildConfig
import com.khalsatorrent.cs3builder.MainActivity
import com.khalsatorrent.cs3builder.R
import com.khalsatorrent.cs3builder.codegen.CS3CodeGenerator
import com.khalsatorrent.cs3builder.codegen.SiteAnalyzer
import com.khalsatorrent.cs3builder.databinding.FragmentLogBinding
import com.khalsatorrent.cs3builder.export.LogExporter
import com.khalsatorrent.cs3builder.export.LogImporter
import com.khalsatorrent.cs3builder.model.LogKind
import com.khalsatorrent.cs3builder.model.NetworkLog
import com.khalsatorrent.cs3builder.network.LogRepository
import com.khalsatorrent.cs3builder.utils.Prefs
import com.khalsatorrent.cs3builder.utils.ShareUtils
import com.khalsatorrent.cs3builder.utils.Urls
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogFragment : Fragment() {

    private var _binding: FragmentLogBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: LogAdapter
    private lateinit var prefs: Prefs

    private var filterText = ""
    private var allLogs: List<NetworkLog> = emptyList()
    private val delayedFilter = Runnable { applyFilter() }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFrom(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLogBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        adapter = LogAdapter(
            onClick = { LogDetailSheet.show(requireContext(), it) },
            onLongClick = { ShareUtils.copyToClipboard(requireContext(), it.url, "URL") }
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter

        binding.cbHideNoise.isChecked = prefs.hideNoise
        binding.cbHideNoise.setOnCheckedChangeListener { _, checked -> prefs.hideNoise = checked; applyFilter() }
        binding.chipFilters.setOnCheckedStateChangeListener { _, _ -> applyFilter() }
        binding.etFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { filterText = s?.toString()?.trim().orEmpty()
                // Searching every captured body on each keystroke makes typing stutter
                binding.etFilter.removeCallbacks(delayedFilter)
                binding.etFilter.postDelayed(delayedFilter, 250)
            }
        })

        // A hidden tab only stores the list; filtering thousands of entries on every capture
        // update is done once, when the tab is shown again (onHiddenChanged).
        LogRepository.logs.observe(viewLifecycleOwner) { logs -> allLogs = logs; if (!isHidden) applyFilter() }

        binding.btnExport.setOnClickListener { showExportMenu() }
        binding.btnImport.setOnClickListener { launchImport() }
        binding.btnGenerate.setOnClickListener { generateAndNavigate() }
        // With large text three buttons in a row have no room for icons ("Gener…")
        if (resources.configuration.fontScale > 1.2f) for (b in listOf(binding.btnExport, binding.btnImport, binding.btnGenerate)) b.icon = null
        setupMenu()
    }

    // ---- filtering

    private var filterJob: kotlinx.coroutines.Job? = null
    private var filterAgain = false

    /** Filters away from the screen's own thread: searching thousands of bodies takes a while. */
    private fun applyFilter() {
        if (_binding == null) return
        filterAgain = true
        if (filterJob?.isActive == true) return
        filterJob = viewLifecycleOwner.lifecycleScope.launch {
            while (filterAgain) {
                filterAgain = false
                val b = _binding ?: break
                val logs = allLogs
                val chip = b.chipFilters.checkedChipId
                val hideNoise = b.cbHideNoise.isChecked
                val query = filterText
                val filtered = withContext(Dispatchers.Default) { filter(logs, chip, hideNoise, query) }
                val bb = _binding ?: break
                adapter.submitList(filtered)
                bb.tvCount.text = if (filtered.size == logs.size) "${logs.size} requests" else "Showing ${filtered.size} of ${logs.size}"
                val empty = filtered.isEmpty()
                bb.tvEmpty.text = if (logs.isEmpty()) getString(R.string.empty_logs) else "Nothing matches these filters."
                bb.tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
                bb.recyclerView.visibility = if (empty) View.GONE else View.VISIBLE
            }
        }
    }

    private fun filter(logs: List<NetworkLog>, chip: Int, hideNoise: Boolean, q: String): List<NetworkLog> {
        val mainHost = if (chip == R.id.chipSite) mainHost(logs) else null
        return logs.filter { l ->
            if (hideNoise && LogKind.isNoise(l.kind)) return@filter false
            val chipOk = when (chip) {
                R.id.chipApi -> l.kind == LogKind.XHR || l.kind == LogKind.SOCKET
                R.id.chipMedia -> l.kind == LogKind.STREAM || l.kind == LogKind.MEDIA
                R.id.chipPages -> l.kind == LogKind.DOC || l.kind == LogKind.DOM
                R.id.chipSite -> mainHost != null && Urls.registrable(l.host) == mainHost
                R.id.chipErrors -> l.responseCode >= 400
                else -> true
            }
            if (!chipOk) return@filter false
            if (q.isEmpty()) true
            // contains(ignoreCase = true) avoids allocating lowercased copies of large bodies.
            else l.url.contains(q, true) ||
                l.requestHeaders.any { (k, v) -> k.contains(q, true) || v.contains(q, true) } ||
                l.requestBody?.contains(q, true) == true || l.responseBody?.contains(q, true) == true
        }
    }

    private fun mainHost(logs: List<NetworkLog>): String? {
        val main = logs.firstOrNull { it.isMainFrame || it.kind == LogKind.DOM } ?: return null
        return Urls.registrable(main.host).ifBlank { null }
    }

    // ---- toolbar menu (only while this tab is visible)

    private fun setupMenu() {
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                if (isHidden) return
                menuInflater.inflate(R.menu.menu_main, menu)
                menu.findItem(R.id.action_pause)?.title = if (LogRepository.isPaused) "Resume capture" else "Pause capture"
            }
            override fun onMenuItemSelected(item: MenuItem): Boolean = when (item.itemId) {
                R.id.action_clear_logs -> { confirmClear(); true }
                R.id.action_generate_cs3 -> { generateAndNavigate(); true }
                R.id.action_pause -> { LogRepository.setPaused(!LogRepository.isPaused); requireActivity().invalidateOptionsMenu(); true }
                R.id.action_check_updates -> { (activity as? MainActivity)?.checkForUpdates(manual = true); true }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun confirmClear() {
        if (allLogs.isEmpty()) return
        AlertDialog.Builder(requireContext())
            .setTitle("Clear ${allLogs.size} captured requests?")
            .setPositiveButton("Clear") { _, _ -> LogRepository.clearLogs() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- export / import

    private fun showExportMenu() {
        val logs = LogRepository.getSnapshot()
        if (logs.isEmpty()) { showEmptyDialog(); return }
        val options = arrayOf(
            "Send to Claude (log + generated extension)",
            "Claude-ready log (.txt)",
            "HAR file (.har) — DevTools / Charles / HAR viewers",
            "Session (.json) — re-import later",
            "Copy log text"
        )
        AlertDialog.Builder(requireContext())
            .setTitle("Export ${logs.size} requests")
            .setItems(options) { _, which -> export(which, logs) }
            .show()
    }

    private fun export(which: Int, logs: List<NetworkLog>) {
        val ctx = requireContext().applicationContext
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val host = SiteAnalyzer.hostOf(logs.firstOrNull { it.isMainFrame }?.url ?: logs.first().url)?.removePrefix("www.") ?: "capture"
        val author = prefs.authorName
        viewLifecycleOwner.lifecycleScope.launch {
            val toast = Toast.makeText(ctx, "Preparing export…", Toast.LENGTH_SHORT)
            toast.show()
            try {
                when (which) {
                    0 -> {
                        val (template, log) = withContext(Dispatchers.Default) {
                            val t = CS3CodeGenerator.generate(logs, null, author)
                            t to LogExporter.claudeLog(logs, t.logSummary)
                        }
                        val prep = withContext(Dispatchers.IO) { ShareUtils.prepareClaudeShare(ctx, template, log) }
                        ShareUtils.copyToClipboard(requireContext(), prep.prompt, "Claude prompt")
                        ShareUtils.shareFiles(requireContext(), prep.files, prep.prompt, "CS3 extension — ${template.providerName}")
                    }
                    1 -> {
                        val text = withContext(Dispatchers.Default) {
                            LogExporter.claudeLog(logs, runCatching { CS3CodeGenerator.generate(logs).logSummary }.getOrNull())
                        }
                        val f = withContext(Dispatchers.IO) { ShareUtils.writeExport(ctx, "${host}_log_$ts.txt", text) }
                        ShareUtils.shareFiles(requireContext(), listOf(f), null, "Network log — $host")
                    }
                    2 -> {
                        // Stream the HAR straight to disk; building it as one giant String can OOM on large captures.
                        val f = withContext(Dispatchers.IO) {
                            val out = ShareUtils.exportFile(ctx, "${host}_$ts.har")
                            try {
                                LogExporter.writeHar(out, logs, BuildConfig.VERSION_NAME)
                            } catch (t: Throwable) {
                                out.delete()
                                throw t
                            }
                            out
                        }
                        ShareUtils.shareFiles(requireContext(), listOf(f), null, "HAR — $host")
                    }
                    3 -> {
                        val f = withContext(Dispatchers.IO) {
                            val out = ShareUtils.exportFile(ctx, "${host}_session_$ts.json")
                            out.bufferedWriter(Charsets.UTF_8).use { w -> GsonBuilder().disableHtmlEscaping().create().toJson(logs, w) }
                            out
                        }
                        ShareUtils.shareFiles(requireContext(), listOf(f), null, "Session — $host")
                    }
                    4 -> {
                        val text = withContext(Dispatchers.Default) { LogExporter.claudeLog(logs, null) }
                        if (text.length > 150_000) Toast.makeText(ctx, "Log is too big for the clipboard — use the .txt export", Toast.LENGTH_LONG).show()
                        else ShareUtils.copyToClipboard(requireContext(), text, "Network log")
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Toast.makeText(ctx, "Export failed: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importFrom(uri: Uri) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        LogImporter.importStream(input, "import")
                    } ?: throw IllegalArgumentException("Could not read the file")
                }
                if (result.logs.isEmpty()) {
                    Toast.makeText(ctx, "No requests found in that file", Toast.LENGTH_LONG).show()
                    return@launch
                }
                LogRepository.addLogs(result.logs)
                Toast.makeText(ctx, "Imported ${result.logs.size} requests (${result.format})", Toast.LENGTH_LONG).show()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val activity = activity
                if (activity == null || !isAdded) return@launch
                AlertDialog.Builder(activity)
                    .setTitle("Import failed")
                    .setMessage("${t.message ?: t.javaClass.simpleName}\n\nSupported: .pcap / .pcapng (PCAPdroid, tcpdump, Wireshark), .har exports (Reqable, HttpCanary, Chrome DevTools, Charles, mitmproxy) and session .json files from this app.")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    fun launchImport() {
        // TV boxes often have no file picker at all; launching it would crash the app
        try { importLauncher.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) {
            Toast.makeText(context ?: return, "This device has no file picker, so files cannot be imported here", Toast.LENGTH_LONG).show()
        }
    }

    private fun showEmptyDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle("No logs yet")
            .setMessage("Browse a site in the Browser tab (or import a HAR from the Apps tab) first.\n\nTip: open the home page, search for something, open a title and press play — then generate.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun generateAndNavigate() {
        val logs = LogRepository.getSnapshot()
        if (logs.isEmpty()) { showEmptyDialog(); return }
        (activity as? MainActivity)?.generateAndShowCode()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) applyFilter()
        activity?.invalidateOptionsMenu()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
