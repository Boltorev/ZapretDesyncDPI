package com.zapret.byedpi.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.zapret.byedpi.R
import com.zapret.byedpi.core.DiagnosticsReporter
import com.zapret.byedpi.core.LocaleManager
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.databinding.ActivityDiagnosticsBinding
import com.zapret.byedpi.util.LogExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiagnosticsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    private lateinit var binding: ActivityDiagnosticsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnDiagnosticsCheck.setOnClickListener { runCheck() }
        binding.btnDiagnosticsShare.setOnClickListener { shareLog() }

        runCheck()
    }

    override fun onResume() {
        super.onResume()
        LocaleManager.applyIfNeeded(this)
    }

    private fun runCheck() {
        binding.btnDiagnosticsCheck.isEnabled = false
        binding.tvDiagnostics.text = getString(R.string.diagnostics_running)
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                val check = NetworkDiagnostics.check(this@DiagnosticsActivity)
                DiagnosticsReporter.build(this@DiagnosticsActivity, check)
            }
            binding.tvDiagnostics.text = text
            binding.btnDiagnosticsCheck.isEnabled = true
        }
    }

    private fun shareLog() {
        binding.btnDiagnosticsShare.isEnabled = false
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                try {
                    LogExporter.buildShareReport(this@DiagnosticsActivity)
                } catch (_: Throwable) {
                    null
                }
            }
            binding.btnDiagnosticsShare.isEnabled = true
            if (report == null) {
                Toast.makeText(
                    this@DiagnosticsActivity,
                    R.string.diagnostics_share_failed,
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            try {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "ZapretDesyncDPI — диагностический отчёт")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                startActivity(Intent.createChooser(send, getString(R.string.diagnostics_share)))
            } catch (_: Throwable) {
                Toast.makeText(
                    this@DiagnosticsActivity,
                    R.string.diagnostics_share_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
