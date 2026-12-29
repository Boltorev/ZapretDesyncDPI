package com.zapret.byedpi.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Добавление виджета и переход на экран с ним.
 *
 * На стоковом Android используется системный requestPinAppWidget.
 * На MIUI виджет ставится сразу на первый экран (рядом с приложением), после
 * чего рабочий стол открывается на первом экране с виджетом.
 *
 * При первом добавлении MIUI показывает запрос разрешения «Ярлыки рабочего
 * стола». Пока он открыт, никуда не переходим; после разрешения повторяем
 * установку, а при запрете показываем подсказку с переходом в настройки.
 */
internal object WidgetPinHelper {
    private const val MIUI_HOME_PACKAGE = "com.miui.home"
    private const val MIUI_INSTALL_WIDGET_RECEIVER =
        "com.miui.home.launcher.InstallWidgetReceiver"
    private const val MIUI_FIRST_SCREEN_ID = 1L
    private const val MIUI_FIRST_SCREEN_CELL_X = 2
    private const val MIUI_FIRST_SCREEN_CELL_Y = 2
    private const val POLL_TIMEOUT_MS = 1200L
    private const val RETRY_DEBOUNCE_MS = 500L
    private const val SECOND_HOME_DELAY_MS = 400L

    private val handler = Handler(Looper.getMainLooper())

    private var pendingProvider: ComponentName? = null
    private var pendingBefore: Set<Int> = emptySet()
    private var permissionCallback: (() -> Unit)? = null
    private var appContext: Context? = null
    private var pollUntil = 0L
    private var lastSendAt = 0L
    private var polling = false
    private var waitingSettingsReturn = false
    private var permissionDialogShowing = false
    private var appFocused = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            val provider = pendingProvider ?: return
            val app = appContext ?: return
            val manager = AppWidgetManager.getInstance(app)
            if (hasNewWidget(manager, provider)) {
                finishAndOpen()
                return
            }
            if (SystemClock.elapsedRealtime() < pollUntil) {
                handler.postDelayed(this, 150L)
                return
            }
            polling = false
            if (appFocused && !waitingSettingsReturn && !permissionDialogShowing) {
                val callback = permissionCallback
                if (callback != null) {
                    permissionDialogShowing = true
                    callback()
                }
            }
        }
    }

    fun requestPinAndOpenWidget(
        activity: Activity,
        provider: ComponentName,
        onUnsupported: () -> Unit,
        onPermissionNeeded: () -> Unit
    ) {
        val app = activity.applicationContext
        appContext = app
        val manager = AppWidgetManager.getInstance(app)
        if (isMiuiHome(app)) {
            resetPending()
            if (widgetIds(manager, provider).isNotEmpty()) {
                // Виджет уже добавлен на первый экран — просто открываем его.
                openDefaultScreen(app)
                return
            }
            permissionCallback = onPermissionNeeded
            pendingProvider = provider
            pendingBefore = widgetIds(manager, provider)
            lastSendAt = SystemClock.elapsedRealtime()
            sendMiuiInstallWidget(app, provider)
            startPolling()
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

    fun onResume(activity: Activity) {
        appContext = activity.applicationContext
        if (waitingSettingsReturn) {
            waitingSettingsReturn = false
            retryNow()
        }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            appFocused = false
            return
        }
        val wasFocused = appFocused
        appFocused = true
        if (wasFocused) return
        val provider = pendingProvider ?: return
        val app = appContext ?: return
        if (hasNewWidget(AppWidgetManager.getInstance(app), provider)) {
            finishAndOpen()
        } else if (!waitingSettingsReturn && !permissionDialogShowing && !polling) {
            // Вернулись из системного диалога разрешения MIUI — пробуем ещё раз.
            retryNow()
        }
    }

    fun onPermissionDialogOpenSettings() {
        permissionDialogShowing = false
        waitingSettingsReturn = true
        polling = false
        handler.removeCallbacks(pollRunnable)
    }

    fun onPermissionDialogCancel() {
        resetPending()
    }

    private fun retryNow() {
        val provider = pendingProvider ?: return
        val app = appContext ?: return
        if (polling) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSendAt < RETRY_DEBOUNCE_MS) return
        lastSendAt = now
        sendMiuiInstallWidget(app, provider)
        startPolling()
    }

    private fun startPolling() {
        polling = true
        pollUntil = SystemClock.elapsedRealtime() + POLL_TIMEOUT_MS
        handler.removeCallbacks(pollRunnable)
        handler.postDelayed(pollRunnable, 150L)
    }

    private fun resetPending() {
        pendingProvider = null
        pendingBefore = emptySet()
        permissionCallback = null
        polling = false
        waitingSettingsReturn = false
        permissionDialogShowing = false
        handler.removeCallbacks(pollRunnable)
    }

    private fun sendMiuiInstallWidget(app: Context, provider: ComponentName) {
        val install = Intent("com.miui.home.launcher.action.INSTALL_WIDGET").apply {
            component = ComponentName(MIUI_HOME_PACKAGE, MIUI_INSTALL_WIDGET_RECEIVER)
            putExtra("miui.intent.extra.provider_component_name", provider)
            putExtra("screenId", MIUI_FIRST_SCREEN_ID)
            putExtra("cellX", MIUI_FIRST_SCREEN_CELL_X)
            putExtra("cellY", MIUI_FIRST_SCREEN_CELL_Y)
        }
        try {
            app.sendBroadcast(install)
        } catch (_: Throwable) {
        }
    }

    private fun finishAndOpen() {
        val app = appContext ?: return
        resetPending()
        handler.postDelayed({ openDefaultScreen(app) }, 150L)
    }

    private fun openDefaultScreen(app: Context) {
        launchHome(app)
        // Второй вызов HOME, когда лаунчер уже в фокусе, переводит его
        // на главный (первый) экран — там и находится виджет.
        handler.postDelayed({ launchHome(app) }, SECOND_HOME_DELAY_MS)
    }

    private fun launchHome(app: Context) {
        try {
            app.startActivity(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: Throwable) {
        }
    }

    private fun widgetIds(manager: AppWidgetManager, provider: ComponentName): Set<Int> {
        return try {
            manager.getAppWidgetIds(provider).toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun hasNewWidget(manager: AppWidgetManager, provider: ComponentName): Boolean {
        return widgetIds(manager, provider).any { it !in pendingBefore }
    }

    fun isMiuiHome(context: Context): Boolean {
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
