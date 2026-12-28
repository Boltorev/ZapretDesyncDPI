package com.zapret.byedpi.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.card.MaterialCardView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.Autostart
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.SettingsBackup
import com.zapret.byedpi.core.SupercellDns
import com.zapret.byedpi.core.ThemeManager
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.databinding.ActivitySettingsBinding
import com.zapret.byedpi.service.VpnController
import com.zapret.byedpi.telegram.TelegramPrefs
import com.zapret.byedpi.util.NotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Настройки: приложения и домены, автозапуск, резервная копия.
 *
 * Автозапуск по умолчанию выключен: пользователь сам отмечает, что поднимать
 * после перезагрузки — VPN, Telegram-прокси или и то и другое.
 */
class SettingsActivity : ZapretActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivitySettingsBinding

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val saved = SettingsBackup.export(this, uri)
        Toast.makeText(
            this,
            if (saved) R.string.backup_export_ok else R.string.backup_export_fail,
            Toast.LENGTH_LONG
        ).show()
        if (saved) AppLog.i(TAG, "Настройки сохранены: $uri")
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        confirmImport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        binding.bottomNav.selectedItemId = R.id.nav_settings
        setContentView(binding.root)
        restoreScrollPosition(savedInstanceState)

        binding.btnApps.setOnClickListener {
            startActivity(Intent(this, AppListActivity::class.java))
        }
        binding.btnDomains.setOnClickListener {
            startActivity(Intent(this, DomainListActivity::class.java))
        }
        binding.btnDiagnostics.setOnClickListener {
            // Проверка и диагностика теперь живут вместе с журналом.
            startActivity(Intent(this, LogActivity::class.java))
        }

        setupLanguageSection()
        setupPersonalizationSection()

        // Автозапуск: сохраняем сразу, отдельной кнопки не нужно.
        binding.swAutostartVpn.isChecked = Autostart.vpnEnabled()
        binding.swAutostartProxy.isChecked = Autostart.proxyEnabled()
        binding.swAutostartVpn.setOnCheckedChangeListener { _, checked ->
            Autostart.setVpn(checked)
            AppLog.i(TAG, "Автозапуск VPN: ${if (checked) "включён" else "выключен"}")
        }
        binding.swAutostartProxy.setOnCheckedChangeListener { _, checked ->
            Autostart.setProxy(checked)
            AppLog.i(TAG, "Автозапуск прокси: ${if (checked) "включён" else "выключен"}")
        }

        binding.btnBackupExport.setOnClickListener {
            exportLauncher.launch(SettingsBackup.suggestFileName())
        }
        binding.btnBackupImport.setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        setupNetworkSection()

        binding.bottomNav.setOnItemSelectedListener { item ->
            BottomNavNavigator.navigate(this, R.id.nav_settings, item.itemId)
            true
        }
    }

    override fun onResume() {
        super.onResume()
        com.zapret.byedpi.core.LocaleManager.applyIfNeeded(this)
        binding.bottomNav.selectedItemId = R.id.nav_settings
        binding.swAutostartVpn.isChecked = Autostart.vpnEnabled()
        binding.swAutostartProxy.isChecked = Autostart.proxyEnabled()
        binding.swSupercellDns.isChecked = SupercellDns.enabled()
        binding.swProxyBypass.isChecked = TelegramPrefs.viaBypass()
        updateSupercellStatus()
    }

    private fun confirmImport(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_import)
            .setMessage(R.string.backup_import_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ -> doImport(uri) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun doImport(uri: Uri) {
        lifecycleScope.launch {
            val themeBefore = ThemeManager.currentId()
            val count = withContext(Dispatchers.IO) { SettingsBackup.import(this@SettingsActivity, uri) }
            if (count < 0) {
                Toast.makeText(this@SettingsActivity, R.string.backup_import_fail, Toast.LENGTH_LONG).show()
                return@launch
            }
            val themeChanged = ThemeManager.currentId() != themeBefore
            if (themeChanged) NotificationHelper.refreshActive(this@SettingsActivity)
            binding.swAutostartVpn.isChecked = Autostart.vpnEnabled()
            binding.swAutostartProxy.isChecked = Autostart.proxyEnabled()
            Toast.makeText(this@SettingsActivity, R.string.backup_import_ok, Toast.LENGTH_LONG).show()
            AppLog.i(TAG, "Настройки восстановлены из копии ($count ключей)")

            // Новые правила приложений и домены применяются только после
            // перезапуска туннеля.
            if (com.zapret.byedpi.core.VpnRuntime.state.value.phase ==
                com.zapret.byedpi.core.VpnPhase.RUNNING
            ) {
                VpnController.restartAsync(this@SettingsActivity)
            }
            if (themeChanged) {
                pendingScrollY = binding.settingsScroll.scrollY
                recreate()
            }
        }
    }

    /** Возвращает экран настроек на то же место после пересоздания (смена темы/языка). */
    private fun restoreScrollPosition(savedInstanceState: Bundle?) {
        val target = if (pendingScrollY >= 0) {
            pendingScrollY
        } else {
            savedInstanceState?.getInt(KEY_SCROLL_Y, -1) ?: -1
        }
        pendingScrollY = -1
        if (target > 0) {
            binding.settingsScroll.post { binding.settingsScroll.scrollTo(0, target) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::binding.isInitialized) {
            outState.putInt(KEY_SCROLL_Y, binding.settingsScroll.scrollY)
        }
    }

    companion object {
        private const val TAG = "Settings"
        private const val KEY_SCROLL_Y = "settings_scroll_y"
        private var pendingScrollY = -1
    }

    /**
     * Сеть и DNS: DNS для игр Supercell и маршрут Telegram-прокси.
     *
     * Обе настройки применяются только после перезапуска туннеля, поэтому
     * если обход уже работает — сразу перезапускаем его.
     */
    private fun setupNetworkSection() {
        binding.swSupercellDns.isChecked = SupercellDns.enabled()
        binding.swSupercellDns.setOnCheckedChangeListener { _, checked ->
            if (checked == SupercellDns.enabled()) return@setOnCheckedChangeListener
            SupercellDns.setEnabled(checked)
            AppLog.i(TAG, "DNS для игр Supercell: ${if (checked) "включён" else "выключен"}")
            Toast.makeText(this, R.string.supercell_dns_saved, Toast.LENGTH_LONG).show()
            updateSupercellStatus()
            restartVpnIfRunning()
        }
        binding.btnSupercellRefresh.setOnClickListener {
            binding.btnSupercellRefresh.isEnabled = false
            lifecycleScope.launch {
                val records = withContext(Dispatchers.IO) { SupercellDns.refreshNow() }
                val status = SupercellDns.status()
                binding.btnSupercellRefresh.isEnabled = true
                updateSupercellStatus()
                val message = when {
                    records.isEmpty() -> getString(R.string.supercell_refresh_failed)
                    records.size < SupercellDns.hostCount() ->
                        getString(R.string.supercell_refresh_partial, records.size, SupercellDns.hostCount())
                    else -> getString(R.string.supercell_refresh_ok, records.size, SupercellDns.hostCount())
                }
                Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
                AppLog.i(
                    TAG,
                    "DNS Supercell обновлён вручную: записей ${status.records}/${status.total}"
                )
                restartVpnIfRunning()
            }
        }

        binding.swProxyBypass.isChecked = TelegramPrefs.viaBypass()
        binding.swProxyBypass.setOnCheckedChangeListener { _, checked ->
            if (checked == TelegramPrefs.viaBypass()) return@setOnCheckedChangeListener
            TelegramPrefs.setViaBypass(checked)
            AppLog.i(TAG, "Прокси через обход: ${if (checked) "включён" else "выключен"}")
            Toast.makeText(this, R.string.proxy_bypass_saved, Toast.LENGTH_LONG).show()
            restartVpnIfRunning()
        }
    }

    private fun updateSupercellStatus() {
        val status = SupercellDns.status()
        val updated = if (status.updatedAt > 0L) {
            SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(status.updatedAt))
        } else {
            null
        }
        val text = when {
            !status.enabled && SupercellDns.hasInstalledGame(this) ->
                getString(R.string.supercell_status_game_off)
            !status.enabled && status.records > 0 ->
                getString(R.string.supercell_status_off_with_cache, status.records, status.total)
            !status.enabled ->
                getString(R.string.supercell_status_off)
            !status.complete ->
                getString(R.string.supercell_status_partial, status.records, status.total)
            updated != null ->
                getString(R.string.supercell_status_ready, status.records, status.total, updated)
            else ->
                getString(R.string.supercell_status_loaded, status.records, status.total)
        }
        binding.tvSupercellStatus.text = text
    }

    private fun setupPersonalizationSection() {
        val container = binding.themeList
        container.removeAllViews()
        val density = resources.displayMetrics.density
        val selectedId = ThemeManager.currentId()
        for (theme in ThemeManager.themes) {
            val row = layoutInflater.inflate(R.layout.item_theme_option, container, false)
            val card = row as MaterialCardView
            val swatchBg = row.findViewById<View>(R.id.swatchBg)
            val swatchAccent = row.findViewById<View>(R.id.swatchAccent)
            val name = row.findViewById<TextView>(R.id.tvThemeName)
            val description = row.findViewById<TextView>(R.id.tvThemeDescription)
            val radio = row.findViewById<RadioButton>(R.id.rbThemeChoice)

            val surface = ThemeManager.resolveColorForTheme(this, theme.themeRes, R.attr.zpSurface)
            val outline = ThemeManager.resolveColorForTheme(this, theme.themeRes, R.attr.zpOutline)
            val brand = ThemeManager.resolveColorForTheme(this, theme.themeRes, R.attr.zpBrand)
            swatchBg.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(surface)
                setStroke((1f * density).toInt().coerceAtLeast(1), outline)
            }
            swatchAccent.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(brand)
            }
            name.text = getString(theme.titleRes)
            description.text = getString(theme.descriptionRes)
            val selected = theme.id == selectedId
            radio.isChecked = selected
            if (selected) {
                card.setStrokeColor(ThemeManager.resolveColor(this, R.attr.zpBrand))
                card.strokeWidth = (2f * density).toInt().coerceAtLeast(2)
            }
            card.setOnClickListener {
                if (theme.id == ThemeManager.currentId()) return@setOnClickListener
                pendingScrollY = binding.settingsScroll.scrollY
                ThemeManager.setTheme(this, theme.id)
                recreate()
            }
            container.addView(row)
        }
    }

    /** Перезапускает обход, если он запущен: новые настройки читаются при старте. */
    private fun restartVpnIfRunning() {
        if (VpnRuntime.state.value.phase == VpnPhase.RUNNING) {
            VpnController.restartAsync(this)
        }
    }
    /** Язык интерфейса: «как в системе», русский, английский, китайский. */
    private fun setupLanguageSection() {
        val current = LocaleManager.current()
        when (current) {
            LocaleManager.RUSSIAN -> binding.rbLangRu.isChecked = true
            LocaleManager.ENGLISH -> binding.rbLangEn.isChecked = true
            LocaleManager.CHINESE -> binding.rbLangZh.isChecked = true
            else -> binding.rbLangSystem.isChecked = true
        }

        binding.btnLanguageSave.setOnClickListener {
            val tag = when {
                binding.rbLangRu.isChecked -> LocaleManager.RUSSIAN
                binding.rbLangEn.isChecked -> LocaleManager.ENGLISH
                binding.rbLangZh.isChecked -> LocaleManager.CHINESE
                else -> LocaleManager.SYSTEM
            }
            val changed = tag != current
            LocaleManager.set(tag)
            // Названия каналов и уже показанные уведомления — на новом языке.
            val localized = LocaleManager.wrap(applicationContext)
            NotificationHelper.createChannel(localized)
            NotificationHelper.refreshActive(localized)
            Toast.makeText(this, R.string.language_saved, Toast.LENGTH_SHORT).show()
            if (changed) {
                // Пересоздаём экран: attachBaseContext применит новую локаль.
                pendingScrollY = binding.settingsScroll.scrollY
                recreate()
            }
        }
    }
}
