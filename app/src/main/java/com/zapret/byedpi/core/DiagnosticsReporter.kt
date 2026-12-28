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
 * Человекочитаемая сводка для экрана «Проверка и диагностика».
 * Не заменяет полный отчёт LogExporter, но отвечает на главные вопросы:
 * есть ли сеть, какой DNS/Private DNS, поднят ли VPN, загружены ли адреса
 * Null's Proxy и что сейчас делает Telegram WS-прокси.
 */
object DiagnosticsReporter {

    fun build(context: Context, check: NetworkDiagnostics.Report): String {
        val state = VpnRuntime.state.value
        val telegram = TelegramRuntime.state.value
        val supercell = SupercellDns.status()
        val supercellRecords = SupercellDns.snapshot()
        val physical = NetworkDiagnostics.physicalNetworks(context)
        val privateDnsMode = readSetting(context, "private_dns_mode")
        val privateDnsSpecifier = readSetting(context, "private_dns_specifier")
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

        return buildString {
            appendLine("Проверка ZapretDesyncDPI")
            appendLine("Версия: ${appVersion()}")
            appendLine("Время: ${formatTime(System.currentTimeMillis())}")
            appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
            appendLine()

            appendLine("СЕТЬ")
            appendLine("  Итог проверки: ${if (check.ok) "OK" else "ЕСТЬ ПРОБЛЕМА"}")
            appendLine("  Сеть: ${check.network}")
            appendLine("  DNS-тест: ${check.dns}")
            appendLine("  Маршрут: ${check.route}")
            appendLine("  Интернет: ${if (NetworkDiagnostics.hasInternet(context)) "есть" else "НЕТ"}")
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
            appendLine("  Private DNS: ${privateDnsMode.ifBlank { "не задан" }}" +
                if (privateDnsSpecifier.isNotBlank()) " ($privateDnsSpecifier)" else "")
            appendLine()

            appendLine("VPN")
            appendLine("  Состояние: ${state.phase}")
            appendLine("  Пресет: ${state.presetName}")
            appendLine("  Движок: ${state.engineLabel ?: "—"}")
            appendLine("  TUN: ${state.tunName ?: "—"}")
            appendLine("  SOCKS5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}")
            if (state.errorMessage.isNullOrBlank()) {
                appendLine("  Ошибка: нет")
            } else {
                appendLine("  Ошибка: ${state.errorMessage}")
            }
            if (state.lastEvent.isNullOrBlank()) {
                appendLine("  Событие: —")
            } else {
                appendLine("  Событие: ${state.lastEvent}")
            }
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
                appendLine(
                    "  TUN трафик: tx=${hevStats[1]} байт, rx=${hevStats[3]} байт"
                )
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
            if (supercellRecords.isNotEmpty()) {
                for ((host, ips) in supercellRecords) {
                    appendLine("    • $host -> ${ips.joinToString()}")
                }
            }
            if (!supercell.enabled && SupercellDns.hasInstalledGame(context)) {
                appendLine("  ⚠ Найдена игра Supercell, но DNS-подмена выключена.")
            }
            if (supercell.enabled && !supercell.complete) {
                appendLine("  ⚠ Загружены не все записи — нажмите «Обновить DNS» в настройках.")
            }
            if (privateDnsMode == "hostname" && privateDnsSpecifier.isNotBlank() &&
                !privateDnsSpecifier.equals(SupercellDns.SERVER, ignoreCase = true)
            ) {
                appendLine(
                    "  ⚠ Строгий Private DNS ($privateDnsSpecifier) может обходить " +
                        "встроенный DNS-перехват Supercell."
                )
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
            appendLine("  Через обход: ${if (TelegramPrefs.viaBypass()) "да" else "нет"}; CF: ${if (TelegramPrefs.cfEnabled()) "да" else "нет"}")
            appendLine(
                "  Запомненный канал: Wi-Fi=${channelPref(TelegramPrefs.NET_WIFI)}, " +
                    "мобильный=${channelPref(TelegramPrefs.NET_CELL)}"
            )
            if (!tgStats.isNullOrBlank()) {
                appendLine("  Статистика: $tgStats")
            }
            appendLine()
            appendLine("Полный отчёт с логами — кнопка «Поделиться логом».")
        }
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
