package com.zapret.byedpi.ui

import com.zapret.byedpi.core.ThemeManager

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zapret.byedpi.R
import com.zapret.byedpi.core.CellKind
import com.zapret.byedpi.core.ProbeCell
import com.zapret.byedpi.core.ProbeStatus
import com.zapret.byedpi.core.ServiceId
import com.zapret.byedpi.core.ServiceReport
import com.zapret.byedpi.core.ServiceVerdict

/**
 * Таблица Автопилота по образцу Zapret-flowise: по каждому домену колонки
 * HTTP / TLS 1.2 / TLS 1.3 / RTT, статусы OK / FAIL / TIMEOUT / UNSUP.
 *
 * Строится кодом, а не RecyclerView: строк немного (26 доменов), зато
 * TableLayout сам выравнивает колонки по самому широкому домену, а
 * HorizontalScrollView спасает узкие экраны от обрезки имён.
 */
object ServiceTableView {

    /** Короткие вердикты по сервисам — над таблицами. */
    fun renderVerdicts(container: LinearLayout, reports: List<ServiceReport>) {
        container.removeAllViews()
        val ctx = container.context
        if (reports.isEmpty()) {
            container.addView(
                verdictLine(
                    ctx,
                    ctx.getString(R.string.autopilot_report_empty),
                    R.attr.zpTextSecondary,
                    bold = false
                )
            )
            return
        }
        for (report in reports) {
            container.addView(
                verdictLine(
                    ctx,
                    ctx.getString(
                        R.string.autopilot_service_verdict,
                        serviceTitle(ctx, report.id),
                        ctx.getString(verdictRes(report.verdict)),
                        report.criticalPassed,
                        report.criticalTotal
                    ),
                    verdictColor(report.verdict),
                    bold = true
                )
            )
        }
    }

    /** Подробные таблицы: один блок на сервис. */
    fun renderTables(container: LinearLayout, reports: List<ServiceReport>) {
        container.removeAllViews()
        val ctx = container.context
        for (report in reports) {
            if (report.rows.isEmpty()) continue
            container.addView(serviceHeader(ctx, report))
            container.addView(buildTable(ctx, report))
        }
    }

    private fun serviceHeader(ctx: Context, report: ServiceReport): TextView =
        TextView(ctx).apply {
            text = ctx.getString(
                R.string.autopilot_service_table_title,
                serviceTitle(ctx, report.id),
                report.criticalPassed,
                report.criticalTotal
            )
            setTextColor(ContextCompat.getColor(ctx, R.attr.zpTextPrimary))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 2))
        }

    private fun buildTable(ctx: Context, report: ServiceReport): View {
        val table = TableLayout(ctx).apply {
            setPadding(0, dp(ctx, 2), 0, dp(ctx, 2))
        }

        val header = TableRow(ctx)
        header.addView(
            cell(ctx, ctx.getString(R.string.autopilot_col_domain), R.attr.zpTextSecondary, bold = true)
        )
        header.addView(
            cell(
                ctx, ctx.getString(R.string.autopilot_col_http),
                R.attr.zpTextSecondary, bold = true, minWidthDp = 46
            )
        )
        header.addView(
            cell(
                ctx, ctx.getString(R.string.autopilot_col_tls12),
                R.attr.zpTextSecondary, bold = true, minWidthDp = 52
            )
        )
        header.addView(
            cell(
                ctx, ctx.getString(R.string.autopilot_col_tls13),
                R.attr.zpTextSecondary, bold = true, minWidthDp = 56
            )
        )
        header.addView(
            cell(
                ctx, ctx.getString(R.string.autopilot_col_rtt),
                R.attr.zpTextSecondary, bold = true, minWidthDp = 54
            )
        )
        table.addView(header)

        for (row in report.rows) {
            val tr = TableRow(ctx)
            val domainText = if (row.mediaHint) {
                row.domain + "  " + ctx.getString(R.string.autopilot_media_info)
            } else {
                row.domain
            }
            tr.addView(
                cell(
                    ctx,
                    domainText,
                    if (row.critical) R.attr.zpTextPrimary else R.attr.zpTextSecondary,
                    bold = row.critical
                )
            )
            tr.addView(statusCell(ctx, row.http, CellKind.HTTP, 46))
            tr.addView(statusCell(ctx, row.tls12, CellKind.TLS12, 52))
            tr.addView(statusCell(ctx, row.tls13, CellKind.TLS13, 56))
            tr.addView(
                cell(
                    ctx,
                    row.http.rttMs?.let { "$it ms" } ?: "—",
                    R.attr.zpTextSecondary,
                    minWidthDp = 54
                )
            )
            table.addView(tr)
        }

        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(
                table,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return scroll
    }

    private fun statusCell(
        ctx: Context,
        probe: ProbeCell,
        kind: CellKind,
        minWidthDp: Int
    ): TextView {
        val text = when (probe.status) {
            ProbeStatus.OK -> if (kind == CellKind.HTTP) {
                (probe.httpCode ?: 200).toString()
            } else {
                ctx.getString(R.string.autopilot_status_ok)
            }
            ProbeStatus.FAIL -> ctx.getString(R.string.autopilot_status_fail)
            ProbeStatus.TIMEOUT -> ctx.getString(R.string.autopilot_status_timeout)
            ProbeStatus.UNSUP -> ctx.getString(R.string.autopilot_status_unsup)
        }
        val tv = cell(ctx, text, statusColor(probe.status), minWidthDp = minWidthDp)
        // Детали (код ошибки, причина) — в описание для TalkBack: в таблице
        // они не помещаются, но нужны для разбора.
        probe.detail?.let { tv.contentDescription = "$text: $it" }
        return tv
    }

    private fun cell(
        ctx: Context,
        text: String,
        colorRes: Int,
        bold: Boolean = false,
        minWidthDp: Int = 0
    ): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(ThemeManager.resolveColor(ctx, colorRes))
        textSize = 11f
        typeface = Typeface.MONOSPACE
        if (bold) setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        includeFontPadding = false
        setPadding(dp(ctx, 4), dp(ctx, 2), dp(ctx, 8), dp(ctx, 2))
        if (minWidthDp > 0) minWidth = dp(ctx, minWidthDp)
        isSingleLine = true
    }

    private fun verdictLine(
        ctx: Context,
        text: String,
        colorRes: Int,
        bold: Boolean
    ): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(ThemeManager.resolveColor(ctx, colorRes))
        textSize = 14f
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setPadding(0, dp(ctx, 1), 0, dp(ctx, 1))
    }

    private fun serviceTitle(ctx: Context, id: ServiceId): String = ctx.getString(
        when (id) {
            ServiceId.YOUTUBE -> R.string.autopilot_service_youtube
            ServiceId.DISCORD -> R.string.autopilot_service_discord
            ServiceId.X -> R.string.autopilot_service_x
            ServiceId.META -> R.string.autopilot_service_meta
        }
    )

    private fun verdictRes(verdict: ServiceVerdict): Int = when (verdict) {
        ServiceVerdict.OK -> R.string.autopilot_verdict_ok
        ServiceVerdict.PARTIAL -> R.string.autopilot_verdict_partial
        ServiceVerdict.FAIL -> R.string.autopilot_verdict_fail
    }

    private fun verdictColor(verdict: ServiceVerdict): Int = when (verdict) {
        ServiceVerdict.OK -> R.attr.zpStateOn
        ServiceVerdict.PARTIAL -> R.attr.zpStateBusy
        ServiceVerdict.FAIL -> R.attr.zpStateOff
    }

    private fun statusColor(status: ProbeStatus): Int = when (status) {
        ProbeStatus.OK -> R.attr.zpStateOn
        ProbeStatus.FAIL -> R.attr.zpStateOff
        ProbeStatus.TIMEOUT -> R.attr.zpStateBusy
        ProbeStatus.UNSUP -> R.attr.zpTextSecondary
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()
}
