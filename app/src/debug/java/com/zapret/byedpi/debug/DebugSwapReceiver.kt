package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.NativeEngine
import java.io.File

class DebugSwapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cfgFile = File(context.filesDir, "debug-config.toml")
        val cfg = if (cfgFile.isFile) cfgFile.readText() else intent.getStringExtra("config") ?: """
            schema = 1
            name = "native-swap"
            position_policy = "auto"
            default = [{ type = "split", pos = 1 }]
        """.trimIndent()
        val rc = NativeEngine.nativeUpdateConfig(cfg)
        AppLog.i("DebugSwap", "nativeUpdateConfig rc=$rc hosts=${NativeEngine.nativeConfigHosts()}")
    }
}
