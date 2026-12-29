package com.zapret.byedpi.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.zapret.byedpi.MainActivity
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.service.VpnController
import com.zapret.byedpi.telegram.TelegramPhase
import com.zapret.byedpi.telegram.TelegramProxyController
import com.zapret.byedpi.telegram.TelegramProxyService
import com.zapret.byedpi.telegram.TelegramRuntime

/** Нажатия на виджет: включение/выключение VPN и Telegram-прокси. */
class ZapretWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TOGGLE_VPN -> toggleVpn(context)
            ACTION_TOGGLE_PROXY -> toggleProxy(context)
            ACTION_APPLY_PROXY -> applyProxy(context)
            else -> return
        }
        ZapretWidgetProvider.refresh(context)
    }

    private fun toggleVpn(context: Context) {
        when (VpnRuntime.state.value.phase) {
            VpnPhase.RUNNING, VpnPhase.STARTING, VpnPhase.STOPPING -> {
                AppLog.i(TAG, "Виджет: выключаем VPN")
                VpnController.stop(context)
            }
            else -> {
                val consent = try {
                    VpnService.prepare(context)
                } catch (_: Throwable) {
                    null
                }
                if (consent != null) {
                    // Разрешение ещё не выдано — откроем приложение и запустим обычный сценарий.
                    val open = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra(MainActivity.EXTRA_START_VPN, true)
                    }
                    try {
                        context.startActivity(open)
                    } catch (t: Throwable) {
                        AppLog.w(TAG, "Виджет: не удалось открыть приложение для разрешения VPN: ${t.message}")
                    }
                } else {
                    AppLog.i(TAG, "Виджет: включаем VPN")
                    VpnController.start(context)
                }
            }
        }
    }

    private fun toggleProxy(context: Context) {
        val phase = TelegramRuntime.state.value.phase
        if (phase == TelegramPhase.RUNNING || phase == TelegramPhase.STARTING) {
            AppLog.i(TAG, "Виджет: выключаем Telegram-прокси")
            TelegramProxyService.stop(context)
        } else {
            AppLog.i(TAG, "Виджет: включаем Telegram-прокси")
            try {
                TelegramProxyService.start(context)
            } catch (t: Throwable) {
                AppLog.e(TAG, "Виджет: не удалось запустить прокси: ${t.message}", t)
            }
        }
    }

    private fun applyProxy(context: Context) {
        AppLog.i(TAG, "Виджет: применяем прокси в Telegram")
        TelegramProxyController.apply(context)
    }

    companion object {
        private const val TAG = "Widget"
        const val ACTION_TOGGLE_VPN = "com.zapret.byedpi.action.WIDGET_TOGGLE_VPN"
        const val ACTION_TOGGLE_PROXY = "com.zapret.byedpi.action.WIDGET_TOGGLE_PROXY"
        const val ACTION_APPLY_PROXY = "com.zapret.byedpi.action.WIDGET_APPLY_PROXY"
    }
}
