package com.zapret.byedpi.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.zapret.byedpi.R
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.ThemeManager
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.telegram.TelegramPhase
import com.zapret.byedpi.telegram.TelegramRuntime

/** Виджет 3×2: статус VPN и Telegram-прокси и переключение одним касанием. */
class ZapretWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        try {
            appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context))
        } catch (_: Throwable) {
        }
    }

    companion object {
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, ZapretWidgetProvider::class.java)
                )
                if (ids.isEmpty()) return
                manager.updateAppWidget(ids, buildViews(context))
            } catch (_: Throwable) {
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val localized = LocaleManager.wrap(context)
            val views = RemoteViews(context.packageName, R.layout.widget_zapret_v7)

            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val vpnIntent = PendingIntent.getBroadcast(
                context,
                201,
                Intent(context, ZapretWidgetActionReceiver::class.java).apply {
                    action = ZapretWidgetActionReceiver.ACTION_TOGGLE_VPN
                },
                flags
            )
            val proxyIntent = PendingIntent.getBroadcast(
                context,
                202,
                Intent(context, ZapretWidgetActionReceiver::class.java).apply {
                    action = ZapretWidgetActionReceiver.ACTION_TOGGLE_PROXY
                },
                flags
            )
            val applyIntent = PendingIntent.getBroadcast(
                context,
                203,
                Intent(context, ZapretWidgetActionReceiver::class.java).apply {
                    action = ZapretWidgetActionReceiver.ACTION_APPLY_PROXY
                },
                flags
            )
            views.setOnClickPendingIntent(R.id.widgetVpnButton, vpnIntent)
            views.setOnClickPendingIntent(R.id.widgetProxyButton, proxyIntent)
            views.setOnClickPendingIntent(R.id.widgetProxyApply, applyIntent)

            val vpnPhase = VpnRuntime.state.value.phase
            val vpnActive = vpnPhase == VpnPhase.RUNNING || vpnPhase == VpnPhase.STARTING
            val vpnBusy = vpnPhase == VpnPhase.STARTING || vpnPhase == VpnPhase.STOPPING
            val vpnColor = when {
                vpnPhase == VpnPhase.RUNNING -> ThemeManager.resolveColor(context, R.attr.zpBrand)
                vpnBusy -> ThemeManager.resolveColor(context, R.attr.zpStateBusy)
                vpnPhase == VpnPhase.ERROR -> ThemeManager.resolveColor(context, R.attr.zpStateOff)
                else -> Color.parseColor("#8A94A6")
            }
            val vpnStatus = when (vpnPhase) {
                VpnPhase.RUNNING -> R.string.widget_status_on
                VpnPhase.STARTING -> R.string.widget_status_starting
                VpnPhase.STOPPING -> R.string.widget_status_stopping
                VpnPhase.ERROR -> R.string.widget_status_error
                VpnPhase.STOPPED -> R.string.widget_status_off
            }
            views.setTextViewText(R.id.widgetVpnStatus, localized.getString(vpnStatus))
            views.setTextColor(R.id.widgetVpnStatus, vpnColor)
            views.setInt(R.id.widgetVpnIcon, "setColorFilter", if (vpnActive) vpnColor else Color.parseColor("#8A94A6"))

            val proxyPhase = TelegramRuntime.state.value.phase
            val proxyActive = proxyPhase == TelegramPhase.RUNNING || proxyPhase == TelegramPhase.STARTING
            val proxyColor = when (proxyPhase) {
                TelegramPhase.RUNNING -> ThemeManager.resolveColor(context, R.attr.zpBrand)
                TelegramPhase.STARTING -> ThemeManager.resolveColor(context, R.attr.zpStateBusy)
                TelegramPhase.ERROR -> ThemeManager.resolveColor(context, R.attr.zpStateOff)
                TelegramPhase.STOPPED -> Color.parseColor("#8A94A6")
            }
            val proxyStatus = when (proxyPhase) {
                TelegramPhase.RUNNING -> R.string.widget_status_on
                TelegramPhase.STARTING -> R.string.widget_status_starting
                TelegramPhase.ERROR -> R.string.widget_status_error
                TelegramPhase.STOPPED -> R.string.widget_status_off
            }
            views.setTextViewText(R.id.widgetProxyStatus, localized.getString(proxyStatus))
            views.setTextColor(R.id.widgetProxyStatus, proxyColor)
            views.setInt(R.id.widgetProxyIcon, "setColorFilter", if (proxyActive) proxyColor else Color.parseColor("#8A94A6"))
            return views
        }
    }
}
