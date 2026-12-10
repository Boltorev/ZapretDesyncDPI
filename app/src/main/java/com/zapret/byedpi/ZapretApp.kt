package com.zapret.byedpi

import android.app.Application
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.EngineConfig
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.Prefs
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.util.NotificationHelper

/**
 * Application-класс — самая ранняя точка входа в процесс приложения.
 *
 * Здесь:
 *  1. инициализируем SharedPreferences (Prefs);
 *  2. создаём канал уведомлений (Android 8+ требует канал заранее);
 *  3. пишем первую запись в журнал.
 *
 * Класс зарегистрирован в AndroidManifest.xml через android:name=".ZapretApp".
 */
class ZapretApp : Application() {

    override fun onCreate() {
        super.onCreate()

        Prefs.init(this)
        // Встроенный чёрный список (AdGuard exclusions): без desync.
        DomainStore.initExclusions(this)
        // Язык применяется в attachBaseContext каждой активности и службы;
        // здесь только убираем настройки AppCompat от прошлых версий.
        LocaleManager.resetLegacyOnce()
        NotificationHelper.createChannel(this)

        /*
         * Показываем в UI сохранённый выбор ещё до запуска службы.
         * Раньше здесь всегда стоял EngineConfig.PRESET_LABEL ("SIMPLE"),
         * поэтому главный экран писал SIMPLE независимо от выбранного
         * пресета (жалоба по логу 0.9.7).
         */
        val forced = AutopilotStore.forcedStrategy()
        val storedPreset = when {
            AutopilotStore.isManual() ->
                AutopilotStore.manualPreset() ?: EngineConfig.strategies().first().name
            forced != null -> forced
            else -> EngineConfig.strategies().first().name
        }
        VpnRuntime.update {
            it.copy(presetName = storedPreset)
        }

        AppLog.i(TAG, "Приложение запущено")
        val firstStrategy = EngineConfig.strategies().first()
        AppLog.i(
            TAG,
            "Стратегия по умолчанию: ${firstStrategy.name}, " +
                "аргументы: ${EngineConfig.argsPreview(firstStrategy)}"
        )
    }

    companion object {
        private const val TAG = "App"
    }
}
