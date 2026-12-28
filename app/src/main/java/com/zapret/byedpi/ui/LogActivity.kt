package com.zapret.byedpi.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import com.google.android.material.chip.Chip
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.DiagnosticsReporter
import com.zapret.byedpi.core.LogEntry
import com.zapret.byedpi.core.LogLevel
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.core.StrategyChecker
import com.zapret.byedpi.core.ThemeManager
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.databinding.ActivityLogBinding
import com.zapret.byedpi.telegram.TelegramRuntime
import com.zapret.byedpi.util.LogExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogActivity : ZapretActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityLogBinding
    private val adapter = LogLineAdapter()

    private var allEntries: List<LogEntry> = emptyList()
    private var levelFilter: LogLevel? = null
    private var diagnostics: DiagnosticsReporter.Snapshot? = null
    private var diagnosticsRunning = false
    private var diagnosticsRefreshPending = false

    private var unseenNewEntries = false
    private var pendingNewEntries = false
    private var networkCallbackRegistered = false
    private var selectedTag: String? = null
    private var renderedTags: List<String> = emptyList()

    private val connectivityCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = requestDiagnosticsRefresh()
        override fun onLost(network: Network) = requestDiagnosticsRefresh()
        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) = requestDiagnosticsRefresh()
    }

    private val createLogFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                LogExporter.write(this@LogActivity, uri)
            }
            Toast.makeText(
                this@LogActivity,
                if (saved) R.string.log_export_success else R.string.log_export_error,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogBinding.inflate(layoutInflater)
        binding.bottomNav.selectedItemId = R.id.nav_logs
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnDownload.setOnClickListener {
            createLogFileLauncher.launch(LogExporter.suggestFileName())
        }
        binding.btnCopy.setOnClickListener { copyVisible() }
        binding.btnClear.setOnClickListener { confirmClear() }
        binding.btnDiagnosticsCheck.setOnClickListener { runDiagnostics() }
        binding.btnCopyDiagnostics.setOnClickListener { copyDiagnostics() }
        binding.btnCheckStrategy.setOnClickListener { runStrategyCheck() }
        binding.btnDiagnosticsDetails.setOnClickListener { showDiagnosticsDetails() }
        binding.btnShareLog.setOnClickListener { shareLog() }
        binding.btnNewLogs.setOnClickListener {
            unseenNewEntries = false
            updateNewLogsButton()
            val count = adapter.itemCount
            if (count > 0) binding.rvLog.smoothScrollToPosition(count - 1)
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            BottomNavNavigator.navigate(this, R.id.nav_logs, item.itemId)
            true
        }

        val levels = listOf(
            getString(R.string.log_level_all),
            getString(R.string.log_level_debug),
            getString(R.string.log_level_info),
            getString(R.string.log_level_warn),
            getString(R.string.log_level_error)
        )
        binding.spLevel.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            levels
        )
        binding.spLevel.setOnItemSelectedListener(
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>?,
                    view: android.view.View?,
                    position: Int,
                    id: Long
                ) {
                    levelFilter = when (position) {
                        1 -> LogLevel.DEBUG
                        2 -> LogLevel.INFO
                        3 -> LogLevel.WARN
                        4 -> LogLevel.ERROR
                        else -> null
                    }
                    render()
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
        )

        binding.etSearch.addTextChangedListener(
            object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = render()
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            }
        )

        binding.rvLog.layoutManager = LinearLayoutManager(this)
        binding.rvLog.adapter = adapter
        binding.rvLog.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (unseenNewEntries && !recyclerView.canScrollVertically(1)) {
                    unseenNewEntries = false
                    updateNewLogsButton()
                }
            }
        })

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AppLog.entries.collect { entries ->
                        val previous = allEntries
                        allEntries = entries
                        pendingNewEntries = entries.isNotEmpty() &&
                            previous.isNotEmpty() &&
                            (entries.size > previous.size ||
                                entries.lastOrNull() != previous.lastOrNull())
                        updateTagChips()
                        render()
                        pendingNewEntries = false
                    }
                }
                launch {
                    VpnRuntime.state
                        .map { it.phase }
                        .distinctUntilChanged()
                        .collect { runDiagnostics() }
                }
                launch {
                    TelegramRuntime.state
                        .map { Triple(it.phase, it.channel, it.probing) }
                        .distinctUntilChanged()
                        .collect { runDiagnostics() }
                }
            }
        }

        runDiagnostics()
    }

    override fun onStart() {
        super.onStart()
        registerConnectivityCallback()
    }

    override fun onStop() {
        super.onStop()
        unregisterConnectivityCallback()
    }

    override fun onResume() {
        super.onResume()
        binding.bottomNav.selectedItemId = R.id.nav_logs
        if (diagnostics != null) runDiagnostics()
    }

    private fun registerConnectivityCallback() {
        if (networkCallbackRegistered) return
        try {
            val manager = getSystemService(ConnectivityManager::class.java) ?: return
            manager.registerDefaultNetworkCallback(connectivityCallback)
            networkCallbackRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterConnectivityCallback() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        try {
            getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(connectivityCallback)
        } catch (_: Throwable) {
        }
    }

    private fun requestDiagnosticsRefresh() {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) runDiagnostics()
        }
    }

    private fun runDiagnostics() {
        if (diagnosticsRunning) {
            diagnosticsRefreshPending = true
            return
        }
        diagnosticsRunning = true
        binding.btnDiagnosticsCheck.isEnabled = false
        binding.tvDiagnosticsStatus.text = getString(R.string.diagnostics_running)
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val check = NetworkDiagnostics.check(this@LogActivity)
                DiagnosticsReporter.collect(this@LogActivity, check)
            }
            diagnosticsRunning = false
            diagnostics = snapshot
            if (!isFinishing && !isDestroyed) {
                binding.btnDiagnosticsCheck.isEnabled = true
                binding.btnCopyDiagnostics.isEnabled = true
                renderDiagnostics(snapshot)
                if (diagnosticsRefreshPending) {
                    diagnosticsRefreshPending = false
                    runDiagnostics()
                }
            } else {
                diagnosticsRefreshPending = false
            }
        }
    }

    private fun renderDiagnostics(snapshot: DiagnosticsReporter.Snapshot) {
        val colorAttr = when {
            !snapshot.ok && snapshot.statusTitle == "Есть проблема" -> R.attr.zpStateOff
            snapshot.warnings.isNotEmpty() || !snapshot.ok -> R.attr.zpStateBusy
            else -> R.attr.zpActiveText
        }
        val statusColor = ThemeManager.resolveColor(this, colorAttr)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(snapshot.checkedAt))
        binding.viewDiagnosticsDot.backgroundTintList = ColorStateList.valueOf(statusColor)
        binding.tvDiagnosticsStatus.text = getString(
            R.string.diagnostics_status_updated,
            snapshot.statusTitle,
            time
        )
        binding.tvDiagnosticsStatus.setTextColor(statusColor)
        binding.tvDiagnosticsSummary.text = snapshot.summary.joinToString("\n")
        if (snapshot.warnings.isEmpty()) {
            binding.tvDiagnosticsWarnings.visibility = View.GONE
        } else {
            binding.tvDiagnosticsWarnings.visibility = View.VISIBLE
            binding.tvDiagnosticsWarnings.text = snapshot.warnings.joinToString("\n") { "⚠ $it" }
        }
    }

    private fun copyDiagnostics() {
        val snapshot = diagnostics
        if (snapshot == null) {
            runDiagnostics()
            return
        }
        copyToClipboard(snapshot.details)
        Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("ZapretDesyncDPI diagnostics", text))
    }

    private fun runStrategyCheck() {
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) {
            Toast.makeText(this, R.string.strategy_check_need_vpn, Toast.LENGTH_LONG).show()
            return
        }
        binding.btnCheckStrategy.isEnabled = false
        binding.btnCheckStrategy.text = getString(R.string.strategy_check_running)
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { StrategyChecker.run() }
            if (isFinishing || isDestroyed) return@launch
            binding.btnCheckStrategy.isEnabled = true
            binding.btnCheckStrategy.text = getString(R.string.strategy_check_button)
            showStrategyReport(report)
        }
    }

    private fun formatStrategyReport(report: StrategyChecker.Report): String = buildString {
        appendLine(getString(R.string.strategy_report_preset, report.preset, report.engine))
        appendLine(
            getString(
                R.string.strategy_report_summary,
                report.rows.count { it.ok },
                report.rows.size,
                report.elapsedMs
            )
        )
        if (report.rows.isEmpty()) {
            appendLine()
            append(getString(R.string.strategy_report_empty))
            return@buildString
        }
        appendLine()
        for (row in report.rows) {
            val status = if (row.ok) {
                val http = row.httpCode?.let { getString(R.string.strategy_row_http, it) }
                    ?: getString(R.string.strategy_row_ok)
                "${getString(R.string.strategy_row_ok)} ($http, ${getString(R.string.strategy_row_ms, row.ms)})"
            } else {
                "${getString(R.string.strategy_row_fail)}: ${row.failure.orEmpty()} " +
                    "(${getString(R.string.strategy_row_ms, row.ms)})"
            }
            val ruleText = buildString {
                if (!row.rule.isNullOrBlank()) {
                    append(row.rule)
                    if (!row.primitives.isNullOrBlank()) append(' ').append(row.primitives)
                } else {
                    append(getString(R.string.strategy_rule_unknown))
                }
            }
            appendLine("• ${row.host} — $status · $ruleText")
        }
        setLength(length - 1)
    }

    private fun showStrategyReport(report: StrategyChecker.Report) {
        val text = formatStrategyReport(report)
        AlertDialog.Builder(this)
            .setTitle(R.string.strategy_report_title)
            .setMessage(text)
            .setNegativeButton(R.string.diagnostics_copy) { _, _ ->
                copyToClipboard(text)
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showDiagnosticsDetails() {
        val snapshot = diagnostics
        if (snapshot == null) {
            runDiagnostics()
            return
        }
        val density = resources.displayMetrics.density
        val padding = (16f * density).toInt()
        val text = TextView(this).apply {
            this.text = snapshot.details
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(padding, padding / 2, padding, padding / 2)
        }
        val scroll = ScrollView(this).apply { addView(text) }
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_title)
            .setView(scroll)
            .setNegativeButton(R.string.diagnostics_copy) { _, _ ->
                copyToClipboard(snapshot.details)
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun shareLog() {
        binding.btnShareLog.isEnabled = false
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    LogExporter.writeShareFile(this@LogActivity)
                } catch (t: Throwable) {
                    AppLog.w(TAG, "Не удалось подготовить лог для отправки: ${t.message}")
                    null
                }
            }
            binding.btnShareLog.isEnabled = true
            if (file == null) {
                Toast.makeText(this@LogActivity, R.string.diagnostics_share_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            try {
                val uri = FileProvider.getUriForFile(
                    this@LogActivity,
                    "$packageName.fileprovider",
                    file
                )
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "ZapretDesyncDPI — диагностический отчёт")
                    putExtra(
                        Intent.EXTRA_TEXT,
                        "Диагностический отчёт ZapretDesyncDPI во вложении."
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = ClipData.newUri(contentResolver, "ZapretDesyncDPI log", uri)
                }
                startActivity(Intent.createChooser(send, getString(R.string.diagnostics_share)))
            } catch (t: Throwable) {
                AppLog.w(TAG, "Не удалось открыть меню «Поделиться»: ${t.message}")
                Toast.makeText(this@LogActivity, R.string.diagnostics_share_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateTagChips() {
        val tags = allEntries.map { it.tag }.distinct().sorted()
        if (tags == renderedTags) return
        renderedTags = tags
        if (selectedTag != null && selectedTag !in tags) selectedTag = null
        binding.chipTags.removeAllViews()
        addTagChip(null, getString(R.string.log_tag_all))
        for (tag in tags) addTagChip(tag, tag)
    }

    private fun addTagChip(tag: String?, label: String) {
        val chip = Chip(this).apply {
            text = label
            isCheckable = true
            isChecked = tag == selectedTag
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    selectedTag = tag
                    render()
                }
            }
        }
        binding.chipTags.addView(chip)
    }

    private fun filteredEntries(): List<LogEntry> {
        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        return allEntries.asSequence()
            .filter { levelFilter == null || it.level == levelFilter }
            .filter { selectedTag == null || it.tag == selectedTag }
            .filter {
                query.isEmpty() ||
                    it.tag.lowercase().contains(query) ||
                    it.message.lowercase().contains(query)
            }
            .toList()
    }

    private fun render() {
        val filtered = filteredEntries()
        val wasAtBottom = !binding.rvLog.canScrollVertically(1)
        adapter.submit(
            filtered,
            binding.etSearch.text?.toString()?.trim().orEmpty()
        )
        binding.tvCount.text = getString(
            R.string.log_count,
            filtered.size,
            allEntries.size
        )
        if (wasAtBottom && filtered.isNotEmpty()) {
            binding.rvLog.scrollToPosition(filtered.size - 1)
        }
        if (wasAtBottom) {
            unseenNewEntries = false
        } else if (pendingNewEntries) {
            unseenNewEntries = true
        }
        updateNewLogsButton()
        binding.rvLog.post {
            if (unseenNewEntries && !binding.rvLog.canScrollVertically(1)) {
                unseenNewEntries = false
                updateNewLogsButton()
            }
        }
    }

    private fun updateNewLogsButton() {
        binding.btnNewLogs.visibility = if (unseenNewEntries) View.VISIBLE else View.GONE
    }

    private fun copyVisible() {
        val text = filteredEntries().joinToString("\n") { it.toDisplayLine() }
        if (text.isBlank()) {
            Toast.makeText(this, R.string.log_empty_filter, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("ZapretByeDPI log", text))
        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage(R.string.log_clear_confirm)
            .setPositiveButton(R.string.log_clear) { _, _ ->
                AppLog.clear()
                unseenNewEntries = false
                updateNewLogsButton()
                AppLog.i("LogActivity", "Журнал очищен")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val TAG = "LogActivity"
    }
}
