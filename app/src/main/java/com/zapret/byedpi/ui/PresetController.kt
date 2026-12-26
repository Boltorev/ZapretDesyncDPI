package com.zapret.byedpi.ui

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutoStateStore
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.NativeConfig
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.service.VpnController
import kotlinx.coroutines.launch

/**
 * Ручной выбор пресета — общий для главного экрана и Автопилота.
 *
 * В ручном режиме AutoRotator и автоприменение Автопилота отключены,
 * диагностика продолжает работать. «Сбросить» возвращает автоматику:
 * AUTOPILOT_CUSTOM, если он есть и актуален, иначе обычный автовыбор.
 */
class PresetController(
    private val activity: AppCompatActivity,
    private val onChange: () -> Unit
) {

    fun displayName(name: String?): String = when {
        name == null -> "—"
        name == "AUTOPILOT_CUSTOM" -> AutopilotStore.customLabel() ?: name
        else -> name
    }

    fun showChooser() {
        // label -> значение пресета; пустое значение = «Авто».
        val items = mutableListOf<Pair<String, String>>()
        items += activity.getString(R.string.autopilot_preset_auto) to ""
        for (name in NativeConfig.presetNames) {
            items += name to name
        }
        if (AutopilotStore.hasValidCustom()) {
            items += displayName("AUTOPILOT_CUSTOM") to "AUTOPILOT_CUSTOM"
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.autopilot_preset_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which ->
                val value = items.getOrNull(which)?.second ?: return@setItems
                if (value.isEmpty()) {
                    resetToAuto()
                } else {
                    applyManual(value)
                }
            }
            .show()
    }

    fun resetToAuto() {
        AutopilotStore.resetToAuto()
        // «Авто» — свежий подбор под текущую сеть; ручные пресеты это не трогают.
        AutoStateStore.reset()
        AppLog.i(
            "Autopilot",
            "Сброс к автоматике: ${AutopilotStore.forcedStrategy() ?: "автовыбор"}"
        )
        Toast.makeText(activity, R.string.autopilot_reset_done, Toast.LENGTH_SHORT).show()
        onChange()
        restartIfRunning()
    }

    private fun applyManual(preset: String) {
        AutopilotStore.selectManualPreset(preset)
        if (!AutopilotStore.isManual()) {
            // AUTOPILOT_CUSTOM без сохранённых аргументов применять нечего.
            Toast.makeText(activity, R.string.autopilot_preset_empty, Toast.LENGTH_LONG).show()
            onChange()
            return
        }
        AppLog.i(
            "Autopilot",
            "Ручной пресет: $preset, авто-ротация и автоподбор отключены"
        )
        Toast.makeText(
            activity,
            activity.getString(R.string.autopilot_preset_applied, displayName(preset)),
            Toast.LENGTH_LONG
        ).show()
        onChange()
        restartIfRunning()
    }

    private fun restartIfRunning() {
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) return
        activity.lifecycleScope.launch {
            VpnController.restart(activity)
            onChange()
        }
    }
}
