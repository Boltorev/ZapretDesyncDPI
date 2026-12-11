package com.zapret.byedpi.service

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.zapret.byedpi.R
import com.zapret.byedpi.core.AppMode
import com.zapret.byedpi.core.AppRules
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AutoRotator
import com.zapret.byedpi.core.AutoState
import com.zapret.byedpi.core.AutoStateStore
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.DnsResolver
import com.zapret.byedpi.core.EngineConfig
import com.zapret.byedpi.core.NativeEngine
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.core.PortPicker
import com.zapret.byedpi.core.Prefs
import com.zapret.byedpi.core.ProbeFailure
import com.zapret.byedpi.core.ProbeResult
import com.zapret.byedpi.core.SupercellDns
import com.zapret.byedpi.core.VpnConfig
import com.zapret.byedpi.core.VpnConflict
import com.zapret.byedpi.core.VpnPhase
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.core.VpnState
import com.zapret.byedpi.telegram.TelegramPrefs
import com.zapret.byedpi.telegram.TelegramProxyService
import com.zapret.byedpi.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * VPN-Р РЋР С“Р В Р’В»Р РЋРЎвЂњР В Р’В¶Р В Р’В±Р В Р’В° Р РЋР РЉР РЋРІР‚С™Р В Р’В°Р В РЎвЂ”Р В Р’В° 2.
 *
 * Р В Р Р‹Р РЋРІР‚В¦Р В Р’ВµР В РЎВР В Р’В°:
 *
 *   Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р Р†РІР‚В РІР‚в„ў TUN (VpnService)
 *              Р Р†РІР‚В РІР‚в„ў libhev-socks5-tunnel.so (tun2socks, JNI)
 *              Р Р†РІР‚В РІР‚в„ў SOCKS5 127.0.0.1:1080
 *              Р Р†РІР‚В РІР‚в„ў libbyedpi.so (ciadpi Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’ВµР В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІР‚В Р В Р’ВµР РЋР С“Р РЋР С“)
 *              Р Р†РІР‚В РІР‚в„ў Р В РЎвЂР В Р вЂ¦Р РЋРІР‚С™Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р В Р’ВµР РЋРІР‚С™
 *
 * Р В РЎвЂєР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў Р РЋР С“Р В Р’В°Р В РЎВР В РЎвЂў Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В РЎвЂР В Р’В· VPN Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· addDisallowedApplication(),
 * Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„– Р В РЎвЂ Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„– Р В РўвЂР В РЎвЂўР РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р вЂ¦Р В Р’ВµР В РЎвЂ“Р В РЎвЂў ciadpi Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂўР РЋР вЂљР В Р’В°Р РЋРІР‚РЋР В РЎвЂР В Р вЂ Р В Р’В°Р РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  TUN.
 * Р В РІР‚СњР В Р’В»Р РЋР РЏ ciadpi Р В РўвЂР В РЎвЂўР В РЎвЂ”Р В РЎвЂўР В Р’В»Р В Р вЂ¦Р В РЎвЂР РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂў Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™ --protect-path. Р В Р’ВР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р Р†Р вЂљРІР‚Сњ Р РЋР вЂљР В Р’ВµР В Р’В¶Р В РЎвЂР В РЎВ
 * Р вЂ™Р’В«Telegram-Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР вЂ™Р’В»: Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ, Р В Р вЂ¦Р В Р’В°Р В РЎвЂўР В Р’В±Р В РЎвЂўР РЋР вЂљР В РЎвЂўР РЋРІР‚С™, Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ
 * Р В Р вЂ  VPN, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р РЋР С“Р В РЎвЂўР В Р’ВµР В РўвЂР В РЎвЂР В Р вЂ¦Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р В РЎвЂќ Cloudflare Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР В Р’В»Р В РЎвЂ Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ DPI; Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„–
 * ciadpi Р В Р вЂ  Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р РЋР вЂљР В Р’ВµР В Р’В¶Р В РЎвЂР В РЎВР В Р’Вµ Р В Р’В·Р В Р’В°Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚В°Р В Р’В°Р В Р’ВµР РЋРІР‚С™ protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ.
 *
 * Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ/Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В Р’В° Р В РўвЂР В Р вЂ Р В РЎвЂР В Р’В¶Р В РЎвЂќР В Р’В° Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р В Р вЂ¦Р РЋР РЏР РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’ВµР В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂўР В РЎВ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В РЎвЂўР В РЎвЂ”Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РЎВ executor,
 * Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰ main thread (Р В РЎвЂўР В Р’В¶Р В РЎвЂР В РўвЂР В Р’В°Р В Р вЂ¦Р В РЎвЂР В Р’Вµ SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™Р В Р’В°, Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В Р’В° Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІР‚В Р В Р’ВµР РЋР С“Р РЋР С“Р В Р’В°).
 */
class ZapretVpnService : VpnService() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    companion object {
        const val ACTION_START = "com.zapret.byedpi.action.START"
        const val ACTION_STOP = "com.zapret.byedpi.action.STOP"
        const val ACTION_RESTART = "com.zapret.byedpi.action.RESTART"
        const val ACTION_NATIVE_SWAP = "com.zapret.byedpi.action.NATIVE_SWAP"

        private const val TAG = "VpnService"
        private const val PROTECT_SOCKET_NAME = "ciadpi-protect.sock"

        /** Р В Р Р‹Р В РЎвЂќР В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р РЋР вЂљР В Р’В°Р В Р’В· Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР В Р’ВµР В РЎВ establish(): null Р В Р’В±Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р В РЎвЂ“Р В РЎвЂўР В Р вЂ¦Р В РЎвЂќР В Р’Вµ Р РЋР С“ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р В РЎвЂўР В РІвЂћвЂ“ Р РЋР С“Р В Р’В»Р РЋРЎвЂњР В Р’В¶Р В Р’В±Р В РЎвЂўР В РІвЂћвЂ“. */
        private const val ESTABLISH_ATTEMPTS = 2

        /** Р В РЎСџР В Р’В°Р РЋРЎвЂњР В Р’В·Р В Р’В° Р В РЎВР В Р’ВµР В Р’В¶Р В РўвЂР РЋРЎвЂњ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В Р’В°Р В РЎВР В РЎвЂ establish(). */
        private const val ESTABLISH_RETRY_DELAY_MS = 700L

        /** Р В РЎСџР В Р’В°Р РЋРЎвЂњР В Р’В·Р В Р’В° Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РўвЂ Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р РЋРІР‚в„–Р В РЎВ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° Р В РЎвЂР В Р’В· Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ. */
        private const val RESTART_DELAY_MS = 1200L

        /**
         * Р В РІР‚ВР РЋР вЂ№Р В РўвЂР В Р’В¶Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂ Р В Р вЂ¦Р В Р’В° Р В Р вЂ Р В Р’ВµР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В Р’Вµ.
         * Р В РІР‚СњР В Р’В°Р В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р РЋРЎвЂњР В Р’ВµР В РЎВ fallback: Р В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР РЋРІвЂљВ¬Р В Р’Вµ Р В Р’В±Р РЋРІР‚в„–Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В РЎвЂў Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚РЋР В РЎвЂР В РІвЂћвЂ“ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰
         * Р В РЎвЂ Р В РўвЂР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ AutoRotator Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™, Р РЋРІР‚РЋР В Р’ВµР В РЎВ Р В РЎВР В РЎвЂР В Р вЂ¦Р РЋРЎвЂњР РЋРІР‚С™Р В Р’В°Р В РЎВР В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂќР В Р’В°Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰
         * Р вЂ™Р’В«Р В РЎСџР В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’ВµР Р†Р вЂљР’В¦Р вЂ™Р’В».
         */
        private const val SCAN_BUDGET_MS = 40_000L

        /** Р В РЎС›Р В Р’В°Р В РІвЂћвЂ“Р В РЎВР В Р’В°Р РЋРЎвЂњР РЋРІР‚С™ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“ TLS-Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ Р В РЎвЂў Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР РЋР РЏ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљР В Р’В° (2 Р В Р’В°Р В РўвЂР РЋР вЂљР В Р’ВµР РЋР С“Р В Р’В° Р В Р вЂ¦Р В Р’В° Р РЋРІР‚В¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™). */
        private const val SELECT_PROBE_TIMEOUT_MS = 3_000
    }

    private var tunnel: ParcelFileDescriptor? = null

    @Volatile
    private var protectServer: ProtectServer? = null

    @Volatile
    private var byeDpi: ByeDpiProcess? = null

    @Volatile
    private var tun2Socks: Tun2Socks? = null

    @Volatile
    private var starting = false

    @Volatile
    private var stopping = false

    @Volatile
    private var activeStrategy: EngineConfig.Strategy? = null

    @Volatile
    private var autoRotator: AutoRotator? = null

    @Volatile
    private var rotateInProgress = false

    @Volatile
    private var ytApiIndex = 0

    @Volatile
    private var ytMediaIndex = 0

    @Volatile
    private var discordIndex = 0

    @Volatile
    private var xIndex = 0

    /** Р В РІР‚в„ўР В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™ Р В РўвЂР В Р’В»Р РЋР РЏ Р В РЎВР В Р’ВµР В РўвЂР В РЎвЂР В Р’В° X (pbs/video/abs.twimg.com), Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В РЎвЂР РЋР вЂљР РЋРЎвЂњР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’ВµР В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂў. */
    @Volatile
    private var xMediaIndex = 0

    @Volatile
    private var userHosts: List<String> = emptyList()

    /** Р В Р Р‹Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР РЋР С“Р В РЎвЂќР В РЎвЂР В Р’Вµ DNS-Р В Р’В·Р В Р’В°Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В РЎвЂ Р В РўвЂР В Р’В»Р РЋР РЏ Р В РЎвЂР В РЎвЂ“Р РЋР вЂљ Supercell (host -> IPv4 Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ). */
    @Volatile
    private var supercellMapDns: Map<String, String> = emptyMap()

    /**
     * Р В РЎвЂ™Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В РІвЂћвЂ“Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В°Р РЋРІР‚С™: Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ Р В Р вЂ  VPN Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰Р В Р’В·Р РЋР РЏ (protect Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™).
     * Р В РЎС›Р В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ TUN Р РЋР С“ Р В РЎвЂўР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р РЋРІР‚в„–Р В РЎВ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’ВµР В РЎВ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ.
     */
    @Volatile
    private var forceExcludeSelf = false

    private val stopEnqueued = AtomicBoolean(false)

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastNetworkId: String? = null

    @Volatile
    private var networkRestartScheduled = false

    private val engineExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vpn-engine").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannel(this)
        registerNetworkMonitor()
        AppLog.i(TAG, "Р В Р Р‹Р В Р’В»Р РЋРЎвЂњР В Р’В¶Р В Р’В±Р В Р’В° VPN Р РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р В Р вЂ¦Р В Р’В°")
    }

    private fun registerNetworkMonitor() {
        try {
            val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = manager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val id = network.toString()
                    val previous = lastNetworkId
                    lastNetworkId = id
                    if (previous == null) {
                        AppLog.i(TAG, "Р В Р Р‹Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰ Р В РўвЂР В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРЎвЂњР В РЎвЂ”Р В Р вЂ¦Р В Р’В°: $id")
                        return
                    }
                    if (previous == id) return
                    AppLog.w(TAG, "Р В Р Р‹Р В РЎВР В Р’ВµР В Р вЂ¦Р В Р’В° Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ: $previous -> $id")
                    DnsResolver.clear()
                    scheduleEngineRestartForNetwork()
                }

                override fun onLost(network: Network) {
                    AppLog.w(TAG, "Р В Р Р‹Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР РЋРІР‚С™Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р вЂ¦Р В Р’В°: $network")
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            manager.registerNetworkCallback(request, callback)
        } catch (t: Throwable) {
            AppLog.w(TAG, "NetworkCallback Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р РЋР вЂљР В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р В Р вЂ¦: ${t.message}")
        }
    }

    private fun scheduleEngineRestartForNetwork() {
        if (networkRestartScheduled) return
        val strategy = activeStrategy ?: return
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) return
        networkRestartScheduled = true
        try {
            engineExecutor.execute {
                try {
                    Thread.sleep(800L)
                    if (stopping) return@execute
                    AppLog.i(TAG, "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ ciadpi Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р РЋР С“Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ")
                    if (restartByeDpi(strategy)) {
                        VpnRuntime.update {
                            it.copy(lastEvent = getString(R.string.event_network_restarted))
                        }
                        updateNotification()
                    } else {
                        AppLog.e(TAG, "Р В РЎСџР В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р РЋР С“Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ ciadpi Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР В Р’В»Р РЋР С“Р РЋР РЏ")
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    networkRestartScheduled = false
                }
            }
        } catch (e: RejectedExecutionException) {
            networkRestartScheduled = false
            AppLog.w(TAG, "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р РЋР С“Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В»Р В РЎвЂўР В Р вЂ¦Р РЋРІР‚ВР В Р вЂ¦: ${e.message}")
        }
    }

    private fun unregisterNetworkMonitor() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            connectivityManager?.unregisterNetworkCallback(callback)
        } catch (_: Throwable) {
        }
        connectivityManager = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                requestStop("Р В РЎвЂќР В РЎвЂўР В РЎВР В Р’В°Р В Р вЂ¦Р В РўвЂР В Р’В° STOP", keepError = false)
                return START_NOT_STICKY
            }

            ACTION_NATIVE_SWAP -> {
                val cfg = intent.getStringExtra("config") ?: """schema = 1
name = "native-swap"
position_policy = "auto"
default = [{ type = "split", pos = 1 }]"""
                val rc = NativeEngine.nativeUpdateConfig(cfg)
                AppLog.i(TAG, "NativeEngine swap rc=$rc")
                return START_NOT_STICKY
            }

            ACTION_START, null -> startTunnel()

            ACTION_RESTART -> {
                // Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р В РЎвЂР В Р’В· Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ: Р В РЎвЂ“Р В Р’В°Р РЋР С“Р В РЎвЂР В РЎВ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В РЎвЂР В РЎВР В Р’В°Р В Р’ВµР В РЎВ Р В Р’В·Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂў.
                AppLog.i(TAG, "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р В РЎвЂ”Р В РЎвЂў Р В РЎвЂќР В РЎвЂўР В РЎВР В Р’В°Р В Р вЂ¦Р В РўвЂР В Р’Вµ Р В РЎвЂР В Р’В· Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ")
                requestStop("Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ", keepError = false)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    try {
                        VpnController.start(this)
                    } catch (t: Throwable) {
                        AppLog.w(TAG, "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р РЋР С“Р РЋР РЏ: ${t.message}")
                    }
                }, RESTART_DELAY_MS)
                return START_NOT_STICKY
            }

            else -> {
                AppLog.w(TAG, "Р В РЎСљР В Р’ВµР В РЎвЂР В Р’В·Р В Р вЂ Р В Р’ВµР РЋР С“Р РЋРІР‚С™Р В Р вЂ¦Р В РЎвЂўР В Р’Вµ Р В РўвЂР В Р’ВµР В РІвЂћвЂ“Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В РЎвЂР В Р’Вµ: ${intent.action}")
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    // -----------------------------------------------------------------------
    // Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ
    // -----------------------------------------------------------------------

    private fun startNativeTunnel() {
        CoroutineScope(Dispatchers.IO).launch { startNativeTunnelBlocking() }
    }

    private fun startNativeTunnelBlocking() {
        try {
            val pfd = establishTunnel()
            tunnel = pfd
            val setRc = NativeEngine.nativeSetService(this)
            AppLog.i(TAG, "NativeEngine setService rc=$setRc")
            Thread {
                Thread.sleep(6000)
                AppLog.i(TAG, "NativeEngine protect calls=${NativeEngine.nativeProtectCalls()} lastOk=${NativeEngine.nativeProtectLastOk()}")
                AppLog.i(TAG, "NativeEngine sendTrace=${NativeEngine.nativeSendTrace()}")
                AppLog.i(TAG, "NativeEngine lastRule=${NativeEngine.nativeLastRule()}")
                AppLog.i(TAG, "NativeEngine connection=${NativeEngine.nativeConnectionTrace()}")
            }.start()
            val config = """
                schema = 1
                name = "native"
                position_policy = "auto"
                default = [{ type = "oob", pos = 3 }]
            """.trimIndent()
            if (NativeEngine.nativeStart(config) != 0) {
                throw EngineException("nativeStart failed")
            }
            val ready = java.util.concurrent.atomic.AtomicBoolean(false)
            val probe = Thread {
                for (i in 0 until 25) {
                    try {
                        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 1080), 200) }
                        ready.set(true)
                        break
                    } catch (_: IOException) {
                        Thread.sleep(200)
                    }
                }
            }
            probe.start()
            probe.join(6000)
            if (!ready.get()) throw EngineException("native SOCKS5 did not start on 1080")
            val socks = Tun2Socks()
            socks.onStopped = { code -> onEngineFailed("hev Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“Р В Р’В°Р В РЎВ (code=$code)") }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks
            Thread.sleep(200)
            if (!socks.isRunning) throw EngineException("hev Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ")
            VpnRuntime.update {
                it.copy(
                    phase = VpnPhase.RUNNING,
                    presetName = "NATIVE",
                    engineLabel = "rust + hev",
                    tunName = VpnConfig.TUN_NAME,
                    startedAt = System.currentTimeMillis(),
                    errorMessage = null,
                    lastEvent = null
                )
            }
            updateNotification()
            AppLog.i(TAG, "VPN Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™: TUN -> hev -> SOCKS5 -> NativeEngine")
        } catch (t: Throwable) {
            AppLog.e(TAG, "NativeEngine failed: ${t.message}", t)
            NativeEngine.nativeStop()
            Prefs.putBool("engine.native", false)
            try {
                tunnel?.close()
            } catch (_: Throwable) {
            }
            tunnel = null
            tun2Socks = null
            starting = false
            // Instant legacy fallback; no UI action.
            startTunnel()
        } finally {
            starting = false
        }
    }

    private fun startTunnel() {
        if (starting || stopping || tunnel != null || tun2Socks != null) {
            AppLog.d(TAG, "Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В РЎвЂР В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В РЎвЂР В Р’В»Р В РЎвЂ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В Р’В°Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р’ВµР В Р вЂ¦ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР В РЎВ")
            return
        }

        starting = true
        stopping = false
        stopEnqueued.set(false)
        DnsResolver.clear()
        // startForegroundService() has a 5 s deadline. Enter foreground before
        // any strategy logging or native/legacy engine setup.
        if (!startForegroundOrFail()) {
            starting = false
            return
        }
        if (Prefs.getBool("engine.native", false)) {
            startNativeTunnel()
            return
        }

        VpnRuntime.update {
            it.copy(
                phase = VpnPhase.STARTING,
                presetName = storedPresetLabel(),
                engineLabel = null,
                rotationCount = 0,
                tunName = null,
                startedAt = null,
                errorMessage = null,
                lastEvent = null
            )
        }
        AppLog.i(
            TAG,
            "Р В Р Р‹Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™. Р В РЎв„ўР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™Р РЋРІР‚в„– Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР В РІвЂћвЂ“: " +
                EngineConfig.strategies().joinToString { it.name }
        )
        EngineConfig.strategies().forEach { strategy ->
            AppLog.i(
                TAG,
                "Р В РЎв„ўР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™ ${strategy.name} runtime: " +
                    EngineConfig.argsPreview(
                        strategy,
                        protectPath = File(filesDir, "ciadpi-protect.sock").absolutePath,
                        quicFakePath = File(filesDir, "quic_initial.bin").absolutePath,
                        socksPort = EngineConfig.SOCKS_PORT
                    )
            )
        }

        // Р В РЎСљР В РЎвЂўР В Р вЂ Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В Р’В° Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋР РЏР В Р’ВµР РЋРІР‚С™ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРЎвЂњР РЋР вЂ№ Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР РЋРЎвЂњ: Р В РЎвЂќР РЋР вЂљР В Р’В°Р РЋР С“Р В Р вЂ¦Р В РЎвЂўР В Р’Вµ Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ
        // Р В РЎвЂў Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р В РЎвЂўР В РІвЂћвЂ“ Р В Р вЂ¦Р В Р’ВµР РЋРЎвЂњР В РўвЂР В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В Р вЂ¦Р В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р В РЎвЂў Р В Р вЂ Р В РЎвЂР РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ  Р РЋРІвЂљВ¬Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂќР В Р’Вµ. Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В Р’В° Р РЋР С“Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В°
        // Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р В Р’В»Р В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р Р†Р вЂљРІР‚Сњ Р В Р вЂ¦Р В РЎвЂР В Р’В¶Р В Р’Вµ Р В РЎвЂўР В РЎвЂ”Р РЋРЎвЂњР В Р’В±Р В Р’В»Р В РЎвЂР В РЎвЂќР РЋРЎвЂњР В Р’ВµР В РЎВ Р РЋР С“Р В Р вЂ Р В Р’ВµР В Р’В¶Р В Р’ВµР В Р’Вµ.
        NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)

        engineExecutor.execute { startEngineBlocking() }
    }

    private fun startEngineBlocking() {
        try {
            if (stopping) return
            forceExcludeSelf = false

            // 0. Р В РЎСџР В РЎвЂўР РЋР вЂљР РЋРІР‚С™ SOCKS5 Р В РЎвЂ Р РЋРЎвЂњР В Р’В±Р В РЎвЂўР РЋР вЂљР В РЎвЂќР В Р’В° Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р РЋРІР‚в„–Р РЋРІР‚В¦ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІР‚В Р В Р’ВµР РЋР С“Р РЋР С“Р В РЎвЂўР В Р вЂ .
            //
            // Р В Р’В Р В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р В Р’В±Р РЋРІР‚в„–Р В Р’В» Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р РЋРІР‚С™Р В РЎвЂўР В РІвЂћвЂ“ 1080: Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР В РўвЂР РЋРІР‚в„–Р В РўвЂР РЋРЎвЂњР РЋРІР‚В°Р В РЎвЂР В РІвЂћвЂ“ ciadpi Р В Р вЂ¦Р В Р’Вµ
            // Р РЋРЎвЂњР РЋР С“Р В РЎвЂ”Р В Р’ВµР В Р’В» Р РЋРЎвЂњР В РЎВР В Р’ВµР РЋР вЂљР В Р’ВµР РЋРІР‚С™Р РЋР Р‰ (Р В РЎвЂР В Р’В»Р В РЎвЂ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’В»Р В Р’В° Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В Р’В°Р РЋР РЏ Р В РЎвЂќР В РЎвЂўР В РЎвЂ”Р В РЎвЂР РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ), Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р В РІвЂћвЂ“
            // Р В РЎвЂ”Р В Р’В°Р В РўвЂР В Р’В°Р В Р’В» Р РЋР С“ code=255 Р В Р вЂ¦Р В Р’В° Р В РЎвЂќР В Р’В°Р В Р’В¶Р В РўвЂР В РЎвЂўР В РЎВ Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™Р В Р’Вµ, Р В РЎвЂ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂў Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂ“Р В Р’В»Р РЋР РЏР В РўвЂР В Р’ВµР В Р’В»Р В РЎвЂў Р В РЎвЂќР В Р’В°Р В РЎвЂќ
            // Р вЂ™Р’В«Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏР вЂ™Р’В».
            prepareSocksPort()

            // Р В Р Р‹Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂР В РІвЂћвЂ“ VPN (Р РЋРІР‚РЋР В Р’В°Р РЋРІР‚В°Р В Р’Вµ Р В Р вЂ Р РЋР С“Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р РЋРІР‚В°Р В РЎвЂР В РЎвЂќ Р РЋР вЂљР В Р’ВµР В РЎвЂќР В Р’В»Р В Р’В°Р В РЎВР РЋРІР‚в„– Р В Р вЂ Р РЋР вЂљР В РЎвЂўР В РўвЂР В Р’Вµ AdGuard)
            // Р В Р’В·Р В Р’В°Р В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С›Р В РЎвЂР В РЎвЂќ Р В РЎвЂР В Р’В»Р В РЎвЂ Р В РЎвЂўР РЋРІР‚С™Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В°Р РЋРІвЂљВ¬ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰. Р В Р Р‹Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋРЎвЂњ Р В РЎвЂ”Р В РЎвЂР РЋРІвЂљВ¬Р В Р’ВµР В РЎВ Р В РЎвЂўР В Р’В± Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ
            // Р В Р вЂ  Р В Р’В¶Р РЋРЎвЂњР РЋР вЂљР В Р вЂ¦Р В Р’В°Р В Р’В»: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р РЋРІР‚С™Р В Р’В°Р В РЎвЂќР В РЎвЂўР В РІвЂћвЂ“ Р РЋР С“Р В Р’В±Р В РЎвЂўР В РІвЂћвЂ“ Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂ“Р В Р’В»Р РЋР РЏР В РўвЂР В РЎвЂР РЋРІР‚С™ Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р вЂ™Р’В«Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р вЂ™Р’В».
            val conflictAtStart = VpnConflict.check(this)
            if (conflictAtStart.detected) {
                AppLog.w(
                    TAG,
                    "Р В РЎвЂєР В Р’В±Р В Р вЂ¦Р В Р’В°Р РЋР вЂљР РЋРЎвЂњР В Р’В¶Р В Р’ВµР В Р вЂ¦ Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂР В РІвЂћвЂ“ VPN" +
                        (VpnConflict.culprit(conflictAtStart)?.let { " ($it)" } ?: "") +
                        " Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В Р вЂ¦ Р В РЎВР В РЎвЂўР В Р’В¶Р В Р’ВµР РЋРІР‚С™ Р В РЎВР В Р’ВµР РЋРІвЂљВ¬Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР РЋРЎвЂњ Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР В Р’В°"
                )
            }

            // 1. protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р’ВµР В Р вЂ¦ Р В Р’В±Р РЋРІР‚в„–Р РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ ciadpi.
            val protectPath = File(filesDir, PROTECT_SOCKET_NAME).absolutePath
            val protector = ProtectServer(this, protectPath)
            val protectStarted = protector.start()
            val protectReady = protectStarted && protector.verify()
            if (protectReady) {
                protectServer = protector
                AppLog.i(TAG, "protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  (self-test OK)")
            } else {
                protector.close()
                protectServer = null
                AppLog.w(
                    TAG,
                    "protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р РЋРІР‚ВР В Р’В» self-test; " +
                        "ciadpi Р В РЎвЂ”Р В РЎвЂўР В РІвЂћвЂ“Р В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В Р’В±Р В Р’ВµР В Р’В· --protect-path (Р В Р’В·Р В Р’В°Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚С™Р В Р’В° Р В РЎвЂ”Р В РЎвЂў UID)"
                )
            }

            if (stopping) return

            // 1b. DNS Р В РўвЂР В Р’В»Р РЋР РЏ Clash of Clans / Clash Royale / Brawl Stars.
            //     Р В Р Р‹Р В РЎвЂ”Р РЋР вЂљР В Р’В°Р РЋРІвЂљВ¬Р В РЎвЂР В Р вЂ Р В Р’В°Р В Р’ВµР В РЎВ dns.nullsproxy.com Р В РЎвЂ”Р В РЎвЂў DoT/DoH Р В РЎвЂ Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ hev Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р В Р’Вµ
            //     Р В Р’В·Р В Р’В°Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В РЎвЂ: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂР В РЎвЂ“Р РЋР вЂљР РЋРІР‚в„– Р В РЎвЂР В Р’В· Р В Р’В Р В Р’В¤/Р В РІР‚ВР В Р’ВµР В Р’В»Р В Р’В°Р РЋР вЂљР РЋРЎвЂњР РЋР С“Р В РЎвЂ Р РЋРЎвЂњР В РЎвЂ”Р В РЎвЂР РЋР вЂљР В Р’В°Р РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  Р В РЎвЂ“Р В Р’ВµР В РЎвЂў-Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В РЎвЂќР РЋРЎвЂњ,
            //     Р В РЎвЂ Р В РЎвЂўР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ DPI Р РЋРІР‚С™Р РЋРЎвЂњР РЋРІР‚С™ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РЎВР В РЎвЂўР В РЎвЂ“Р В Р’В°Р В Р’ВµР РЋРІР‚С™.
            val gamesInstalled = SupercellDns.hasInstalledGame(this)
            supercellMapDns = if (SupercellDns.enabled() && gamesInstalled) {
                try {
                    SupercellDns.prepareBlocking()
                } catch (t: Throwable) {
                    AppLog.w(TAG, "DNS Supercell Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦: ${t.message}")
                    emptyMap()
                }
            } else {
                emptyMap()
            }
            if (SupercellDns.enabled()) {
                if (!gamesInstalled) {
                    AppLog.i(TAG, "DNS Supercell: Р В РЎвЂР В РЎвЂ“Р РЋР вЂљР РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ DNS")
                } else if (supercellMapDns.isEmpty()) {
                    AppLog.w(
                        TAG,
                        "DNS Supercell Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦, Р В Р вЂ¦Р В РЎвЂў Р В Р’В·Р В Р’В°Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р Р†Р вЂљРІР‚Сњ " +
                            "Р В РЎвЂР В РЎвЂ“Р РЋР вЂљР РЋРІР‚в„– Р В РЎвЂ”Р В РЎвЂўР В РІвЂћвЂ“Р В РўвЂР РЋРЎвЂњР РЋРІР‚С™ Р В РЎвЂ”Р В РЎвЂў Р В РЎвЂўР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РЎВР РЋРЎвЂњ DNS"
                    )
                } else {
                    AppLog.i(
                        TAG,
                        "DNS Supercell: ${supercellMapDns.size} Р В Р’В·Р В Р’В°Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В Р’ВµР В РІвЂћвЂ“, " +
                            "mapdns ${VpnConfig.MAPDNS_ADDRESS}"
                    )
                }
            }

            // 2. Р В РЎСџР В РЎвЂўР В РўвЂР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР В РЎВ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР вЂ№ Р В РЎвЂ”Р В РЎвЂў Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂўР В РЎВР РЋРЎвЂњ TLS Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· SOCKS.
            //    Р В РЎСџР В РЎвЂўР В РЎвЂќР В Р’В° VPN Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™, Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р В Р’В° Р В РЎвЂР В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР РЋР РЏР В РЎВР РЋРЎвЂњР РЋР вЂ№ Р В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р В РЎвЂР РЋРІР‚С™ Р В РЎвЂўР РЋРІР‚С™ TUN.
            val protectArg = if (protectReady) protectPath else null
            /*
             * QUIC fake Р РЋР С“ -a 11 Р В РЎвЂ”Р В РЎвЂўР В РЎВР В РЎвЂўР В РЎвЂ“Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В° Wi-Fi, Р В Р вЂ¦Р В РЎвЂў Р В Р вЂ¦Р В Р’В° Р РЋР С“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р РЋРІР‚В¦ Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР РЏР РЋРІР‚В¦
             * YouTube/QUIC Р РЋРІР‚РЋР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂў Р В РЎвЂ Р РЋРІР‚С™Р В Р’В°Р В РЎвЂќ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™, Р В Р’В° 11 Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РўвЂР В Р’ВµР В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р РЋРІР‚В¦ Initial
             * Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РўвЂ Р В Р вЂ¦Р В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР РЏР РЋРІР‚В°Р В РЎвЂР В РЎВ Р В Р’В»Р В РЎвЂўР В РЎВР В Р’В°Р РЋР вЂ№Р РЋРІР‚С™ Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂў. Р В РЎСџР В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р В Р вЂ¦Р В Р’В° cellular Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР В РЎВ.
             */
            /*
             * QUIC fake Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР В РЎВ Р В Р вЂ¦Р В Р’В° Р В РІР‚в„ўР В Р Р‹Р В РІР‚СћР В РўС’ Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР РЏР РЋРІР‚В¦, Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋР РЏ Р РЋР С“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р РЋРЎвЂњР РЋР вЂ№: Р В Р вЂ¦Р В Р’В° Wi-Fi
             * fake + media split Р В РЎвЂўР В Р’В¶Р В РЎвЂР В Р вЂ Р В РЎвЂР В Р’В» Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂў, Р В Р’В° Р В Р вЂ¦Р В Р’В° Р РЋР С“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎВР РЋРІР‚в„– Р В Р’ВµР В РЎвЂ“Р В РЎвЂў
             * Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р В Р’В»Р В РЎвЂ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂ YouTube/Discord/Meta Р В РЎВР В Р’ВµР В РўвЂР В РЎвЂР В Р’В° Р В Р вЂ Р В РЎвЂР РЋР С“Р В Р’ВµР В Р’В»Р В РЎвЂ, Р РЋРІР‚В¦Р В РЎвЂўР РЋРІР‚С™Р РЋР РЏ
             * TCP-API (X) Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’В». 0.7.4.5-Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В Р’В°Р В Р вЂ Р В РЎвЂР В Р’В»Р В РЎвЂў Р вЂ™Р’В«Р В Р вЂ¦Р В Р’В° Р РЋР С“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ fake
             * Р В Р’В»Р В РЎвЂўР В РЎВР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂўР вЂ™Р’В» Р В Р’В±Р В РЎвЂўР В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р РЋР РЏР В Р’ВµР В РЎВ.
             */
            val quicFakePath = prepareQuicFakeAsset()
            AppLog.i(
                TAG,
                if (quicFakePath == null) {
                    "QUIC fake: Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰"
                } else {
                    "QUIC fake: Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦ (fake + media split, Р В Р вЂ Р РЋР С“Р В Р’Вµ Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ)"
                }
            )
            // Р В РЎСџР В РЎвЂўР РЋР вЂљР РЋР РЏР В РўвЂР В РЎвЂўР В РЎвЂќ media-Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™Р В РЎвЂўР В Р вЂ  Р В РЎвЂР В Р’В·Р В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р В Р вЂ  0.9.3 (-q 1 Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦
            // Р В Р вЂ  Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р В Р’ВµР РЋРІР‚В ): Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚в„–Р В Р’Вµ Р В РЎвЂР В Р вЂ¦Р В РўвЂР В Р’ВµР В РЎвЂќР РЋР С“Р РЋРІР‚в„– Р РЋРЎвЂњР В РЎвЂќР В Р’В°Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’В»Р В РЎвЂ Р В Р’В±Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’В° Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂР В Р’Вµ Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™Р РЋРІР‚в„–,
            // Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р РЋР С“Р В Р’В±Р РЋР вЂљР В Р’В°Р РЋР С“Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР В РЎВ Р В РЎвЂР РЋРІР‚В¦ Р В РЎвЂўР В РўвЂР В РЎвЂР В Р вЂ¦ Р РЋР вЂљР В Р’В°Р В Р’В·.
            AutoStateStore.migrateLayout("5", listOf("ym", "yt", "dc", "x", "xm"))
            ytApiIndex = AutoStateStore.load("yt").index
            ytMediaIndex = AutoStateStore.load("ym").index
            discordIndex = AutoStateStore.load("dc").index
            xIndex = AutoStateStore.load("x").index
            xMediaIndex = AutoStateStore.load("xm").index
            userHosts = DomainStore.load(this)
            AppLog.i(TAG, "Р В РЎСџР В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР Р‰Р РЋР С“Р В РЎвЂќР В РЎвЂР РЋРІР‚В¦ Р В РўвЂР В РЎвЂўР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂўР В Р вЂ : ${userHosts.size}")
            val baseCandidates = EngineConfig.strategies().map { strategy ->
                when (strategy.name) {
                    "PER_HOST_YT" -> EngineConfig.hostRoutedStrategy(
                        mediaIndex = ytMediaIndex,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                    "PER_HOST_YT_TLSREC" -> EngineConfig.hostRoutedStrategy(
                        mediaIndex = 1,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                    else -> strategy
                }
            }
            /*
             * Р В РЎв„ўР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ, Р РЋР С“Р В РЎвЂўР РЋРІР‚В¦Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋРІР‚ВР В Р вЂ¦Р В Р вЂ¦Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР В РЎвЂўР В РІвЂћвЂ“ Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР С“Р В РЎвЂР В Р’ВµР В РІвЂћвЂ“ (0.9.1 Р В РЎвЂ
             * Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ), Р В Р вЂ¦Р В Р’Вµ Р РЋР С“Р В РЎвЂўР В РўвЂР В Р’ВµР РЋР вЂљР В Р’В¶Р В РЎвЂР РЋРІР‚С™ Meta-Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”, Р В Р’В° media-Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™ Р РЋРІР‚С™Р В Р’В°Р В РЎВ Р В РЎВР В РЎвЂўР В РЎвЂ“ Р В Р’В±Р РЋРІР‚в„–Р РЋРІР‚С™Р РЋР Р‰
             * `-q 1`, Р В РЎвЂР В Р’В·-Р В Р’В·Р В Р’В° Р В РЎвЂќР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂў Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В Р’В·Р В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р’В±Р В Р’ВµР РЋР С“Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р В Р’ВµР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў. Р В РЎС›Р В Р’В°Р В РЎвЂќР В РЎвЂР В Р’Вµ
             * Р В Р’В°Р РЋР вЂљР В РЎвЂ“Р РЋРЎвЂњР В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚С™Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р РЋР РЏР В Р’ВµР В РЎВ: Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР В РЎВ per-host Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР вЂ№.
             */
            if (AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" &&
                !AutopilotStore.hasValidCustom()
            ) {
                AppLog.w(
                    TAG,
                    "Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™: Р В РЎвЂќР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР В Р’ВµР В Р’В»Р В Р’В° (v${AutopilotStore.customVersion()}), " +
                        "Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р РЋР вЂ№ per-host"
                )
                AutopilotStore.clearForcedStrategy()
            }
            val customOptions = AutopilotStore.customOptions()
            val customLabel = AutopilotStore.customLabel()
            val candidates = buildList {
                if (AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" &&
                    AutopilotStore.hasValidCustom()
                ) {
                    AppLog.i(
                        TAG,
                        "Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™: Р В РЎвЂќР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ ${customLabel ?: "AUTOPILOT_CUSTOM"} " +
                            "(${customOptions.size} Р В Р’В°Р РЋР вЂљР В РЎвЂ“Р РЋРЎвЂњР В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚С™Р В РЎвЂўР В Р вЂ )"
                    )
                    add(EngineConfig.Strategy("AUTOPILOT_CUSTOM", customOptions))
                }
                addAll(baseCandidates)
            }
            var chosen: EngineConfig.Strategy? = null
            var networkFailure: ProbeResult? = null

            val diagnostics = NetworkDiagnostics.check(this)
            AppLog.i(
                TAG,
                "Р В Р Р‹Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰: ${diagnostics.network}, DNS: ${diagnostics.dns}, Р В РЎВР В Р’В°Р РЋР вЂљР РЋРІвЂљВ¬Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™: ${diagnostics.route}"
            )
            if (!diagnostics.ok) {
                AppLog.w(TAG, "Р В Р Р‹Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰/DNS Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–, Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂќР В Р’В° Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· 1.5 Р РЋР С“")
                Thread.sleep(1_500L)
                val retry = NetworkDiagnostics.check(this)
                AppLog.i(
                    TAG,
                    "Р В РЎСџР В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂќР В Р’В° Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ: ${retry.network}, DNS=${retry.dns}, route=${retry.route}"
                )
                if (!retry.ok) {
                    throw EngineException(
                        "Р В Р Р‹Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰/DNS Р В Р вЂ¦Р В Р’ВµР В РўвЂР В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРЎвЂњР В РЎвЂ”Р В Р вЂ¦Р РЋРІР‚в„– (${retry.network}, DNS=${retry.dns}, " +
                            "route=${retry.route}). Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР В РІвЂћвЂ“ Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р РЋР вЂ№."
                    )
                }
            }

            /*
             * Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂўР В РЎвЂ“Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР В Р вЂ¦ Р В РЎвЂ”Р В РЎвЂў Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂ. Р В Р’В Р В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р В Р’В¶Р РЋРІР‚ВР РЋР С“Р РЋРІР‚С™Р В РЎвЂќР В РЎвЂў Р В Р’В·Р В Р’В°Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р В РЎвЂўР В РЎВ
             * Google Р В РЎвЂќР В Р’В°Р В Р’В¶Р В РўвЂР РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™ Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В РЎвЂР В Р’В» ~45 Р РЋР С“ (8 IP Р вЂњРІР‚вЂќ 5 Р РЋР С“ Р В Р вЂ¦Р В Р’В° Р В РЎвЂўР В РўвЂР В РЎвЂР В Р вЂ¦ Р РЋРІР‚В¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™),
             * Р В РЎвЂ 9 Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™Р В РЎвЂўР В Р вЂ  Р В РўвЂР В Р’В°Р В Р вЂ Р В Р’В°Р В Р’В»Р В РЎвЂ ~7 Р В РЎВР В РЎвЂР В Р вЂ¦Р РЋРЎвЂњР РЋРІР‚С™ Р вЂ™Р’В«Р В Р’В±Р В Р’ВµР РЋР С“Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р В Р’ВµР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р вЂ™Р’В»
             * (Р В Р’В»Р В РЎвЂўР В РЎвЂ“ 0.6.3, cellular). Р В РЎС›Р В Р’ВµР В РЎвЂ”Р В Р’ВµР РЋР вЂљР РЋР Р‰ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р В Р’В° Р В Р’В±Р В Р’ВµР РЋР вЂљР РЋРІР‚ВР РЋРІР‚С™ 2 Р В Р’В°Р В РўвЂР РЋР вЂљР В Р’ВµР РЋР С“Р В Р’В° Р В РЎвЂ”Р В РЎвЂў 3 Р РЋР С“,
             * Р В Р’В° Р В Р вЂ Р В Р’ВµР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р РЋРЎвЂњР В РЎвЂќР В Р’В»Р В Р’В°Р В РўвЂР РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  SCAN_BUDGET_MS; Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ Р В Р вЂ¦Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР В РЎвЂ“Р В РЎвЂў
             * Р В Р вЂ¦Р В Р’Вµ Р В Р вЂ¦Р В Р’В°Р РЋРІвЂљВ¬Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р Р†Р вЂљРІР‚Сњ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р РЋРЎвЂњР В Р’ВµР В РЎВ fallback Р В РЎвЂ Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰ AutoRotator.
             */
            val scanStartedAt = System.currentTimeMillis()
            var candidateNo = 0
            var scanTimedOut = false
            val forced = AutopilotStore.forcedStrategy()
            val ordered = if (forced == null) {
                candidates
            } else {
                AppLog.i(TAG, "Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™: Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР В Р’ВµР В РЎВ $forced")
                candidates.sortedBy { if (it.name == forced) 0 else 1 }
            }
            for (strategy in ordered) {
                if (stopping) return
                candidateNo++
                if (System.currentTimeMillis() - scanStartedAt > SCAN_BUDGET_MS) {
                    scanTimedOut = true
                    AppLog.w(
                        TAG,
                        "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦ Р В РЎвЂ”Р В РЎвЂў Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂ (${SCAN_BUDGET_MS / 1000} Р РЋР С“, " +
                            "Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р вЂ¦Р В РЎвЂў $candidateNo Р В РЎвЂР В Р’В· ${candidates.size}). " +
                            "Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР РЋР вЂ№ fallback, Р В РўвЂР В Р’В°Р В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР РЋРІР‚В¦Р В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В РЎвЂР РЋРІР‚С™ AutoRotator."
                    )
                    break
                }

                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“Р В Р’В°Р В РЎВ (code=$code)")
                }
                // Р В РЎСџР РЋР вЂљР В РЎвЂўР В РЎвЂ“Р РЋР вЂљР В Р’ВµР РЋР С“Р РЋР С“ Р В Р вЂ  Р В РЎвЂќР В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В РЎвЂўР РЋРІР‚РЋР В РЎвЂќР В Р’Вµ Р РЋР С“Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР РЏР В Р вЂ¦Р В РЎвЂР РЋР РЏ: Р В Р вЂ Р В РЎвЂР В РўвЂР В Р вЂ¦Р В РЎвЂў, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂР В РўвЂР РЋРІР‚ВР РЋРІР‚С™,
                // Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р вЂ™Р’В«Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р В Р’В»Р В РЎвЂў Р В Р вЂ¦Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В РЎвЂР вЂ™Р’В».
                VpnRuntime.update {
                    it.copy(presetName = "Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂќР В Р’В° $candidateNo/${candidates.size}")
                }

                try {
                    AppLog.i(
                        TAG,
                        "Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР В Р’ВµР В РЎВ $candidateNo/${candidates.size} ${strategy.name}: " +
                            EngineConfig.argsPreview(strategy, protectArg, quicFakePath)
                    )
                    proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFakePath, denyUdp = denyUdpFor(strategy)))
                    byeDpi = proxy

                    if (!proxy.awaitSocksReady(4_000)) {
                        AppLog.w(
                            TAG,
                            "${strategy.name}: SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р В Р’В»Р РЋР С“Р РЋР РЏ Р Р†Р вЂљРІР‚Сњ ${proxy.failureSummary()}"
                        )
                        proxy.stop()
                        byeDpi = null
                        continue
                    }

                    /*
                     * Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ API YouTube. Р В РЎС™Р В Р’ВµР В РўвЂР В РЎвЂР В Р’В°-Р РЋРІР‚В¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™
                     * redirector.googlevideo.com Р РЋР С“Р РЋР вЂ№Р В РўвЂР В Р’В° Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ“Р В РЎвЂўР В РўвЂР В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ: Р В Р вЂ¦Р В Р’В° Р РЋРІР‚РЋР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂ
                     * Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В Р’ВµР В РІвЂћвЂ“ Р В РЎвЂўР В Р вЂ¦ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В Р вЂ Р В Р’ВµР РЋРІР‚РЋР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В° TLS, Р РЋРІР‚В¦Р В РЎвЂўР РЋРІР‚С™Р РЋР РЏ Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂў Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В Р’В·Р В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ
                     * Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂР В Р’Вµ googlevideo-Р РЋРІР‚В¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРІР‚в„–. Р В Р’ВР В Р’В·-Р В Р’В·Р В Р’В° Р В Р вЂ¦Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ
                     * Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’В»Р В РЎвЂў OOB3/fallback Р В РЎвЂ Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В РЎвЂР В Р’В»Р В РЎвЂў Р В РЎвЂ”Р В РЎвЂў 5 Р РЋР С“Р В Р’ВµР В РЎвЂќР РЋРЎвЂњР В Р вЂ¦Р В РўвЂ Р В Р вЂ¦Р В Р’В°
                     * Р В РЎвЂќР В Р’В°Р В Р’В¶Р В РўвЂР В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™Р В Р’В°.
                     */
                    var apiResult = proxy.probeTlsHostname(
                        "youtubei.googleapis.com", 443, SELECT_PROBE_TIMEOUT_MS
                    )
                    /*
                     * Р В РЎСџР В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р В Р’В° Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋРЎвЂњ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В Р’В° ciadpi Р В РЎвЂР В Р вЂ¦Р В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р В Р’В»Р В РЎвЂўР В Р вЂ Р В РЎвЂР РЋРІР‚С™
                     * Р РЋРІР‚С™Р В Р’В°Р В РІвЂћвЂ“Р В РЎВР В Р’В°Р РЋРЎвЂњР РЋРІР‚С™ (Р В Р’В»Р В РЎвЂўР В РЎвЂ“ 0.9.7: AUTOPILOT_CUSTOM Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р РЋРІР‚ВР В Р’В», Р В Р’В°
                     * PER_HOST_YT Р РЋР С“Р В Р’В»Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВ Р Р†Р вЂљРІР‚Сњ Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋРЎвЂњ OK). Р В РЎСџР В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ Р В РЎвЂўР В РўвЂР В РЎвЂР В Р вЂ¦ Р РЋР вЂљР В Р’В°Р В Р’В·,
                     * Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚РЋР В РЎвЂР В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР С“Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂўР РЋРІР‚С™Р В Р’В±Р РЋР вЂљР В Р’В°Р РЋР С“Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р’В·Р РЋР вЂљР РЋР РЏ.
                     */
                    if (!apiResult.ok && !apiResult.isNetworkProblem) {
                        Thread.sleep(800L)
                        apiResult = proxy.probeTlsHostname(
                            "youtubei.googleapis.com", 443, SELECT_PROBE_TIMEOUT_MS
                        )
                    }

                    if (apiResult.isNetworkProblem) {
                        networkFailure = apiResult
                        AppLog.e(
                            TAG,
                            "${strategy.name}: ${apiResult.failure} Р Р†Р вЂљРІР‚Сњ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂў Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰/DNS, " +
                                "Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ. Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦: ${apiResult.detail}"
                        )
                        proxy.stop()
                        byeDpi = null
                        break
                    }

                    val youtubeOk = apiResult.ok
                    AppLog.i(
                        TAG,
                        "${strategy.name}: TLS api=$youtubeOk " +
                            "(api=${apiResult.failure})"
                    )

                    if (youtubeOk) {
                        chosen = strategy
                        break
                    }

                    proxy.stop()
                    byeDpi = null
                } catch (e: Throwable) {
                    AppLog.w(TAG, "${strategy.name}: Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°/Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРІР‚в„–: ${e.message}")
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    byeDpi = null
                }
            }

            if (chosen?.name == "PER_HOST_YT_TLSREC") {
                // Р В Р в‚¬ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В РўвЂР В РЎвЂР В РўвЂР В Р’В°Р РЋРІР‚С™Р В Р’В° media-Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”Р В Р’В° Р Р†Р вЂљРІР‚Сњ TLS-record (Р В РЎвЂР В Р вЂ¦Р В РўвЂР В Р’ВµР В РЎвЂќР РЋР С“ 1).
                // Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р В РЎвЂўР В РЎВР В РЎвЂР В Р вЂ¦Р В Р’В°Р В Р’ВµР В РЎВ, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’ВµР В РўвЂР РЋРЎвЂњР РЋР вЂ№Р РЋРІР‚В°Р В РЎвЂР В Р’Вµ Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРЎвЂњР В Р’В»Р В РЎвЂ split.
                ytMediaIndex = 1
            }

            if (chosen == null && networkFailure != null) {
                throw EngineException(
                    "Р В РЎСљР В Р’ВµР РЋРІР‚С™ DNS/Р В РЎВР В Р’В°Р РЋР вЂљР РЋРІвЂљВ¬Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™Р В Р’В° (${networkFailure.failure}): " +
                        "${networkFailure.detail}. Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР Р‰Р РЋРІР‚С™Р В Р’Вµ Р В РЎвЂР В Р вЂ¦Р РЋРІР‚С™Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂ DNS; " +
                        "Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР В РІвЂћвЂ“ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР РЋР РЏ."
                )
            }

            if (chosen == null) {
                // Р В РЎСљР В РЎвЂ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В Р’В° Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р В Р’В° YouTube. Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР В РЎВ
                // Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ fallback, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР РЏ
                // Р В Р вЂ Р В РЎвЂўР В РЎвЂўР В Р’В±Р РЋРІР‚В°Р В Р’Вµ Р В Р’В±Р В Р’ВµР В Р’В· Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР РЏ.
                /*
                 * Fallback Р РЋР С“Р В РЎвЂўР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР В РЎВ Р В РЎвЂР В Р’В· Р В РЎС›Р В РІР‚СћР В РЎв„ўР В Р в‚¬Р В Р’В©Р В Р’ВР В РўС’ Р В РЎвЂР В Р вЂ¦Р В РўвЂР В Р’ВµР В РЎвЂќР РЋР С“Р В РЎвЂўР В Р вЂ  Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”, Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂР В Р’В· Р В Р вЂ¦Р РЋРЎвЂњР В Р’В»Р В Р’ВµР В РІвЂћвЂ“:
                 * Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р В Р вЂ¦Р В Р’ВµР РЋРЎвЂњР В РўвЂР В Р’В°Р РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В Р’В° Р РЋРІР‚С™Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’В»Р В РЎвЂР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ
                 * Discord/X/media-Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™Р РЋРІР‚в„– (Р В Р’В»Р В РЎвЂўР В РЎвЂ“ 0.9.9: PER_HOST_YT Р РЋР С“ dc=0,
                 * Discord Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’В» Р В РўвЂР В РЎвЂў Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР В РЎвЂ).
                 */
                val fallback = EngineConfig.hostRoutedStrategy(
                    mediaIndex = ytMediaIndex,
                    apiIndex = ytApiIndex,
                    discordIndex = discordIndex,
                    xIndex = xIndex,
                    xMediaIndex = xMediaIndex,
                    userHosts = userHosts
                )
                AppLog.w(
                    TAG,
                    "Р В РЎСљР В РЎвЂ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В Р’В° Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р В Р’В° TLS-Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњ YouTube" +
                        (if (scanTimedOut) " (Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’В°Р В Р вЂ¦ Р В РЎвЂ”Р В РЎвЂў Р РЋРІР‚С™Р В Р’В°Р В РІвЂћвЂ“Р В РЎВР В Р’В°Р РЋРЎвЂњР РЋРІР‚С™Р РЋРЎвЂњ)" else "") +
                        ". Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР В РЎВ ${fallback.name} Р В РЎвЂќР В Р’В°Р В РЎвЂќ fallback, " +
                        "Р В РўвЂР В Р’В°Р В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В РЎвЂР РЋРІР‚С™ AutoRotator."
                )
                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“Р В Р’В°Р В РЎВ (code=$code)")
                }
                proxy.start(EngineConfig.byedpiArgs(fallback, protectArg, quicFakePath, denyUdp = denyUdpFor(fallback)))
                if (!proxy.awaitSocksReady(5_000)) {
                    val summary = proxy.failureSummary()
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    throw EngineException(
                        "ciadpi Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р В Р’В» SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ " +
                            "${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}: $summary"
                    )
                }
                chosen = fallback
                byeDpi = proxy
            }

            val selected = chosen ?: throw EngineException("Р В РЎСљР В Р’Вµ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р’В° Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ")
            activeStrategy = selected
            AppLog.i(
                TAG,
                "Р В РІР‚в„ўР РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р’В° Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ ${selected.name}: " +
                    EngineConfig.argsPreview(selected, protectArg, quicFakePath)
            )

            if (stopping) return

            // 3. Р В Р Р‹Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ TUN. Р В РІР‚в„ўР В Р’ВµР РЋР С“Р РЋР Р‰ Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С›Р В РЎвЂР В РЎвЂќ, Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РЎВР В Р’Вµ Р В Р вЂ¦Р В Р’В°Р РЋРІвЂљВ¬Р В Р’ВµР В РЎвЂ“Р В РЎвЂў UID, Р В РЎвЂР В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В Р вЂ  Р В Р вЂ¦Р В Р’ВµР В РЎвЂ“Р В РЎвЂў.
            //    Р В РЎСџР РЋР вЂљР В РЎвЂ null Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В Р’В° Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р В Р вЂ¦Р В Р’В°Р РЋР РЏ Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В°.
            var pfd = establishTunnel()

            /*
             * Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ Р В РЎВР РЋРІР‚в„– Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР В Р’В»Р В РЎвЂ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ Р В Р вЂ  VPN Р РЋР вЂљР В Р’В°Р В РўвЂР В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ, Р В РЎвЂўР В Р’В±Р РЋР РЏР В Р’В·Р В Р’В°Р В Р вЂ¦Р В Р’В° Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰
             * Р В Р’В·Р В Р’В°Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚С™Р В Р’В° Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В РЎвЂўР В Р вЂ . Р В Р’ВР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂР РЋР С“Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР РЋР РЏР РЋРІР‚В°Р В РЎвЂР В Р’Вµ ciadpi Р РЋРЎвЂњР В РІвЂћвЂ“Р В РўвЂР РЋРЎвЂњР РЋРІР‚С™ Р В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р вЂ¦Р В РЎвЂў Р В Р вЂ  TUN
             * Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р РЋР РЏ: Р В РЎвЂР В Р вЂ¦Р РЋРІР‚С™Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р В Р’ВµР РЋРІР‚С™ Р вЂ™Р’В«Р В Р’ВµР РЋР С“Р РЋРІР‚С™Р РЋР Р‰Р вЂ™Р’В», Р В Р вЂ¦Р В РЎвЂў Р В Р вЂ¦Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ.
             * Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ protect() Р В Р вЂ¦Р В Р’В° Р В Р вЂ¦Р В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР РЏР РЋРІР‚В°Р В Р’ВµР В РЎВ Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В Р’Вµ Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋРЎвЂњ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ establish
             * Р В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р В Р вЂ¦Р В Р’ВµР РЋРЎвЂњР В РўвЂР В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ TUN Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В Р’В±Р В Р’ВµР В Р’В· Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ.
             */
            if (TelegramPrefs.viaBypass() && protectServer != null &&
                !forceExcludeSelf && !canProtectSockets()
            ) {
                AppLog.w(
                    TAG,
                    "protect() Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋР вЂ№ TUN Р В Р’В±Р В Р’ВµР В Р’В· Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ " +
                        "Р В Р вЂ  VPN (Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РІвЂћвЂ“Р В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР РЋР РЏР В РЎВР РЋРЎвЂњР РЋР вЂ№)"
                )
                forceExcludeSelf = true
                try {
                    pfd.close()
                } catch (_: Throwable) {
                }
                tunnel = null
                pfd = establishTunnel()
            }
            tunnel = pfd
            AppLog.i(TAG, "TUN Р РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р В Р вЂ¦, fd=${pfd.fd}")
            AppLog.i(
                TAG,
                "Р В РЎС™Р В Р’В°Р РЋР вЂљР РЋРІвЂљВ¬Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™: Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В Р вЂ  VPN=${TelegramPrefs.viaBypass() && !forceExcludeSelf}, " +
                    "protect=${protectServer != null}, " +
                    "mapdns=${supercellMapDns.size} Р В Р’В·Р В Р’В°Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В Р’ВµР В РІвЂћвЂ“, " +
                    "DNS=${if (supercellMapDns.isNotEmpty()) VpnConfig.MAPDNS_ADDRESS else "Р В РЎвЂ”Р РЋРЎвЂњР В Р’В±Р В Р’В»Р В РЎвЂР РЋРІР‚РЋР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“"}"
            )

            if (stopping) return

            // 4. Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР В РЎВ tun2socks.
            val socks = Tun2Socks()
            socks.onStopped = { code ->
                onEngineFailed("hev Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“Р В Р’В°Р В РЎВ (code=$code)")
            }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks

            // Р В РІР‚СњР В Р’В°Р РЋРІР‚ВР В РЎВ hev Р РЋРІвЂљВ¬Р В Р’В°Р В Р вЂ¦Р РЋР С“ Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋРЎвЂњ Р РЋР С“Р В РЎвЂўР В РЎвЂўР В Р’В±Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂўР В Р’В± Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’Вµ (Р В Р вЂ¦Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В РЎВР В Р’ВµР РЋР вЂљ, Р В РЎвЂќР РЋР вЂљР В РЎвЂР В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р РЋРІР‚С›Р В РЎвЂР В РЎвЂ“).
            Thread.sleep(200)
            if (!socks.isRunning) {
                throw EngineException("hev Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ. Р В Р Р‹Р В РЎВР В РЎвЂўР РЋРІР‚С™Р РЋР вЂљР В РЎвЂР РЋРІР‚С™Р В Р’Вµ hev.log Р В РЎвЂ Logcat (ZapretHev).")
            }

            if (stopping) return

            VpnRuntime.update {
                it.copy(
                    phase = VpnPhase.RUNNING,
                    presetName = selected.name,
                    engineLabel = "ciadpi + hev",
                    tunName = VpnConfig.TUN_NAME,
                    startedAt = System.currentTimeMillis(),
                    errorMessage = null,
                    lastEvent = null
                )
            }
            updateNotification()
            // Р В РЎС›Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР В Р’В»Р РЋР С“Р РЋР РЏ Р Р†Р вЂљРІР‚Сњ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР В Р’В°Р РЋР РЏ Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В Р’В±Р В РЎвЂўР В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В Р вЂ¦Р В Р’Вµ Р В Р’В°Р В РЎвЂќР РЋРІР‚С™Р РЋРЎвЂњР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В Р’В°.
            NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)
            AppLog.i(TAG, "VPN Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™: TUN Р Р†РІР‚В РІР‚в„ў hev Р Р†РІР‚В РІР‚в„ў SOCKS5 Р Р†РІР‚В РІР‚в„ў ciadpi (${selected.name})")
            /*
             * Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋРІР‚В°Р В Р’ВµР В Р вЂ¦, Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚в„–Р В Р’Вµ Р РЋР С“Р В РЎвЂўР В Р’ВµР В РўвЂР В РЎвЂР В Р вЂ¦Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦Р РЋРІР‚в„–
             * Р В Р вЂ¦Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР РЋР РЏР В РЎВР РЋРЎвЂњР РЋР вЂ№. Р В РЎС›Р В Р’ВµР В РЎвЂ”Р В Р’ВµР РЋР вЂљР РЋР Р‰ Р В РЎВР В Р’В°Р РЋР вЂљР РЋРІвЂљВ¬Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋР С“Р В РЎвЂР В РЎВ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰Р РЋР С“Р РЋР РЏ.
             */
            if (TelegramPrefs.viaBypass()) {
                TelegramProxyService.reload(this)
            }
            if (AutopilotStore.isManual()) {
                // Р В Р’В Р РЋРЎвЂњР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР С“Р В Р’ВµР РЋРІР‚С™: Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р’В» Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР вЂ№ Р РЋР С“Р В Р’В°Р В РЎВ, Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ
                // Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В Р’В°Р РЋР вЂљР В Р’ВµР В РІвЂћвЂ“Р В РЎвЂќР В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р РЋРІР‚в„– Р В Р’ВµР РЋРІР‚В Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎВР В Р’ВµР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰. Р В РІР‚СњР В РЎвЂР В Р’В°Р В РЎвЂ“Р В Р вЂ¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В РЎвЂќР В Р’В° Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™Р В Р’В°
                // Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р В РЎвЂўР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў.
                AppLog.i(
                    TAG,
                    "Р В Р’В Р РЋРЎвЂњР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“ Р РЋР вЂљР В Р’ВµР В Р’В¶Р В РЎвЂР В РЎВ: ${AutopilotStore.manualPreset() ?: "Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР С“Р В Р’ВµР РЋРІР‚С™"} Р Р†Р вЂљРІР‚Сњ " +
                        "Р В Р’В°Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂў-Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В Р’В°"
                )
            } else {
                startAutoRotator()
            }
        } catch (t: Throwable) {
            val base = t.message ?: t.javaClass.simpleName
            // Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ Р РЋР вЂљР РЋР РЏР В РўвЂР В РЎвЂўР В РЎВ Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р РЋРІР‚РЋР РЋРЎвЂњР В Р’В¶Р В РЎвЂўР В РІвЂћвЂ“ VPN, Р В Р’В±Р В РЎвЂўР В Р’В»Р РЋР Р‰Р РЋРІвЂљВ¬Р В РЎвЂР В Р вЂ¦Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В РЎвЂў Р РЋР С“Р В Р’В±Р В РЎвЂўР В Р’ВµР В Р вЂ  Р В РЎвЂўР В Р’В±Р РЋР вЂ°Р РЋР РЏР РЋР С“Р В Р вЂ¦Р РЋР РЏР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ
            // Р В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂў Р В РЎвЂР В РЎВ Р Р†Р вЂљРІР‚Сњ Р В РўвЂР В РЎвЂўР В Р’В±Р В Р’В°Р В Р вЂ Р В Р’В»Р РЋР РЏР В Р’ВµР В РЎВ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’В·Р В РЎвЂќР РЋРЎвЂњ Р В РЎвЂ”Р РЋР вЂљР РЋР РЏР В РЎВР В РЎвЂў Р В Р вЂ  Р РЋР С“Р В РЎвЂўР В РЎвЂўР В Р’В±Р РЋРІР‚В°Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂўР В Р’В± Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’Вµ.
            val conflict = VpnConflict.check(this)
            val message = if (conflict.detected) {
                base + "\n" + VpnConflict.describe(this, conflict)
            } else {
                base
            }
            AppLog.e(TAG, "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РўвЂР В Р вЂ Р В РЎвЂР В Р’В¶Р В РЎвЂўР В РЎвЂќ: $message", t)
            VpnRuntime.update {
                it.copy(
                    phase = VpnPhase.ERROR,
                    errorMessage = message,
                    engineLabel = null,
                    tunName = null,
                    startedAt = null,
                    lastEvent = message
                )
            }
            updateNotification()
            NotificationHelper.notifyProblem(this, NotificationHelper.Target.VPN, message)
            stopping = true
            enqueueStop(keepError = true)
        } finally {
            starting = false
        }
    }

    /**
     * Р В РІР‚СљР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В РЎвЂР РЋРІР‚С™ SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В° Р РЋР С“Р В Р’ВµР РЋР С“Р РЋР С“Р В РЎвЂР РЋР вЂ№: Р РЋРЎвЂњР В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР В Р’Вµ ciadpi Р В РЎвЂ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р В РЎвЂР РЋР вЂљР В Р’В°Р В Р’ВµР РЋРІР‚С™
     * Р РЋР С“Р В Р вЂ Р В РЎвЂўР В Р’В±Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ (1080, Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ Р В РЎвЂўР В Р вЂ¦ Р РЋР С“Р В Р вЂ Р В РЎвЂўР В Р’В±Р В РЎвЂўР В РўвЂР В Р’ВµР В Р вЂ¦).
     *
     * Р В РЎСџР В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р РЋРІР‚С›Р В РЎвЂР В РЎвЂќР РЋР С“Р В РЎвЂР РЋР вЂљР РЋРЎвЂњР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  [EngineConfig] Р В РўвЂР В РЎвЂў Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° ciadpi, Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ
     * Р В Р’В°Р РЋР вЂљР В РЎвЂ“Р РЋРЎвЂњР В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚С™Р РЋРІР‚в„– `-p`, Р В РЎвЂќР В РЎвЂўР В Р вЂ¦Р РЋРІР‚С›Р В РЎвЂР В РЎвЂ“ hev Р В РЎвЂ Р В Р вЂ Р РЋР С“Р В Р’Вµ TLS-Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В РЎвЂР РЋР С“Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р РЋРЎвЂњР РЋР вЂ№Р РЋРІР‚С™ Р В РЎвЂўР В РўвЂР В Р вЂ¦Р В РЎвЂў Р В Р’В·Р В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ.
     */
    private fun prepareSocksPort() {
        try {
            val stale = StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            if (stale > 0) {
                AppLog.w(TAG, "Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В РўвЂ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР РЋРІР‚В¦ ciadpi: $stale")
            }
        } catch (t: Throwable) {
            // Р В РЎСљР В Р’Вµ Р В РЎвЂќР РЋР вЂљР В РЎвЂР РЋРІР‚С™Р В РЎвЂР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў: Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ /proc Р В Р вЂ¦Р В Р’ВµР В РўвЂР В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРЎвЂњР В РЎвЂ”Р В Р’ВµР В Р вЂ¦, Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂў Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚С™Р РЋРЎвЂњР В Р’ВµР В РЎВ Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ.
            AppLog.w(TAG, "Р В РЎСџР В РЎвЂўР В РЎвЂР РЋР С“Р В РЎвЂќ Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР РЋРІР‚В¦ ciadpi Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р РЋР С“Р РЋР РЏ: ${t.message}")
        }

        val port = PortPicker.pickSocksPort(
            EngineConfig.SOCKS_HOST,
            EngineConfig.DEFAULT_SOCKS_PORT
        )
        if (port <= 0) {
            throw EngineException(
                "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р В Р вЂ Р В РЎвЂўР В Р’В±Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В Р’В»Р В РЎвЂўР В РЎвЂќР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р В РўвЂР В Р’В»Р РЋР РЏ SOCKS5. " +
                    "Р В РІР‚вЂќР В Р’В°Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РІвЂћвЂ“Р РЋРІР‚С™Р В Р’Вµ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂР В Р’Вµ Р В РЎвЂќР В РЎвЂўР В РЎвЂ”Р В РЎвЂР В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР В РІвЂћвЂ“Р РЋРІР‚С™Р В Р’Вµ Р РЋР С“Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В°."
            )
        }

        if (port != EngineConfig.DEFAULT_SOCKS_PORT) {
            AppLog.w(
                TAG,
                "Р В РЎСџР В РЎвЂўР РЋР вЂљР РЋРІР‚С™ ${EngineConfig.DEFAULT_SOCKS_PORT} Р В Р’В·Р В Р’В°Р В Р вЂ¦Р РЋР РЏР РЋРІР‚С™ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂР РЋР С“Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р РЋРЎвЂњР РЋР вЂ№ $port " +
                    "(ciadpi, hev Р В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’В° Р В Р вЂ¦Р В Р’ВµР В РЎвЂ“Р В РЎвЂў)"
            )
        }
        EngineConfig.useSocksPort(port)
        AppLog.i(TAG, "SOCKS5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}")
    }

    /**
     * UDP Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋРІР‚В°Р В Р’В°Р В Р’ВµР В РЎВ: Р РЋР С“ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РЎВ mapdns DNS Р РЋРЎвЂњР РЋРІР‚В¦Р В РЎвЂўР В РўвЂР В РЎвЂР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В° Р В РЎвЂ”Р РЋРЎвЂњР В Р’В±Р В Р’В»Р В РЎвЂР РЋРІР‚РЋР В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ
     * Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІР‚в„– Р В РЎвЂ”Р В РЎвЂў UDP, Р В Р’В° -U Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р’В±Р РЋРІР‚в„– Р РЋРЎвЂњР В Р’В±Р В РЎвЂР В Р’В». Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р’В±Р В Р’В»Р В Р’ВµР В РЎВР В Р’В° Р В Р вЂ Р В РЎвЂР В РўвЂР В Р’ВµР В РЎвЂў Р В РЎвЂўР В РЎвЂќР В Р’В°Р В Р’В·Р В Р’В°Р В Р’В»Р В Р’В°Р РЋР С“Р РЋР Р‰ Р В Р вЂ 
     * fake-IP mapdns (198.18.x.x), Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р В Р вЂ  QUIC.
     */
    private fun denyUdpFor(strategy: EngineConfig.Strategy): Boolean = false

    /** Р В Р Р‹Р В РЎвЂўР РЋРІР‚В¦Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋРІР‚ВР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р В РЎвЂўР РЋР вЂљ Р В РўвЂР В Р’В»Р РЋР РЏ UI: Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР С“Р В Р’ВµР РЋРІР‚С™, Autopilot #N Р В РЎвЂР В Р’В»Р В РЎвЂ Р В Р’В±Р В Р’В°Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ. */
    private fun storedPresetLabel(): String {
        AutopilotStore.manualPreset()?.let { return it }
        return AutopilotStore.forcedStrategy() ?: EngineConfig.strategies().first().name
    }

    private fun isCellularNetwork(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        // Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ VPN Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™, activeNetwork Р Р†Р вЂљРІР‚Сњ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂў Р В Р вЂ¦Р В Р’В°Р РЋРІвЂљВ¬ TUN Р РЋР С“ TRANSPORT_VPN.
        // Р В РЎСџР В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р РЋР С“Р В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’В°Р В Р’В»Р В Р’В° Р РЋР С“Р В РЎВР В РЎвЂўР РЋРІР‚С™Р РЋР вЂљР В РЎвЂР В РЎВ underlyingNetworks.
        // Р В РІР‚в„ўР РЋРІР‚в„–Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РўвЂР В РЎвЂў establish(), Р В РЎвЂќР В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° activeNetwork Р Р†Р вЂљРІР‚Сњ Р В Р’ВµР РЋРІР‚В°Р РЋРІР‚В Р РЋР С“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋР РЏ Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰.
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    private fun startAutoRotator() {
        autoRotator?.stop()
        autoRotator = AutoRotator(
            check = { host ->
                val proxy = byeDpi
                if (proxy == null) {
                    ProbeResult.fail(ProbeFailure.IO, "ciadpi Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋРІР‚В°Р В Р’ВµР В Р вЂ¦")
                } else if (host == "pbs.twimg.com") {
                    // Р В РЎС™Р В Р’ВµР В РўвЂР В РЎвЂР В Р’В° X: Р В РЎвЂќР В Р’В°Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР В РЎВ Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРЎвЂњР РЋР вЂ№ Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р В РЎвЂР В РЎвЂќР РЋРЎвЂњ abs.twimg.com, Р В Р’В° Р В Р вЂ¦Р В Р’Вµ
                    // Р В РЎвЂќР В РЎвЂўР РЋР вЂљР В Р’ВµР В Р вЂ¦Р РЋР Р‰ pbs.twimg.com (Р РЋРІР‚С™Р В РЎвЂўР РЋРІР‚С™ Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ HTTP 400 Р В РЎвЂ Р вЂ™Р’В«OKР вЂ™Р’В» Р В РўвЂР В Р’В°Р В Р’В¶Р В Р’Вµ
                    // Р В РЎвЂќР В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р В РЎвЂќР В Р’В°Р РЋР вЂљР РЋРІР‚С™Р В РЎвЂР В Р вЂ¦Р В РЎвЂќР В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В Р’В·Р РЋР РЏР РЋРІР‚С™Р РЋР С“Р РЋР РЏ). Р В РІР‚СњР В РЎвЂўР В РЎВР В Р’ВµР В Р вЂ¦ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РўвЂР В Р’В°Р РЋРІР‚ВР В РЎВ Р В Р вЂ  SOCKS,
                    // Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂў per-host Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”Р РЋРЎвЂњ xm.
                    proxy.probeHttpsHostname(
                        "abs.twimg.com", 443, 6_000, "/favicons/twitter.ico"
                    )
                } else if (host == "discord.com") {
                    // Discord: HTTP /api/v9/gateway Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ 403/429 Р В Р’В·Р В Р’В°
                    // Cloudflare Р В РўвЂР В Р’В°Р В Р’В¶Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р В Р’В¶Р В РЎвЂР В Р вЂ Р В РЎвЂўР В РЎВ Discord Р В РЎвЂ Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ Р В Р’В»Р В РЎвЂўР В Р’В¶Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ FAIL,
                    // Р В РЎвЂР В Р’В·-Р В Р’В·Р В Р’В° Р В РЎвЂќР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В Р’В°Р РЋР вЂљР В Р’ВµР В РІвЂћвЂ“Р В РЎвЂќР В Р’В° Р В Р’В·Р РЋР вЂљР РЋР РЏ Р В РЎвЂќР РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™Р В РЎвЂР В Р’В»Р В Р’В° dc. Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ TLS
                    // Р В РЎвЂ, Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™, Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р’В±Р РЋРЎвЂњР В Р’ВµР В РЎВ gateway.discord.gg.
                    val main = proxy.probeTlsHostname("discord.com", 443, 6_000)
                    if (main.ok) {
                        main
                    } else {
                        proxy.probeTlsHostname("gateway.discord.gg", 443, 6_000)
                    }
                } else if (isXHost(host)) {
                    /*
                     * X Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ Р В РўвЂР В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РЎВР В РЎвЂ, Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР РЋРЎвЂњР В РЎвЂќР В РЎвЂўР В РЎвЂ”Р В РЎвЂўР В Р’В¶Р В Р’В°Р РЋРІР‚С™Р В РЎвЂР В Р’ВµР В РЎВ: Р В Р вЂ  Р В Р’В»Р В РЎвЂўР В РЎвЂ“Р В Р’В°Р РЋРІР‚В¦ 0.6.2
                     * Р В РЎвЂ api.x.com, Р В РЎвЂ Р В РЎВР В Р’ВµР В РўвЂР В РЎвЂР В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В РўвЂР В Р’В°Р В Р вЂ Р В Р’В°Р В Р’В»Р В РЎвЂ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРІР‚ВР РЋРІР‚С™
                     * TLS (~340-530 Р В Р’В±Р В Р’В°Р В РІвЂћвЂ“Р РЋРІР‚С™) Р В РЎвЂ Р В Р’В·Р В Р’В°Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’В»Р В РЎвЂР РЋР С“Р РЋР Р‰, Р В Р вЂ¦Р В РЎвЂў startHandshake()
                     * Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІР‚В¦Р В РЎвЂўР В РўвЂР В РЎвЂР В Р’В» Р В РЎвЂ Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В Р’В±Р РЋРІР‚в„–Р В Р’В»Р В РЎвЂў.
                     */
                    proxy.probeHttpsHostname(host, 443, 6_000)
                } else {
                    val timeout = if (host.endsWith("x.com")) 3_000 else 6_000
                    proxy.probeTlsHostname(host, 443, timeout)
                }
            },
            onRotate = { key ->
                try {
                    engineExecutor.execute { rotateStrategy(key) }
                } catch (e: RejectedExecutionException) {
                    AppLog.w(TAG, "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљ: executor Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦: ${e.message}")
                }
            }
        ).also { it.start() }
    }

    private fun stopAutoRotator() {
        autoRotator?.stop()
        autoRotator = null
    }

    /**
     * Р В РўС’Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРІР‚в„– X/Twitter, Р В РўвЂР В Р’В»Р РЋР РЏ Р В РЎвЂќР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР РЋРІР‚в„–Р РЋРІР‚В¦ Р В РЎвЂќР В Р’В°Р В Р вЂ¦Р В Р’В°Р РЋР вЂљР В Р’ВµР В РІвЂћвЂ“Р В РЎвЂќР В Р’В° Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР РЋРІР‚С™ Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ Р В РўвЂР В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ
     * (HTTP-Р В РЎвЂўР РЋРІР‚С™Р В Р вЂ Р В Р’ВµР РЋРІР‚С™), Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў TLS-Р РЋР вЂљР РЋРЎвЂњР В РЎвЂќР В РЎвЂўР В РЎвЂ”Р В РЎвЂўР В Р’В¶Р В Р’В°Р РЋРІР‚С™Р В РЎвЂР В Р’Вµ.
     */
    private fun isXHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower.endsWith("x.com") ||
            lower.endsWith("twitter.com") ||
            lower.endsWith("t.co") ||
            lower.endsWith("twimg.com")
    }

    /**
     * Р В РЎСџР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў ciadpi, Р В Р вЂ¦Р В Р’Вµ Р РЋРІР‚С™Р РЋР вЂљР В РЎвЂўР В РЎвЂ“Р В Р’В°Р РЋР РЏ TUN/hev.
     *
     * Р В Р’В­Р РЋРІР‚С™Р В РЎвЂў Р В РЎвЂ”Р В РЎвЂўР В Р’В·Р В Р вЂ Р В РЎвЂўР В Р’В»Р РЋР РЏР В Р’ВµР РЋРІР‚С™ Р РЋР С“Р В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР вЂ№ Р В Р’В±Р В Р’ВµР В Р’В· Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р В Р вЂ¦Р В РЎвЂР РЋР РЏ VPN: hev Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚ВР РЋРІР‚С™Р РЋР С“Р РЋР РЏ
     * Р В Р вЂ¦Р В Р’В° Р В РЎВР В Р’ВµР РЋР С“Р РЋРІР‚С™Р В Р’Вµ, Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂќ Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂўР В РЎВР РЋРЎвЂњ SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™Р РЋРЎвЂњ.
     */
    private fun restartByeDpi(
        strategy: EngineConfig.Strategy,
        stopExisting: Boolean = true
    ): Boolean {
        if (stopping) return false

        if (stopExisting) {
            try {
                byeDpi?.stop()
            NativeEngine.nativeStop()
                NativeEngine.nativeStop()
            } catch (t: Throwable) {
                AppLog.w(TAG, "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ: Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В РЎвЂ ciadpi: ${t.message}")
            }
            byeDpi = null
            // Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ destroyForcibly Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР РЋР С“Р В РЎвЂ”Р В Р’ВµР В Р’В», Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІР‚В Р В Р’ВµР РЋР С“Р РЋР С“ Р В РЎВР В РЎвЂўР В РЎвЂ“ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰Р РЋР С“Р РЋР РЏ Р В РЎвЂ Р В РўвЂР В Р’ВµР РЋР вЂљР В Р’В¶Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰
            // SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™. Р В РЎС›Р В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р РЋР С“Р В Р’В»Р В Р’ВµР В РўвЂР РЋРЎвЂњР РЋР вЂ№Р РЋРІР‚В°Р В РЎвЂР В РІвЂћвЂ“ ciadpi Р РЋРЎвЂњР В РЎвЂ”Р В Р’В°Р В Р’В» Р В Р’В±Р РЋРІР‚в„– Р РЋР С“ code=255.
            try {
                StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            } catch (t: Throwable) {
                AppLog.w(TAG, "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ: Р РЋРЎвЂњР В Р’В±Р В РЎвЂўР РЋР вЂљР В РЎвЂќР В Р’В° Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР РЋРІР‚В¦ ciadpi Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В Р’В°Р РЋР С“Р РЋР Р‰: ${t.message}")
            }
        }

        val protectArg = if (protectServer != null) {
            File(filesDir, PROTECT_SOCKET_NAME).absolutePath
        } else {
            null
        }
        val quicFake = File(filesDir, "quic_initial.bin")
            .takeIf { it.isFile }
            ?.absolutePath

        val proxy = ByeDpiProcess(this)
        proxy.onUnexpectedExit = { code ->
            onEngineFailed("ciadpi Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“Р В Р’В°Р В РЎВ (code=$code)")
        }

        return try {
            proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFake, denyUdp = denyUdpFor(strategy)))
            if (!proxy.awaitSocksReady(6_000)) {
                AppLog.w(
                    TAG,
                    "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ: ${strategy.name} Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р В Р’В» SOCKS-Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™ Р Р†Р вЂљРІР‚Сњ ${proxy.failureSummary()}"
                )
                proxy.stop()
                false
            } else {
                byeDpi = proxy
                AppLog.i(TAG, "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ: ciadpi Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋРІР‚В°Р В Р’ВµР В Р вЂ¦ Р РЋР С“Р В РЎвЂў Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР В Р’ВµР В РІвЂћвЂ“ ${strategy.name}")
                true
            }
        } catch (t: Throwable) {
            AppLog.e(TAG, "Р В Р’В Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ: Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° ${strategy.name}: ${t.message}", t)
            try {
                proxy.stop()
            } catch (_: Throwable) {
            }
            false
        }
    }

    private fun rotateStrategy(key: String) {
        if (stopping || rotateInProgress) return
        if (VpnRuntime.state.value.phase != VpnPhase.RUNNING) return
        if (AutopilotRuntime.active) {
            // Р В РІР‚в„ўР В РЎвЂў Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР РЋР РЏ Р В РўвЂР В РЎвЂР В Р’В°Р В РЎвЂ“Р В Р вЂ¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В РЎвЂќР В РЎвЂ Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™Р В Р’В° Р В Р’В¶Р В РЎвЂР В Р вЂ Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р В Р’В° Р В Р’В±Р РЋРІР‚в„–Р РЋРІР‚С™Р РЋР Р‰
            // Р В Р вЂ¦Р В Р’ВµР В РЎвЂР В Р’В·Р В РЎВР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р РЋРІР‚С™Р В Р’В°Р В Р’В±Р В Р’В»Р В РЎвЂР РЋРІР‚В Р В Р’В° Р В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂќР В Р’В° Р В РЎВР В Р’ВµР РЋР вЂљР РЋР РЏР РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ¦Р В Р’В° Р РЋР вЂљР В Р’В°Р В Р’В·Р В Р вЂ¦Р РЋРІР‚в„–Р РЋРІР‚В¦
            // Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏР РЋРІР‚В¦, Р В Р’В° restartByeDpi Р РЋРЎвЂњР В Р’В±Р В РЎвЂР В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р вЂ Р РЋР вЂљР В Р’ВµР В РЎВР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ ciadpi.
            AppLog.i(TAG, "Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™: Р В РЎвЂР В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В РўвЂР В РЎвЂР В Р’В°Р В РЎвЂ“Р В Р вЂ¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В РЎвЂќР В Р’В°, Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ $key Р В РЎвЂўР РЋРІР‚С™Р В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В Р’В°")
            return
        }

        rotateInProgress = true
        try {
            val current = activeStrategy ?: return
            if (current.name == "AUTOPILOT_CUSTOM") {
                // Р В РЎв„ўР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р вЂ¦Р РЋРЎвЂњР РЋР вЂ№ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР вЂ№ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р’В» Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р РЋРІР‚В¦
                // Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂўР В РЎвЂќ. Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂў-Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В Р’В°Р РЋРІР‚В Р В РЎвЂР РЋР РЏ Р В Р вЂ¦Р В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎВР В Р’ВµР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰ Р В Р’ВµР РЋРІР‚В Р В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р вЂ¦Р В РЎвЂў
                // Р В Р вЂ¦Р В Р’В° PER_HOST_YT: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В Р вЂ  Р В РЎвЂ“Р В Р’В»Р В Р’В°Р В Р вЂ Р В Р вЂ¦Р В РЎвЂўР В РЎВ Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋР вЂ№ Р РЋР С“Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР РЋР РЏР В Р вЂ Р В Р’В»Р РЋР РЏР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ
                // Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР вЂљР РЋРІР‚в„–Р В РІвЂћвЂ“ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР С“Р В Р’ВµР РЋРІР‚С™, Р РЋРІР‚В¦Р В РЎвЂўР РЋРІР‚С™Р РЋР РЏ Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™ Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В Р вЂ Р РЋР С“Р РЋРІР‚В Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂР В Р’В».
                AppLog.i(TAG, "Р В РЎвЂ™Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎвЂ”Р В РЎвЂР В Р’В»Р В РЎвЂўР РЋРІР‚С™: Р В РЎвЂќР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р вЂ¦Р В Р’В°Р РЋР РЏ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р’ВµР В РЎвЂ“Р В РЎвЂР РЋР РЏ Р В Р вЂ¦Р В Р’Вµ Р РЋР вЂљР В РЎвЂўР РЋРІР‚С™Р В РЎвЂР РЋР вЂљР РЋРЎвЂњР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р’В°Р В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР В РЎВР В Р’В°Р РЋРІР‚С™Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР РЋР С“Р В РЎвЂќР В РЎвЂ")
                return
            }

            val next: EngineConfig.Strategy
            val nextIndex: Int
            when (key) {
                "yt" -> {
                    ytApiIndex = (ytApiIndex + 1) % EngineConfig.apiVariantCount
                    nextIndex = ytApiIndex
                    next = EngineConfig.hostRoutedStrategy(
                        mediaIndex = ytMediaIndex,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                }
                "dc" -> {
                    discordIndex = (discordIndex + 1) % EngineConfig.discordVariantCount
                    nextIndex = discordIndex
                    next = EngineConfig.hostRoutedStrategy(
                        mediaIndex = ytMediaIndex,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                }
                "x" -> {
                    xIndex = (xIndex + 1) % EngineConfig.xVariantCount
                    nextIndex = xIndex
                    next = EngineConfig.hostRoutedStrategy(
                        mediaIndex = ytMediaIndex,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                }
                "xm" -> {
                    xMediaIndex = (xMediaIndex + 1) % EngineConfig.xMediaVariantCount
                    nextIndex = xMediaIndex
                    next = EngineConfig.hostRoutedStrategy(
                        mediaIndex = ytMediaIndex,
                        apiIndex = ytApiIndex,
                        discordIndex = discordIndex,
                        xIndex = xIndex,
                        xMediaIndex = xMediaIndex,
                        userHosts = userHosts
                    )
                }
                else -> return
            }

            AppLog.w(
                TAG,
                "AUTO $key: ${current.name} -> index=$nextIndex " +
                    "(yt api=$ytApiIndex, ym=$ytMediaIndex, dc=$discordIndex, " +
                    "x=$xIndex, xm=$xMediaIndex)"
            )

            if (restartByeDpi(next)) {
                activeStrategy = next
                AutoStateStore.save(
                    key,
                    AutoState(index = nextIndex, fails = 0, lastFailAt = System.currentTimeMillis())
                )
                VpnRuntime.update {
                    it.copy(
                        presetName = next.name,
                        rotationCount = it.rotationCount + 1,
                        lastEvent = getString(
                            R.string.event_strategy_changed,
                            next.name,
                            nextIndex
                        )
                    )
                }
                updateNotification()
                AppLog.i(TAG, "AUTO $key: Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В Р вЂ¦Р В Р’В° Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™ $nextIndex")
            } else {
                AppLog.e(TAG, "AUTO $key: Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™ $nextIndex Р В Р вЂ¦Р В Р’Вµ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ, Р В Р вЂ Р В РЎвЂўР В Р’В·Р В Р вЂ Р РЋР вЂљР В Р’В°Р РЋРІР‚В°Р В Р’В°Р В Р’ВµР В РЎВ Р РЋРІР‚С™Р В Р’ВµР В РЎвЂќР РЋРЎвЂњР РЋРІР‚В°Р В РЎвЂР В РІвЂћвЂ“")
                if (restartByeDpi(current, stopExisting = false)) {
                    activeStrategy = current
                    VpnRuntime.update {
                        it.copy(
                            presetName = current.name,
                            lastEvent = "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™ $nextIndex Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р’В»Р РЋР С“Р РЋР РЏ ${current.name}"
                        )
                    }
                    updateNotification()
                } else {
                    onEngineFailed("AUTO: Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ¦Р В РЎвЂ Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р В РІвЂћвЂ“, Р В Р вЂ¦Р В РЎвЂ Р РЋРІР‚С™Р В Р’ВµР В РЎвЂќР РЋРЎвЂњР РЋРІР‚В°Р В РЎвЂР В РІвЂћвЂ“ Р В Р вЂ Р В Р’В°Р РЋР вЂљР В РЎвЂР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™")
                }
            }
        } finally {
            rotateInProgress = false
        }
    }

    /**
     * Р В РЎв„ўР В РЎвЂўР В РЎвЂ”Р В РЎвЂР РЋР вЂљР РЋРЎвЂњР В Р’ВµР РЋРІР‚С™ QUIC Initial Р В РЎвЂР В Р’В· assets Р В Р вЂ  filesDir: ciadpi Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р вЂ¦Р В РЎвЂР В РЎВР В Р’В°Р В Р’ВµР РЋРІР‚С™ -l Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў
     * Р В РЎвЂ”Р РЋРЎвЂњР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂќ Р РЋРІР‚С›Р В Р’В°Р В РІвЂћвЂ“Р В Р’В»Р РЋРЎвЂњ. Р В Р’В­Р РЋРІР‚С™Р В РЎвЂў Р В Р вЂ¦Р РЋРЎвЂњР В Р’В¶Р В Р вЂ¦Р В РЎвЂў Р В РўвЂР В Р’В»Р РЋР РЏ UDP-only Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”Р РЋРІР‚в„– PER_HOST_YT.
     */
    private fun prepareQuicFakeAsset(): String? {
        return try {
            val out = File(filesDir, "quic_initial.bin")
            assets.open("quic_initial.bin").use { input ->
                out.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (out.length() > 0) {
                AppLog.i(TAG, "QUIC fake Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ : ${out.length()} Р В Р’В±Р В Р’В°Р В РІвЂћвЂ“Р РЋРІР‚С™")
                out.absolutePath
            } else {
                AppLog.w(TAG, "QUIC fake Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂўР В РІвЂћвЂ“; UDP-Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В РЎвЂ”Р В РЎвЂ”Р В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В Р’В°")
                null
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "QUIC fake Р В Р вЂ¦Р В Р’ВµР В РўвЂР В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРЎвЂњР В РЎвЂ”Р В Р’ВµР В Р вЂ¦: ${e.message}")
            null
        }
    }

    private fun establishTunnel(): ParcelFileDescriptor {
        val foreignVpn = activeVpnTransports()
        if (foreignVpn.isNotEmpty()) {
            AppLog.w(
                TAG,
                "Р В РЎвЂ™Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р’ВµР В Р вЂ¦ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ VPN-Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР С“Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™: ${foreignVpn.joinToString()}. " +
                    "Р В РЎвЂєР В Р вЂ¦ Р В РЎВР В РЎвЂўР В Р’В¶Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂ”Р В РЎвЂўР В РЎВР В Р’ВµР РЋРІвЂљВ¬Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰ establish()"
            )
        }

        for (attempt in 1..ESTABLISH_ATTEMPTS) {
            if (stopping) throw EngineException("Р В Р Р‹Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р В Р вЂ¦Р В РЎвЂР В Р’Вµ TUN Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’В°Р В Р вЂ¦Р В РЎвЂў Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В РЎвЂўР В РІвЂћвЂ“ VPN")

            val pfd = createTunnel()
            if (pfd != null) {
                if (attempt > 1) {
                    AppLog.i(TAG, "establish() Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р РЋР С“Р РЋР РЏ Р РЋР С“ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В РЎвЂ $attempt")
                }
                return pfd
            }

            AppLog.w(TAG, "establish() Р В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРЎвЂњР В Р’В» null (Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В Р’В° $attempt Р В РЎвЂР В Р’В· $ESTABLISH_ATTEMPTS)")
            if (attempt < ESTABLISH_ATTEMPTS) {
                try {
                    Thread.sleep(ESTABLISH_RETRY_DELAY_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }

        throw EngineException(establishFailureMessage(foreignVpn))
    }

    /**
     * Р В Р Р‹Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р В РІвЂћвЂ“ Builder Р В РЎвЂ Р В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰ TUN.
     *
     * Builder Р РЋР С“Р В РЎвЂўР В Р’В·Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р’В·Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂў Р В Р вЂ¦Р В Р’В° Р В РЎвЂќР В Р’В°Р В Р’В¶Р В РўвЂР РЋРЎвЂњР РЋР вЂ№ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР РЋРЎвЂњ: Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ establish()
     * Р В Р вЂ¦Р В Р’В° Р РЋРІР‚С™Р В РЎвЂўР В РЎВ Р В Р’В¶Р В Р’Вµ Р В РЎвЂўР В Р’В±Р РЋР вЂ°Р В Р’ВµР В РЎвЂќР РЋРІР‚С™Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ null Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ“Р В Р’В°Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋРІР‚С™Р В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р В Р вЂ¦, Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В Р вЂ¦Р В РЎвЂўР В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В±Р В Р’В°Р В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ
     * Р В РЎВР В Р’В°Р РЋР вЂљР РЋРІвЂљВ¬Р РЋР вЂљР РЋРЎвЂњР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  Р В Р вЂ¦Р В Р’В° Р РЋРІР‚С™Р В РЎвЂўР В РЎВ Р В Р’В¶Р В Р’Вµ Builder Р В Р вЂ¦Р В Р’Вµ Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР В РўвЂР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’В·Р РЋРЎвЂњР В Р’ВµР В РЎВР В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р РЋР вЂљР В Р’ВµР В Р’В·Р РЋРЎвЂњР В Р’В»Р РЋР Р‰Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р В Р’В°.
     */
    private fun createTunnel(): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(VpnConfig.SESSION_NAME)
            .setMtu(VpnConfig.MTU)
            .addAddress(VpnConfig.ADDRESS_V4, VpnConfig.PREFIX_V4)
            .addRoute("0.0.0.0", 0)

        if (VpnConfig.ENABLE_IPV6) {
            builder.addAddress(VpnConfig.ADDRESS_V6, VpnConfig.PREFIX_V6)
            builder.addRoute("::", 0)
        }

        if (SupercellDns.enabled() && supercellMapDns.isNotEmpty()) {
            /*
             * Р вЂ™Р’В«Р В РІР‚в„ўР В Р вЂ¦Р РЋРЎвЂњР РЋРІР‚С™Р РЋР вЂљР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂР В РІвЂћвЂ“Р вЂ™Р’В» DNS mapdns: Р В РЎвЂўР В Р вЂ¦ Р В РЎвЂўР РЋРІР‚С™Р В Р вЂ Р В Р’ВµР РЋРІР‚РЋР В Р’В°Р В Р’ВµР РЋРІР‚С™ Р В Р’В·Р В Р’В° Р В РЎвЂР В РЎвЂ“Р РЋР вЂљР В РЎвЂўР В Р вЂ Р РЋРІР‚в„–Р В Р’Вµ Р РЋРІР‚В¦Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р РЋРІР‚в„–
             * Supercell Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В РЎВР В РЎвЂ Р В Р’В°Р В РўвЂР РЋР вЂљР В Р’ВµР РЋР С“Р В Р’В°Р В РЎВР В РЎвЂ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Null's Proxy, Р В Р’В°
             * Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В РЎВ Р В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В Р’В°Р В РЎВ Р В Р вЂ Р РЋРІР‚в„–Р В РўвЂР В Р’В°Р РЋРІР‚ВР РЋРІР‚С™ fake-IP, Р В РЎвЂќР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР РЋРІР‚в„–Р В РІвЂћвЂ“ hev Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР В Р вЂ Р РЋР вЂљР В Р’В°Р РЋРІР‚В°Р В Р’В°Р В Р’ВµР РЋРІР‚С™
             * Р В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р вЂ¦Р В РЎвЂў Р В Р вЂ  Р В РЎвЂР В РЎВР РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р РЋР С“Р В РЎвЂўР В Р’ВµР В РўвЂР В РЎвЂР В Р вЂ¦Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В РЎвЂ.
             */
            builder.addDnsServer(VpnConfig.MAPDNS_ADDRESS)
        } else {
            builder.addDnsServer(VpnConfig.DNS_PRIMARY)
            builder.addDnsServer(VpnConfig.DNS_SECONDARY)
            builder.addDnsServer(VpnConfig.DNS_TERTIARY)
            builder.addDnsServer(VpnConfig.DNS_QUATERNARY)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // addDisallowedApplication(packageName) Р Р†Р вЂљРІР‚Сњ Р В РЎвЂќР РЋР вЂљР В РЎвЂР РЋРІР‚С™Р В РЎвЂР РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў: Р В Р’В±Р В Р’ВµР В Р’В· Р В Р вЂ¦Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В РЎвЂР РЋР С“Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР РЋР РЏР РЋРІР‚В°Р В РЎвЂР В Р’Вµ
        // Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„– hev Р В РЎвЂ ciadpi Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р В Р’В°Р В РўвЂР РЋРЎвЂњР РЋРІР‚С™ Р В Р вЂ  Р РЋР С“Р В РЎвЂўР В Р’В±Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ TUN Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р РЋР РЏ.
        applyPerAppRules(builder)

        return builder.establish()
    }

    /**
     * Р В РЎвЂ™Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ VPN-Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР С“Р В РЎвЂ”Р В РЎвЂўР РЋР вЂљР РЋРІР‚С™Р РЋРІР‚в„–, Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РЎВР В Р’Вµ Р В Р вЂ¦Р В Р’В°Р РЋРІвЂљВ¬Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР РЏ. Р В РІР‚в„ўР РЋРІР‚в„–Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РўвЂР В РЎвЂў
     * establish(), Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р В Р вЂ  Р РЋР С“Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’Вµ Р Р†Р вЂљРІР‚Сњ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р РЋРІР‚РЋР РЋРЎвЂњР В Р’В¶Р В РЎвЂР В Р’Вµ VPN Р В РЎвЂР В Р’В»Р В РЎвЂ Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР В РІвЂћвЂ“
     * Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР В РўвЂР РЋРІР‚в„–Р В РўвЂР РЋРЎвЂњР РЋРІР‚В°Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В Р’В¶Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ.
     */
    private fun activeVpnTransports(): List<String> {
        val manager = connectivityManager ?: return emptyList()
        return try {
            @Suppress("DEPRECATION")
            val networks = manager.allNetworks
            networks.mapNotNull { network ->
                val capabilities = manager.getNetworkCapabilities(network)
                    ?: return@mapNotNull null
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return@mapNotNull null
                }
                network.toString()
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР РЋРІР‚РЋР В РЎвЂР РЋР С“Р В Р’В»Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ VPN-Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р В РЎвЂ: ${t.message}")
            emptyList()
        }
    }

    /**
     * Р В РЎвЂєР В Р’В±Р РЋР вЂ°Р РЋР РЏР РЋР С“Р В Р вЂ¦Р РЋР РЏР В Р’ВµР РЋРІР‚С™ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР вЂ№, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў Р В РЎвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂў Р В РЎвЂ”Р В РЎвЂўР В РЎВР В Р’ВµР РЋРІвЂљВ¬Р В Р’В°Р В Р’В»Р В РЎвЂў Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰ TUN.
     *
     * Р В Р’В Р В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р В Р вЂ  Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РІвЂћвЂ“ Р РЋР С“Р В РЎвЂР РЋРІР‚С™Р РЋРЎвЂњР В Р’В°Р РЋРІР‚В Р В РЎвЂР В РЎвЂ Р В Р’В±Р РЋРІР‚в„–Р В Р’В» Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р РЋРІР‚С™Р В Р’ВµР В РЎвЂќР РЋР С“Р РЋРІР‚С™ Р вЂ™Р’В«establish() Р В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРЎвЂњР В Р’В» nullР вЂ™Р’В»,
     * Р В РЎвЂ”Р В РЎвЂў Р В РЎвЂќР В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В РЎВР РЋРЎвЂњ Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰Р В Р’В·Р РЋР РЏ Р В РЎвЂ”Р В РЎвЂўР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў Р В РўвЂР В Р’ВµР В Р’В»Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰.
     */
    private fun establishFailureMessage(foreignVpn: List<String>): String {
        val permissionLost = try {
            // null Р В РЎвЂўР В Р’В·Р В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР РЋРІР‚С™, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋР вЂљР В Р’ВµР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В Р вЂ Р РЋРІР‚в„–Р В РўвЂР В Р’В°Р В Р вЂ¦Р В РЎвЂў (Р В РЎвЂР В Р’В»Р В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р РЋРІР‚С™Р РЋР вЂљР В Р’ВµР В Р’В±Р РЋРЎвЂњР В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ).
            VpnService.prepare(this) != null
        } catch (_: Throwable) {
            false
        }

        // Р В Р’ВР В РЎВР РЋР РЏ Р В Р вЂ Р В РЎвЂР В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р вЂ¦Р В РЎвЂР В РЎвЂќР В Р’В° (AdGuard Р В РЎвЂ Р РЋРІР‚С™. Р В РЎвЂ”.) Р В Р вЂ Р В Р’В°Р В Р’В¶Р В Р вЂ¦Р В Р’ВµР В Р’Вµ, Р РЋРІР‚РЋР В Р’ВµР В РЎВ Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В РЎвЂўР В РЎвЂќР В Р’В° network.toString().
        val conflict = VpnConflict.check(this)
        val culprit = VpnConflict.culprit(conflict)

        return buildString {
            append("Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р РЋР Р‰ VPN: establish() Р В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРЎвЂњР В Р’В» null ")
            append("($ESTABLISH_ATTEMPTS Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂќР В РЎвЂ). ")
            when {
                permissionLost -> append(
                    "Р В Р в‚¬ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В Р вЂ¦Р В Р’ВµР РЋРІР‚С™ Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋР вЂљР В Р’ВµР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ VPN Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В Р вЂ¦Р В РЎвЂў Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р’В·Р В Р вЂ Р В Р’В°Р В Р вЂ¦Р В РЎвЂў Р В РЎвЂР В Р’В»Р В РЎвЂ Р РЋР С“Р В Р’В±Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂў. " +
                        "Р В РЎвЂєР РЋРІР‚С™Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РІвЂћвЂ“Р РЋРІР‚С™Р В Р’Вµ ZapretByeDPI Р В РЎвЂ Р В Р вЂ¦Р В Р’В°Р В Р’В¶Р В РЎВР В РЎвЂР РЋРІР‚С™Р В Р’Вµ Р вЂ™Р’В«Р В РЎСџР В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰Р вЂ™Р’В», Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ Р РЋРІР‚в„–Р В РўвЂР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р’В·Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂў."
                )
                conflict.detected || foreignVpn.isNotEmpty() -> {
                    append(VpnConflict.blockedText(this@ZapretVpnService, conflict))
                    if (culprit == null && foreignVpn.isNotEmpty()) {
                        append(" Р В РЎвЂ™Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р вЂ¦Р В Р’В°Р РЋР РЏ VPN-Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР Р‰: ")
                        append(foreignVpn.joinToString())
                        append('.')
                    }
                }
                else -> append(
                    "Р В РІР‚в„ўР В РЎвЂўР В Р’В·Р В РЎВР В РЎвЂўР В Р’В¶Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР РЋРІР‚РЋР В РЎвЂР В Р вЂ¦Р РЋРІР‚в„–: Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ Р В Р’В°Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ VPN, Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋР С“Р РЋРІвЂљВ¬Р В РЎвЂР В РІвЂћвЂ“ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР РЋРІвЂљВ¬Р В Р’В»Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў " +
                        "Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В° Р В РЎвЂР В Р’В»Р В РЎвЂ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р’В·Р В Р вЂ Р В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р В РЎвЂўР В Р’Вµ Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋР вЂљР В Р’ВµР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ. Р В РІР‚вЂќР В Р’В°Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РІвЂћвЂ“Р РЋРІР‚С™Р В Р’Вµ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ VPN Р В РЎвЂ Р В Р вЂ¦Р В Р’В°Р В Р’В¶Р В РЎВР В РЎвЂР РЋРІР‚С™Р В Р’Вµ " +
                        "Р вЂ™Р’В«Р В РЎСџР В РЎвЂўР В РўвЂР В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰Р вЂ™Р’В» Р В Р’ВµР РЋРІР‚В°Р РЋРІР‚В Р РЋР вЂљР В Р’В°Р В Р’В·; Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РЎВР В РЎвЂўР В РЎвЂ“Р В Р’В°Р В Р’ВµР РЋРІР‚С™ Р Р†Р вЂљРІР‚Сњ Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В·Р В Р’В°Р В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњР В Р’В·Р В РЎвЂР РЋРІР‚С™Р В Р’Вµ Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р В Р’ВµР РЋРІР‚С›Р В РЎвЂўР В Р вЂ¦."
                )
            }
        }
    }

    /**
     * Per-App VPN:
     *   ALL    Р Р†Р вЂљРІР‚Сњ Р В Р вЂ Р РЋР С“Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ;
     *   ONLY   Р Р†Р вЂљРІР‚Сњ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В Р’Вµ;
     *   EXCEPT Р Р†Р вЂљРІР‚Сњ Р В Р вЂ Р РЋР С“Р В Р’Вµ, Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РЎВР В Р’Вµ Р В Р вЂ Р РЋРІР‚в„–Р В Р’В±Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р РЋРІР‚В¦.
     *
     * Р В РЎвЂєР В Р’В±Р РЋРІР‚в„–Р РЋРІР‚РЋР В Р вЂ¦Р В РЎвЂў Р РЋР С“Р В Р’В°Р В РЎВР В РЎвЂў Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В РЎвЂР В Р’В· VPN (addDisallowedApplication),
     * Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„– hev/ciadpi Р РЋРЎвЂњР В РІвЂћвЂ“Р В РўвЂР РЋРЎвЂњР РЋРІР‚С™ Р В Р вЂ  Р РЋР С“Р В РЎвЂўР В Р’В±Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ TUN. Р В РЎСљР В РЎвЂў Р РЋРЎвЂњ Telegram-Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ
     * Р В РЎвЂўР В Р’В±Р РЋР вЂљР В Р’В°Р РЋРІР‚С™Р В Р вЂ¦Р В Р’В°Р РЋР РЏ Р В Р’В·Р В Р’В°Р В РўвЂР В Р’В°Р РЋРІР‚РЋР В Р’В°: Р В Р вЂ¦Р В Р’В° Р В Р’В·Р В Р’В°Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’В°Р В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р РЋРІР‚В¦ Р РЋР С“Р В Р’ВµР РЋРІР‚С™Р РЋР РЏР РЋРІР‚В¦ Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р В РЎвЂўР В Р’ВµР В РўвЂР В РЎвЂР В Р вЂ¦Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂќ Cloudflare
     * Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р РЋРІР‚в„– Р В РЎвЂР В РўвЂР РЋРІР‚С™Р В РЎвЂ Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р РЋРІР‚С™Р В РЎвЂўР РЋРІР‚С™ Р В Р’В¶Р В Р’Вµ Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ DPI. Р В РЎСџР В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂ Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂўР В РІвЂћвЂ“ Р В Р вЂ¦Р В Р’В°Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В РЎвЂўР В РІвЂћвЂ“Р В РЎвЂќР В Р’Вµ
     * Р вЂ™Р’В«Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР вЂ™Р’В» Р В РЎВР РЋРІР‚в„– Р В РЎСљР В РІР‚Сћ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р В Р’ВµР В РЎВ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ, Р В Р’В° Р В Р’В·Р В Р’В°Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚В°Р В Р’В°Р В Р’ВµР В РЎВ Р РЋРЎвЂњР РЋР РЏР В Р’В·Р В Р вЂ Р В РЎвЂР В РЎВР РЋРІР‚в„–Р В Р’Вµ Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р РЋРІР‚в„–
     * Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ (ciadpi) Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В Р вЂ¦ Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќР В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р РЋР вЂљР В Р’В°Р В Р вЂ¦Р РЋР Р‰Р РЋРІвЂљВ¬Р В Р’Вµ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР РЏ.
     *
     * Р В РІР‚СћР РЋР С“Р В Р’В»Р В РЎвЂ protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В Р вЂ¦Р РЋР РЏР В Р’В»Р РЋР С“Р РЋР РЏ, Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ Р В Р вЂ  VPN Р В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂў Р В Р’В±Р РЋРІР‚в„– Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р РЋР вЂ№,
     * Р В РЎвЂ”Р В РЎвЂўР РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВР РЋРЎвЂњ Р В Р вЂ  Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р РЋР С“Р В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В Р’В°Р В Р’Вµ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В°Р РЋРІР‚С™Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР В РЎВР РЋР С“Р РЋР РЏ Р В РЎвЂќ Р В РЎвЂ”Р РЋР вЂљР В Р’ВµР В Р’В¶Р В Р вЂ¦Р В Р’ВµР В РЎВР РЋРЎвЂњ Р В РЎвЂ”Р В РЎвЂўР В Р вЂ Р В Р’ВµР В РўвЂР В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР вЂ№.
     */
    private fun applyPerAppRules(builder: Builder) {
        val mode = AppRules.mode()
        val selected = AppRules.packages().filter { it != packageName }
        val viaBypassWanted = TelegramPrefs.viaBypass()
        val viaBypass = viaBypassWanted && protectServer != null && !forceExcludeSelf
        // Р В Р’ВР В РЎвЂ“Р РЋР вЂљР РЋРІР‚в„– Supercell Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р РЋРІР‚в„– Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰Р РЋР С“Р РЋР РЏ Р В Р вЂ  VPN: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ mapdns Р В Р вЂ¦Р В Р’Вµ Р РЋР С“Р В РЎВР В РЎвЂўР В Р’В¶Р В Р’ВµР РЋРІР‚С™
        // Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎВР В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂР В РЎВ Р В Р’В°Р В РўвЂР РЋР вЂљР В Р’ВµР РЋР С“ Р В РЎвЂР В РЎвЂ“Р РЋР вЂљР В РЎвЂўР В Р вЂ Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљР В Р’В° Р В Р вЂ¦Р В Р’В° Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Null's Proxy.
        val keepGames = SupercellDns.enabled()
        if (viaBypassWanted && !viaBypass) {
            AppLog.w(
                TAG,
                "Р В РЎСџР РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦, Р В Р вЂ¦Р В РЎвЂў protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљ Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ“Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  Р Р†Р вЂљРІР‚Сњ " +
                    "Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ Р В Р вЂ¦Р В Р’Вµ VPN (Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В РІвЂћвЂ“Р В РўвЂР РЋРІР‚ВР РЋРІР‚С™ Р В Р вЂ¦Р В Р’В°Р В РЎвЂ”Р РЋР вЂљР РЋР РЏР В РЎВР РЋРЎвЂњР РЋР вЂ№)"
            )
        }
        if (viaBypass) {
            AppLog.i(
                TAG,
                "Р В РЎСџР РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р РЋРІР‚РЋР В Р’ВµР РЋР вЂљР В Р’ВµР В Р’В· Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ: ZapretByeDPI Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР РЋРІР‚ВР В Р вЂ¦ Р В Р вЂ  VPN, " +
                    "Р РЋР С“Р В РЎвЂўР В Р’ВµР В РўвЂР В РЎвЂР В Р вЂ¦Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В Р’В°Р РЋРІР‚С™ Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ DPI"
            )
        }

        when (mode) {
            AppMode.ALL -> {
                if (viaBypass) {
                    AppLog.i(TAG, "Per-App: Р В Р вЂ Р РЋР С“Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ, Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ")
                } else {
                    excludeSelf(builder)
                    AppLog.i(TAG, "Per-App: Р В Р вЂ Р РЋР С“Р В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ (Р В РЎвЂќР РЋР вЂљР В РЎвЂўР В РЎВР В Р’Вµ Р РЋР С“Р В Р’В°Р В РЎВР В РЎвЂўР В РЎвЂ“Р В РЎвЂў ZapretByeDPI)")
                }
            }

            AppMode.ONLY -> {
                if (selected.isEmpty()) {
                    AppLog.w(TAG, "Per-App ONLY: Р РЋР С“Р В РЎвЂ”Р В РЎвЂР РЋР С“Р В РЎвЂўР В РЎвЂќ Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™, Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В°Р РЋРІР‚С™ Р В Р вЂ  ALL")
                    if (!viaBypass) excludeSelf(builder)
                } else {
                    var added = 0
                    for (pkg in selected) {
                        try {
                            builder.addAllowedApplication(pkg)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: Р В Р вЂ¦Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В Р’В° $pkg")
                        }
                    }
                    if (keepGames) {
                        // Р В РІР‚ВР В Р’ВµР В Р’В· Р В РЎвЂР В РЎвЂ“Р РЋР вЂљ Р В Р вЂ  VPN DNS-Р В РЎвЂўР В Р’В±Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂ Supercell Р В Р вЂ¦Р В Р’Вµ Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™.
                        for (pkg in SupercellDns.PACKAGES) {
                            if (pkg in selected) continue
                            try {
                                builder.addAllowedApplication(pkg)
                                added++
                                AppLog.i(TAG, "Per-App ONLY: $pkg Р В РўвЂР В РЎвЂўР В Р’В±Р В Р’В°Р В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦ Р В РўвЂР В Р’В»Р РЋР РЏ DNS Supercell")
                            } catch (_: PackageManager.NameNotFoundException) {
                                // Р В Р’ВР В РЎвЂ“Р РЋР вЂљР В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦Р В Р’В° Р Р†Р вЂљРІР‚Сњ Р В Р вЂ¦Р В РЎвЂР РЋРІР‚РЋР В Р’ВµР В РЎвЂ“Р В РЎвЂў Р РЋР С“Р РЋРІР‚С™Р РЋР вЂљР В Р’В°Р РЋРІвЂљВ¬Р В Р вЂ¦Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў.
                            }
                        }
                    }
                    if (viaBypass) {
                        // Р В Р Р‹Р В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™ Р РЋРІР‚С™Р В РЎвЂўР В Р’В¶Р В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р’ВµР В Р вЂ¦ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂ”Р В Р’В°Р РЋР С“Р РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ  allowed-list,
                        // Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂўР В РЎвЂќР РЋР С“Р В РЎвЂ Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В Р вЂ Р В РЎвЂР В РўвЂР В РЎвЂР РЋРІР‚С™ Р РЋРІР‚С™Р РЋРЎвЂњР В Р вЂ¦Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰.
                        try {
                            builder.addAllowedApplication(packageName)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РўвЂР В РЎвЂўР В Р’В±Р В Р’В°Р В Р вЂ Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р В Р вЂ Р В РЎвЂўР В РІвЂћвЂ“ Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™: ${e.message}")
                        }
                    }
                    if (added == 0) {
                        AppLog.w(TAG, "Per-App ONLY: Р В Р вЂ¦Р В РЎвЂ Р В РЎвЂўР В РўвЂР В РЎвЂР В Р вЂ¦ Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™ Р В Р вЂ¦Р В Р’Вµ Р В РўвЂР В РЎвЂўР В Р’В±Р В Р’В°Р В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦, Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В°Р РЋРІР‚С™ Р В Р вЂ  ALL")
                        if (!viaBypass) excludeSelf(builder)
                    } else {
                        AppLog.i(TAG, "Per-App ONLY: Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  $added")
                    }
                }
            }

            AppMode.EXCEPT -> {
                if (!viaBypass) excludeSelf(builder)
                var added = 0
                for (pkg in selected) {
                    if (keepGames && pkg in SupercellDns.PACKAGES) {
                        // Р В Р’ВР В РЎвЂ“Р РЋР вЂљР РЋРЎвЂњ Р В Р вЂ¦Р В Р’ВµР В Р’В»Р РЋР Р‰Р В Р’В·Р РЋР РЏ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋРІР‚С™Р РЋР Р‰: Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р В РЎвЂўР В Р вЂ¦Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™
                        // Р В РЎвЂ”Р В РЎвЂўР В РўвЂР В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚ВР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ DNS Р В РЎвЂ Р РЋРЎвЂњР В РЎвЂ”Р РЋР вЂљР РЋРІР‚ВР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  Р В РЎвЂ“Р В Р’ВµР В РЎвЂў-Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р В РЎвЂќР РЋРЎвЂњ.
                        AppLog.w(
                            TAG,
                            "Per-App EXCEPT: $pkg Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦ Р В Р вЂ  VPN Р В РўвЂР В Р’В»Р РЋР РЏ DNS Supercell"
                        )
                        continue
                    }
                    try {
                        builder.addDisallowedApplication(pkg)
                        added++
                    } catch (e: PackageManager.NameNotFoundException) {
                        AppLog.w(TAG, "Per-App: Р В Р вЂ¦Р В Р’ВµР РЋРІР‚С™ Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В Р’В° $pkg")
                    }
                }
                AppLog.i(TAG, "Per-App EXCEPT: Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В РЎвЂ”Р В Р’В°Р В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В РЎвЂўР В Р вЂ  $added")
            }
        }
    }

    /**
     * Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР РЋРІР‚С™, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў VpnService.protect() Р РЋР вЂљР В Р’ВµР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂў Р РЋР вЂљР В Р’В°Р В Р’В±Р В РЎвЂўР РЋРІР‚С™Р В Р’В°Р В Р’ВµР РЋРІР‚С™.
     *
     * Р В РЎСљР РЋРЎвЂњР В Р’В¶Р В Р вЂ¦Р В РЎвЂў Р В РЎвЂ”Р В Р’ВµР РЋР вЂљР В Р’ВµР В РўвЂ Р РЋРІР‚С™Р В Р’ВµР В РЎВ, Р В РЎвЂќР В Р’В°Р В РЎвЂќ Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’В°Р РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р В РЎвЂўР В Р’В±Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ UID Р В Р вЂ  VPN: Р В Р’ВµР РЋР С“Р В Р’В»Р В РЎвЂ protect
     * Р В РЎВР В РЎвЂўР В Р’В»Р РЋРІР‚РЋР В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋР С“Р РЋР вЂљР В Р’В°Р В Р’В±Р В Р’В°Р РЋРІР‚С™Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™, Р В РЎвЂР РЋР С“Р РЋРІР‚В¦Р В РЎвЂўР В РўвЂР РЋР РЏР РЋРІР‚В°Р В РЎвЂР В Р’Вµ ciadpi Р В Р’В·Р В Р’В°Р В Р вЂ Р В РЎвЂўР РЋР вЂљР В Р’В°Р РЋРІР‚РЋР В РЎвЂР В Р вЂ Р В Р’В°Р РЋР вЂ№Р РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В Р вЂ  TUN Р В РЎвЂ
     * Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В Р’В°Р В Р’ВµР РЋРІР‚С™Р РЋР С“Р РЋР РЏ Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р РЋР РЏ. Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР РЋР РЏР В Р’ВµР В РЎВ Р В Р вЂ¦Р В Р’В° Р В Р вЂ¦Р В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР РЏР РЋРІР‚В°Р В Р’ВµР В РЎВ UDP-Р РЋР С“Р В РЎвЂўР В РЎвЂќР В Р’ВµР РЋРІР‚С™Р В Р’Вµ.
     */
    private fun canProtectSockets(): Boolean = try {
        java.net.DatagramSocket().use { socket ->
            val ok = protect(socket)
            if (!ok) AppLog.w(TAG, "protect(DatagramSocket) Р В Р вЂ Р В Р’ВµР РЋР вЂљР В Р вЂ¦Р РЋРЎвЂњР В Р’В» false")
            ok
        }
    } catch (t: Throwable) {
        AppLog.w(TAG, "Р В РЎСџР РЋР вЂљР В РЎвЂўР В Р вЂ Р В Р’ВµР РЋР вЂљР В РЎвЂќР В Р’В° protect() Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В Р’В°Р РЋР С“Р РЋР Р‰: ${t.message}")
        false
    }

    private fun excludeSelf(builder: Builder) {        try {
            builder.addDisallowedApplication(packageName)
            AppLog.i(TAG, "Р В Р Р‹Р В Р вЂ Р В РЎвЂўР РЋРІР‚В Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂў Р В РЎвЂР В Р’В· VPN (Р В Р’В·Р В Р’В°Р РЋРІР‚В°Р В РЎвЂР РЋРІР‚С™Р В Р’В° Р В РЎвЂўР РЋРІР‚С™ Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р В РЎвЂ)")
        } catch (e: PackageManager.NameNotFoundException) {
            // Р В РІР‚ВР В Р’ВµР В Р’В· Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў hev Р В РЎвЂ ciadpi Р В РЎВР В РЎвЂўР В РЎвЂ“Р РЋРЎвЂњР РЋРІР‚С™ Р РЋРЎвЂњР В РІвЂћвЂ“Р РЋРІР‚С™Р В РЎвЂ Р В Р вЂ  Р РЋР С“Р В РЎвЂўР В Р’В±Р РЋР С“Р РЋРІР‚С™Р В Р вЂ Р В Р’ВµР В Р вЂ¦Р В Р вЂ¦Р РЋРІР‚в„–Р В РІвЂћвЂ“ TUN.
            AppLog.e(TAG, "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р РЋР С“Р В Р’ВµР В Р’В±Р РЋР РЏ Р В РЎвЂР В Р’В· VPN: ${e.message}")
            throw EngineException(
                "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂР РЋР С“Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р В РЎвЂР В Р’В· VPN: ${e.message}. " +
                    "Р В РІР‚вЂќР В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р В РЎвЂќ Р В РЎвЂўР РЋРІР‚С™Р В РЎВР В Р’ВµР В Р вЂ¦Р РЋРІР‚ВР В Р вЂ¦, Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В Р вЂ¦Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р В РЎвЂ”Р В Р’ВµР РЋРІР‚С™Р В Р’В»Р РЋР вЂ№."
            )
        }
    }

    // -----------------------------------------------------------------------
    // Р В РЎвЂєР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В Р’В°
    // -----------------------------------------------------------------------

    private fun requestStop(reason: String, keepError: Boolean) {
        stopping = true
        if (!keepError) {
            VpnRuntime.update {
                if (it.phase == VpnPhase.ERROR) it else it.copy(phase = VpnPhase.STOPPING)
            }
        }
        AppLog.i(TAG, "Р В РЎвЂєР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В Р’В° VPN: $reason")
        enqueueStop(keepError)
    }

    private fun enqueueStop(keepError: Boolean) {
        if (!stopEnqueued.compareAndSet(false, true)) return
        try {
            engineExecutor.execute { stopEngineBlocking(keepError) }
        } catch (e: RejectedExecutionException) {
            AppLog.w(TAG, "Executor Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦: ${e.message}")
        }
    }

    private fun onEngineFailed(message: String) {
        if (stopping) return
        AppLog.e(TAG, message)
        VpnRuntime.update {
            it.copy(
                phase = VpnPhase.ERROR,
                errorMessage = message,
                engineLabel = null,
                tunName = null,
                startedAt = null,
                lastEvent = message
            )
        }
        // Р В РЎвЂєР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР РЋРЎвЂњ Р В РўвЂР В РЎвЂўР В Р’В»Р В Р’В¶Р В Р вЂ¦Р В РЎвЂў Р В Р’В±Р РЋРІР‚в„–Р РЋРІР‚С™Р РЋР Р‰ Р В Р вЂ Р В РЎвЂР В РўвЂР В Р вЂ¦Р В РЎвЂў Р В РЎвЂ Р В Р вЂ  Р РЋРІвЂљВ¬Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂќР В Р’Вµ, Р В Р’В° Р В Р вЂ¦Р В Р’Вµ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р В Р вЂ  Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В РЎвЂ.
        updateNotification()
        NotificationHelper.notifyProblem(this, NotificationHelper.Target.VPN, message)
        requestStop("Р В РўвЂР В Р вЂ Р В РЎвЂР В Р’В¶Р В РЎвЂўР В РЎвЂќ Р В Р’В·Р В Р’В°Р В Р вЂ Р В Р’ВµР РЋР вЂљР РЋРІвЂљВ¬Р В РЎвЂР В Р’В»Р РЋР С“Р РЋР РЏ", keepError = true)
    }

    @Synchronized
    private fun stopEngineBlocking(keepError: Boolean) {
        AppLog.i(TAG, "Р В РЎвЂєР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В Р’В°Р В Р вЂ Р В Р’В»Р В РЎвЂР В Р вЂ Р В Р’В°Р В Р’ВµР В РЎВ Р В РўвЂР В Р вЂ Р В РЎвЂР В Р’В¶Р В РЎвЂўР В РЎвЂќР Р†Р вЂљР’В¦")
        stopAutoRotator()
        activeStrategy = null

        try {
            tun2Socks?.stop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р В РЎвЂєР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В РЎвЂ hev: ${t.message}")
        }
        tun2Socks = null

        try {
            byeDpi?.stop()
            NativeEngine.nativeStop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р В РЎвЂєР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В РЎвЂ ciadpi: ${t.message}")
        }
        byeDpi = null

        try {
            protectServer?.close()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р В РЎвЂєР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂќР В РЎвЂ protect-Р РЋР С“Р В Р’ВµР РЋР вЂљР В Р вЂ Р В Р’ВµР РЋР вЂљР В Р’В°: ${t.message}")
        }
        protectServer = null

        val fd = tunnel
        tunnel = null
        try {
            fd?.close()
        } catch (e: IOException) {
            AppLog.w(TAG, "Р В РЎвЂєР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР В Р’В° Р В Р’В·Р В Р’В°Р В РЎвЂќР РЋР вЂљР РЋРІР‚в„–Р РЋРІР‚С™Р В РЎвЂР РЋР РЏ TUN: ${e.message}")
        }

        if (keepError) {
            VpnRuntime.update {
                it.copy(engineLabel = null, tunName = null, startedAt = null)
            }
        } else {
            VpnRuntime.update {
                VpnState(
                    phase = VpnPhase.STOPPED,
                    presetName = storedPresetLabel()
                )
            }
        }

        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        // Р В Р’В¤Р В РЎвЂР В Р вЂ¦Р В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р В РЎвЂўР В Р’Вµ Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ Р вЂ™Р’В«Р В Р вЂ Р РЋРІР‚в„–Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В Р’ВµР В Р вЂ¦Р В РЎвЂўР вЂ™Р’В»: Р РЋРЎвЂњР В Р’В¶Р В Р’Вµ Р В Р’В±Р В Р’ВµР В Р’В· ongoing, Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В РЎВР В РЎвЂўР В Р’В¶Р В Р вЂ¦Р В РЎвЂў
        // Р РЋР С“Р В РЎВР В Р’В°Р РЋРІР‚В¦Р В Р вЂ¦Р РЋРЎвЂњР РЋРІР‚С™Р РЋР Р‰. Р В РЎСџР РЋРЎвЂњР В Р’В±Р В Р’В»Р В РЎвЂР В РЎвЂќР РЋРЎвЂњР В Р’ВµР В РЎВ Р В РЎвЂ”Р В РЎвЂўР РЋР С“Р В Р’В»Р В Р’Вµ stopForeground Р Р†Р вЂљРІР‚Сњ Р В РЎвЂР В Р вЂ¦Р В Р’В°Р РЋРІР‚РЋР В Р’Вµ Р РЋР С“Р В РЎвЂР РЋР С“Р РЋРІР‚С™Р В Р’ВµР В РЎВР В Р’В° Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂР РЋРІР‚С™
        // Р В Р’ВµР В РЎвЂ“Р В РЎвЂў Р В Р вЂ Р В РЎВР В Р’ВµР РЋР С“Р РЋРІР‚С™Р В Р’Вµ Р РЋР С“ foreground-Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’ВµР В РЎВ (id Р РЋРІР‚С™Р В РЎвЂўР РЋРІР‚С™ Р В Р’В¶Р В Р’Вµ).
        NotificationHelper.notifyStopped(this, NotificationHelper.Target.VPN)
        stopSelf()
        AppLog.i(TAG, "VPN Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦")
    }

    /**
     * Р В Р Р‹Р В РЎвЂР РЋР С“Р РЋРІР‚С™Р В Р’ВµР В РЎВР В Р’В° Р В Р вЂ Р РЋРІР‚в„–Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР РЋРІР‚С™ onRevoke(), Р В РЎвЂќР В РЎвЂўР В РЎвЂ“Р В РўвЂР В Р’В° Р В РЎвЂ”Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В Р’В·Р В РЎвЂўР В Р вЂ Р В Р’В°Р РЋРІР‚С™Р В Р’ВµР В Р’В»Р РЋР Р‰ Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР В Р’В» VPN,
     * Р В Р’В·Р В Р’В°Р В РЎвЂ”Р РЋРЎвЂњР РЋР С“Р РЋРІР‚С™Р В РЎвЂР В Р’В» Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ VPN Р В РЎвЂР В Р’В»Р В РЎвЂ Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР В Р’В» always-on Р В РўвЂР В Р’В»Р РЋР РЏ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РЎвЂ“Р В РЎвЂў Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР В Р’В»Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В РЎвЂР РЋР РЏ.
     */
    override fun onRevoke() {
        // Р В Р Р‹Р В Р’В°Р В РЎВР В Р’В°Р РЋР РЏ Р РЋРІР‚РЋР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋР РЏ Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР РЋРІР‚РЋР В РЎвЂР В Р вЂ¦Р В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В° Р Р†Р вЂљРІР‚Сњ Р РЋРІР‚С™Р В РЎвЂўР В Р’В»Р РЋР Р‰Р В РЎвЂќР В РЎвЂў Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂў Р В Р вЂ Р В РЎвЂќР В Р’В»Р РЋР вЂ№Р РЋРІР‚РЋР В РЎвЂР В Р’В»Р В РЎвЂ Р В РўвЂР РЋР вЂљР РЋРЎвЂњР В РЎвЂ“Р В РЎвЂўР В РІвЂћвЂ“ VPN
        // (Р РЋРІР‚РЋР В Р’В°Р РЋР С“Р РЋРІР‚С™Р В РЎвЂў Р РЋР РЉР РЋРІР‚С™Р В РЎвЂў Р В Р’В±Р В Р’В»Р В РЎвЂўР В РЎвЂќР В РЎвЂР РЋР вЂљР В РЎвЂўР В Р вЂ Р РЋРІР‚В°Р В РЎвЂР В РЎвЂќ Р РЋР вЂљР В Р’ВµР В РЎвЂќР В Р’В»Р В Р’В°Р В РЎВР РЋРІР‚в„– Р РЋР С“Р В РЎвЂў Р РЋР С“Р В Р вЂ Р В РЎвЂўР В РЎвЂР В РЎВ Р В Р’В»Р В РЎвЂўР В РЎвЂќР В Р’В°Р В Р’В»Р РЋР Р‰Р В Р вЂ¦Р РЋРІР‚в„–Р В РЎВ VpnService).
        // Р В РІР‚в„ў Р РЋР РЉР РЋРІР‚С™Р В РЎвЂўР В РЎВ Р РЋР С“Р В Р’В»Р РЋРЎвЂњР РЋРІР‚РЋР В Р’В°Р В Р’Вµ Р В РЎвЂ”Р В РЎвЂўР В РЎвЂќР В Р’В°Р В Р’В·Р РЋРІР‚в„–Р В Р вЂ Р В Р’В°Р В Р’ВµР В РЎВ Р В Р вЂ¦Р В Р’Вµ Р вЂ™Р’В«Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂўР вЂ™Р’В», Р В Р’В° Р В РЎвЂ”Р В РЎвЂўР В Р вЂ¦Р РЋР РЏР РЋРІР‚С™Р В Р вЂ¦Р РЋРЎвЂњР РЋР вЂ№ Р В РЎвЂўР РЋРІвЂљВ¬Р В РЎвЂР В Р’В±Р В РЎвЂќР РЋРЎвЂњ,
        // Р РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В±Р РЋРІР‚в„– Р В РЎвЂ”Р РЋР вЂљР В РЎвЂР РЋРІР‚РЋР В РЎвЂР В Р вЂ¦Р В Р’В° Р В Р’В±Р РЋРІР‚в„–Р В Р’В»Р В Р’В° Р В Р вЂ Р В РЎвЂР В РўвЂР В Р вЂ¦Р В Р’В° Р В РЎвЂ Р В Р вЂ¦Р В Р’В° Р РЋР РЉР В РЎвЂќР РЋР вЂљР В Р’В°Р В Р вЂ¦Р В Р’Вµ, Р В РЎвЂ Р В Р вЂ  Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В РЎвЂ.
        val conflict = VpnConflict.check(this)
        if (conflict.detected) {
            val reason = VpnConflict.revokedText(this, conflict)
            AppLog.w(TAG, "Р В Р Р‹Р В РЎвЂР РЋР С“Р РЋРІР‚С™Р В Р’ВµР В РЎВР В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р’В·Р В Р вЂ Р В Р’В°Р В Р’В»Р В Р’В° VPN: $reason")
            VpnRuntime.update {
                it.copy(
                    phase = VpnPhase.ERROR,
                    errorMessage = reason,
                    lastEvent = reason,
                    engineLabel = null,
                    tunName = null,
                    startedAt = null
                )
            }
            updateNotification()
            requestStop("onRevoke: Р РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР вЂљР В РЎвЂўР В Р вЂ¦Р В Р вЂ¦Р В РЎвЂР В РІвЂћвЂ“ VPN", keepError = true)
        } else {
            AppLog.w(TAG, "Р В Р Р‹Р В РЎвЂР РЋР С“Р РЋРІР‚С™Р В Р’ВµР В РЎВР В Р’В° Р В РЎвЂўР РЋРІР‚С™Р В РЎвЂўР В Р’В·Р В Р вЂ Р В Р’В°Р В Р’В»Р В Р’В° VPN-Р РЋР вЂљР В Р’В°Р В Р’В·Р РЋР вЂљР В Р’ВµР РЋРІвЂљВ¬Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ")
            requestStop("onRevoke", keepError = false)
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        stopping = true
        unregisterNetworkMonitor()
        stopAutoRotator()
        activeStrategy = null
        engineExecutor.shutdownNow()

        try {
            tun2Socks?.stop()
        } catch (_: Throwable) {
        }
        tun2Socks = null
        try {
            byeDpi?.stop()
            NativeEngine.nativeStop()
        } catch (_: Throwable) {
        }
        byeDpi = null
        try {
            protectServer?.close()
        } catch (_: Throwable) {
        }
        protectServer = null

        val fd = tunnel
        tunnel = null
        try {
            fd?.close()
        } catch (_: IOException) {
        }

        val phase = VpnRuntime.state.value.phase
        if (phase == VpnPhase.RUNNING ||
            phase == VpnPhase.STARTING ||
            phase == VpnPhase.STOPPING
        ) {
            VpnRuntime.update {
                it.copy(phase = VpnPhase.STOPPED, engineLabel = null, tunName = null, startedAt = null)
            }
        }

        AppLog.i(TAG, "Р В Р Р‹Р В Р’В»Р РЋРЎвЂњР В Р’В¶Р В Р’В±Р В Р’В° VPN Р РЋРЎвЂњР В Р вЂ¦Р В РЎвЂР РЋРІР‚РЋР РЋРІР‚С™Р В РЎвЂўР В Р’В¶Р В Р’ВµР В Р вЂ¦Р В Р’В°")
        // Р В РЎСџР В Р’В»Р В РЎвЂР РЋРІР‚С™Р В РЎвЂќР В Р’В° Р В РЎВР В РЎвЂўР В РЎвЂ“Р В Р’В»Р В Р’В° Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В Р’В°Р РЋРІР‚С™Р РЋР Р‰Р РЋР С“Р РЋР РЏ Р В Р вЂ  Р РЋР С“Р В РЎвЂўР РЋР С“Р РЋРІР‚С™Р В РЎвЂўР РЋР РЏР В Р вЂ¦Р В РЎвЂР В РЎвЂ Р вЂ™Р’В«Р В Р’В°Р В РЎвЂќР РЋРІР‚С™Р В РЎвЂР В Р вЂ Р В Р вЂ¦Р В РЎвЂўР вЂ™Р’В» Р Р†Р вЂљРІР‚Сњ Р В РЎвЂўР В Р’В±Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В Р’В»Р РЋР РЏР В Р’ВµР В РЎВ.
        VpnTileService.refresh(this)
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Foreground-Р РЋР С“Р В Р’В»Р РЋРЎвЂњР В Р’В¶Р В Р’В±Р В Р’В° Р В РЎвЂ Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ
    // -----------------------------------------------------------------------

    private fun startForegroundOrFail(): Boolean {
        return try {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }

            ServiceCompat.startForeground(
                this,
                NotificationHelper.NOTIFICATION_ID,
                NotificationHelper.buildVpn(this, VpnRuntime.state.value),
                serviceType
            )
            true
        } catch (e: Exception) {
            val message = "startForeground() Р В Р вЂ¦Р В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р РЋР С“Р РЋР РЏ: ${e.message}"
            AppLog.e(TAG, message, e)
            VpnRuntime.update {
                it.copy(phase = VpnPhase.ERROR, errorMessage = message, startedAt = null)
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            false
        }
    }

    private fun updateNotification() {
        try {
            NotificationManagerCompat.from(this).notify(
                NotificationHelper.NOTIFICATION_ID,
                NotificationHelper.buildVpn(this, VpnRuntime.state.value)
            )
        } catch (e: SecurityException) {
            AppLog.w(TAG, "Р В РЎСљР В Р’Вµ Р РЋРЎвЂњР В РўвЂР В Р’В°Р В Р’В»Р В РЎвЂўР РЋР С“Р РЋР Р‰ Р В РЎвЂўР В Р’В±Р В Р вЂ¦Р В РЎвЂўР В Р вЂ Р В РЎвЂР РЋРІР‚С™Р РЋР Р‰ Р РЋРЎвЂњР В Р вЂ Р В Р’ВµР В РўвЂР В РЎвЂўР В РЎВР В Р’В»Р В Р’ВµР В Р вЂ¦Р В РЎвЂР В Р’Вµ: ${e.message}")
        }
    }
}







