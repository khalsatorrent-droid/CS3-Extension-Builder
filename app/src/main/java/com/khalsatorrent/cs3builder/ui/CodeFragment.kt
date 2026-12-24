package com.khalsatorrent.cs3builder.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.khalsatorrent.cs3builder.codegen.CS3CodeGenerator
import com.khalsatorrent.cs3builder.databinding.FragmentCodeBinding
import com.khalsatorrent.cs3builder.export.LogExporter
import com.khalsatorrent.cs3builder.model.CS3Template
import com.khalsatorrent.cs3builder.model.GeneratedFile
import com.khalsatorrent.cs3builder.network.LogRepository
import com.khalsatorrent.cs3builder.utils.CodeHighlighter
import com.khalsatorrent.cs3builder.utils.Prefs
import com.khalsatorrent.cs3builder.utils.ShareUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CodeFragment : Fragment() {

    private var _binding: FragmentCodeBinding? = null
    private val binding get() = _binding!!

    private var template: CS3Template? = null
    private var selected: GeneratedFile? = null
    private var pendingRegenerate = false
    private var busy = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentCodeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnRegenerate.setOnClickListener { regenerate() }
        binding.etName.setOnEditorActionListener { _, id, event -> if (id == EditorInfo.IME_ACTION_DONE || isEnter(id, event)) { regenerate(); true } else false }

        binding.btnCopy.setOnClickListener {
            val f = selected ?: return@setOnClickListener toast("Generate first")
            ShareUtils.copyToClipboard(requireContext(), f.content, f.name)
        }
        binding.btnShare.setOnClickListener {
            val t = template ?: return@setOnClickListener toast("Generate first")
            val ctx = requireContext().applicationContext
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val zip = withContext(Dispatchers.IO) { ShareUtils.moduleZip(ctx, t) }
                    if (isAdded) ShareUtils.shareFiles(requireContext(), listOf(zip), null, "${t.providerName} CloudStream module")
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    toast("Share failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        binding.btnShareClaude.setOnClickListener {
            val t = template ?: return@setOnClickListener toast("Generate first")
            val logs = LogRepository.getSnapshot()
            val ctx = requireContext().applicationContext
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val log = withContext(Dispatchers.Default) { LogExporter.claudeLog(logs, t.logSummary) }
                    val prep = withContext(Dispatchers.IO) { ShareUtils.prepareClaudeShare(ctx, t, log) }
                    if (!isAdded) return@launch
                    ShareUtils.copyToClipboard(requireContext(), prep.prompt, "Claude prompt")
                    ShareUtils.shareFiles(requireContext(), prep.files, prep.prompt, "CS3 extension — ${t.providerName}")
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (isAdded) toast("Share failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        // The code survives a switch to dark mode, another font size or a split screen
        (template ?: last)?.let { show(it) }
        if (pendingRegenerate || savedInstanceState?.getBoolean(STATE_BUSY) == true) { pendingRegenerate = false; regenerate() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_BUSY, busy || pendingRegenerate)
    }

    fun regenerate() {
        val b = _binding ?: run { pendingRegenerate = true; return }
        val logs = LogRepository.getSnapshot()
        if (logs.isEmpty()) {
            b.tvCode.text = "// Nothing captured yet.\n// Browse a site (home → search → title → play) or import a HAR, then tap Regenerate."
            return
        }
        val name = b.etName.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val author = Prefs(requireContext()).authorName
        b.btnRegenerate.isEnabled = false
        busy = true
        b.tvCode.text = "// Analysing ${logs.size} requests…"
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { CS3CodeGenerator.generate(logs, name, author) }
            }
            busy = false
            val bb = _binding ?: return@launch
            bb.btnRegenerate.isEnabled = true
            result.onSuccess { show(it) }
                .onFailure { bb.tvCode.text = "// Generation failed: ${it.javaClass.simpleName}: ${it.message}" }
        }
    }

    private fun show(t: CS3Template) {
        template = t
        last = t
        val b = _binding ?: return
        if (b.etName.text.isNullOrBlank()) b.etName.hint = "Extension name (${t.providerName})"
        b.chipFiles.removeAllViews()
        // Notes first so the analysis is the first thing seen
        val ordered = t.files.sortedBy { if (it.name.endsWith(".md")) 0 else if (it.name.endsWith("Provider.kt")) 1 else 2 }
        ordered.forEachIndexed { i, f ->
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = if (f.name.endsWith(".md")) "Analysis" else f.name
                isCheckable = true
                setOnClickListener { select(f) }
            }
            b.chipFiles.addView(chip)
            if (i == 0) chip.isChecked = true
        }
        ordered.firstOrNull()?.let { select(it) }
    }

    private fun select(f: GeneratedFile) {
        selected = f
        val b = _binding ?: return
        b.tvPath.text = "${template?.providerName}/${f.path}"
        b.tvCode.text = CodeHighlighter.highlight(f.content, f.name)
        b.scroll.scrollTo(0, 0)
        b.btnCopy.text = if (f.name.endsWith(".md")) "Copy notes" else "Copy file"
    }

    private fun toast(msg: String) { Toast.makeText(context ?: return, msg, Toast.LENGTH_SHORT).show() }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val STATE_BUSY = "code_busy"

        /** What was generated last, for a screen that is built again. */
        private var last: CS3Template? = null

        /** Enter on a real keyboard comes as a key press, not as one of the on-screen keyboard's actions. */
        fun isEnter(actionId: Int, event: android.view.KeyEvent?): Boolean = actionId == EditorInfo.IME_NULL &&
            event != null && event.action == android.view.KeyEvent.ACTION_DOWN && (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
    }
}
