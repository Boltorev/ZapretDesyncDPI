package com.zapret.byedpi.core

/**
 * Модель «честной» таблицы Автопилота: домены → HTTP / TLS 1.2 / TLS 1.3 / RTT.
 *
 * Зачем отдельно от [ProbeResult]: у старой пробы один булев результат, а для
 * таблицы нужно четыре независимых измерения на домен и три состояния-ошибки
 * (FAIL / TIMEOUT / UNSUP). UNSUP — это не сбой обхода, а «эндпоинт или
 * эта версия Android не умеет TLS 1.3»: такой столбец нельзя записывать в
 * минус стратегии.
 */
enum class ProbeStatus {
    OK,
    FAIL,
    TIMEOUT,

    /**
     * Проверка неприменима: например, TLS 1.3 нет в системе (Android 8–9)
     * или сервер честно ответил alert `protocol_version`.
     */
    UNSUP
}

/** Какой именно замер делаем на домене. */
enum class CellKind {
    /** GET / после TLS-рукопожатия (любой HTTP-код = путь жив). */
    HTTP,

    /** Только рукопожатие TLS 1.2 с SNI. */
    TLS12,

    /** Только рукопожатие TLS 1.3 с SNI. */
    TLS13
}

/**
 * Одна ячейка таблицы.
 *
 * @param status   OK / FAIL / TIMEOUT / UNSUP.
 * @param httpCode HTTP-код (только для [CellKind.HTTP]).
 * @param rttMs    время SOCKS5 CONNECT, то есть TCP-connect через прокси, в мс.
 *                 ICMP-ping на Android без root недоступен, это его замена.
 * @param failure  типизированная причина отказа — нужна, чтобы отличить
 *                 «сеть/DNS» от «стратегия сломала TLS».
 */
data class ProbeCell(
    val status: ProbeStatus,
    val httpCode: Int? = null,
    val rttMs: Int? = null,
    val failure: ProbeFailure? = null,
    val detail: String? = null
) {
    val ok: Boolean get() = status == ProbeStatus.OK

    companion object {
        fun ok(httpCode: Int? = null, rttMs: Int? = null): ProbeCell =
            ProbeCell(ProbeStatus.OK, httpCode = httpCode, rttMs = rttMs)

        fun fail(
            detail: String? = null,
            rttMs: Int? = null,
            failure: ProbeFailure? = null
        ): ProbeCell = ProbeCell(ProbeStatus.FAIL, rttMs = rttMs, failure = failure, detail = detail)

        fun timeout(
            detail: String? = null,
            rttMs: Int? = null,
            failure: ProbeFailure = ProbeFailure.TIMEOUT
        ): ProbeCell = ProbeCell(ProbeStatus.TIMEOUT, rttMs = rttMs, failure = failure, detail = detail)

        fun unsup(detail: String? = null): ProbeCell =
            ProbeCell(ProbeStatus.UNSUP, detail = detail)
    }
}

/**
 * Сервис, по которому Автопилот выставляет вердикт.
 *
 * Telegram здесь намеренно отсутствует: у прокси свой экран и своя
 * диагностика, к обходу DPI он отношения не имеет.
 */
enum class ServiceId(val key: String, val logName: String) {
    YOUTUBE("youtube", "YouTube"),
    DISCORD("discord", "Discord"),
    X("x", "X"),
    META("meta", "Meta");

    companion object {
        fun fromKey(key: String): ServiceId? =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
    }
}

enum class ServiceVerdict { OK, PARTIAL, FAIL }

/**
 * Строка таблицы по домену.
 *
 * @param critical  решает ли домен вердикт сервиса.
 * @param mediaHint строго информационная media-строка (redirector.googlevideo.com):
 *                  показывается, но вердикт никогда не меняет.
 */
data class DomainRow(
    val domain: String,
    val critical: Boolean,
    val mediaHint: Boolean = false,
    val http: ProbeCell,
    val tls12: ProbeCell,
    val tls13: ProbeCell
) {
    /**
     * TLS-канал живой, если прошёл TLS 1.3. Если TLS 1.3 неприменим
     * (UNSUP) — достаточно TLS 1.2. Провал TLS 1.3 при рабочем TLS 1.2
     * считается проблемой: современные приложения идут по 1.3.
     */
    val secureOk: Boolean
        get() = tls13.ok || (tls13.status == ProbeStatus.UNSUP && tls12.ok)

    /** Домен прошёл полностью: и HTTP-ответ, и TLS. */
    val passed: Boolean
        get() = http.ok && secureOk
}

data class ServiceReport(
    val id: ServiceId,
    val verdict: ServiceVerdict,
    val rows: List<DomainRow>
) {
    val criticalTotal: Int get() = rows.count { it.critical }

    val criticalPassed: Int get() = rows.count { it.critical && it.passed }

    val infoTotal: Int get() = rows.count { !it.critical }

    val infoPassed: Int get() = rows.count { !it.critical && it.passed }

    /** Критичные домены прошли все: именно это означает «сервис работает». */
    val works: Boolean get() = criticalTotal > 0 && criticalPassed == criticalTotal
}

/**
 * Вердикт по правилам задачи:
 *  - FAIL    — хотя бы один критичный домен не прошёл;
 *  - OK      — критичные и все информационные прошли;
 *  - PARTIAL — критичные прошли, но часть информационных упала.
 * Информационные строки (включая redirector) вердикт не роняют.
 */
fun verdictOf(rows: List<DomainRow>): ServiceVerdict {
    val critical = rows.filter { it.critical }
    if (critical.isEmpty()) return ServiceVerdict.FAIL
    if (critical.any { !it.passed }) return ServiceVerdict.FAIL
    return if (rows.any { !it.passed }) ServiceVerdict.PARTIAL else ServiceVerdict.OK
}

/**
 * Компактное хранение отчёта в SharedPreferences и выгрузка в лог.
 *
 * Формат строки (разделитель `|`):
 * `service|critical|media|domain|httpStatus|httpCode|rtt|tls12Status|tls13Status`
 * Детали ошибок не сохраняем: они нужны только в момент показа, а статусы
 * и RTT — это то, что должно пережить перезапуск и попасть в экспорт.
 */
object ReportCodec {
    private const val SEP = "|"

    fun encode(reports: List<ServiceReport>): String =
        reports.flatMap { report ->
            report.rows.map { row ->
                listOf(
                    report.id.key,
                    flag(row.critical),
                    flag(row.mediaHint),
                    row.domain,
                    row.http.status.name,
                    row.http.httpCode?.toString().orEmpty(),
                    row.http.rttMs?.toString().orEmpty(),
                    row.tls12.status.name,
                    row.tls13.status.name
                ).joinToString(SEP)
            }
        }.joinToString("\n")

    fun decode(text: String): List<ServiceReport> {
        if (text.isBlank()) return emptyList()
        val byService = LinkedHashMap<ServiceId, MutableList<DomainRow>>()
        for (line in text.lineSequence()) {
            val parts = line.split(SEP)
            if (parts.size < 9) continue
            val id = ServiceId.fromKey(parts[0]) ?: continue
            val domain = parts[3].trim()
            if (domain.isEmpty()) continue
            val row = DomainRow(
                domain = domain,
                critical = parts[1] == "1",
                mediaHint = parts[2] == "1",
                http = cell(parts[4], parts[5].toIntOrNull(), parts[6].toIntOrNull()),
                tls12 = cell(parts[7], null, null),
                tls13 = cell(parts[8], null, null)
            )
            byService.getOrPut(id) { mutableListOf() } += row
        }
        return ServiceId.entries.mapNotNull { id ->
            val rows = byService[id] ?: return@mapNotNull null
            ServiceReport(id, verdictOf(rows), rows)
        }
    }

    /** Человекочитаемый блок для экспорта логов. */
    fun readable(reports: List<ServiceReport>): String = buildString {
        for (report in reports) {
            appendLine(
                "${report.id.logName}: ${report.verdict} " +
                    "(критичные ${report.criticalPassed}/${report.criticalTotal}, " +
                    "инфо ${report.infoPassed}/${report.infoTotal})"
            )
            for (row in report.rows) {
                val kind = if (row.critical) "critical" else "info"
                append("  ").append(row.domain).append(" [").append(kind).append("]: ")
                append("http=").append(row.http.status.name)
                row.http.httpCode?.let { append("(").append(it).append(")") }
                append(" tls12=").append(row.tls12.status.name)
                append(" tls13=").append(row.tls13.status.name)
                append(" rtt=").append(row.http.rttMs?.let { "$it ms" } ?: "-")
                if (row.mediaHint) append(" (media, справочно)")
                appendLine()
            }
        }
    }

    private fun flag(value: Boolean): String = if (value) "1" else "0"

    private fun cell(status: String, code: Int?, rtt: Int?): ProbeCell {
        val parsed = runCatching { ProbeStatus.valueOf(status) }.getOrDefault(ProbeStatus.FAIL)
        return ProbeCell(parsed, httpCode = code, rttMs = rtt)
    }
}
