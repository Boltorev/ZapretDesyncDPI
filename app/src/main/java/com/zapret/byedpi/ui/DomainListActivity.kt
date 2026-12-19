package com.zapret.byedpi.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.databinding.ActivityDomainsBinding
import com.zapret.byedpi.service.VpnController
import kotlinx.coroutines.launch

/**
 * Редактор открытых списков доменов:
 *  - белый список — домены, для которых применяется обход DPI;
 *  - чёрный список — домены без desync (приоритетнее белого).
 */
class DomainListActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityDomainsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDomainsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }

        binding.etWhitelist.setText(DomainStore.loadWhitelistText(this))
        binding.etBlacklist.setText(DomainStore.loadBlacklistText(this))
        updateCounts()

        binding.etWhitelist.addTextChangedListener(simpleWatcher { updateCounts() })
        binding.etBlacklist.addTextChangedListener(simpleWatcher { updateCounts() })
    }

    private fun simpleWatcher(onChange: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = onChange()
        override fun afterTextChanged(s: Editable?) = Unit
    }

    private fun countDomains(text: CharSequence?): Int =
        text?.toString().orEmpty()
            .lineSequence()
            .map { it.trim() }
            .count { it.isNotEmpty() && !it.startsWith("#") }

    private fun updateCounts() {
        val white = countDomains(binding.etWhitelist.text)
        val black = countDomains(binding.etBlacklist.text)
        binding.tvWhitelistCount.text = getString(R.string.domains_count_whitelist, white)
        binding.tvBlacklistCount.text = getString(R.string.domains_count_blacklist, black)
    }

    private fun save() {
        val whiteText = binding.etWhitelist.text?.toString().orEmpty()
        val blackText = binding.etBlacklist.text?.toString().orEmpty()
        val (white, black) = DomainStore.saveLists(this, whiteText, blackText)
        binding.etWhitelist.setText(DomainStore.loadWhitelistText(this))
        binding.etBlacklist.setText(DomainStore.loadBlacklistText(this))
        updateCounts()
        AppLog.i("Domains", "Сохранены списки: белый=$white чёрный=$black")
        Toast.makeText(
            this,
            getString(R.string.domains_saved_both, white, black),
            Toast.LENGTH_SHORT
        ).show()

        if (VpnRuntime.state.value.phase == VpnPhase.RUNNING ||
            VpnRuntime.state.value.phase == VpnPhase.STARTING ||
            VpnRuntime.state.value.phase == VpnPhase.STOPPING
        ) {
            Toast.makeText(this, R.string.vpn_restarting, Toast.LENGTH_LONG).show()
            lifecycleScope.launch {
                VpnController.restart(this@DomainListActivity)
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
