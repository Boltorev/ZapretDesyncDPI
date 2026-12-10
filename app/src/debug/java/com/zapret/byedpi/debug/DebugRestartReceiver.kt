package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.zapret.byedpi.service.ZapretVpnService

/**
 * Debug-only restart trigger for the Stage-0 ADB harness.
 *
 * This file lives in `src/debug`; it is not part of a release manifest. It
 * exists because `ZapretVpnService` is not exported and `adb shell
 * am startservice` from uid 2000 is denied on HyperOS.
 */
class DebugRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        Log.i(TAG, "debug restart requested")
        val svc = Intent(context, ZapretVpnService::class.java)
            .setAction(ZapretVpnService.ACTION_RESTART)
        context.startForegroundService(svc)
    }

    companion object {
        const val ACTION = "com.zapret.byedpi.DEBUG_RESTART"
        private const val TAG = "Zapret/DebugRestart"
    }
}
