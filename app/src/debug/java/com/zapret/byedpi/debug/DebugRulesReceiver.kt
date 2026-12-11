package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.NativeEngine

class DebugRulesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cfg = """
            schema = 1
            name = "native-rules"
            position_policy = "auto"
            default = [{ type = "split", pos = 1 }]

            [hosts."redirector.googlevideo.com"]
            primitives = [{ type = "split", pos = 1 }, { type = "disorder", pos = 1 }]

            [hosts."googlevideo.com"]
            primitives = [{ type = "split", pos = 1 }]
        """.trimIndent()
        val rc = NativeEngine.nativeUpdateConfig(cfg)
        AppLog.i("DebugRules", "nativeUpdateConfig rc=$rc")
        AppLog.i("DebugRules", "nativeConfigHosts=${NativeEngine.nativeConfigHosts()}")
        Thread {
            repeat(6) {
                Thread.sleep(2000)
                AppLog.i("DebugRules", "lastRule=${NativeEngine.nativeLastRule()}")
            }
        }.start()
    }
}
