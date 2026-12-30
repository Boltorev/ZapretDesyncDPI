package com.zapret.byedpi.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.core.WarpManager
import com.zapret.byedpi.databinding.ActivityWarpDomainsBinding
import com.zapret.byedpi.service.VpnController
import kotlinx.coroutines.launch

/**
 * Отдельный список доменов для ручной проверки WARP.
 * Такие домены идут строго через WARP, без обычного обхода и fallback.
 */
class WarpDomainsActivity : ZapretActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityWarpDomainsBinding
    private var fullText: String = ""
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWarpDomainsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }

        fullText = WarpManager.forceDomainsText()
        binding.etSearch.addTextChangedListener(simpleWatcher { render() })
        binding.etWarpDomains.addTextChangedListener(simpleWatcher {
            if (!updating && binding.etSearch.text.isNullOrBlank()) {
                fullText = binding.etWarpDomains.text?.toString().orEmpty()
            }
            updateCount()
        })
        render()
    }

    private fun simpleWatcher(onChange: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = onChange()
        override fun afterTextChanged(s: Editable?) = Unit
    }

    private fun countDomains(text: String): Int =
        text.lineSequence()
            .map { it.trim() }
            .count { it.isNotEmpty() && !it.startsWith("#") }

    private fun render() {
        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val total = countDomains(fullText)
        updating = true
        if (query.isEmpty()) {
            binding.etWarpDomains.isEnabled = true
            if (binding.etWarpDomains.text?.toString().orEmpty() != fullText) {
                binding.etWarpDomains.setText(fullText)
                binding.etWarpDomains.setSelection(binding.etWarpDomains.text?.length ?: 0)
            }
            binding.tvCount.text = getString(R.string.domains_saved, total)
        } else {
            binding.etWarpDomains.isEnabled = false
            val matches = fullText.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .filter { it.lowercase().contains(query) }
                .toList()
            binding.etWarpDomains.setText(matches.joinToString("\n"))
            binding.tvCount.text = getString(R.string.domains_search_found, matches.size, total)
        }
        updating = false
    }

    private fun updateCount() {
        if (binding.etSearch.text.isNullOrBlank()) {
            binding.tvCount.text = getString(R.string.domains_saved, countDomains(fullText))
        }
    }

    private fun save() {
        val saved = WarpManager.setForceDomainsText(fullText)
        fullText = WarpManager.forceDomainsText()
        binding.etSearch.setText("")
        render()
        AppLog.i("Warp", "WARP force domains saved: $saved")
        Toast.makeText(
            this,
            getString(R.string.warp_domains_saved, saved),
            Toast.LENGTH_SHORT
        ).show()

        if (VpnRuntime.state.value.phase == VpnPhase.RUNNING ||
            VpnRuntime.state.value.phase == VpnPhase.STARTING ||
            VpnRuntime.state.value.phase == VpnPhase.STOPPING
        ) {
            Toast.makeText(this, R.string.vpn_restarting, Toast.LENGTH_LONG).show()
            lifecycleScope.launch {
                VpnController.restart(this@WarpDomainsActivity)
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
