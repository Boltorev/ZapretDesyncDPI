package com.zapret.byedpi.service

import com.zapret.byedpi.core.CellKind
import com.zapret.byedpi.core.DomainRow
import com.zapret.byedpi.core.ProbeCell
import com.zapret.byedpi.core.ProbeFailure
import com.zapret.byedpi.core.ProbeStatus
import com.zapret.byedpi.core.ServiceId
import com.zapret.byedpi.core.ServiceReport
import com.zapret.byedpi.core.verdictOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Насколько широко проверяем: полная таблица или только критичные домены. */
enum class MatrixProfile {
    /** Все домены сервиса: то, что видит пользователь в таблице. */
    FULL,

    /** Только критичные и короткие таймауты: для перебора кандидатов. */
    CRITICAL
}

/**
 * Каталог доменов, по которым Автопилот выставляет честный вердикт.
 *
 * Домены взяты из реальных per-host групп приложения (EngineConfig), а не из
 * PC-тестов: Cloudflare-хосты TG-прокси сюда не входят, Telegram исключён.
 *
 * Правила:
 *  - критичные домены решают вердикт сервиса;
 *  - информационные только показываются;
 *  - `redirector.googlevideo.com` — строго информационная media-строка:
 *    он врёт (урок 0.7.4.4/0.8.0) и не должен ронять YouTube.
 *
 * Пробы идут через SOCKS текущего ciadpi и передают ему имя хоста — это
 * ровно тот путь, которым ходит трафик из VPN. Прямые (direct) пробы
 * остаются в [TrafficProfiler] и служат только для диагноза сети.
 */
object ServiceMatrix {

    data class Result(
        val reports: List<ServiceReport>,
        val networkProblem: Boolean,
        val elapsedMs: Long
    )

    private data class DomainSpec(
        val domain: String,
        val critical: Boolean,
        val mediaHint: Boolean = false
    )

    private data class ServiceSpec(
        val id: ServiceId,
        val domains: List<DomainSpec>
    )

    private val services = listOf(
        ServiceSpec(
            ServiceId.YOUTUBE,
            listOf(
                /*
                 * Критичные — всё, что нужно приложению для комфортной
                 * работы: API, мобильный сайт, превью, аватары, короткие
                 * ссылки. www.youtube.com оставлен информационным: на сети
                 * пользователя он блокируется отдельно (142.251.150.4,
                 * после OOB recv 0), при этом приложение работает.
                 */
                DomainSpec("youtubei.googleapis.com", critical = true),
                DomainSpec("m.youtube.com", critical = true),
                DomainSpec("i.ytimg.com", critical = true),
                DomainSpec("yt3.ggpht.com", critical = true),
                DomainSpec("youtube.googleapis.com", critical = true),
                /*
                 * yt3.googleusercontent.com — вспомогательный CDN аватаров.
                 * На этой сети он стабильно падает даже при рабочем YouTube
                 * (лог 0.9.7: 7/8, все API-варианты 5/8 или 0/8). Основные
                 * аватары идут через ggpht/ytimg, они проходят. Держать его
                 * критичным — снова врать FAIL'ом.
                 */
                DomainSpec("yt3.googleusercontent.com", critical = false),
                DomainSpec("youtu.be", critical = true),
                DomainSpec("yt.be", critical = true),
                DomainSpec("www.youtube.com", critical = false),
                // Media: только справочные строки, вердикт не меняют.
                DomainSpec("redirector.googlevideo.com", critical = false, mediaHint = true),
                DomainSpec("manifest.googlevideo.com", critical = false, mediaHint = true)
            )
        ),
        ServiceSpec(
            ServiceId.DISCORD,
            listOf(
                // Всё, без чего приложение не грузит чаты, вложения и аватары.
                DomainSpec("discord.com", critical = true),
                DomainSpec("gateway.discord.gg", critical = true),
                DomainSpec("cdn.discordapp.com", critical = true),
                DomainSpec("media.discordapp.net", critical = true)
                // Голый discordapp.net — не эндпоинт (нет HTTP), в таблицу
                // не включаем; группа :discordapp.net в стратегии остаётся.
            )
        ),
        ServiceSpec(
            ServiceId.X,
            listOf(
                DomainSpec("api.x.com", critical = true),
                DomainSpec("x.com", critical = true),
                DomainSpec("twitter.com", critical = true),
                DomainSpec("video.x.com", critical = true),
                DomainSpec("t.co", critical = true),
                DomainSpec("pbs.twimg.com", critical = true),
                DomainSpec("abs.twimg.com", critical = true),
                DomainSpec("upload.x.com", critical = false)
            )
        ),
        ServiceSpec(
            ServiceId.META,
            listOf(
                // Instagram-приложение: API, граф, CDN фото/видео и
                // родительский facebook.com (mqtt/chat-e2ee — его поддомены).
                DomainSpec("www.instagram.com", critical = true),
                DomainSpec("i.instagram.com", critical = true),
                DomainSpec("graph.instagram.com", critical = true),
                DomainSpec("scontent.cdninstagram.com", critical = true),
                DomainSpec("video.cdninstagram.com", critical = true),
                DomainSpec("facebook.com", critical = true),
                DomainSpec("ig.me", critical = false),
                DomainSpec("instagr.am", critical = false)
            )
        )
    )

    private data class Timing(val httpMs: Int, val tlsMs: Int, val lanes: Int)

    private fun timingFor(profile: MatrixProfile): Timing = when (profile) {
        /*
         * Полная таблица: не гонимся за секундами, важна честность.
         * 6 полос, а не 10: на телефоне/в ciadpi десять параллельных
         * TLS-рукопожатий сами по себе провоцировали таймауты и давали
         * ложные FAIL (лог 0.9.3: www.youtube.com, i.ytimg.com, abs.twimg.com).
         */
        MatrixProfile.FULL -> Timing(httpMs = 6_000, tlsMs = 5_000, lanes = 6)
        // Перебор: короткие таймауты, но всё равно без перегруза.
        MatrixProfile.CRITICAL -> Timing(httpMs = 3_000, tlsMs = 3_000, lanes = 6)
    }

    /**
     * Прогоняет матрицу через уже поднятый ciadpi (его SOCKS-порт).
     *
     * @param onService вызывается перед началом проверки сервиса; может
     *                  вызываться из фонового потока.
     */
    suspend fun run(
        proxy: ByeDpiProcess,
        profile: MatrixProfile,
        onService: (ServiceId) -> Unit = {}
    ): Result = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val timing = timingFor(profile)
        val lanes = Semaphore(timing.lanes)

        val reports = coroutineScope {
            services.map { spec ->
                async {
                    onService(spec.id)
                    val domains = if (profile == MatrixProfile.CRITICAL) {
                        spec.domains.filter { it.critical }
                    } else {
                        spec.domains
                    }
                    val rows = domains.map { domain ->
                        async {
                            // Один домен = одна «полоса»: три пробы идут
                            // последовательно, чтобы не устраивать очередь
                            // из сокетов к одному и тому же хосту.
                            lanes.withPermit {
                                // Критичные ячейки повторяем один раз: одиночный
                                // таймаут на мобильной сети — это ещё не FAIL.
                                val attempts = if (domain.critical) 2 else 1
                                DomainRow(
                                    domain = domain.domain,
                                    critical = domain.critical,
                                    mediaHint = domain.mediaHint,
                                    http = probeWithRetry(
                                        proxy, domain.domain, CellKind.HTTP,
                                        timing.httpMs, attempts
                                    ),
                                    tls12 = probeWithRetry(
                                        proxy, domain.domain, CellKind.TLS12,
                                        timing.tlsMs, 1
                                    ),
                                    tls13 = probeWithRetry(
                                        proxy, domain.domain, CellKind.TLS13,
                                        timing.tlsMs, attempts
                                    )
                                )
                            }
                        }
                    }.awaitAll()
                    ServiceReport(spec.id, verdictOf(rows), rows)
                }
            }.awaitAll()
        }

        val criticalCells = reports
            .flatMap { report -> report.rows.filter { it.critical } }
            .flatMap { row -> listOf(row.http, row.tls12, row.tls13) }
        /*
         * ROUTE ставим только если все критичные пробы упали именно на
         * DNS/маршруте: тогда менять стратегию бессмысленно. Таймауты и
         * сбросы — это уже DPI/стратегия, а не отсутствие сети.
         */
        val networkProblem = criticalCells.isNotEmpty() &&
            criticalCells.none { it.ok } &&
            criticalCells.all {
                it.failure == ProbeFailure.DNS || it.failure == ProbeFailure.ROUTE
            }

        Result(
            reports = reports,
            networkProblem = networkProblem,
            elapsedMs = System.currentTimeMillis() - startedAt
        )
    }

    /**
     * Домен для проверки media-группы YouTube.
     *
     * Вердикт сервиса по нему не ставится (redirector врёт), но Автопилоту
     * он нужен, чтобы отличить media-вариант, проходящий TLS до
     * googlevideo, от заведомо ломающего видео (`-q 1`, OOB в длинный
     * ClientHello). На этом операторе это была главная причина
     * «видео грузится бесконечно».
     */
    const val MEDIA_PROBE = "redirector.googlevideo.com"

    /** Критичные домены сервиса — их Автопилот перебирает вариантами. */
    fun criticalDomains(id: ServiceId): List<String> =
        services.firstOrNull { it.id == id }
            ?.domains
            ?.filter { it.critical }
            ?.map { it.domain }
            .orEmpty()

    /**
     * Проба с одним повтором. Повторяем только провал/таймаут: UNSUP —
     * это свойство эндпоинта, повторять бессмысленно.
     */
    private suspend fun probeWithRetry(
        proxy: ByeDpiProcess,
        host: String,
        kind: CellKind,
        timeoutMs: Int,
        attempts: Int
    ): ProbeCell {
        var result = proxy.probeCell(host, kind, timeoutMs)
        var left = attempts - 1
        while (left > 0 && !result.ok && result.status != ProbeStatus.UNSUP) {
            left--
            delay(250)
            result = proxy.probeCell(host, kind, timeoutMs)
        }
        return result
    }

    /** Домены сервиса — для отладки и логов (имя → критичность). */
    fun domainsOf(id: ServiceId): List<Pair<String, Boolean>> =
        services.firstOrNull { it.id == id }
            ?.domains
            ?.map { it.domain to it.critical }
            .orEmpty()

    fun serviceCount(): Int = services.size
}
