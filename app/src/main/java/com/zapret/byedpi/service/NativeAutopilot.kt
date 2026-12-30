package com.zapret.byedpi.service

import android.content.Context
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutoStateStore
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.NativeConfig
import com.zapret.byedpi.core.NativeEngine
import com.zapret.byedpi.core.NativeProbe
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.core.ProbeResult
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Нативный Автопилот для Android-тестирования.
 *
 * Работает поверх уже запущенного RustRoute: для каждой группы сервисов
 * проверяет текущий вариант, затем остальные варианты через локальный
 * SOCKS5, переключая стратегию через `nativeUpdateConfig` (hot-swap).
 * Найденные индексы сохраняются и применяются при следующих запусках.
 * В финальный конфиг добавляются fallbacks — движок продолжает
 * адаптироваться, даже если DPI изменится без перезапуска.
 */
object NativeAutopilot {
    private const val TAG = "AutoPilot"
    private const val GROUP_BUDGET_MS = 18_000L
    private const val TOTAL_BUDGET_MS = 75_000L
    private const val PROBE_TIMEOUT_MS = 2_200
    /** Не запускаем повторный скан по событию сразу после предыдущего. */
    private const val EVENT_RESCAN_COOLDOWN_MS = 90_000L

    data class Params(
        val presetName: String,
        val whitelist: List<String>,
        val blacklist: List<String>,
        val supercell: Map<String, List<String>>,
        val blockDot: Boolean,
        val indices: NativeConfig.VariantIndices
    )

    private val lock = Any()
    @Volatile
    private var running = false
    @Volatile
    private var cancelRequested = false
    @Volatile
    private var pending: Params? = null
    @Volatile
    private var lastParams: Params? = null
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var lastScanFinishedAt = 0L

    fun requestScan(
        context: Context,
        params: Params,
        reason: String = "start"
    ) {
        if (!AutoStateStore.enabled()) {
            AppLog.i(TAG, "автоподбор выключен в настройках")
            return
        }
        appContext = context.applicationContext
        synchronized(lock) {
            pending = params
            cancelRequested = false
            if (running) {
                AppLog.i(TAG, "запрошен повторный скан ($reason) после текущего")
                return
            }
            running = true
            Thread({ workerLoop() }, "native-autopilot").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun requestRescan(reason: String) {
        val params = lastParams ?: return
        val ctx = appContext ?: return
        if (!AutoStateStore.enabled()) return
        // Частые переключения Wi-Fi/соты не должны запускать сканы подряд:
        // во время скана движок перебирает варианты, и активные видео/сайты
        // на секунды получают нерабочую стратегию.
        if (running) {
            AppLog.i(TAG, "скан по событию ($reason) пропущен: скан уже идёт")
            return
        }
        val finished = lastScanFinishedAt
        if (finished > 0 && System.currentTimeMillis() - finished < EVENT_RESCAN_COOLDOWN_MS) {
            AppLog.i(TAG, "скан по событию ($reason) пропущен: пауза после предыдущего")
            return
        }
        AppLog.i(TAG, "скан вариантов по событию: $reason")
        requestScan(ctx, params, reason)
    }

    fun cancel() {
        cancelRequested = true
        synchronized(lock) {
            pending = null
        }
    }

    private fun workerLoop() {
        try {
            while (true) {
                val params = synchronized(lock) {
                    val next = pending
                    pending = null
                    next
                } ?: break
                if (cancelRequested) break
                lastParams = params
                // К повторному скану берём уже сохранённые индексы, а не
                // снимок с момента прошлого запуска VPN.
                scanOnce(params.copy(indices = AutoStateStore.indices()))
                lastScanFinishedAt = System.currentTimeMillis()
                val hasNext = synchronized(lock) {
                    if (pending == null || cancelRequested) {
                        running = false
                        false
                    } else {
                        true
                    }
                }
                if (!hasNext) return
            }
        } finally {
            synchronized(lock) {
                running = false
            }
        }
    }

    private data class GroupOutcome(
        val group: NativeConfig.Group,
        val index: Int,
        val passed: Int,
        val total: Int
    )

    /**
     * Сеть сейчас активно используется (видео, загрузки и т.п.)?
     * Во время скана Автопилот подменяет стратегию движка для проверки
     * вариантов, поэтому на занятой сети новые соединения могут на секунды
     * получить нерабочий вариант. В таком случае скан лучше отложить.
     */
    private fun networkBusy(): Boolean {
        return try {
            val rx1 = android.net.TrafficStats.getTotalRxBytes()
            val tx1 = android.net.TrafficStats.getTotalTxBytes()
            if (rx1 < 0 || tx1 < 0) return false
            Thread.sleep(1200)
            val rx2 = android.net.TrafficStats.getTotalRxBytes()
            val tx2 = android.net.TrafficStats.getTotalTxBytes()
            (rx2 - rx1) + (tx2 - tx1) > 100_000L
        } catch (_: Throwable) {
            false
        }
    }

    private fun scanOnce(params: Params) {
        val ctx = appContext ?: return
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) {
            AppLog.i(TAG, "VPN не RUNNING — скан пропущен")
            return
        }
        val network = NetworkDiagnostics.check(ctx)
        if (!network.ok) {
            AppLog.w(TAG, "сеть/DNS недоступны (${network.dns}), автоподбор пропущен")
            return
        }
        if (networkBusy()) {
            AppLog.i(TAG, "сеть занята — автоподбор отложен")
            return
        }
        AppLog.i(TAG, "старт: ${params.indices.describe()} сеть=${network.network}")
        var indices = params.indices
        val checks = mutableListOf<String>()
        val startedAt = System.currentTimeMillis()
        val totalDeadline = startedAt + TOTAL_BUDGET_MS
        var stoppedForTraffic = false
        try {
            for (group in NativeConfig.Group.entries) {
                if (cancelRequested || System.currentTimeMillis() > totalDeadline) break
                val count = NativeConfig.variantCount(group)
                val current = indices.get(group).mod(count)
                val order = listOf(current) + (0 until count).filter { it != current }
                val groupDeadline = minOf(
                    totalDeadline,
                    System.currentTimeMillis() + GROUP_BUDGET_MS
                )
                var bestIndex = current
                var bestPassed = -1
                var currentPassed = 0
                for ((position, candidate) in order.withIndex()) {
                    if (cancelRequested) break
                    if (System.currentTimeMillis() > groupDeadline && position > 0) {
                        AppLog.w(TAG, "${group.title}: бюджет группы исчерпан")
                        break
                    }
                    if (position > 0 && networkBusy()) {
                        AppLog.i(TAG, "${group.title}: сеть занята — скан остановлен")
                        stoppedForTraffic = true
                        break
                    }
                    val testIndices = indices.with(group, candidate)
                    // Проверка текущего варианта не должна менять поведение
                    // движка: оставляем fallbacks как в рабочем конфиге.
                    val cfg = buildConfig(
                        params,
                        testIndices,
                        autoFallbacks = candidate == current
                    )
                    if (NativeEngine.nativeUpdateConfig(cfg) != 0) {
                        AppLog.w(TAG, "${group.title} #${candidate + 1}: nativeUpdateConfig rc!=0")
                        continue
                    }
                    var passed = 0
                    var detail = ""
                    for (host in group.probes) {
                        var result = NativeProbe.probeHttps(host, timeoutMs = PROBE_TIMEOUT_MS)
                        if (!result.ok && !result.isServiceNeutral) {
                            Thread.sleep(120)
                            result = NativeProbe.probeHttps(host, timeoutMs = PROBE_TIMEOUT_MS)
                        }
                        if (result.ok) {
                            passed++
                        } else {
                            detail = "$host=${result.failure}${result.detail?.let { ": $it" } ?: ""}"
                            break
                        }
                    }
                    if (candidate == current) currentPassed = passed
                    AppLog.i(
                        TAG,
                        "${group.title} #${candidate + 1}/$count (${NativeConfig.variantLabel(group, candidate)}): " +
                            "$passed/${group.probes.size}" + if (detail.isNotEmpty()) " [$detail]" else ""
                    )
                    if (passed > bestPassed) {
                        bestPassed = passed
                        bestIndex = candidate
                    }
                    if (passed == group.probes.size) break
                }
                if (stoppedForTraffic) break
                if (bestPassed > 0) {
                    val finalIndex = if (bestPassed >= currentPassed) bestIndex else current
                    if (finalIndex != current) {
                        AppLog.i(
                            TAG,
                            "${group.title}: ${current + 1} -> ${finalIndex + 1} " +
                                "(${NativeConfig.variantLabel(group, finalIndex)})"
                        )
                    }
                    indices = indices.with(group, finalIndex)
                    checks += "${group.title}: #${finalIndex + 1}/$count " +
                        "(${NativeConfig.variantLabel(group, finalIndex)}) $bestPassed/${group.probes.size}"
                } else {
                    AppLog.w(TAG, "${group.title}: рабочий вариант не найден, оставлен #${current + 1}")
                    checks += "${group.title}: рабочий вариант не найден"
                }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "скан прерван: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            if (cancelRequested) {
                // Не оставляем движок на промежуточном тестовом варианте.
                val saved = AutoStateStore.indices()
                NativeEngine.nativeUpdateConfig(buildConfig(params.copy(indices = saved), saved, true))
                AppLog.i(TAG, "скан отменён, восстановлен конфиг ${saved.describe()}")
                return
            }
            AutoStateStore.save(indices)
            val finalCfg = buildConfig(params, indices, autoFallbacks = true)
            val rc = NativeEngine.nativeUpdateConfig(finalCfg)
            AppLog.i(TAG, "готово: ${indices.describe()} rc=$rc за ${System.currentTimeMillis() - startedAt} мс")
            AutopilotStore.save(
                diagnosis = "NATIVE_AUTO",
                recommended = if (params.presetName == NativeConfig.DEFAULT_PRESET) "PER_HOST_YT" else params.presetName,
                checks = checks.joinToString("\n"),
                network = network.network,
                rows = AutopilotStore.lastRows()
            )
        }
    }

    private fun buildConfig(
        params: Params,
        indices: NativeConfig.VariantIndices,
        autoFallbacks: Boolean
    ): String = NativeConfig.build(
        presetName = params.presetName,
        whitelist = params.whitelist,
        blacklist = params.blacklist,
        supercell = params.supercell,
        blockDot = params.blockDot,
        indices = indices,
        autoFallbacks = autoFallbacks
    )
}
