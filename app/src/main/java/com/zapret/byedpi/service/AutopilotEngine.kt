package com.zapret.byedpi.service

import android.content.Context
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.core.ReportCodec
import com.zapret.byedpi.core.ServiceId
import com.zapret.byedpi.core.ServiceReport
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class AutopilotDiagnosis {
    VPN_OFF,
    DNS,
    ROUTE,
    IP_BLOCK,
    SNI,
    STRATEGY,
    MEDIA,
    PARTIAL,
    OK,
    UNKNOWN
}

data class AutopilotCheck(
    val title: String,
    val ok: Boolean,
    val detail: String
)

data class AutopilotResult(
    val network: String,
    val diagnosis: AutopilotDiagnosis,
    val checks: List<AutopilotCheck>,
    val recommended: String?,
    val customOptions: List<String>,
    val activePreset: String,
    val profile: TrafficProfile?,
    val checkedAt: Long,
    /** Честная таблица по доменам: HTTP / TLS 1.2 / TLS 1.3 / RTT. */
    val services: List<ServiceReport> = emptyList(),
    /** Автопилот применил найденную стратегию сам (в auto-режиме). */
    val applied: Boolean = false,
    /**
     * Нужно перезапустить обход: либо применили новую стратегию, либо сняли
     * устаревшую кастомную и службе нужно пересобрать per-host.
     */
    val restartRequested: Boolean = false
)

/**
 * Автопилот: разбор трафика и синтез стратегии.
 *
 * Два слоя проверок, которые нельзя путать:
 *  1. [TrafficProfiler] — direct-пробы (напрямую, без ciadpi): что блокирует
 *     оператор. Используется только для диагноза (DNS / IP / SNI / ROUTE).
 *  2. [ServiceMatrix] — proxy-пробы через SOCKS текущего ciadpi с передачей
 *     имени хоста: именно они решают вердикт сервиса и оценку кандидата.
 *
 * Telegram в проверках Автопилота отсутствует: у прокси свой экран и своя
 * диагностика, к обходу DPI он не относится.
 */
object AutopilotEngine {

    suspend fun run(
        context: Context,
        onProgress: (String) -> Unit = {}
    ): AutopilotResult = withContext(Dispatchers.IO) {
        /*
         * На всё время диагностики блокируем авто-ротацию живой стратегии:
         * иначе таблица и проверка меряются на разных стратегиях, а
         * restartByeDpi убивает временный ciadpi (лог 0.9.6).
         */
        AutopilotRuntime.active = true
        try {
            runLocked(context, onProgress)
        } finally {
            AutopilotRuntime.active = false
        }
    }

    private suspend fun runLocked(
        context: Context,
        onProgress: (String) -> Unit
    ): AutopilotResult {
        /*
         * Если VPN ещё поднимается (занятый 1080 → служба выбирает другой
         * порт), все пробы по старому порту дают сплошной FAIL. Ждём
         * RUNNING, чтобы мерить уже живую сессию.
         */
        if (VpnRuntime.state.value.phase == VpnPhase.STARTING) {
            onProgress(context.getString(R.string.autopilot_progress_network))
            withTimeoutOrNull(25_000L) {
                VpnRuntime.state.first {
                    it.phase == VpnPhase.RUNNING || it.phase == VpnPhase.ERROR
                }
            }
        }
        onProgress(context.getString(R.string.autopilot_progress_network))
        val report = NetworkDiagnostics.check(context)
        val vpnRunning = VpnRuntime.state.value.phase == VpnPhase.RUNNING
        val checks = mutableListOf<AutopilotCheck>()

        checks += AutopilotCheck(
            "Сеть",
            report.network != "none",
            report.network
        )

        val profile = TrafficProfiler.run(context)
        checks += profile.checks
        val dnsOk = profile.dnsSystemOk

        val activePreset = VpnRuntime.state.value.presetName.let { name ->
            if (name == "AUTOPILOT_CUSTOM") {
                AutopilotStore.customLabel() ?: name
            } else {
                name
            }
        }

        if (!vpnRunning) {
            AutopilotStore.save(
                diagnosis = AutopilotDiagnosis.VPN_OFF.name,
                recommended = null,
                checks = checksText(checks),
                network = report.network,
                // Таблицу прошлой проверки не стираем: она остаётся полезной.
                rows = AutopilotStore.lastRows()
            )
            return AutopilotResult(
                network = report.network,
                diagnosis = AutopilotDiagnosis.VPN_OFF,
                checks = checks,
                recommended = null,
                customOptions = emptyList(),
                activePreset = activePreset,
                profile = profile,
                checkedAt = System.currentTimeMillis(),
                services = emptyList()
            )
        }

        onProgress(context.getString(R.string.autopilot_progress_services))
        val proxy = ByeDpiProcess(context)
        val reportService: (ServiceId) -> Unit = { id ->
            onProgress(
                context.getString(
                    R.string.autopilot_progress_service,
                    serviceTitle(context, id)
                )
            )
        }
        var matrix = ServiceMatrix.run(proxy, MatrixProfile.FULL, reportService)
        /*
         * В логе 0.9.12 проверка попала в просадку сети: все пробы упали по
         * таймауту, хотя приложения работали. Один повтор отделяет реальную
         * блокировку от временного сбоя.
         */
        if (matrix.reports.none { it.works }) {
            AppLog.w("Autopilot", "Все сервисы FAIL — повтор проверки через 1.5 с")
            delay(1_500L)
            matrix = ServiceMatrix.run(proxy, MatrixProfile.FULL, reportService)
        }
        val services = matrix.reports
        for (service in services) {
            AppLog.i(
                "Autopilot",
                "${service.id.logName}: ${service.verdict} " +
                    "(критичные ${service.criticalPassed}/${service.criticalTotal}, " +
                    "инфо ${service.infoPassed}/${service.infoTotal})"
            )
            // Каждую упавшую строку — в журнал: по нему видно, какой именно
            // домен не пустил оператор, не дожидаясь экспорта отчёта.
            for (row in service.rows.filter { !it.passed }) {
                AppLog.w(
                    "Autopilot",
                    "${service.id.logName} ${row.domain}: " +
                        "http=${row.http.status.name}" +
                        (row.http.httpCode?.let { "($it)" } ?: "") +
                        " tls12=${row.tls12.status.name}" +
                        " tls13=${row.tls13.status.name}" +
                        " rtt=${row.http.rttMs?.let { "$it ms" } ?: "-"}"
                )
            }
        }

        val youtube = services.firstOrNull { it.id == ServiceId.YOUTUBE }
        val ytWorks = youtube?.works == true
        val ytMediaFailed = youtube?.rows?.any { it.mediaHint && !it.passed } == true
        val allWork = services.isNotEmpty() && services.all { it.works }

        /*
         * Кастомная стратегия от старой версии (0.9.1 и раньше) не содержит
         * Meta-групп, а media-вариант там мог быть `-q 1`, ломающий видео.
         * Снимаем её сразу: ниже либо найдём и применим новую, либо служба
         * пересоберёт per-host стратегию при следующем старте.
         */
        val staleCustom = AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" &&
            !AutopilotStore.hasValidCustom()
        if (staleCustom) {
            AppLog.w(
                "Autopilot",
                "Кастомная стратегия устарела (v${AutopilotStore.customVersion()}), " +
                    "пересобираю per-host"
            )
            AutopilotStore.clearForcedStrategy()
        }

        val directTlsOk = profile.tlsSniOk || profile.tlsNoSniOk
        val diagnosis = when {
            !dnsOk -> AutopilotDiagnosis.DNS
            profile.directValid && !profile.tcpOk -> AutopilotDiagnosis.IP_BLOCK
            // TCP идёт, а TLS не проходит ни с SNI, ни без SNI — это
            // прозрачная блокировка TLS. Раньше такой случай падал в UNKNOWN
            // и Автопилот не запускал перебор (лог 0.9.3).
            profile.directValid && profile.tcpOk && !directTlsOk ->
                AutopilotDiagnosis.STRATEGY
            profile.directValid && !profile.tlsSniOk && profile.tlsNoSniOk ->
                AutopilotDiagnosis.SNI
            matrix.networkProblem -> AutopilotDiagnosis.ROUTE
            allWork && ytMediaFailed -> AutopilotDiagnosis.MEDIA
            allWork -> AutopilotDiagnosis.OK
            ytWorks -> AutopilotDiagnosis.PARTIAL
            services.any { !it.works } -> AutopilotDiagnosis.STRATEGY
            else -> AutopilotDiagnosis.UNKNOWN
        }
        AppLog.i("Autopilot", "Диагноз: ${diagnosis.name}")

        /*
         * Перебор запускаем всегда, когда есть хоть одна непройденная строка,
         * а не только при «удобном» диагнозе. Иначе UNKNOWN оставлял
         * пользователя без рекомендации.
         */
        val needsTuning = services.any { service ->
            service.rows.any { row -> !row.passed }
        }
        val evaluation = if (needsTuning) {
            AutopilotEvaluator.evaluate(context, diagnosis, services, onProgress)
        } else {
            null
        }
        if (evaluation != null) {
            checks += evaluation.checks
        }
        val evaluatedBest = evaluation?.best
        val synth = evaluatedBest ?: if (evaluation == null) {
            AutopilotSynthesizer.synthesize(context, diagnosis, activePreset)
        } else {
            null
        }
        val recommended = when {
            synth != null -> synth.label
            // Перебор не нашёл лучше текущего — честно рекомендуем оставить базу.
            evaluation != null -> activePreset
            diagnosis == AutopilotDiagnosis.ROUTE -> "OOB3"
            else -> null
        }
        val customOptions = synth?.options ?: emptyList()

        /*
         * Применяем, если evaluator признал кандидата стоящим: лучше базы
         * или равный счёт с изменённой media-группой (split не тянет видео,
         * tlsrec может). Если кандидат хуже — best == null и остаёмся на базе.
         */
        val baselineScore = services.count { it.works }
        val applied = evaluation != null && evaluatedBest != null &&
            !AutopilotStore.isManual()
        if (applied && synth != null) {
            AutopilotStore.applyCustom(
                synth.label,
                synth.options,
                evaluation?.indices?.describe()
            )
            AppLog.i(
                "Autopilot",
                "Применено автоматически: ${synth.label} " +
                    "(${evaluation?.indices?.describe()}, " +
                    "${evaluation?.finalScore}/4, было $baselineScore/4)"
            )
        } else if (evaluation != null && evaluatedBest == null) {
            AppLog.i(
                "Autopilot",
                "Подобранный вариант не лучше текущего ($baselineScore/4): " +
                    "оставляем $activePreset"
            )
        } else if (evaluation != null && synth != null && AutopilotStore.isManual()) {
            AppLog.i(
                "Autopilot",
                "Ручной режим: ${synth.label} только рекомендован, не применяется"
            )
        }

        AutopilotStore.save(
            diagnosis = diagnosis.name,
            recommended = recommended,
            checks = checksText(checks),
            network = report.network,
            rows = ReportCodec.encode(services)
        )

        onProgress(context.getString(R.string.autopilot_progress_done))
        return AutopilotResult(
            network = report.network,
            diagnosis = diagnosis,
            checks = checks,
            recommended = recommended,
            customOptions = customOptions,
            activePreset = activePreset,
            profile = profile,
            checkedAt = System.currentTimeMillis(),
            services = services,
            applied = applied,
            restartRequested = applied || staleCustom
        )
    }

    /**
     * Проверяет только текущий (уже применённый) пресет и обновляет таблицу.
     * Без перебора: нужно, чтобы после «Применить» таблица показывала
     * результаты новой стратегии, а не старой.
     */
    suspend fun checkCurrentPreset(
        context: Context,
        onProgress: (String) -> Unit = {}
    ): List<ServiceReport>? = withContext(Dispatchers.IO) {
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) return@withContext null
        AutopilotRuntime.active = true
        try {
            suspend fun runOnce(): List<ServiceReport> {
                onProgress(context.getString(R.string.autopilot_progress_services))
                val proxy = ByeDpiProcess(context)
                return ServiceMatrix.run(proxy, MatrixProfile.FULL) { id ->
                    onProgress(
                        context.getString(
                            R.string.autopilot_progress_service,
                            serviceTitle(context, id)
                        )
                    )
                }.reports
            }

            var reports = runOnce()
            /*
             * Все красные при живых приложениях — обычно не «пресет плохой»,
             * а временная просадка сети/ciadpi: в логе 0.9.12 все пробы
             * падали по 3-секундному таймауту. Повторяем один раз и не
             * затираем прошлую нормальную таблицу.
             */
            if (reports.none { it.works }) {
                AppLog.w("Autopilot", "Проверка пресета: все FAIL, повтор через 1.5 с")
                delay(1_500L)
                reports = runOnce()
            }
            if (reports.none { it.works }) {
                AppLog.w("Autopilot", "Проверка пресета не удалась: сеть/ciadpi нестабильны")
                return@withContext null
            }
            AutopilotStore.saveRows(ReportCodec.encode(reports))
            reports
        } finally {
            AutopilotRuntime.active = false
        }
    }

    private fun serviceTitle(context: Context, id: ServiceId): String =
        context.getString(
            when (id) {
                ServiceId.YOUTUBE -> R.string.autopilot_service_youtube
                ServiceId.DISCORD -> R.string.autopilot_service_discord
                ServiceId.X -> R.string.autopilot_service_x
                ServiceId.META -> R.string.autopilot_service_meta
            }
        )

    private fun checksText(checks: List<AutopilotCheck>): String =
        checks.joinToString("\n") { "${if (it.ok) "✓" else "✗"} ${it.title}: ${it.detail}" }
}
