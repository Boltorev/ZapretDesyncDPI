package com.zapret.byedpi.core

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import androidx.appcompat.view.ContextThemeWrapper
import com.zapret.byedpi.R
import com.zapret.byedpi.util.NotificationHelper

/**
 * Персонализация оформления: выбирает одну из встроенных тем.
 *
 * Тема хранится в Prefs и применяется в базовой Activity до super.onCreate,
 * поэтому переключение сразу меняет все экраны. Ключи цветов оформлены как
 * атрибуты темы (zpSurface, zpCard и т.д.), а не как @color/..., чтобы
 * layout'ы автоматически подхватывали выбранную палитру.
 */
object ThemeManager {
    private const val KEY_THEME = "ui_theme"

    data class ThemeOption(
        val id: String,
        val themeRes: Int,
        val titleRes: Int,
        val descriptionRes: Int
    )

    val themes: List<ThemeOption> = buildList {
        add(ThemeOption(
            id = "default",
            themeRes = R.style.Theme_ZapretDesyncDPI,
            titleRes = R.string.theme_default,
            descriptionRes = R.string.theme_default_desc
        ))
        add(ThemeOption(
            id = "midnight",
            themeRes = R.style.Theme_ZapretDesyncDPI_Midnight,
            titleRes = R.string.theme_midnight,
            descriptionRes = R.string.theme_midnight_desc
        ))
        add(ThemeOption(
            id = "ocean",
            themeRes = R.style.Theme_ZapretDesyncDPI_Ocean,
            titleRes = R.string.theme_ocean,
            descriptionRes = R.string.theme_ocean_desc
        ))
        add(ThemeOption(
            id = "ruby",
            themeRes = R.style.Theme_ZapretDesyncDPI_Ruby,
            titleRes = R.string.theme_ruby,
            descriptionRes = R.string.theme_ruby_desc
        ))
        add(ThemeOption(
            id = "sunset",
            themeRes = R.style.Theme_ZapretDesyncDPI_Sunset,
            titleRes = R.string.theme_sunset,
            descriptionRes = R.string.theme_sunset_desc
        ))
        add(ThemeOption(
            id = "lavender",
            themeRes = R.style.Theme_ZapretDesyncDPI_Lavender,
            titleRes = R.string.theme_lavender,
            descriptionRes = R.string.theme_lavender_desc
        ))
        add(ThemeOption(
            id = "sky",
            themeRes = R.style.Theme_ZapretDesyncDPI_Sky,
            titleRes = R.string.theme_sky,
            descriptionRes = R.string.theme_sky_desc
        ))
        add(ThemeOption(
            id = "rose",
            themeRes = R.style.Theme_ZapretDesyncDPI_Rose,
            titleRes = R.string.theme_rose,
            descriptionRes = R.string.theme_rose_desc
        ))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(ThemeOption(
                id = "dynamic",
                themeRes = R.style.Theme_ZapretDesyncDPI_Dynamic,
                titleRes = R.string.theme_dynamic,
                descriptionRes = R.string.theme_dynamic_desc
            ))
        }
    }

    fun currentId(): String {
        val stored = Prefs.getString(KEY_THEME, "default")
        return if (themes.any { it.id == stored }) stored else "default"
    }

    fun currentOption(): ThemeOption =
        themes.firstOrNull { it.id == currentId() } ?: themes.first()

    fun themeRes(): Int = currentOption().themeRes

    fun setTheme(context: Context, id: String) {
        if (themes.none { it.id == id }) return
        Prefs.putString(KEY_THEME, id)
        AppLog.i(TAG, "Тема оформления: $id")
        NotificationHelper.refreshActive(context)
    }

    fun apply(activity: Activity) {
        activity.setTheme(themeRes())
    }

    fun resolveColor(context: Context, attr: Int): Int =
        resolveColorForTheme(context, themeRes(), attr)

    fun resolveColorForTheme(context: Context, themeRes: Int, attr: Int): Int {
        val themed = ContextThemeWrapper(context, themeRes)
        val ta = themed.obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, Color.BLACK)
        } finally {
            ta.recycle()
        }
    }

    private const val TAG = "Theme"
}
