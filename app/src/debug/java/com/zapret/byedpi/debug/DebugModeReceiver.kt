package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.NativeEngine

class DebugModeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mode = intent.getStringExtra("mode") ?: "oob"
        val cfg = when (mode) {
            "explicit" -> """
                schema = 1
                name = "native-explicit"
                position_policy = "auto"
                default = [{ type = "split", pos = 1 }]
                [hosts."redirector.googlevideo.com"]
                primitives = [{ type = "split", pos = 1 }, { type = "disorder", pos = 1 }]
                [hosts."googlevideo.com"]
                primitives = [{ type = "split", pos = 1 }]
            """.trimIndent()
            "discord" -> rule("native-discord", ".discord.com", "oob")
            "twimg" -> rule("native-twimg", ".twimg.com", "oob")
            "pbs" -> rule("native-pbs", "pbs.twimg.com", "oob")
            "google" -> rule("native-google", ".google.com", "tlsrec")
            "nfrag" -> """
                schema = 1
                name = "native-nfrag4"
                position_policy = "auto"
                default = [{ type = "split_n", positions = [30, 60, 90, 120] }]
            """.trimIndent()
            else -> """
                schema = 1
                name = "native-oob3"
                position_policy = "auto"
                default = [{ type = "oob", pos = 3 }]
            """.trimIndent()
        }
        val rc = NativeEngine.nativeUpdateConfig(cfg)
        AppLog.i("DebugMode", "mode=$mode rc=$rc hosts=${NativeEngine.nativeConfigHosts()}")
        Thread {
            repeat(6) {
                Thread.sleep(2000)
                AppLog.i("DebugMode", "connection=${NativeEngine.nativeConnectionTrace()}")
                AppLog.i("DebugMode", "udpProtect=${NativeEngine.nativeUdpProtect()}")
                AppLog.i("DebugMode", "udpProbe=${NativeEngine.nativeUdpProbe()}")
            }
        }.start()
    }

    private fun rule(name: String, host: String, kind: String): String = """
        schema = 1
        name = "$name"
        position_policy = "auto"
        default = [{ type = "oob", pos = 3 }]
        [hosts."$host"]
        primitives = [{ type = "$kind", pos = 3 }]
    """.trimIndent()
}

