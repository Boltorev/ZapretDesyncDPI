package com.zapret.byedpi.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.zapret.byedpi.BuildConfig
import com.zapret.byedpi.nativebridge.HevBridge
import com.zapret.byedpi.telegram.TelegramNative
import com.zapret.byedpi.telegram.TelegramPrefs
import com.zapret.byedpi.telegram.TelegramRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Сводка для карточки «Проверка и диагностика» на экране журнала.
 * Короткие строки видны сразу, подробности открываются кнопкой «Подробнее».
 */
object DiagnosticsReporter {

    data class Snapshot(
        val ok: Boolean,
        val statusTitle: String,
        val summary: List<String>,
        val warnings: List<String>,
        val details: String,
        val checkedAt: Long
    )

    fun collect(context: Context, check: NetworkDiagnostics.Report): Snapshot {
        val checkedAt = System.currentTimeMillis()
        val state = VpnRuntime.state.value
        val telegram = TelegramRuntime.state.value
        val supercell = SupercellDns.status()
        val supercellRecords = SupercellDns.snapshot()
        val physical = NetworkDiagnostics.physicalNetworks(context)
        val privateDnsMode = readSetting(context, "private_dns_mode")
        val privateDnsSpecifier = readSetting(context, "private_dns_specifier")
        val hasInternet = NetworkDiagnostics.hasInternet(context)
        val vpnLabel = vpnPhaseLabel(state.phase)
        val tgLabel = telegramPhaseLabel(telegram.phase)
        val netLabel = when (check.network) {
            "wifi" -> "Wi-Fi"
            "cellular" -> "мобильный интернет"
            "ethernet" -> "Ethernet"
            "vpn" -> "VPN"
            "none" -> "нет сети"
            else -> check.network
        }
        val dnsOk = check.dns.startsWith("ok")
        val warnings = buildList {
            if (!check.ok) add("Проверка сети/DNS не пройдена: ${check.dns}")
            if (!hasInternet) add("Нет подключения к интернету.")
            if (!supercell.enabled && SupercellDns.hasInstalledGame(context)) {
                add("Найдена игра Supercell, но DNS-подмена выключена.")
            }
            if (supercell.enabled && !supercell.complete) {
                add("Загружены не все записи DNS Supercell (${supercell.records} из ${supercell.total}).")
            }
            if (privateDnsMode == "hostname" && privateDnsSpecifier.isNotBlank() &&
                !privateDnsSpecifier.equals(SupercellDns.SERVER, ignoreCase = true)
            ) {
                add("Строгий Private DNS ($privateDnsSpecifier) может обходить перехват DNS Supercell.")
            }
            if (state.phase == VpnPhase.ERROR) {
                add("VPN: ${state.errorMessage ?: "ошибка"}")
            }
            if (telegram.phase == com.zapret.byedpi.telegram.TelegramPhase.ERROR) {
                add("Telegram WS-прокси: ${telegram.error ?: "ошибка"}")
            }
        }
        val statusTitle = when {
            !check.ok || !hasInternet -> "Есть проблема"
            warnings.isNotEmpty() -> "Работает, есть замечания"
            else -> "Всё работает"
        }
        val summary = listOf(
            "Сеть: $netLabel · DNS: ${if (dnsOk) "OK" else "проблема"} · интернет: ${if (hasInternet) "есть" else "нет"}",
            "VPN: $vpnLabel · TUN: ${state.tunName ?: "—"} · Supercell DNS: ${supercell.records}/${supercell.total}",
            "Telegram: $tgLabel · ${telegram.channel ?: "канал не выбран"}${if (telegram.probing) " (подбор)" else ""}"
        )

        val hevStats = try {
            HevBridge.statsOrNull()
        } catch (_: Throwable) {
            null
        }
        val tgStats = try {
            TelegramNative.stats()
        } catch (_: Throwable) {
            null
        }
        val details = buildString {
            appendLine("Проверка ZapretDesyncDPI")
            appendLine("Версия: ${appVersion()}")
            appendLine("Время: ${formatTime(checkedAt)}")
            appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
            appendLine()

            appendLine("СЕТЬ")
            appendLine("  Итог проверки: ${if (check.ok) "OK" else "ЕСТЬ ПРОБЛЕМА"}")
            appendLine("  Сеть: $netLabel")
            appendLine("  DNS-тест: ${check.dns}")
            appendLine("  Маршрут: ${check.route}")
            appendLine("  Интернет: ${if (hasInternet) "есть" else "НЕТ"}")
            if (physical.isEmpty()) {
                appendLine("  Физические сети: нет")
            } else {
                appendLine("  Физические сети:")
                for (net in physical) {
                    appendLine(
                        "    • ${net.kind}: " +
                            (if (net.validated) "интернет подтверждён" else "интернет не подтверждён") +
                            if (net.metered) ", лимитный трафик" else ""
                    )
                }
            }
            appendLine(
                "  Private DNS: ${privateDnsMode.ifBlank { "не задан" }}" +
                    if (privateDnsSpecifier.isNotBlank()) " ($privateDnsSpecifier)" else ""
            )
            appendLine()

            appendLine("VPN")
            appendLine("  Состояние: ${state.phase}")
            appendLine("  Пресет: ${state.presetName}")
            appendLine("  Движок: ${state.engineLabel ?: "—"}")
            appendLine("  TUN: ${state.tunName ?: "—"}")
            appendLine("  SOCKS5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}")
            appendLine("  Ошибка: ${state.errorMessage ?: "нет"}")
            appendLine("  Событие: ${state.lastEvent ?: "—"}")
            val nativeRunning = try {
                NativeEngine.nativeIsRunning() != 0
            } catch (_: Throwable) {
                false
            }
            appendLine("  Native запущен: ${if (nativeRunning) "да" else "нет"}")
            try {
                appendLine(
                    "  Native protect: calls=${NativeEngine.nativeProtectCalls()} " +
                        "lastOk=${NativeEngine.nativeProtectLastOk()}"
                )
            } catch (_: Throwable) {
                // Нативный движок мог ещё не загрузиться.
            }
            if (hevStats != null && hevStats.size >= 4) {
                appendLine("  TUN трафик: tx=${hevStats[1]} байт, rx=${hevStats[3]} байт")
            } else {
                appendLine("  TUN трафик: нет данных")
            }
            appendLine()

            appendLine("DNS ДЛЯ SUPERCELL")
            appendLine(
                "  Подмена: ${if (supercell.enabled) "включена" else "выключена"}; " +
                    "записей ${supercell.records}/${supercell.total}"
            )
            if (supercell.updatedAt > 0L) {
                appendLine("  Обновлено: ${formatTime(supercell.updatedAt)}")
            } else {
                appendLine("  Обновлено: ещё не загружалось")
            }
            for ((host, ips) in supercellRecords) {
                appendLine("    • $host -> ${ips.joinToString()}")
            }
            if (privateDnsMode == "hostname" &&
                privateDnsSpecifier.equals(SupercellDns.SERVER, ignoreCase = true)
            ) {
                appendLine("  ℹ Private DNS указывает на ${SupercellDns.SERVER} — это рабочий вариант.")
            }
            appendLine()

            appendLine("TELEGRAM WS-ПРОКСИ")
            appendLine("  Состояние: ${telegram.phase}")
            appendLine("  Порт: ${telegram.port}")
            appendLine("  Канал: ${telegram.channel ?: "—"}${if (telegram.probing) " (подбор)" else ""}")
            appendLine("  Ошибка: ${telegram.error ?: "нет"}")
            appendLine("  Событие: ${telegram.lastEvent ?: "—"}")
            appendLine(
                "  Через обход: ${if (TelegramPrefs.viaBypass()) "да" else "нет"}; " +
                    "CF: ${if (TelegramPrefs.cfEnabled()) "да" else "нет"}"
            )
            appendLine(
                "  Запомненный канал: Wi-Fi=${channelPref(TelegramPrefs.NET_WIFI)}, " +
                    "мобильный=${channelPref(TelegramPrefs.NET_CELL)}"
            )
            if (!tgStats.isNullOrBlank()) {
                appendLine("  Статистика: $tgStats")
            }
            appendLine()
            if (warnings.isNotEmpty()) {
                appendLine("ЗАМЕЧАНИЯ")
                for (warning in warnings) appendLine("  • $warning")
            } else {
                appendLine("ЗАМЕЧАНИЙ НЕТ")
            }
        }
        return Snapshot(
            ok = check.ok && hasInternet && warnings.isEmpty(),
            statusTitle = statusTitle,
            summary = summary,
            warnings = warnings,
            details = details,
            checkedAt = checkedAt
        )
    }

    private fun vpnPhaseLabel(phase: VpnPhase): String = when (phase) {
        VpnPhase.RUNNING -> "работает"
        VpnPhase.STARTING -> "запускается"
        VpnPhase.STOPPING -> "останавливается"
        VpnPhase.ERROR -> "ошибка"
        VpnPhase.STOPPED -> "остановлен"
    }

    private fun telegramPhaseLabel(phase: com.zapret.byedpi.telegram.TelegramPhase): String =
        when (phase) {
            com.zapret.byedpi.telegram.TelegramPhase.RUNNING -> "работает"
            com.zapret.byedpi.telegram.TelegramPhase.STARTING -> "запускается"
            com.zapret.byedpi.telegram.TelegramPhase.ERROR -> "ошибка"
            com.zapret.byedpi.telegram.TelegramPhase.STOPPED -> "остановлен"
        }

    private fun readSetting(context: Context, key: String): String = try {
        Settings.Global.getString(context.contentResolver, key) ?: ""
    } catch (_: Throwable) {
        ""
    }

    private fun channelPref(kind: String): String = when (TelegramPrefs.secureFor(kind)) {
        true -> "TLS 443"
        false -> "HTTP 80"
        null -> "авто"
    }

    private fun appVersion(): String = try {
        BuildConfig.VERSION_NAME
    } catch (_: Throwable) {
        "unknown"
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))
}
