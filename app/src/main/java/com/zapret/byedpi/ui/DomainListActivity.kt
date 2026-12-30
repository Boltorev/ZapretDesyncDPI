package com.zapret.byedpi.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Toast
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
 *
 * Поиск фильтрует показанные строки, не меняя сами списки: при пустом
 * поле список снова редактируется целиком.
 */
class DomainListActivity : ZapretActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityDomainsBinding
    private var fullWhitelist: String = ""
    private var fullBlacklist: String = ""
    private var updatingFields = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDomainsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }

        fullWhitelist = DomainStore.loadWhitelistText(this)
        fullBlacklist = DomainStore.loadBlacklistText(this)

        binding.etWhitelist.addTextChangedListener(simpleWatcher {
            if (!updatingFields && binding.etDomainSearch.text.isNullOrBlank()) {
                fullWhitelist = binding.etWhitelist.text?.toString().orEmpty()
            }
            updateCounts()
        })
        binding.etBlacklist.addTextChangedListener(simpleWatcher {
            if (!updatingFields && binding.etDomainSearch.text.isNullOrBlank()) {
                fullBlacklist = binding.etBlacklist.text?.toString().orEmpty()
            }
            updateCounts()
        })
        binding.etDomainSearch.addTextChangedListener(simpleWatcher { renderFilter() })
        renderFilter()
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

    private fun filterLines(text: String, query: String): List<String> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .filter { it.lowercase().contains(query) }
            .toList()

    private fun renderFilter() {
        val query = binding.etDomainSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        updatingFields = true
        if (query.isEmpty()) {
            binding.etWhitelist.isEnabled = true
            binding.etBlacklist.isEnabled = true
            if (binding.etWhitelist.text?.toString().orEmpty() != fullWhitelist) {
                binding.etWhitelist.setText(fullWhitelist)
            }
            if (binding.etBlacklist.text?.toString().orEmpty() != fullBlacklist) {
                binding.etBlacklist.setText(fullBlacklist)
            }
            updateCounts()
        } else {
            binding.etWhitelist.isEnabled = false
            binding.etBlacklist.isEnabled = false
            val whiteMatches = filterLines(fullWhitelist, query)
            val blackMatches = filterLines(fullBlacklist, query)
            binding.etWhitelist.setText(whiteMatches.joinToString("\n"))
            binding.etBlacklist.setText(blackMatches.joinToString("\n"))
            val whiteTotal = countDomains(fullWhitelist)
            val blackTotal = countDomains(fullBlacklist)
            binding.tvWhitelistCount.text = getString(
                R.string.domains_search_found,
                whiteMatches.size,
                whiteTotal
            )
            binding.tvBlacklistCount.text = getString(
                R.string.domains_search_found,
                blackMatches.size,
                blackTotal
            )
        }
        updatingFields = false
    }

    private fun updateCounts() {
        val white = countDomains(fullWhitelist)
        val black = countDomains(fullBlacklist)
        binding.tvWhitelistCount.text = getString(R.string.domains_count_whitelist, white)
        binding.tvBlacklistCount.text = getString(R.string.domains_count_blacklist, black)
    }

    private fun save() {
        // Если открыт поиск, поля показывают только совпадения и не редактируются;
        // сохраняем полные списки без потерь.
        if (!updatingFields && binding.etDomainSearch.text.isNullOrBlank()) {
            fullWhitelist = binding.etWhitelist.text?.toString().orEmpty()
            fullBlacklist = binding.etBlacklist.text?.toString().orEmpty()
        }
        val (white, black) = DomainStore.saveLists(this, fullWhitelist, fullBlacklist)
        fullWhitelist = DomainStore.loadWhitelistText(this)
        fullBlacklist = DomainStore.loadBlacklistText(this)
        binding.etDomainSearch.setText("")
        renderFilter()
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
