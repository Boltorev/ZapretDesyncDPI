package com.zapret.byedpi.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.ThemeManager
import com.zapret.byedpi.util.NotificationHelper

/**
 * Базовая Activity: применяет выбранную тему до super.onCreate и следит,
 * чтобы при возврате на уже открытый экран тема/язык обновились.
 */
open class ZapretActivity : AppCompatActivity() {
    private var appliedThemeId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        appliedThemeId = ThemeManager.currentId()
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        LocaleManager.applyIfNeeded(this)
        if (appliedThemeId != ThemeManager.currentId()) {
            AppLog.i(TAG, "Тема изменилась — пересоздаём экран")
            NotificationHelper.refreshActive(this)
            recreate()
        }
    }

    companion object {
        private const val TAG = "Theme"
    }
}
