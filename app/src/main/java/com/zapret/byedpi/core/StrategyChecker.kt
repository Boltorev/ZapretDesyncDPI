package com.zapret.byedpi.core

import android.os.SystemClock

/**
 * Ручная проверка текущего пресета по тестовым доменам.
 *
 * Пробы идут через локальный SOCKS5 нативного движка — тем же путём,
 * которым ходит реальный трафик из TUN. Для каждого домена фиксируем
 * результат, время ответа и (если движок успел оставить трассу) правило.
 */
object StrategyChecker {
    private const val TAG = "StrategyCheck"

    data class Row(
        val host: String,
        val ok: Boolean,
        val httpCode: Int?,
        val failure: String?,
        val ms: Long,
        val rule: String?,
        val primitives: String?
    )

    data class Report(
        val preset: String,
        val engine: String,
        val rows: List<Row>,
        val elapsedMs: Long
    )

    /** Популярные сервисы, для которых важна работа обхода. */
    val testHosts: List<String> = listOf(
        "www.youtube.com",
        "discord.com",
        "x.com",
        "www.instagram.com",
        "www.facebook.com"
    )

    fun run(): Report {
        val state = VpnRuntime.state.value
        val started = SystemClock.elapsedRealtime()
        val rows = testHosts.map { host ->
            val rowStart = SystemClock.elapsedRealtime()
            val result = NativeProbe.probeHttps(host, timeoutMs = 3_500)
            val ms = SystemClock.elapsedRealtime() - rowStart
            val trace = try {
                NativeEngine.nativeConnectionTrace()
            } catch (_: Throwable) {
                ""
            }
            val matchesHost = trace.contains("host=$host") || trace.contains("sni=$host")
            val rule = if (matchesHost) {
                Regex("rule=([^\\s]+)").find(trace)?.groupValues?.get(1)
            } else {
                null
            }
            val primitives = if (matchesHost) {
                Regex("primitives=(\\[[^\\]]*\\]|\\S+)").find(trace)?.groupValues?.get(1)
            } else {
                null
            }
            Row(
                host = host,
                ok = result.ok,
                httpCode = result.httpCode,
                failure = if (result.ok) null else (result.detail ?: result.failure.name),
                ms = ms,
                rule = rule,
                primitives = primitives
            )
        }
        val report = Report(
            preset = state.presetName,
            engine = state.engineLabel ?: "—",
            rows = rows,
            elapsedMs = SystemClock.elapsedRealtime() - started
        )
        AppLog.i(
            TAG,
            "Проверка стратегии ${report.preset}: успешно ${rows.count { it.ok }}/${rows.size}, " +
                "${report.elapsedMs} мс"
        )
        return report
    }
}
