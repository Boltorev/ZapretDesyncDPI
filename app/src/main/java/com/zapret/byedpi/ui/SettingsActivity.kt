package com.zapret.byedpi.ui

import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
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
import com.zapret.byedpi.core.WarpManager
import com.zapret.byedpi.databinding.ActivitySettingsBinding
import com.zapret.byedpi.service.VpnController
import com.zapret.byedpi.telegram.TelegramPrefs
import com.zapret.byedpi.util.NotificationHelper
import com.zapret.byedpi.widget.WidgetPinHelper
import com.zapret.byedpi.widget.ZapretWidgetProvider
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

    /** "day" / "night" — выбор темы прямо в общем списке тем. */
    private var schedulePickMode: String? = null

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
        setupScheduleSection()
        setupWidgetSection()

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
        setupLogLimitSection()
        setupSettingsSearch()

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
        binding.swWarp.isChecked = WarpManager.isEnabled()
        updateSupercellStatus()
        updateWarpStatus()
        WidgetPinHelper.onResume(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        WidgetPinHelper.onWindowFocusChanged(hasFocus)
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
            binding.swWarp.isChecked = WarpManager.isEnabled()
            updateWarpStatus()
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
        setupWarpSection()
    }

    /** Экспериментальный WARP-фолбэк: выключен по умолчанию, ключи создаются локально. */
    private fun setupWarpSection() {
        binding.swWarp.isChecked = WarpManager.isEnabled()
        binding.btnWarpDomains.setOnClickListener {
            startActivity(Intent(this, WarpDomainsActivity::class.java))
        }
        binding.btnWarpApps.setOnClickListener {
            startActivity(Intent(this, WarpAppListActivity::class.java))
        }
        updateWarpStatus()
        binding.swWarp.setOnCheckedChangeListener { _, checked ->
            if (checked == WarpManager.isEnabled()) return@setOnCheckedChangeListener
            if (!checked) {
                WarpManager.setEnabled(false)
                AppLog.i(TAG, "WARP-фолбэк: выключен")
                updateWarpStatus()
                Toast.makeText(this, R.string.warp_disabled, Toast.LENGTH_SHORT).show()
                restartVpnIfRunning()
                return@setOnCheckedChangeListener
            }
            binding.swWarp.isEnabled = false
            binding.tvWarpStatus.setText(R.string.warp_status_registering)
            lifecycleScope.launch {
                val failure = withContext(Dispatchers.IO) {
                    try {
                        WarpManager.ensureRegistered()
                        null
                    } catch (t: Throwable) {
                        t
                    }
                }
                binding.swWarp.isEnabled = true
                if (failure == null) {
                    WarpManager.setEnabled(true)
                    binding.swWarp.isChecked = true
                    AppLog.i(TAG, "WARP-фолбэк: включён endpoint=${WarpManager.endpoint()}")
                    updateWarpStatus()
                    Toast.makeText(this@SettingsActivity, R.string.warp_register_ok, Toast.LENGTH_LONG).show()
                    restartVpnIfRunning()
                } else {
                    binding.swWarp.isChecked = false
                    updateWarpStatus()
                    AppLog.w(TAG, "WARP регистрация не удалась: ${failure.message}")
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(R.string.warp_register_failed, failure.message ?: "?"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun updateWarpStatus() {
        binding.tvWarpStatus.text = when {
            !WarpManager.isEnabled() -> getString(R.string.warp_status_off)
            !WarpManager.hasConfig() -> getString(R.string.warp_status_no_key)
            else -> getString(R.string.warp_status_on)
        }
        val listsStatus = getString(
            R.string.warp_lists_status,
            WarpManager.forceDomains().size,
            WarpManager.forceApps().size
        )
        binding.tvWarpListsStatus.text = if (
            WarpManager.isEnabled() && WarpManager.hasConfig() &&
            WarpManager.forceApps().isNotEmpty()
        ) {
            listsStatus + getString(R.string.warp_lists_status_apps_on)
        } else {
            listsStatus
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
        val pickMode = schedulePickMode
        val selectedId = when (pickMode) {
            "day" -> ThemeManager.dayThemeId()
            "night" -> ThemeManager.nightThemeId()
            else -> ThemeManager.currentId()
        }
        for (theme in ThemeManager.themes) {
            val selected = theme.id == selectedId
            container.addView(
                buildThemeRow(container, theme, selected) {
                    val mode = schedulePickMode
                    if (mode != null) {
                        ThemeManager.setScheduleTheme(this, mode == "day", theme.id)
                        schedulePickMode = null
                        updateScheduleUi()
                        setupPersonalizationSection()
                        if (ThemeManager.scheduleEnabled()) {
                            pendingScrollY = settingsScrollYForBottom(binding.btnThemeNight)
                            recreate()
                        } else {
                            scrollToScheduleControlsAtBottom()
                        }
                        return@buildThemeRow
                    }
                    if (theme.id == ThemeManager.currentId() && !ThemeManager.scheduleEnabled()) {
                        return@buildThemeRow
                    }
                    pendingScrollY = binding.settingsScroll.scrollY
                    ThemeManager.setTheme(this, theme.id)
                    recreate()
                }
            )
        }
    }

    private fun scrollToView(view: View) {
        binding.settingsScroll.post {
            binding.settingsScroll.smoothScrollTo(0, settingsScrollYFor(view))
        }
    }

    private fun scrollToScheduleControlsAtBottom() {
        binding.settingsScroll.post {
            binding.settingsScroll.smoothScrollTo(
                0,
                settingsScrollYForBottom(binding.btnThemeNight)
            )
        }
    }

    private fun settingsScrollYFor(view: View): Int {
        val viewLoc = IntArray(2)
        val scrollLoc = IntArray(2)
        view.getLocationInWindow(viewLoc)
        binding.settingsScroll.getLocationInWindow(scrollLoc)
        val padding = (16f * resources.displayMetrics.density).toInt()
        return (binding.settingsScroll.scrollY + viewLoc[1] - scrollLoc[1] - padding)
            .coerceAtLeast(0)
    }

    /** Прокручивает так, чтобы кнопки день/ночь остались у нижнего края экрана. */
    private fun settingsScrollYForBottom(view: View): Int {
        val viewLoc = IntArray(2)
        val scrollLoc = IntArray(2)
        view.getLocationInWindow(viewLoc)
        binding.settingsScroll.getLocationInWindow(scrollLoc)
        val bottomInContent = binding.settingsScroll.scrollY +
            (viewLoc[1] + view.height - scrollLoc[1])
        val margin = (24f * resources.displayMetrics.density).toInt()
        return (bottomInContent - binding.settingsScroll.height + margin).coerceAtLeast(0)
    }

    private fun buildThemeRow(
        parent: android.view.ViewGroup,
        theme: ThemeManager.ThemeOption,
        selected: Boolean,
        onClick: () -> Unit
    ): View {
        val row = layoutInflater.inflate(R.layout.item_theme_option, parent, false)
        val card = row as MaterialCardView
        val swatchBg = row.findViewById<View>(R.id.swatchBg)
        val swatchAccent = row.findViewById<View>(R.id.swatchAccent)
        val name = row.findViewById<TextView>(R.id.tvThemeName)
        val description = row.findViewById<TextView>(R.id.tvThemeDescription)
        val radio = row.findViewById<RadioButton>(R.id.rbThemeChoice)
        val density = resources.displayMetrics.density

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
        radio.isChecked = selected
        if (selected) {
            card.setStrokeColor(ThemeManager.resolveColor(this, R.attr.zpBrand))
            card.strokeWidth = (2f * density).toInt().coerceAtLeast(2)
        }
        card.setOnClickListener { onClick() }
        return row
    }

    private fun setupScheduleSection() {
        updateScheduleUi()
        binding.swThemeSchedule.setOnCheckedChangeListener { _, checked ->
            if (checked == ThemeManager.scheduleEnabled()) return@setOnCheckedChangeListener
            schedulePickMode = null
            pendingScrollY = binding.settingsScroll.scrollY
            ThemeManager.setSchedule(this, checked)
            recreate()
        }
        binding.btnThemeDay.setOnClickListener { toggleSchedulePick("day") }
        binding.btnThemeNight.setOnClickListener { toggleSchedulePick("night") }
    }

    private fun toggleSchedulePick(mode: String) {
        schedulePickMode = if (schedulePickMode == mode) null else mode
        updateScheduleUi()
        setupPersonalizationSection()
        if (schedulePickMode != null) {
            scrollToView(binding.themeList)
        } else {
            scrollToScheduleControlsAtBottom()
        }
    }

    private fun updateScheduleUi() {
        val day = themeTitle(ThemeManager.dayThemeId())
        val night = themeTitle(ThemeManager.nightThemeId())
        binding.swThemeSchedule.isChecked = ThemeManager.scheduleEnabled()
        val hint = when (schedulePickMode) {
            "day" -> getString(R.string.theme_pick_hint_day)
            "night" -> getString(R.string.theme_pick_hint_night)
            else -> getString(R.string.theme_schedule_hint, day, night)
        }
        binding.tvThemeScheduleHint.text = hint
        binding.btnThemeDay.text = when (schedulePickMode) {
            "day" -> getString(R.string.theme_day_pick)
            else -> getString(R.string.theme_day_button, day)
        }
        binding.btnThemeNight.text = when (schedulePickMode) {
            "night" -> getString(R.string.theme_night_pick)
            else -> getString(R.string.theme_night_button, night)
        }
    }

    private fun themeTitle(id: String): String {
        val option = ThemeManager.themes.firstOrNull { it.id == id }
        return if (option != null) getString(option.titleRes) else id
    }

    private fun setupWidgetSection() {
        if (WidgetPinHelper.isMiuiHome(this)) {
            binding.tvWidgetPermissionHint.visibility = View.VISIBLE
            binding.btnWidgetPermissionSettings.visibility = View.VISIBLE
            binding.btnWidgetPermissionSettings.setOnClickListener {
                openAppDetailsSettings()
            }
        } else {
            binding.tvWidgetPermissionHint.visibility = View.GONE
            binding.btnWidgetPermissionSettings.visibility = View.GONE
        }
        binding.btnAddWidget.setOnClickListener {
            val provider = ComponentName(applicationContext, ZapretWidgetProvider::class.java)
            WidgetPinHelper.requestPinAndOpenWidget(
                this,
                provider,
                onUnsupported = {
                    Toast.makeText(
                        this,
                        R.string.widget_add_unavailable,
                        Toast.LENGTH_LONG
                    ).show()
                },
                onPermissionNeeded = { showWidgetPermissionDialog() }
            )
        }
    }

    private fun openAppDetailsSettings(): Boolean {
        return try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun showWidgetPermissionDialog() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(R.string.widget_permission_title)
            .setMessage(R.string.widget_permission_message)
            .setPositiveButton(R.string.widget_permission_open) { _, _ ->
                WidgetPinHelper.onPermissionDialogOpenSettings()
                if (!openAppDetailsSettings()) {
                    WidgetPinHelper.onPermissionDialogCancel()
                }
            }
            .setNegativeButton(R.string.widget_permission_cancel) { _, _ ->
                WidgetPinHelper.onPermissionDialogCancel()
            }
            .setOnCancelListener {
                WidgetPinHelper.onPermissionDialogCancel()
            }
            .show()
    }

    private fun setupLogLimitSection() {
        val limits = intArrayOf(200, 500, 1000, 2000)
        val labels = limits.map { getString(R.string.log_limit_format, it) }
        binding.spLogLimit.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val current = AppLog.maxEntries()
        val index = limits.indexOf(current).let { if (it >= 0) it else 1 }
        binding.spLogLimit.setSelection(index, false)
        binding.spLogLimit.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val limit = limits[position]
                    if (limit != AppLog.maxEntries()) {
                        AppLog.setMaxEntries(limit)
                        AppLog.i(TAG, "Лимит журнала: $limit")
                    }
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
    }

    private fun setupSettingsSearch() {
        binding.etSettingsSearch.addTextChangedListener(
            object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    filterSettings(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            }
        )
    }

    private fun filterSettings(rawQuery: String) {
        val query = rawQuery.trim().lowercase(Locale.getDefault())
        val content = binding.settingsContent
        var firstMatch: View? = null
        var anyMatch = false
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !is MaterialCardView) continue
            val matches = query.isEmpty() || cardSearchText(child).contains(query)
            child.visibility = if (matches) View.VISIBLE else View.GONE
            if (matches) {
                anyMatch = true
                if (query.isNotEmpty() && firstMatch == null) firstMatch = child
            }
        }
        binding.tvSettingsNoResults.visibility =
            if (query.isNotEmpty() && !anyMatch) View.VISIBLE else View.GONE
        if (query.isNotEmpty() && firstMatch != null) {
            val target = firstMatch
            binding.settingsScroll.post {
                binding.settingsScroll.smoothScrollTo(0, target.top.coerceAtLeast(0))
            }
        }
    }

    private fun cardSearchText(view: View): String {
        val sb = StringBuilder()
        fun collect(v: View) {
            when (v) {
                is TextView -> sb.append(v.text).append(' ')
                is android.view.ViewGroup -> {
                    for (i in 0 until v.childCount) collect(v.getChildAt(i))
                }
            }
        }
        collect(view)
        return sb.toString().lowercase(Locale.getDefault())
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
