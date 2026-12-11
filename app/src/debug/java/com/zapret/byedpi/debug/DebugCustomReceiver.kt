package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutopilotStore

class DebugCustomReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AutopilotStore.applyCustom(
            "AUTOPILOT_CUSTOM",
            listOf("-H", ":example.com", "-s", "5+s", "-d", "9+s", "-H", ":api.x.com", "-o", "3+s"),
            null
        )
        AppLog.i("DebugCustom", "custom args applied: ${AutopilotStore.customOptions()}")
    }
}
