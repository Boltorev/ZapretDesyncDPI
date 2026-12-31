package com.zapret.byedpi.ui

import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.core.WarpManager
import com.zapret.byedpi.databinding.ActivityWarpAppsBinding
import com.zapret.byedpi.service.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Список приложений для тестового режима WARP.
 * Только при явно включённом переключателе тестового режима VPN
 * захватывает лишь выбранные приложения, а весь их TCP-трафик идёт
 * строго через WARP. По умолчанию список сохраняется, но не ограничивает VPN.
 */
class WarpAppListActivity : ZapretActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityWarpAppsBinding
    private lateinit var adapter: AppListAdapter
    private var allApps: List<AppEntry> = emptyList()
    private val selected = WarpManager.forceApps().toMutableSet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWarpAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = AppListAdapter { packageName, checked ->
            if (checked) selected += packageName else selected -= packageName
            render()
        }
        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter

        binding.swForceAppMode.isChecked = WarpManager.isForceAppMode()
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }
        binding.etSearch.addTextChangedListener(
            object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = render()
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            }
        )
        loadApps()
    }

    private fun loadApps() {
        binding.tvCount.text = getString(R.string.app_list_loading)
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = packageManager
                pm.getInstalledApplications(0)
                    .asSequence()
                    .filter { it.packageName != packageName }
                    .map {
                        AppEntry(
                            packageName = it.packageName,
                            label = pm.getApplicationLabel(it).toString()
                        )
                    }
                    .sortedBy { it.label.lowercase() }
                    .toList()
            }
            allApps = apps
            render()
        }
    }

    private fun render() {
        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = if (query.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.lowercase().contains(query) ||
                    it.packageName.lowercase().contains(query)
            }
        }
        val ordered = filtered.sortedWith(
            compareByDescending<AppEntry> { it.packageName in selected }
                .thenBy { it.label.lowercase() }
        )
        adapter.submit(ordered, selected, true)
        binding.tvCount.text = getString(
            R.string.app_list_count,
            selected.size,
            allApps.size
        )
    }

    private fun save() {
        val testMode = binding.swForceAppMode.isChecked && selected.isNotEmpty()
        WarpManager.setForceApps(selected)
        WarpManager.setForceAppMode(testMode)
        AppLog.i(
            "Warp",
            "WARP force apps saved: ${selected.size} testMode=$testMode"
        )
        Toast.makeText(
            this,
            if (testMode) {
                getString(R.string.warp_apps_saved, selected.size)
            } else {
                getString(R.string.warp_apps_saved_off, selected.size)
            },
            Toast.LENGTH_LONG
        ).show()
        if (selected.isEmpty()) {
            Toast.makeText(this, R.string.warp_apps_empty_hint, Toast.LENGTH_LONG).show()
        }

        if (VpnRuntime.state.value.phase == VpnPhase.RUNNING ||
            VpnRuntime.state.value.phase == VpnPhase.STARTING ||
            VpnRuntime.state.value.phase == VpnPhase.STOPPING
        ) {
            Toast.makeText(this, R.string.vpn_restarting, Toast.LENGTH_LONG).show()
            lifecycleScope.launch {
                VpnController.restart(this@WarpAppListActivity)
                finish()
            }
        } else {
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        com.zapret.byedpi.core.LocaleManager.applyIfNeeded(this)
    }
}
