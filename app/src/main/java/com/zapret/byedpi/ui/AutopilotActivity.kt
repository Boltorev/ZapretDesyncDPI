package com.zapret.byedpi.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.EngineConfig
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.ReportCodec
import com.zapret.byedpi.core.ServiceReport
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.databinding.ActivityAutopilotBinding
import com.zapret.byedpi.service.AutopilotCheck
import com.zapret.byedpi.service.AutopilotDiagnosis
import com.zapret.byedpi.service.AutopilotEngine
import com.zapret.byedpi.service.AutopilotResult
import com.zapret.byedpi.service.VpnController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Экран Автопилота: диагностика сети, честная таблица по доменам и выбор
 * стратегии.
 *
 * Движок проверяет сеть/DNS напрямую, а сервисы (YouTube, Discord, X, Meta) —
 * через SOCKS текущего ciadpi по реальным доменам, после чего ставит диагноз
 * и предлагает стратегию. «Применить» ставит её первой в переборе, «Выбрать
 * пресет» включает ручной режим (авто-ротация off), «Сбросить» возвращает
 * автоматику.
 */
class AutopilotActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAutopilotBinding
    private lateinit var presetController: PresetController
    private var lastResult: AutopilotResult? = null
    private var running = false

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAutopilotBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnAutopilotBack.setOnClickListener { finish() }
        binding.btnAutopilotRun.setOnClickListener { runAutopilot() }
        if (intent?.getBooleanExtra("zapret_autorun", false) == true) {
            binding.root.post { runAutopilot() }
        }
        binding.btnAutopilotApply.setOnClickListener { applyRecommendation() }
        binding.btnAutopilotClear.setOnClickListener { clearForced() }
        binding.btnAutopilotDiagToggle.setOnClickListener {
            setDiagnosticsExpanded(!binding.tvAutopilotChecks.isVisible)
        }
        binding.btnAutopilotCheckCurrent.setOnClickListener {
            if (running) return@setOnClickListener
            lifecycleScope.launch { refreshCurrentPresetTable() }
        }
        presetController = PresetController(this) { updatePresetUi() }

        renderStored()
        observeRuntime()
    }

    /**
     * Кнопка «Применить» зависит от фазы VPN. После авто-применения VPN
     * перезапускается, и раньше кнопка оставалась выключенной до повторного
     * входа на экран. Теперь состояние обновляется по потоку.
     */
    private fun observeRuntime() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnRuntime.state.collect {
                    updateApplyEnabled()
                    updateForced()
                    updatePresetUi()
                    renderNetwork()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        LocaleManager.applyIfNeeded(this)
        renderNetwork()
        updateForced()
        updatePresetUi()
    }

    private fun runAutopilot() {
        if (running) return
        running = true
        binding.btnAutopilotRun.isEnabled = false
        binding.btnAutopilotApply.isEnabled = false
        binding.pbAutopilot.isVisible = true
        binding.tvAutopilotStatus.setText(R.string.autopilot_status_running)
        binding.tvAutopilotDiagnosis.text = ""
        binding.tvAutopilotRecommend.text = ""
        binding.tvAutopilotChecks.text = ""
        setDiagnosticsExpanded(false)
        binding.llAutopilotVerdicts.removeAllViews()
        binding.llAutopilotTables.removeAllViews()

        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AutopilotEngine.run(this@AutopilotActivity) { message ->
                        runOnUiThread {
                            if (!isFinishing) {
                                binding.tvAutopilotStatus.text = message
                            }
                        }
                    }
                }
                lastResult = result
                render(result)
                if (result.applied) {
                    Toast.makeText(
                        this@AutopilotActivity,
                        getString(
                            R.string.autopilot_applied_auto,
                            result.recommended ?: "Autopilot"
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
                if (result.restartRequested &&
                    VpnRuntime.state.value.phase == VpnPhase.RUNNING
                ) {
                    VpnController.restart(this@AutopilotActivity)
                    waitVpnRunning()
                    updateForced()
                    updatePresetUi()
                    updateApplyEnabled()
                    // Таблица должна показать уже НОВЫЙ пресет, а не старый.
                    refreshCurrentPresetTable()
                }
            } catch (t: Throwable) {
                binding.tvAutopilotStatus.text = t.message ?: t.javaClass.simpleName
                Toast.makeText(
                    this@AutopilotActivity,
                    t.message ?: t.javaClass.simpleName,
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                running = false
                binding.pbAutopilot.isVisible = false
                binding.btnAutopilotRun.isEnabled = true
                updateApplyEnabled()
            }
        }
    }

    private suspend fun waitVpnRunning() {
        withTimeoutOrNull(20_000L) {
            VpnRuntime.state.first { it.phase == VpnPhase.RUNNING }
        }
    }

    /**
     * Перепроверяет ТОЛЬКО текущий пресет и обновляет таблицу.
     *
     * Раньше после применения #N в таблице оставались результаты старого
     * PER_HOST_YT, и получалось «#7 рекомендован, а Discord 0/4».
     */
    private suspend fun refreshCurrentPresetTable() {
        binding.pbAutopilot.isVisible = true
        binding.tvAutopilotStatus.setText(R.string.autopilot_status_running)
        try {
            val services = AutopilotEngine.checkCurrentPreset(this) { message ->
                runOnUiThread {
                    if (!isFinishing) {
                        binding.tvAutopilotStatus.text = message
                    }
                }
            }
            if (services == null) {
                binding.tvAutopilotStatus.text = getString(R.string.autopilot_check_failed)
                return
            }
            renderServices(services)
            binding.tvAutopilotStatus.text = getString(R.string.autopilot_progress_done)
            renderNetwork()
        } catch (t: Throwable) {
            binding.tvAutopilotStatus.text = t.message ?: t.javaClass.simpleName
        } finally {
            binding.pbAutopilot.isVisible = false
        }
    }

    private fun render(result: AutopilotResult) {
        renderNetwork(result.network, result.activePreset)
        binding.tvAutopilotDiagnosis.text = diagnosisText(result.diagnosis)
        val recommendText = result.recommended?.let {
            getString(R.string.autopilot_recommend, it)
        }.orEmpty()
        val tuned = tunedDetail(result.checks, result.recommended)
        binding.tvAutopilotRecommend.text = if (tuned != null) {
            recommendText + "\n" + getString(R.string.autopilot_tuned, tuned)
        } else {
            recommendText
        }
        renderServices(result.services)
        binding.tvAutopilotChecks.text = result.checks.joinToString("\n") {
            "${if (it.ok) "✓" else "✗"} ${it.title}: ${it.detail}"
        }
        setDiagnosticsExpanded(isNetworkDiagnosis(result.diagnosis))
        binding.tvAutopilotStatus.text = getString(R.string.autopilot_progress_done)
        updateApplyEnabled()
        updateForced()
        updatePresetUi()
    }

    private fun renderServices(services: List<ServiceReport>) {
        ServiceTableView.renderVerdicts(binding.llAutopilotVerdicts, services)
        ServiceTableView.renderTables(binding.llAutopilotTables, services)
    }

    private fun renderStored() {
        val network = AutopilotStore.lastNetwork().ifBlank { "—" }
        renderNetwork(network, VpnRuntime.state.value.presetName)
        val diagnosis = AutopilotStore.lastDiagnosis()
        val parsed = if (diagnosis.isNotBlank()) {
            runCatching { AutopilotDiagnosis.valueOf(diagnosis) }.getOrNull()
        } else {
            null
        }
        if (parsed != null) {
            binding.tvAutopilotDiagnosis.text = diagnosisText(parsed)
        }
        val recommended = AutopilotStore.lastRecommended()
        binding.tvAutopilotRecommend.text = recommended?.let {
            getString(R.string.autopilot_recommend, it)
        }.orEmpty()
        binding.tvAutopilotChecks.text = AutopilotStore.lastChecks()
        setDiagnosticsExpanded(parsed != null && isNetworkDiagnosis(parsed))
        renderServices(ReportCodec.decode(AutopilotStore.lastRows()))
        val at = AutopilotStore.lastCheckedAt()
        if (at > 0L) {
            binding.tvAutopilotStatus.text = getString(
                R.string.autopilot_last_check,
                SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(at))
            )
        }
        updateApplyEnabled()
        updateForced()
        updatePresetUi()
    }

    private fun renderNetwork(network: String, activePreset: String) {
        val base = getString(R.string.autopilot_network, network.ifBlank { "—" })
        val presetLabel = if (activePreset == "AUTOPILOT_CUSTOM") {
            AutopilotStore.customLabel() ?: activePreset
        } else {
            activePreset
        }
        binding.tvAutopilotNetwork.text = if (presetLabel.isNotBlank()) {
            "$base · ${getString(R.string.autopilot_preset, presetLabel)}"
        } else {
            base
        }
    }

    private fun renderNetwork() {
        renderNetwork(AutopilotStore.lastNetwork().ifBlank { "—" }, VpnRuntime.state.value.presetName)
    }

    private fun updateApplyEnabled() {
        val fromRun = lastResult?.let {
            it.recommended != null &&
                (it.customOptions.isNotEmpty() || it.recommended != "AUTOPILOT_CUSTOM")
        } ?: false
        val storedCustom = AutopilotStore.hasValidCustom()
        val vpnRunning = VpnRuntime.state.value.phase == VpnPhase.RUNNING
        binding.btnAutopilotApply.isEnabled = (fromRun || storedCustom) && vpnRunning
    }

    private fun updateForced() {
        val forced = AutopilotStore.forcedStrategy()
        val label = if (forced == "AUTOPILOT_CUSTOM") {
            AutopilotStore.customLabel() ?: forced
        } else {
            forced
        }
        binding.tvAutopilotForced.text = if (label != null) {
            getString(R.string.autopilot_forced, label)
        } else {
            getString(R.string.autopilot_not_forced)
        }
    }

    private fun applyRecommendation() {
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) {
            Toast.makeText(this, R.string.autopilot_no_vpn, Toast.LENGTH_LONG).show()
            return
        }
        val result = lastResult
        val recommended = result?.recommended ?: AutopilotStore.lastRecommended()
        /*
         * После перезахода в экран lastResult == null. Раньше в этом случае
         * применялась только подпись ("Autopilot #5") без аргументов, и
         * служба запускала PER_HOST_YT. Теперь берём сохранённые аргументы
         * из AutopilotStore.
         */
        val freshCustom = result?.customOptions?.takeIf { it.isNotEmpty() }
        val storedCustom = AutopilotStore.customOptions()
            .takeIf { AutopilotStore.hasValidCustom() }
        val custom = freshCustom ?: storedCustom
        if (!custom.isNullOrEmpty()) {
            val label = recommended
                ?: AutopilotStore.customLabel()
                ?: "AUTOPILOT_CUSTOM"
            AutopilotStore.applyCustom(
                label,
                custom,
                AutopilotStore.customIndices()
            )
        } else if (recommended != null && isKnownPreset(recommended)) {
            AutopilotStore.setForcedStrategy(recommended)
            // Решение Автопилота — это автоматический режим, а не ручной.
            AutopilotStore.setManualPreset(null)
        } else {
            Toast.makeText(
                this,
                R.string.autopilot_preset_empty,
                Toast.LENGTH_LONG
            ).show()
            return
        }
        updateForced()
        updatePresetUi()
        Toast.makeText(this, R.string.autopilot_apply_done, Toast.LENGTH_LONG).show()
        lifecycleScope.launch {
            VpnController.restart(this@AutopilotActivity)
            waitVpnRunning()
            updateForced()
            updatePresetUi()
            updateApplyEnabled()
            refreshCurrentPresetTable()
        }
    }

    /** Это имя встроенного пресета, а не подпись кандидата? */
    private fun isKnownPreset(name: String): Boolean =
        name == "AUTOPILOT_CUSTOM" || EngineConfig.strategies().any { it.name == name }

    private fun clearForced() {
        if (AutopilotStore.isManual()) {
            // «Сбросить» в ручном режиме = вернуться к автоматике.
            presetController.resetToAuto()
            return
        }
        AutopilotStore.clearAll()
        updatePresetUi()
        updateForced()
        updateApplyEnabled()
        Toast.makeText(this, R.string.autopilot_clear_done, Toast.LENGTH_SHORT).show()
    }

    /**
     * В диагностике показываем выбранный пресет и режим. Сам выбор пресета —
     * на главном экране, здесь только отображение.
     */
    private fun updatePresetUi() {
        val manual = AutopilotStore.manualPreset()
        binding.tvAutopilotManual.text = if (manual != null) {
            getString(
                R.string.autopilot_preset_manual_active,
                presetController.displayName(manual)
            )
        } else {
            getString(R.string.autopilot_preset_auto_active)
        }
    }

    /**
     * Старый блок проверок (DNS/TCP/TLS/кандидаты) прячем в карточку.
     * При сетевых диагнозах раскрываем автоматически — там он и нужен.
     */
    private fun setDiagnosticsExpanded(expanded: Boolean) {
        binding.tvAutopilotChecks.isVisible = expanded
        binding.btnAutopilotDiagToggle.setText(
            if (expanded) R.string.autopilot_diag_hide else R.string.autopilot_diag_show
        )
    }

    private fun isNetworkDiagnosis(diagnosis: AutopilotDiagnosis): Boolean = when (diagnosis) {
        AutopilotDiagnosis.DNS,
        AutopilotDiagnosis.ROUTE,
        AutopilotDiagnosis.IP_BLOCK,
        AutopilotDiagnosis.SNI -> true
        else -> false
    }

    /**
     * Строка «Подобрано: ...» для рекомендации #N: таблица выше — это
     * текущий пресет, а не подобранный. Без этого получалось противоречие
     * «#7 рекомендован, но в таблице Discord 0/4» (лог 0.9.10).
     */
    private fun tunedDetail(checks: List<AutopilotCheck>, recommended: String?): String? {
        if (recommended?.startsWith("Autopilot #") != true) return null
        return checks.lastOrNull { it.title.startsWith("Autopilot #") }?.detail
    }

    private fun diagnosisText(diagnosis: AutopilotDiagnosis): String = getString(
        when (diagnosis) {
            AutopilotDiagnosis.VPN_OFF -> R.string.autopilot_diag_vpn_off
            AutopilotDiagnosis.DNS -> R.string.autopilot_diag_dns
            AutopilotDiagnosis.ROUTE -> R.string.autopilot_diag_route
            AutopilotDiagnosis.IP_BLOCK -> R.string.autopilot_diag_ip_block
            AutopilotDiagnosis.SNI -> R.string.autopilot_diag_sni
            AutopilotDiagnosis.STRATEGY -> R.string.autopilot_diag_strategy
            AutopilotDiagnosis.MEDIA -> R.string.autopilot_diag_media
            AutopilotDiagnosis.PARTIAL -> R.string.autopilot_diag_partial
            AutopilotDiagnosis.OK -> R.string.autopilot_diag_ok
            AutopilotDiagnosis.UNKNOWN -> R.string.autopilot_diag_unknown
        }
    )
}
