package com.zapret.byedpi.service

import android.content.Context
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutoStateStore
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.CellKind
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.EngineConfig
import com.zapret.byedpi.core.ProbeCell
import com.zapret.byedpi.core.ProbeStatus
import com.zapret.byedpi.core.ServiceId
import com.zapret.byedpi.core.ServiceReport
import com.zapret.byedpi.telegram.TelegramPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket

/**
 * Живой подбор стратегии по группам.
 *
 * Раньше перебирались только целые комбинации («Autopilot #1..#6»), и одна
 * плохая группа портила весь кандидат: в логе 0.9.3 YouTube API проходил,
 * а Discord с `-q 1` не открывался вообще — и Автопилот не мог это починить.
 *
 * Теперь каждая per-host группа подбирается независимо, ровно как устроен
 * EngineConfig:
 *   YouTube API (youtubei/www/m), YouTube media (googlevideo),
 *   Discord, X API, X media, Meta.
 * Для каждой группы поднимается временный ciadpi на свободном порту,
 * проверяются только её критичные хосты, затем из найденных индексов
 * собирается один `hostRoutedStrategy`.
 *
 * Вердикт сервиса считается пройденным, когда все его критичные домены
 * ответили по HTTPS. Media YouTube проверяется отдельно по информационному
 * redirector: он не решает вердикт, но отсекает варианты вроде `-q 1`,
 * которые на длинном ClientHello googlevideo дают «бесконечную загрузку».
 */
object AutopilotEvaluator {

    /** YouTube / Discord / X / Meta. */
    private const val SERVICE_TOTAL = 4

    /** Общий бюджет поиска: дальше оставляем лучшее, что нашли. */
    private const val BUDGET_MS = 110_000L

    /** Бюджет на одну группу, чтобы Meta не съела всё время. */
    private const val GROUP_BUDGET_MS = 25_000L

    private const val VARIANT_TIMEOUT_MS = 3_000
    private const val SOCKS_READY_MS = 3_000L

    data class GroupIndices(
        val media: Int,
        val api: Int,
        val discord: Int,
        val x: Int,
        val xMedia: Int,
        val meta: Int
    ) {
        fun describe(): String = "ym=$media yt=$api dc=$discord x=$x xm=$xMedia meta=$meta"
    }

    data class CandidateResult(
        val label: String,
        val options: List<String>,
        val score: Int,
        val total: Int,
        val detail: String,
        val indices: String
    )

    data class Evaluation(
        val best: AutopilotSynthesizer.Synthesis?,
        val results: List<CandidateResult>,
        val checks: List<AutopilotCheck>,
        val indices: GroupIndices,
        val baselineIndices: GroupIndices,
        val baselineScore: Int,
        val finalScore: Int,
        val changed: Boolean
    )

    suspend fun evaluate(
        context: Context,
        diagnosis: AutopilotDiagnosis,
        baseline: List<ServiceReport>,
        onProgress: (String) -> Unit
    ): Evaluation? = withContext(Dispatchers.IO) {
        // Если приложение включено в VPN, временный ciadpi пойдёт через
        // активный туннель — такие пробы бессмысленны.
        if (TelegramPrefs.viaBypass()) return@withContext null

        val deadline = System.currentTimeMillis() + BUDGET_MS
        val userHosts = DomainStore.load(context)

        fun indicesFromAutoState(): GroupIndices = GroupIndices(
            media = AutoStateStore.load("ym").index,
            api = AutoStateStore.load("yt").index,
            discord = AutoStateStore.load("dc").index,
            x = AutoStateStore.load("x").index,
            xMedia = AutoStateStore.load("xm").index,
            meta = 0
        )

        /*
         * Если сейчас активна кастомная стратегия, перебор начинается с её
         * индексов, а не с AutoState базового пресета. Иначе baseline-таблица
         * и собранная стратегия меряются на разных наборах групп
         * (лог 0.9.8: yt=2/dc=0/x=3/xm=4 против yt=0/dc=2/x=0/xm=0
         * у живой Autopilot #5), и проверка даёт 0/4.
         */
        val customActive = AutopilotStore.hasValidCustom() &&
            (AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" ||
                AutopilotStore.manualPreset() == "AUTOPILOT_CUSTOM")
        val baselineIndices = if (customActive) {
            parseIndices(AutopilotStore.customIndices()) ?: indicesFromAutoState()
        } else {
            indicesFromAutoState()
        }
        var indices = baselineIndices

        fun strategy(current: GroupIndices): EngineConfig.Strategy =
            EngineConfig.hostRoutedStrategy(
                mediaIndex = current.media,
                apiIndex = current.api,
                discordIndex = current.discord,
                xIndex = current.x,
                xMediaIndex = current.xMedia,
                metaIndex = current.meta,
                userHosts = userHosts
            )

        val checks = mutableListOf<AutopilotCheck>()
        /** Итог перебора по группам: true — найден вариант, прошедший все хосты. */
        val groupOk = mutableMapOf<String, Boolean>()

        fun reportOf(id: ServiceId): ServiceReport? =
            baseline.firstOrNull { it.id == id }

        fun anyFailed(id: ServiceId): Boolean =
            reportOf(id)?.rows?.any { !it.passed } ?: true

        fun criticalFailed(id: ServiceId): Boolean {
            val report = reportOf(id) ?: return true
            return report.criticalPassed < report.criticalTotal
        }

        // --- YouTube ------------------------------------------------------
        if (criticalFailed(ServiceId.YOUTUBE)) {
            val hosts = ServiceMatrix.criticalDomains(ServiceId.YOUTUBE)
            val found = searchGroup(
                context, "YouTube API", indices.api,
                EngineConfig.apiVariantCount, hosts, deadline, onProgress
            ) { idx -> strategy(indices.copy(api = idx)) }
            if (found?.full == true) {
                checks += variantCheck("YouTube API", found.index, indices.api, EngineConfig.apiVariantCount)
                groupOk["YouTube API"] = true
                indices = indices.copy(api = found.index)
            } else {
                groupOk["YouTube API"] = false
                checks += AutopilotCheck("YouTube API", false, "рабочий вариант не найден")
            }
        }
        if (anyFailed(ServiceId.YOUTUBE)) {
            /*
             * Реальный media-хост берём из недавнего ciadpi.log: там видны
             * `resolve: rr2---sn-....googlevideo.com` — именно те CDN, с
             * которых грузится видео. redirector врёт и часто не отвечает.
             */
            val mediaHosts = recentGooglevideoHosts(context)
                .ifEmpty { listOf(ServiceMatrix.MEDIA_PROBE) }
            AppLog.i("Autopilot", "YouTube media: проверяю ${mediaHosts.joinToString()}")
            val found = searchGroup(
                context, "YouTube media", indices.media,
                EngineConfig.mediaVariantCount, mediaHosts,
                deadline, onProgress, kind = CellKind.TLS13
            ) { idx -> strategy(indices.copy(media = idx)) }
            if (found?.full == true) {
                checks += variantCheck("YouTube media", found.index, indices.media, EngineConfig.mediaVariantCount)
                groupOk["YouTube media"] = true
                indices = indices.copy(media = found.index)
            } else {
                /*
                 * tlsrec по TCP на этой сети не получает ответа от сервера
                 * (`close ... recv: 0` в логе 0.9.14), а split получал.
                 * Поэтому fallback — split; UDP отключает -U в службе.
                 */
                AppLog.w("Autopilot", "YouTube media: вариант не найден, оставлен split")
                checks += AutopilotCheck("YouTube media", false, "не найден, split")
                groupOk["YouTube media"] = false
                indices = indices.copy(media = 0)
            }
        }

        // --- Discord ------------------------------------------------------
        if (anyFailed(ServiceId.DISCORD)) {
            val hosts = ServiceMatrix.criticalDomains(ServiceId.DISCORD)
            val found = searchGroup(
                context, "Discord", indices.discord,
                EngineConfig.discordVariantCount, hosts, deadline, onProgress
            ) { idx -> strategy(indices.copy(discord = idx)) }
            if (found?.full == true) {
                checks += variantCheck("Discord", found.index, indices.discord, EngineConfig.discordVariantCount)
                groupOk["Discord"] = true
                indices = indices.copy(discord = found.index)
            } else {
                groupOk["Discord"] = false
                checks += AutopilotCheck("Discord", false, "рабочий вариант не найден")
            }
        }

        // --- X: API и медиа — разные группы --------------------------------
        val xReport = reportOf(ServiceId.X)
        val xApiSearchHosts = listOf(
            "api.x.com", "x.com", "twitter.com", "video.x.com", "t.co"
        )
        val xMediaSearchHosts = listOf("pbs.twimg.com", "abs.twimg.com")
        fun xHostPassed(domain: String): Boolean =
            xReport?.rows?.firstOrNull { it.domain == domain }?.passed == true
        val xApiFailed = xApiSearchHosts.any { !xHostPassed(it) }
        val xMediaFailed = xMediaSearchHosts.any { !xHostPassed(it) }
        if (xApiFailed) {
            val found = searchGroup(
                context, "X API", indices.x, EngineConfig.xVariantCount,
                xApiSearchHosts, deadline, onProgress
            ) { idx -> strategy(indices.copy(x = idx)) }
            if (found?.full == true) {
                checks += variantCheck("X API", found.index, indices.x, EngineConfig.xVariantCount)
                groupOk["X API"] = true
                indices = indices.copy(x = found.index)
            } else {
                groupOk["X API"] = false
                checks += AutopilotCheck("X API", false, "рабочий вариант не найден")
            }
        }
        if (xMediaFailed) {
            val found = searchGroup(
                context, "X media", indices.xMedia, EngineConfig.xMediaVariantCount,
                xMediaSearchHosts, deadline, onProgress
            ) { idx -> strategy(indices.copy(xMedia = idx)) }
            if (found?.full == true) {
                checks += variantCheck("X media", found.index, indices.xMedia, EngineConfig.xMediaVariantCount)
                groupOk["X media"] = true
                indices = indices.copy(xMedia = found.index)
            } else {
                groupOk["X media"] = false
                checks += AutopilotCheck("X media", false, "рабочий вариант не найден")
            }
        }

        // --- Meta ---------------------------------------------------------
        if (anyFailed(ServiceId.META)) {
            val hosts = ServiceMatrix.criticalDomains(ServiceId.META)
            val found = searchGroup(
                context, "Meta", indices.meta,
                EngineConfig.metaVariantCount, hosts, deadline, onProgress
            ) { idx -> strategy(indices.copy(meta = idx)) }
            if (found?.full == true) {
                checks += variantCheck("Meta", found.index, indices.meta, EngineConfig.metaVariantCount)
                groupOk["Meta"] = true
                indices = indices.copy(meta = found.index)
            } else {
                groupOk["Meta"] = false
                checks += AutopilotCheck("Meta", false, "рабочий вариант не найден")
            }
        }

        // --- Итог: считаем по группам, а не по одной хрупкой проверке ------
        val finalStrategy = strategy(indices)
        val baselineScore = baseline.count { it.works }

        fun baseGroup(id: ServiceId, hosts: List<String>): Boolean =
            reportOf(id)?.rows?.filter { it.domain in hosts }?.all { it.passed } == true

        val ytHosts = ServiceMatrix.criticalDomains(ServiceId.YOUTUBE)
        val ytOk = groupOk["YouTube API"] == true ||
            (indices.api == baselineIndices.api && baseGroup(ServiceId.YOUTUBE, ytHosts))
        val dcHosts = ServiceMatrix.criticalDomains(ServiceId.DISCORD)
        val dcOk = groupOk["Discord"] == true ||
            (indices.discord == baselineIndices.discord && baseGroup(ServiceId.DISCORD, dcHosts))
        val xApiOk = groupOk["X API"] == true ||
            (indices.x == baselineIndices.x && baseGroup(ServiceId.X, xApiSearchHosts))
        val xMediaOk = groupOk["X media"] == true ||
            (indices.xMedia == baselineIndices.xMedia && baseGroup(ServiceId.X, xMediaSearchHosts))
        val xOk = xApiOk && xMediaOk
        val metaHosts = ServiceMatrix.criticalDomains(ServiceId.META)
        val metaOk = groupOk["Meta"] == true ||
            (indices.meta == baselineIndices.meta && baseGroup(ServiceId.META, metaHosts))

        val finalScore = listOf(ytOk, dcOk, xOk, metaOk).count { it }
        val changed = indices != baselineIndices
        val label = "Autopilot #${AutopilotStore.attempt() + 1}"
        val detail = buildString {
            append("YT ").append(if (ytOk) "✓" else "✗")
            append(" · DC ").append(if (dcOk) "✓" else "✗")
            append(" · X ").append(if (xOk) "✓" else "✗")
            append(" · Meta ").append(if (metaOk) "✓" else "✗")
            append(" (").append(finalScore).append("/").append(SERVICE_TOTAL).append(") · ")
            append(indices.describe())
        }

        AppLog.i(
            "Autopilot",
            "Итог подбора: $detail " +
                "(${if (changed) "изменён" else "без изменений"}, " +
                "было $baselineScore/$SERVICE_TOTAL)"
        )

        /*
         * Кандидат отдаём, если он лучше текущего ИЛИ если изменилась только
         * media-группа при том же счёте: видео на split не тянет, а tlsrec
         * может — это не ухудшает остальные сервисы.
         */
        val mediaChanged = indices.media != baselineIndices.media
        val worthApplying = finalScore > baselineScore ||
            (mediaChanged && finalScore == baselineScore)
        checks += AutopilotCheck(
            label,
            worthApplying,
            if (worthApplying) {
                detail
            } else {
                "оставить текущий пресет ($baselineScore/$SERVICE_TOTAL) · $detail"
            }
        )
        val best = if (worthApplying) {
            AutopilotStore.setAttempt(AutopilotStore.attempt() + 1)
            AutopilotSynthesizer.Synthesis(label, finalStrategy.options)
        } else {
            null
        }

        Evaluation(
            best = best,
            results = listOf(
                CandidateResult(
                    label = label,
                    options = finalStrategy.options,
                    score = finalScore,
                    total = SERVICE_TOTAL,
                    detail = detail,
                    indices = indices.describe()
                )
            ),
            checks = checks,
            indices = indices,
            baselineIndices = baselineIndices,
            baselineScore = baselineScore,
            finalScore = finalScore,
            changed = changed
        )
    }

    private fun variantCheck(
        title: String,
        found: Int,
        previous: Int,
        count: Int
    ): AutopilotCheck = AutopilotCheck(
        title,
        true,
        if (found == previous) {
            "вариант ${found + 1}/$count (оставлен)"
        } else {
            "вариант ${previous + 1} -> ${found + 1} из $count"
        }
    )

    /**
     * Перебор вариантов одной группы.
     *
     * Порядок: сначала текущий индекс, потом остальные. `full = true` —
     * вариант прошёл все хосты; `full = false` — лучший частичный (его
     * индекс не применяем, чтобы не ухудшить рабочую группу).
     */
    private data class SearchOutcome(val index: Int, val full: Boolean)

    private suspend fun searchGroup(
        context: Context,
        title: String,
        current: Int,
        count: Int,
        hosts: List<String>,
        deadline: Long,
        onProgress: (String) -> Unit,
        kind: CellKind = CellKind.HTTP,
        build: (Int) -> EngineConfig.Strategy
    ): SearchOutcome? {
        val order = (listOf(current.mod(count)) + (0 until count)).distinct()
        val effectiveDeadline = minOf(deadline, System.currentTimeMillis() + GROUP_BUDGET_MS)
        var bestIndex: Int? = null
        var bestPassed = 0
        for (index in order) {
            if (System.currentTimeMillis() > effectiveDeadline) {
                AppLog.w("Autopilot", "$title: бюджет группы исчерпан")
                break
            }
            onProgress(
                context.getString(
                    R.string.autopilot_progress_testing,
                    "$title ${index + 1}/$count"
                )
            )
            val passed = runVariant(context, build(index), hosts, kind) ?: continue
            AppLog.i("Autopilot", "$title #${index + 1}/$count: $passed/${hosts.size}")
            if (passed > bestPassed) {
                bestPassed = passed
                bestIndex = index
            }
            if (passed == hosts.size) return SearchOutcome(index, true)
        }
        return bestIndex?.let { SearchOutcome(it, false) }
    }

    /** Поднимает временный ciadpi и считает, сколько хостов ответили по HTTPS. */
    private suspend fun runVariant(
        context: Context,
        strategy: EngineConfig.Strategy,
        hosts: List<String>,
        kind: CellKind = CellKind.HTTP
    ): Int? {
        val port = freePort()
        // Пока временный ciadpi жив, StaleProcesses не должен его убивать.
        AutopilotRuntime.registerTempPort(port)
        val process = ByeDpiProcess(context, port)
        var launched = false
        return try {
            process.start(
                EngineConfig.byedpiArgs(
                    strategy = strategy,
                    protectPath = null,
                    quicFakePath = null,
                    socksPort = port
                )
            )
            launched = true
            if (!process.awaitSocksReady(SOCKS_READY_MS)) {
                AppLog.w(
                    "Autopilot",
                    "вариант ${strategy.name}: SOCKS не открылся — ${process.failureSummary()}"
                )
                return null
            }
            var passed = 0
            for (host in hosts) {
                if (probe(process, host, kind)) {
                    passed++
                } else {
                    // Для перебора достаточно знать, что вариант не прошёл
                    // все хосты: дальше его проверять бессмысленно и долго.
                    break
                }
            }
            passed
        } catch (t: Throwable) {
            AppLog.w("Autopilot", "вариант ${strategy.name}: ${t.message}")
            null
        } finally {
            if (launched) {
                try {
                    process.stop()
                } catch (_: Throwable) {
                }
            }
            AutopilotRuntime.unregisterTempPort(port)
        }
    }

    /**
     * Проверка собранной стратегии по критичным доменам всех сервисов.
     * Возвращает карту «сервис -> прошёл», null — если ciadpi не поднялся.
     */
    private suspend fun verify(
        context: Context,
        strategy: EngineConfig.Strategy
    ): Map<ServiceId, Boolean>? {
        val port = freePort()
        AutopilotRuntime.registerTempPort(port)
        val process = ByeDpiProcess(context, port)
        var launched = false
        return try {
            process.start(
                EngineConfig.byedpiArgs(
                    strategy = strategy,
                    protectPath = null,
                    quicFakePath = null,
                    socksPort = port
                )
            )
            launched = true
            if (!process.awaitSocksReady(SOCKS_READY_MS)) {
                AppLog.w("Autopilot", "проверка: SOCKS не открылся — ${process.failureSummary()}")
                return null
            }
            val result = linkedMapOf<ServiceId, Boolean>()
            for (id in ServiceId.entries) {
                var all = true
                for (host in ServiceMatrix.criticalDomains(id)) {
                    if (!probe(process, host, CellKind.HTTP)) {
                        all = false
                        break
                    }
                }
                result[id] = all
            }
            result
        } catch (t: Throwable) {
            AppLog.w("Autopilot", "проверка собранной стратегии: ${t.message}")
            null
        } finally {
            if (launched) {
                try {
                    process.stop()
                } catch (_: Throwable) {
                }
            }
            AutopilotRuntime.unregisterTempPort(port)
        }
    }

    /** Проба с одним повтором: одиночный таймаут — ещё не провал. */
    private suspend fun probe(
        process: ByeDpiProcess,
        host: String,
        kind: CellKind
    ): Boolean {
        var cell: ProbeCell = process.probeCell(host, kind, VARIANT_TIMEOUT_MS)
        if (!cell.ok && cell.status != ProbeStatus.UNSUP) {
            delay(200)
            cell = process.probeCell(host, kind, VARIANT_TIMEOUT_MS)
        }
        return cell.ok
    }

    /**
     * Последние реальные googlevideo-хосты.
     *
     * Сначала `hev.log` — там каждая TCP-сессия пишется как
     * `socks5 client tcp -> [rr2---sn-....googlevideo.com]:443`.
     * `ciadpi.log` — запасной вариант (`resolve: rr...`): он очищается
     * при старте, поэтому после перезапуска VPN реальных хостов там нет
     * (лог 0.9.10: media снова проверялся по redirector и все варианты 0/1).
     */
    private fun recentGooglevideoHosts(context: Context, limit: Int = 1): List<String> {
        val fromHev = scanHosts(
            File(context.filesDir, "hev.log"),
            Regex("""\[(rr[\w.-]+\.googlevideo\.com)\]"""),
            tailBytes = 2_000_000
        )
        if (fromHev.isNotEmpty()) return fromHev.takeLast(limit)
        val fromCiadpi = scanHosts(
            File(context.filesDir, "ciadpi.log"),
            Regex("""resolve:\s+(rr[\w.-]+\.googlevideo\.com)""")
        )
        return fromCiadpi.takeLast(limit)
    }

    private fun scanHosts(file: File, regex: Regex, tailBytes: Int = 300_000): List<String> {
        if (!file.isFile) return emptyList()
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                val start = (length - tailBytes).coerceAtLeast(0L)
                raf.seek(start)
                val bytes = ByteArray((length - start).toInt())
                raf.readFully(bytes)
                val text = String(bytes, Charsets.UTF_8)
                regex.findAll(text)
                    .map { it.groupValues[1] }
                    .distinct()
                    .toList()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Разбор строки `ym=0 yt=0 dc=2 x=0 xm=0 meta=3`. */
    private fun parseIndices(text: String?): GroupIndices? {
        if (text.isNullOrBlank()) return null
        val values = text.split(' ')
            .mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null
                else part.substring(0, eq) to part.substring(eq + 1).toIntOrNull()
            }
            .toMap()
        val media = values["ym"] ?: return null
        val api = values["yt"] ?: return null
        val discord = values["dc"] ?: return null
        val x = values["x"] ?: return null
        val xMedia = values["xm"] ?: return null
        val meta = values["meta"] ?: return null
        return GroupIndices(media, api, discord, x, xMedia, meta)
    }

    private fun shortName(id: ServiceId): String = when (id) {
        ServiceId.YOUTUBE -> "YT"
        ServiceId.DISCORD -> "DC"
        ServiceId.X -> "X"
        ServiceId.META -> "Meta"
    }

    private fun freePort(): Int = try {
        ServerSocket(0).use { it.localPort }
    } catch (_: Throwable) {
        39123
    }
}
