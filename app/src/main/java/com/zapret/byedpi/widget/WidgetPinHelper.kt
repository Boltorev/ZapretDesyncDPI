package com.zapret.byedpi.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.zapret.byedpi.MainActivity

/**
 * Добавление виджета и переход на экран с ним.
 *
 * На MIUI обычный requestPinAppWidget молча отправляет виджет на последний
 * экран, далеко от иконки приложения. Поэтому на MIUI виджет ставится сразу
 * на первый экран (рядом с приложением), после чего лаунчер открывается на
 * странице с иконкой приложения через его встроенный locate_app.
 * На остальных лаунчерах используется стандартный requestPinAppWidget.
 */
internal object WidgetPinHelper {
    private const val MIUI_HOME_PACKAGE = "com.miui.home"
    private const val MIUI_INSTALL_WIDGET_RECEIVER =
        "com.miui.home.launcher.InstallWidgetReceiver"
    private const val MIUI_FIRST_SCREEN_ID = 1L
    private const val MIUI_FIRST_SCREEN_CELL_X = 1
    private const val MIUI_FIRST_SCREEN_CELL_Y = 2

    private val handler = Handler(Looper.getMainLooper())

    fun requestPinAndOpenWidget(
        activity: Activity,
        provider: ComponentName,
        onUnsupported: () -> Unit
    ) {
        val app = activity.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        if (isMiuiHome(app)) {
            val install = Intent("com.miui.home.launcher.action.INSTALL_WIDGET").apply {
                component = ComponentName(MIUI_HOME_PACKAGE, MIUI_INSTALL_WIDGET_RECEIVER)
                putExtra("miui.intent.extra.provider_component_name", provider)
                putExtra("screenId", MIUI_FIRST_SCREEN_ID)
                putExtra("cellX", MIUI_FIRST_SCREEN_CELL_X)
                putExtra("cellY", MIUI_FIRST_SCREEN_CELL_Y)
            }
            val sent = try {
                app.sendBroadcast(install)
                true
            } catch (_: Throwable) {
                false
            }
            if (!sent) {
                onUnsupported()
                return
            }
            handler.postDelayed({ openAppScreen(app) }, 350L)
            return
        }
        val supported = try {
            manager.isRequestPinAppWidgetSupported
        } catch (_: Throwable) {
            false
        }
        if (!supported) {
            onUnsupported()
            return
        }
        val requested = try {
            manager.requestPinAppWidget(provider, null, null)
        } catch (_: Throwable) {
            false
        }
        if (!requested) {
            onUnsupported()
        }
    }

    private fun openAppScreen(app: Context) {
        try {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(
                    "locate_app",
                    ComponentName(app, MainActivity::class.java).flattenToString()
                )
            }
            app.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    private fun isMiuiHome(context: Context): Boolean {
        return try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = context.packageManager
                .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName == MIUI_HOME_PACKAGE
        } catch (_: Throwable) {
            false
        }
    }
}
