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
 * VPN-РЎРѓР В»РЎС“Р В¶Р В±Р В° РЎРЊРЎвЂљР В°Р С—Р В° 2.
 *
 * Р РЋРЎвЂ¦Р ВµР СР В°:
 *
 *   Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ РІвЂ вЂ™ TUN (VpnService)
 *              РІвЂ вЂ™ libhev-socks5-tunnel.so (tun2socks, JNI)
 *              РІвЂ вЂ™ SOCKS5 127.0.0.1:1080
 *              РІвЂ вЂ™ libbyedpi.so (ciadpi Р С”Р В°Р С” Р С•РЎвЂљР Т‘Р ВµР В»РЎРЉР Р…РЎвЂ№Р в„– Р С—РЎР‚Р С•РЎвЂ Р ВµРЎРѓРЎРѓ)
 *              РІвЂ вЂ™ Р С‘Р Р…РЎвЂљР ВµРЎР‚Р Р…Р ВµРЎвЂљ
 *
 * Р С›Р В±РЎвЂ№РЎвЂЎР Р…Р С• РЎРѓР В°Р СР С• Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р С‘Р В· VPN РЎвЂЎР ВµРЎР‚Р ВµР В· addDisallowedApplication(),
 * Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“ Р ВµР С–Р С• РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№ Р С‘ РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№ Р Т‘Р С•РЎвЂЎР ВµРЎР‚Р Р…Р ВµР С–Р С• ciadpi Р Р…Р Вµ Р В·Р В°Р Р†Р С•РЎР‚Р В°РЎвЂЎР С‘Р Р†Р В°РЎР‹РЎвЂљРЎРѓРЎРЏ Р Р† TUN.
 * Р вЂќР В»РЎРЏ ciadpi Р Т‘Р С•Р С—Р С•Р В»Р Р…Р С‘РЎвЂљР ВµР В»РЎРЉР Р…Р С• РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ --protect-path. Р ВРЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘Р Вµ РІР‚вЂќ РЎР‚Р ВµР В¶Р С‘Р С
 * Р’В«Telegram-Р С—РЎР‚Р С•Р С”РЎРѓР С‘ РЎвЂЎР ВµРЎР‚Р ВµР В· Р С•Р В±РЎвЂ¦Р С•Р Т‘Р’В»: РЎвЂљР С•Р С–Р Т‘Р В° Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ, Р Р…Р В°Р С•Р В±Р С•РЎР‚Р С•РЎвЂљ, Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°Р ВµРЎвЂљРЎРѓРЎРЏ
 * Р Р† VPN, РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ РЎРѓР С•Р ВµР Т‘Р С‘Р Р…Р ВµР Р…Р С‘РЎРЏ Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Р С” Cloudflare Р С—Р С•Р В»РЎС“РЎвЂЎР С‘Р В»Р С‘ Р С•Р В±РЎвЂ¦Р С•Р Т‘ DPI; РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№
 * ciadpi Р Р† РЎРЊРЎвЂљР С•Р С РЎР‚Р ВµР В¶Р С‘Р СР Вµ Р В·Р В°РЎвЂ°Р С‘РЎвЂ°Р В°Р ВµРЎвЂљ protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚.
 *
 * Р вЂ”Р В°Р С—РЎС“РЎРѓР С”/Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р В° Р Т‘Р Р†Р С‘Р В¶Р С”Р В° Р Р†РЎвЂ№Р С—Р С•Р В»Р Р…РЎРЏРЎР‹РЎвЂљРЎРѓРЎРЏ Р Р† Р С•РЎвЂљР Т‘Р ВµР В»РЎРЉР Р…Р С•Р С Р С•Р Т‘Р Р…Р С•Р С—Р С•РЎвЂљР С•РЎвЂЎР Р…Р С•Р С executor,
 * РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р Р…Р Вµ Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†Р В°РЎвЂљРЎРЉ main thread (Р С•Р В¶Р С‘Р Т‘Р В°Р Р…Р С‘Р Вµ SOCKS-Р С—Р С•РЎР‚РЎвЂљР В°, Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р В° Р С—РЎР‚Р С•РЎвЂ Р ВµРЎРѓРЎРѓР В°).
 */
class ZapretVpnService : VpnService() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.zapret.byedpi.core.LocaleManager.wrap(newBase))
    }

    companion object {
        const val ACTION_START = "com.zapret.byedpi.action.START"
        const val ACTION_STOP = "com.zapret.byedpi.action.STOP"
        const val ACTION_RESTART = "com.zapret.byedpi.action.RESTART"

        private const val TAG = "VpnService"
        private const val PROTECT_SOCKET_NAME = "ciadpi-protect.sock"

        /** Р РЋР С”Р С•Р В»РЎРЉР С”Р С• РЎР‚Р В°Р В· Р С—РЎР‚Р С•Р В±РЎС“Р ВµР С establish(): null Р В±РЎвЂ№Р Р†Р В°Р ВµРЎвЂљ Р С—РЎР‚Р С‘ Р С–Р С•Р Р…Р С”Р Вµ РЎРѓ Р С—РЎР‚Р С•РЎв‚¬Р В»Р С•Р в„– РЎРѓР В»РЎС“Р В¶Р В±Р С•Р в„–. */
        private const val ESTABLISH_ATTEMPTS = 2

        /** Р СџР В°РЎС“Р В·Р В° Р СР ВµР В¶Р Т‘РЎС“ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р В°Р СР С‘ establish(). */
        private const val ESTABLISH_RETRY_DELAY_MS = 700L

        /** Р СџР В°РЎС“Р В·Р В° Р С—Р ВµРЎР‚Р ВµР Т‘ Р С—Р С•Р Р†РЎвЂљР С•РЎР‚Р Р…РЎвЂ№Р С РЎРѓРЎвЂљР В°РЎР‚РЎвЂљР С•Р С Р С—Р С•РЎРѓР В»Р Вµ Р С—Р ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С”Р В° Р С‘Р В· РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘РЎРЏ. */
        private const val RESTART_DELAY_MS = 1200L

        /**
         * Р вЂРЎР‹Р Т‘Р В¶Р ВµРЎвЂљ Р Р†РЎР‚Р ВµР СР ВµР Р…Р С‘ Р Р…Р В° Р Р†Р ВµРЎРѓРЎРЉ Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘Р в„– Р С—РЎР‚Р С‘ РЎРѓРЎвЂљР В°РЎР‚РЎвЂљР Вµ.
         * Р вЂќР В°Р В»РЎРЉРЎв‚¬Р Вµ РЎРѓРЎвЂљР В°РЎР‚РЎвЂљРЎС“Р ВµР С fallback: Р В»РЎС“РЎвЂЎРЎв‚¬Р Вµ Р В±РЎвЂ№РЎРѓРЎвЂљРЎР‚Р С• Р С—Р С•Р В»РЎС“РЎвЂЎР С‘РЎвЂљРЎРЉ РЎР‚Р В°Р В±Р С•РЎвЂЎР С‘Р в„– РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ
         * Р С‘ Р Т‘Р В°РЎвЂљРЎРЉ AutoRotator Р С—Р С•Р Т‘Р С•Р В±РЎР‚Р В°РЎвЂљРЎРЉ Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ, РЎвЂЎР ВµР С Р СР С‘Р Р…РЎС“РЎвЂљР В°Р СР С‘ Р С—Р С•Р С”Р В°Р В·РЎвЂ№Р Р†Р В°РЎвЂљРЎРЉ
         * Р’В«Р СџР С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘Р ВµРІР‚В¦Р’В».
         */
        private const val SCAN_BUDGET_MS = 40_000L

        /** Р СћР В°Р в„–Р СР В°РЎС“РЎвЂљ Р С•Р Т‘Р Р…Р С•Р в„– TLS-Р С—РЎР‚Р С•Р В±РЎвЂ№ Р Р†Р С• Р Р†РЎР‚Р ВµР СРЎРЏ Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚Р В° (2 Р В°Р Т‘РЎР‚Р ВµРЎРѓР В° Р Р…Р В° РЎвЂ¦Р С•РЎРѓРЎвЂљ). */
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

    /** Р вЂ™Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ Р Т‘Р В»РЎРЏ Р СР ВµР Т‘Р С‘Р В° X (pbs/video/abs.twimg.com), РЎР‚Р С•РЎвЂљР С‘РЎР‚РЎС“Р ВµРЎвЂљРЎРѓРЎРЏ Р С•РЎвЂљР Т‘Р ВµР В»РЎРЉР Р…Р С•. */
    @Volatile
    private var xMediaIndex = 0

    @Volatile
    private var userHosts: List<String> = emptyList()

    /** Р РЋРЎвЂљР В°РЎвЂљР С‘РЎвЂЎР ВµРЎРѓР С”Р С‘Р Вµ DNS-Р В·Р В°Р С—Р С‘РЎРѓР С‘ Р Т‘Р В»РЎРЏ Р С‘Р С–РЎР‚ Supercell (host -> IPv4 Р С—РЎР‚Р С•Р С”РЎРѓР С‘). */
    @Volatile
    private var supercellMapDns: Map<String, String> = emptyMap()

    /**
     * Р С’Р Р†Р В°РЎР‚Р С‘Р в„–Р Р…РЎвЂ№Р в„– Р С•РЎвЂљР С”Р В°РЎвЂљ: Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°РЎвЂљРЎРЉ РЎРѓР ВµР В±РЎРЏ Р Р† VPN Р Р…Р ВµР В»РЎРЉР В·РЎРЏ (protect Р Р…Р Вµ РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ).
     * Р СћР С•Р С–Р Т‘Р В° Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В·Р Т‘Р В°РЎвЂР С TUN РЎРѓ Р С•Р В±РЎвЂ№РЎвЂЎР Р…РЎвЂ№Р С Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘Р ВµР С РЎРѓР ВµР В±РЎРЏ.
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
        AppLog.i(TAG, "Р РЋР В»РЎС“Р В¶Р В±Р В° VPN РЎРѓР С•Р В·Р Т‘Р В°Р Р…Р В°")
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
                        AppLog.i(TAG, "Р РЋР ВµРЎвЂљРЎРЉ Р Т‘Р С•РЎРѓРЎвЂљРЎС“Р С—Р Р…Р В°: $id")
                        return
                    }
                    if (previous == id) return
                    AppLog.w(TAG, "Р РЋР СР ВµР Р…Р В° РЎРѓР ВµРЎвЂљР С‘: $previous -> $id")
                    DnsResolver.clear()
                    scheduleEngineRestartForNetwork()
                }

                override fun onLost(network: Network) {
                    AppLog.w(TAG, "Р РЋР ВµРЎвЂљРЎРЉ Р С—Р С•РЎвЂљР ВµРЎР‚РЎРЏР Р…Р В°: $network")
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            manager.registerNetworkCallback(request, callback)
        } catch (t: Throwable) {
            AppLog.w(TAG, "NetworkCallback Р Р…Р Вµ Р В·Р В°РЎР‚Р ВµР С–Р С‘РЎРѓРЎвЂљРЎР‚Р С‘РЎР‚Р С•Р Р†Р В°Р Р…: ${t.message}")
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
                    AppLog.i(TAG, "Р СџР ВµРЎР‚Р ВµРЎРѓР С•Р В·Р Т‘Р В°РЎвЂР С ciadpi Р С—Р С•РЎРѓР В»Р Вµ РЎРѓР СР ВµР Р…РЎвЂ№ РЎРѓР ВµРЎвЂљР С‘")
                    if (restartByeDpi(strategy)) {
                        VpnRuntime.update {
                            it.copy(lastEvent = getString(R.string.event_network_restarted))
                        }
                        updateNotification()
                    } else {
                        AppLog.e(TAG, "Р СџР С•РЎРѓР В»Р Вµ РЎРѓР СР ВµР Р…РЎвЂ№ РЎРѓР ВµРЎвЂљР С‘ ciadpi Р Р…Р Вµ Р С—Р С•Р Т‘Р Р…РЎРЏР В»РЎРѓРЎРЏ")
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    networkRestartScheduled = false
                }
            }
        } catch (e: RejectedExecutionException) {
            networkRestartScheduled = false
            AppLog.w(TAG, "Р СџР ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С” Р С—Р С•РЎРѓР В»Р Вµ РЎРѓР СР ВµР Р…РЎвЂ№ РЎРѓР ВµРЎвЂљР С‘ Р С•РЎвЂљР С”Р В»Р С•Р Р…РЎвЂР Р…: ${e.message}")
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
                requestStop("Р С”Р С•Р СР В°Р Р…Р Т‘Р В° STOP", keepError = false)
                return START_NOT_STICKY
            }

            ACTION_START, null -> startTunnel()

            ACTION_RESTART -> {
                // Р СџР ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С” Р С‘Р В· РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘РЎРЏ: Р С–Р В°РЎРѓР С‘Р С РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ Р С‘ Р С—Р С•Р Т‘Р Р…Р С‘Р СР В°Р ВµР С Р В·Р В°Р Р…Р С•Р Р†Р С•.
                AppLog.i(TAG, "Р СџР ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С” Р С—Р С• Р С”Р С•Р СР В°Р Р…Р Т‘Р Вµ Р С‘Р В· РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘РЎРЏ")
                requestStop("Р С—Р ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С”", keepError = false)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    try {
                        VpnController.start(this)
                    } catch (t: Throwable) {
                        AppLog.w(TAG, "Р СџР ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С” Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»РЎРѓРЎРЏ: ${t.message}")
                    }
                }, RESTART_DELAY_MS)
                return START_NOT_STICKY
            }

            else -> {
                AppLog.w(TAG, "Р СњР ВµР С‘Р В·Р Р†Р ВµРЎРѓРЎвЂљР Р…Р С•Р Вµ Р Т‘Р ВµР в„–РЎРѓРЎвЂљР Р†Р С‘Р Вµ: ${intent.action}")
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    // -----------------------------------------------------------------------
    // Р вЂ”Р В°Р С—РЎС“РЎРѓР С”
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
            socks.onStopped = { code -> onEngineFailed("hev Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ РЎРѓР В°Р С (code=$code)") }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks
            Thread.sleep(200)
            if (!socks.isRunning) throw EngineException("hev Р Р…Р Вµ Р В·Р В°Р С—РЎС“РЎРѓРЎвЂљР С‘Р В»РЎРѓРЎРЏ")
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
            AppLog.i(TAG, "VPN РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ: TUN -> hev -> SOCKS5 -> NativeEngine")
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
            AppLog.d(TAG, "Р вЂ”Р В°Р С—РЎС“РЎРѓР С” РЎС“Р В¶Р Вµ Р С‘Р Т‘РЎвЂРЎвЂљ Р С‘Р В»Р С‘ РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ Р В°Р С”РЎвЂљР С‘Р Р†Р ВµР Р… РІР‚вЂќ Р С—РЎР‚Р С•Р С—РЎС“РЎРѓР С”Р В°Р ВµР С")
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
            "Р РЋРЎвЂљР В°РЎР‚РЎвЂљ. Р С™Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљРЎвЂ№ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘Р в„–: " +
                EngineConfig.strategies().joinToString { it.name }
        )
        EngineConfig.strategies().forEach { strategy ->
            AppLog.i(
                TAG,
                "Р С™Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљ ${strategy.name} runtime: " +
                    EngineConfig.argsPreview(
                        strategy,
                        protectPath = File(filesDir, "ciadpi-protect.sock").absolutePath,
                        quicFakePath = File(filesDir, "quic_initial.bin").absolutePath,
                        socksPort = EngineConfig.SOCKS_PORT
                    )
            )
        }

        // Р СњР С•Р Р†Р В°РЎРЏ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р В° Р В·Р В°Р С—РЎС“РЎРѓР С”Р В° Р С•РЎвЂљР СР ВµР Р…РЎРЏР ВµРЎвЂљ РЎРѓРЎвЂљР В°РЎР‚РЎС“РЎР‹ Р С•РЎв‚¬Р С‘Р В±Р С”РЎС“: Р С”РЎР‚Р В°РЎРѓР Р…Р С•Р Вµ РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р Вµ
        // Р С• Р С—РЎР‚Р С•РЎв‚¬Р В»Р С•Р в„– Р Р…Р ВµРЎС“Р Т‘Р В°РЎвЂЎР Вµ Р Р…Р Вµ Р Т‘Р С•Р В»Р В¶Р Р…Р С• Р Р†Р С‘РЎРѓР ВµРЎвЂљРЎРЉ Р Р† РЎв‚¬РЎвЂљР С•РЎР‚Р С”Р Вµ. Р вЂўРЎРѓР В»Р С‘ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р В° РЎРѓР Р…Р С•Р Р†Р В°
        // Р С—РЎР‚Р С•Р Р†Р В°Р В»Р С‘РЎвЂљРЎРѓРЎРЏ РІР‚вЂќ Р Р…Р С‘Р В¶Р Вµ Р С•Р С—РЎС“Р В±Р В»Р С‘Р С”РЎС“Р ВµР С РЎРѓР Р†Р ВµР В¶Р ВµР Вµ.
        NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)

        engineExecutor.execute { startEngineBlocking() }
    }

    private fun startEngineBlocking() {
        try {
            if (stopping) return
            forceExcludeSelf = false

            // 0. Р СџР С•РЎР‚РЎвЂљ SOCKS5 Р С‘ РЎС“Р В±Р С•РЎР‚Р С”Р В° Р С—РЎР‚Р С•РЎв‚¬Р В»РЎвЂ№РЎвЂ¦ Р С—РЎР‚Р С•РЎвЂ Р ВµРЎРѓРЎРѓР С•Р Р†.
            //
            // Р В Р В°Р Р…РЎРЉРЎв‚¬Р Вµ Р С—Р С•РЎР‚РЎвЂљ Р В±РЎвЂ№Р В» Р С”Р С•Р Р…РЎРѓРЎвЂљР В°Р Р…РЎвЂљР С•Р в„– 1080: Р ВµРЎРѓР В»Р С‘ Р С—РЎР‚Р ВµР Т‘РЎвЂ№Р Т‘РЎС“РЎвЂ°Р С‘Р в„– ciadpi Р Р…Р Вµ
            // РЎС“РЎРѓР С—Р ВµР В» РЎС“Р СР ВµРЎР‚Р ВµРЎвЂљРЎРЉ (Р С‘Р В»Р С‘ РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р В»Р В° Р Т‘РЎР‚РЎС“Р С–Р В°РЎРЏ Р С”Р С•Р С—Р С‘РЎРЏ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ), Р Р…Р С•Р Р†РЎвЂ№Р в„–
            // Р С—Р В°Р Т‘Р В°Р В» РЎРѓ code=255 Р Р…Р В° Р С”Р В°Р В¶Р Т‘Р С•Р С Р С”Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљР Вµ, Р С‘ РЎРЊРЎвЂљР С• Р Р†РЎвЂ№Р С–Р В»РЎРЏР Т‘Р ВµР В»Р С• Р С”Р В°Р С”
            // Р’В«Р Р…Р Вµ Р С—Р С•Р Т‘Р В±Р С‘РЎР‚Р В°Р ВµРЎвЂљРЎРѓРЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏР’В».
            prepareSocksPort()

            // Р РЋРЎвЂљР С•РЎР‚Р С•Р Р…Р Р…Р С‘Р в„– VPN (РЎвЂЎР В°РЎвЂ°Р Вµ Р Р†РЎРѓР ВµР С–Р С• Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†РЎвЂ°Р С‘Р С” РЎР‚Р ВµР С”Р В»Р В°Р СРЎвЂ№ Р Р†РЎР‚Р С•Р Т‘Р Вµ AdGuard)
            // Р В·Р В°Р В±Р С‘РЎР‚Р В°Р ВµРЎвЂљ РЎвЂљРЎР‚Р В°РЎвЂћР С‘Р С” Р С‘Р В»Р С‘ Р С•РЎвЂљР В·РЎвЂ№Р Р†Р В°Р ВµРЎвЂљ Р Р…Р В°РЎв‚¬ РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ. Р РЋРЎР‚Р В°Р В·РЎС“ Р С—Р С‘РЎв‚¬Р ВµР С Р С•Р В± РЎРЊРЎвЂљР С•Р С
            // Р Р† Р В¶РЎС“РЎР‚Р Р…Р В°Р В»: Р С‘Р Р…Р В°РЎвЂЎР Вµ РЎвЂљР В°Р С”Р С•Р в„– РЎРѓР В±Р С•Р в„– Р Р†РЎвЂ№Р С–Р В»РЎРЏР Т‘Р С‘РЎвЂљ Р С”Р В°Р С” Р’В«Р С•Р В±РЎвЂ¦Р С•Р Т‘ Р Р…Р Вµ РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљР’В».
            val conflictAtStart = VpnConflict.check(this)
            if (conflictAtStart.detected) {
                AppLog.w(
                    TAG,
                    "Р С›Р В±Р Р…Р В°РЎР‚РЎС“Р В¶Р ВµР Р… РЎРѓРЎвЂљР С•РЎР‚Р С•Р Р…Р Р…Р С‘Р в„– VPN" +
                        (VpnConflict.culprit(conflictAtStart)?.let { " ($it)" } ?: "") +
                        " РІР‚вЂќ Р С•Р Р… Р СР С•Р В¶Р ВµРЎвЂљ Р СР ВµРЎв‚¬Р В°РЎвЂљРЎРЉ Р В·Р В°Р С—РЎС“РЎРѓР С”РЎС“ Р С•Р В±РЎвЂ¦Р С•Р Т‘Р В°"
                )
            }

            // 1. protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ Р Т‘Р С•Р В»Р В¶Р ВµР Р… Р В±РЎвЂ№РЎвЂљРЎРЉ Р С–Р С•РЎвЂљР С•Р Р† РЎР‚Р В°Р Р…РЎРЉРЎв‚¬Р Вµ ciadpi.
            val protectPath = File(filesDir, PROTECT_SOCKET_NAME).absolutePath
            val protector = ProtectServer(this, protectPath)
            val protectStarted = protector.start()
            val protectReady = protectStarted && protector.verify()
            if (protectReady) {
                protectServer = protector
                AppLog.i(TAG, "protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ Р С–Р С•РЎвЂљР С•Р Р† (self-test OK)")
            } else {
                protector.close()
                protectServer = null
                AppLog.w(
                    TAG,
                    "protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ Р Р…Р Вµ Р С—РЎР‚Р С•РЎв‚¬РЎвЂР В» self-test; " +
                        "ciadpi Р С—Р С•Р в„–Р Т‘РЎвЂРЎвЂљ Р В±Р ВµР В· --protect-path (Р В·Р В°РЎвЂ°Р С‘РЎвЂљР В° Р С—Р С• UID)"
                )
            }

            if (stopping) return

            // 1b. DNS Р Т‘Р В»РЎРЏ Clash of Clans / Clash Royale / Brawl Stars.
            //     Р РЋР С—РЎР‚Р В°РЎв‚¬Р С‘Р Р†Р В°Р ВµР С dns.nullsproxy.com Р С—Р С• DoT/DoH Р С‘ Р С•РЎвЂљР Т‘Р В°РЎвЂР С hev Р С–Р С•РЎвЂљР С•Р Р†РЎвЂ№Р Вµ
            //     Р В·Р В°Р С—Р С‘РЎРѓР С‘: Р С‘Р Р…Р В°РЎвЂЎР Вµ Р С‘Р С–РЎР‚РЎвЂ№ Р С‘Р В· Р В Р В¤/Р вЂР ВµР В»Р В°РЎР‚РЎС“РЎРѓР С‘ РЎС“Р С—Р С‘РЎР‚Р В°РЎР‹РЎвЂљРЎРѓРЎРЏ Р Р† Р С–Р ВµР С•-Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†Р С”РЎС“,
            //     Р С‘ Р С•Р В±РЎвЂ№РЎвЂЎР Р…РЎвЂ№Р в„– Р С•Р В±РЎвЂ¦Р С•Р Т‘ DPI РЎвЂљРЎС“РЎвЂљ Р Р…Р Вµ Р С—Р С•Р СР С•Р С–Р В°Р ВµРЎвЂљ.
            val gamesInstalled = SupercellDns.hasInstalledGame(this)
            supercellMapDns = if (SupercellDns.enabled() && gamesInstalled) {
                try {
                    SupercellDns.prepareBlocking()
                } catch (t: Throwable) {
                    AppLog.w(TAG, "DNS Supercell Р Р…Р Вµ Р С—Р С•Р Т‘Р С–Р С•РЎвЂљР С•Р Р†Р В»Р ВµР Р…: ${t.message}")
                    emptyMap()
                }
            } else {
                emptyMap()
            }
            if (SupercellDns.enabled()) {
                if (!gamesInstalled) {
                    AppLog.i(TAG, "DNS Supercell: Р С‘Р С–РЎР‚РЎвЂ№ Р Р…Р Вµ РЎС“РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…РЎвЂ№ РІР‚вЂќ Р С•Р В±РЎвЂ№РЎвЂЎР Р…РЎвЂ№Р в„– DNS")
                } else if (supercellMapDns.isEmpty()) {
                    AppLog.w(
                        TAG,
                        "DNS Supercell Р Р†Р С”Р В»РЎР‹РЎвЂЎРЎвЂР Р…, Р Р…Р С• Р В·Р В°Р С—Р С‘РЎРѓР С‘ Р Р…Р Вµ Р С—Р С•Р В»РЎС“РЎвЂЎР ВµР Р…РЎвЂ№ РІР‚вЂќ " +
                            "Р С‘Р С–РЎР‚РЎвЂ№ Р С—Р С•Р в„–Р Т‘РЎС“РЎвЂљ Р С—Р С• Р С•Р В±РЎвЂ№РЎвЂЎР Р…Р С•Р СРЎС“ DNS"
                    )
                } else {
                    AppLog.i(
                        TAG,
                        "DNS Supercell: ${supercellMapDns.size} Р В·Р В°Р С—Р С‘РЎРѓР ВµР в„–, " +
                            "mapdns ${VpnConfig.MAPDNS_ADDRESS}"
                    )
                }
            }

            // 2. Р СџР С•Р Т‘Р В±Р С‘РЎР‚Р В°Р ВµР С РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎР‹ Р С—Р С• РЎР‚Р ВµР В°Р В»РЎРЉР Р…Р С•Р СРЎС“ TLS РЎвЂЎР ВµРЎР‚Р ВµР В· SOCKS.
            //    Р СџР С•Р С”Р В° VPN Р Р…Р Вµ Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљ, Р С—РЎР‚Р С•Р В±Р В° Р С‘Р Т‘РЎвЂРЎвЂљ Р Р…Р В°Р С—РЎР‚РЎРЏР СРЎС“РЎР‹ Р С‘ Р Р…Р Вµ Р В·Р В°Р Р†Р С‘РЎРѓР С‘РЎвЂљ Р С•РЎвЂљ TUN.
            val protectArg = if (protectReady) protectPath else null
            /*
             * QUIC fake РЎРѓ -a 11 Р С—Р С•Р СР С•Р С–Р В°Р ВµРЎвЂљ Р Р…Р В° Wi-Fi, Р Р…Р С• Р Р…Р В° РЎРѓР С•РЎвЂљР С•Р Р†РЎвЂ№РЎвЂ¦ РЎРѓР ВµРЎвЂљРЎРЏРЎвЂ¦
             * YouTube/QUIC РЎвЂЎР В°РЎРѓРЎвЂљР С• Р С‘ РЎвЂљР В°Р С” РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ, Р В° 11 Р С—Р С•Р Т‘Р Т‘Р ВµР В»РЎРЉР Р…РЎвЂ№РЎвЂ¦ Initial
             * Р С—Р ВµРЎР‚Р ВµР Т‘ Р Р…Р В°РЎРѓРЎвЂљР С•РЎРЏРЎвЂ°Р С‘Р С Р В»Р С•Р СР В°РЎР‹РЎвЂљ Р Р†Р С‘Р Т‘Р ВµР С•. Р СџР С•РЎРЊРЎвЂљР С•Р СРЎС“ Р Р…Р В° cellular Р Р†РЎвЂ№Р С”Р В»РЎР‹РЎвЂЎР В°Р ВµР С.
             */
            /*
             * QUIC fake Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°Р ВµР С Р Р…Р В° Р вЂ™Р РЋР вЂўР Тђ РЎРѓР ВµРЎвЂљРЎРЏРЎвЂ¦, Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°РЎРЏ РЎРѓР С•РЎвЂљР С•Р Р†РЎС“РЎР‹: Р Р…Р В° Wi-Fi
             * fake + media split Р С•Р В¶Р С‘Р Р†Р С‘Р В» Р Р†Р С‘Р Т‘Р ВµР С•, Р В° Р Р…Р В° РЎРѓР С•РЎвЂљР С•Р Р†Р С•Р в„– Р СРЎвЂ№ Р ВµР С–Р С•
             * Р Р†РЎвЂ№Р С”Р В»РЎР‹РЎвЂЎР В°Р В»Р С‘ РІР‚вЂќ Р С‘ YouTube/Discord/Meta Р СР ВµР Т‘Р С‘Р В° Р Р†Р С‘РЎРѓР ВµР В»Р С‘, РЎвЂ¦Р С•РЎвЂљРЎРЏ
             * TCP-API (X) РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р В». 0.7.4.5-Р Вµ Р С—РЎР‚Р В°Р Р†Р С‘Р В»Р С• Р’В«Р Р…Р В° РЎРѓР С•РЎвЂљР С•Р Р†Р С•Р в„– fake
             * Р В»Р С•Р СР В°Р ВµРЎвЂљ Р Р†Р С‘Р Т‘Р ВµР С•Р’В» Р В±Р С•Р В»РЎРЉРЎв‚¬Р Вµ Р Р…Р Вµ Р С—РЎР‚Р С‘Р СР ВµР Р…РЎРЏР ВµР С.
             */
            val quicFakePath = prepareQuicFakeAsset()
            AppLog.i(
                TAG,
                if (quicFakePath == null) {
                    "QUIC fake: Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—Р С•Р Т‘Р С–Р С•РЎвЂљР С•Р Р†Р С‘РЎвЂљРЎРЉ"
                } else {
                    "QUIC fake: Р Р†Р С”Р В»РЎР‹РЎвЂЎРЎвЂР Р… (fake + media split, Р Р†РЎРѓР Вµ РЎРѓР ВµРЎвЂљР С‘)"
                }
            )
            // Р СџР С•РЎР‚РЎРЏР Т‘Р С•Р С” media-Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљР С•Р Р† Р С‘Р В·Р СР ВµР Р…Р С‘Р В»РЎРѓРЎРЏ Р Р† 0.9.3 (-q 1 Р С—Р ВµРЎР‚Р ВµРЎРѓРЎвЂљР В°Р Р†Р В»Р ВµР Р…
            // Р Р† Р С”Р С•Р Р…Р ВµРЎвЂ ): РЎРѓРЎвЂљР В°РЎР‚РЎвЂ№Р Вµ Р С‘Р Р…Р Т‘Р ВµР С”РЎРѓРЎвЂ№ РЎС“Р С”Р В°Р В·РЎвЂ№Р Р†Р В°Р В»Р С‘ Р В±РЎвЂ№ Р Р…Р В° Р Т‘РЎР‚РЎС“Р С–Р С‘Р Вµ Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљРЎвЂ№,
            // Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“ РЎРѓР В±РЎР‚Р В°РЎРѓРЎвЂ№Р Р†Р В°Р ВµР С Р С‘РЎвЂ¦ Р С•Р Т‘Р С‘Р Р… РЎР‚Р В°Р В·.
            AutoStateStore.migrateLayout("5", listOf("ym", "yt", "dc", "x", "xm"))
            ytApiIndex = AutoStateStore.load("yt").index
            ytMediaIndex = AutoStateStore.load("ym").index
            discordIndex = AutoStateStore.load("dc").index
            xIndex = AutoStateStore.load("x").index
            xMediaIndex = AutoStateStore.load("xm").index
            userHosts = DomainStore.load(this)
            AppLog.i(TAG, "Р СџР С•Р В»РЎРЉР В·Р С•Р Р†Р В°РЎвЂљР ВµР В»РЎРЉРЎРѓР С”Р С‘РЎвЂ¦ Р Т‘Р С•Р СР ВµР Р…Р С•Р Р†: ${userHosts.size}")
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
             * Р С™Р В°РЎРѓРЎвЂљР С•Р СР Р…Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ, РЎРѓР С•РЎвЂ¦РЎР‚Р В°Р Р…РЎвЂР Р…Р Р…Р В°РЎРЏ РЎРѓРЎвЂљР В°РЎР‚Р С•Р в„– Р Р†Р ВµРЎР‚РЎРѓР С‘Р ВµР в„– (0.9.1 Р С‘
             * РЎР‚Р В°Р Р…РЎРЉРЎв‚¬Р Вµ), Р Р…Р Вµ РЎРѓР С•Р Т‘Р ВµРЎР‚Р В¶Р С‘РЎвЂљ Meta-Р С–РЎР‚РЎС“Р С—Р С—, Р В° media-Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ РЎвЂљР В°Р С Р СР С•Р С– Р В±РЎвЂ№РЎвЂљРЎРЉ
             * `-q 1`, Р С‘Р В·-Р В·Р В° Р С”Р С•РЎвЂљР С•РЎР‚Р С•Р С–Р С• Р Р†Р С‘Р Т‘Р ВµР С• Р С–РЎР‚РЎС“Р В·Р С‘РЎвЂљРЎРѓРЎРЏ Р В±Р ВµРЎРѓР С”Р С•Р Р…Р ВµРЎвЂЎР Р…Р С•. Р СћР В°Р С”Р С‘Р Вµ
             * Р В°РЎР‚Р С–РЎС“Р СР ВµР Р…РЎвЂљРЎвЂ№ Р Р…Р Вµ Р С—РЎР‚Р С‘Р СР ВµР Р…РЎРЏР ВµР С: Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В±Р С‘РЎР‚Р В°Р ВµР С per-host РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎР‹.
             */
            if (AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" &&
                !AutopilotStore.hasValidCustom()
            ) {
                AppLog.w(
                    TAG,
                    "Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ: Р С”Р В°РЎРѓРЎвЂљР С•Р СР Р…Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ РЎС“РЎРѓРЎвЂљР В°РЎР‚Р ВµР В»Р В° (v${AutopilotStore.customVersion()}), " +
                        "Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В±Р С‘РЎР‚Р В°РЎР‹ per-host"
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
                        "Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ: Р С”Р В°РЎРѓРЎвЂљР С•Р СР Р…Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ ${customLabel ?: "AUTOPILOT_CUSTOM"} " +
                            "(${customOptions.size} Р В°РЎР‚Р С–РЎС“Р СР ВµР Р…РЎвЂљР С•Р Р†)"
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
                "Р РЋР ВµРЎвЂљРЎРЉ: ${diagnostics.network}, DNS: ${diagnostics.dns}, Р СР В°РЎР‚РЎв‚¬РЎР‚РЎС“РЎвЂљ: ${diagnostics.route}"
            )
            if (!diagnostics.ok) {
                AppLog.w(TAG, "Р РЋР ВµРЎвЂљРЎРЉ/DNS Р Р…Р Вµ Р С–Р С•РЎвЂљР С•Р Р†РЎвЂ№, Р С—Р С•Р Р†РЎвЂљР С•РЎР‚Р Р…Р В°РЎРЏ Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С”Р В° РЎвЂЎР ВµРЎР‚Р ВµР В· 1.5 РЎРѓ")
                Thread.sleep(1_500L)
                val retry = NetworkDiagnostics.check(this)
                AppLog.i(
                    TAG,
                    "Р СџР С•Р Р†РЎвЂљР С•РЎР‚Р Р…Р В°РЎРЏ Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С”Р В° РЎРѓР ВµРЎвЂљР С‘: ${retry.network}, DNS=${retry.dns}, route=${retry.route}"
                )
                if (!retry.ok) {
                    throw EngineException(
                        "Р РЋР ВµРЎвЂљРЎРЉ/DNS Р Р…Р ВµР Т‘Р С•РЎРѓРЎвЂљРЎС“Р С—Р Р…РЎвЂ№ (${retry.network}, DNS=${retry.dns}, " +
                            "route=${retry.route}). Р СџР ВµРЎР‚Р ВµР В±Р С•РЎР‚ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘Р в„– Р Р…Р Вµ Р В·Р В°Р С—РЎС“РЎРѓР С”Р В°РЎР‹."
                    )
                }
            }

            /*
             * Р СџР ВµРЎР‚Р ВµР В±Р С•РЎР‚ Р С•Р С–РЎР‚Р В°Р Р…Р С‘РЎвЂЎР ВµР Р… Р С—Р С• Р Р†РЎР‚Р ВµР СР ВµР Р…Р С‘. Р В Р В°Р Р…РЎРЉРЎв‚¬Р Вµ Р С—РЎР‚Р С‘ Р В¶РЎвЂРЎРѓРЎвЂљР С”Р С• Р В·Р В°Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†Р В°Р Р…Р Р…Р С•Р С
             * Google Р С”Р В°Р В¶Р Т‘РЎвЂ№Р в„– Р С”Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљ РЎвЂљРЎР‚Р В°РЎвЂљР С‘Р В» ~45 РЎРѓ (8 IP Р“вЂ” 5 РЎРѓ Р Р…Р В° Р С•Р Т‘Р С‘Р Р… РЎвЂ¦Р С•РЎРѓРЎвЂљ),
             * Р С‘ 9 Р С”Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљР С•Р Р† Р Т‘Р В°Р Р†Р В°Р В»Р С‘ ~7 Р СР С‘Р Р…РЎС“РЎвЂљ Р’В«Р В±Р ВµРЎРѓР С”Р С•Р Р…Р ВµРЎвЂЎР Р…Р С•Р С–Р С• Р В·Р В°Р С—РЎС“РЎРѓР С”Р В°Р’В»
             * (Р В»Р С•Р С– 0.6.3, cellular). Р СћР ВµР С—Р ВµРЎР‚РЎРЉ Р С—РЎР‚Р С•Р В±Р В° Р В±Р ВµРЎР‚РЎвЂРЎвЂљ 2 Р В°Р Т‘РЎР‚Р ВµРЎРѓР В° Р С—Р С• 3 РЎРѓ,
             * Р В° Р Р†Р ВµРЎРѓРЎРЉ Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚ РЎС“Р С”Р В»Р В°Р Т‘РЎвЂ№Р Р†Р В°Р ВµРЎвЂљРЎРѓРЎРЏ Р Р† SCAN_BUDGET_MS; Р ВµРЎРѓР В»Р С‘ Р Р…Р С‘РЎвЂЎР ВµР С–Р С•
             * Р Р…Р Вµ Р Р…Р В°РЎв‚¬Р В»Р С•РЎРѓРЎРЉ РІР‚вЂќ РЎРѓРЎвЂљР В°РЎР‚РЎвЂљРЎС“Р ВµР С fallback Р С‘ Р Т‘Р В°РЎвЂР С РЎР‚Р В°Р В±Р С•РЎвЂљР В°РЎвЂљРЎРЉ AutoRotator.
             */
            val scanStartedAt = System.currentTimeMillis()
            var candidateNo = 0
            var scanTimedOut = false
            val forced = AutopilotStore.forcedStrategy()
            val ordered = if (forced == null) {
                candidates
            } else {
                AppLog.i(TAG, "Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ: Р С—Р ВµРЎР‚Р Р†Р С•Р в„– Р С—РЎР‚Р С•Р В±РЎС“Р ВµР С $forced")
                candidates.sortedBy { if (it.name == forced) 0 else 1 }
            }
            for (strategy in ordered) {
                if (stopping) return
                candidateNo++
                if (System.currentTimeMillis() - scanStartedAt > SCAN_BUDGET_MS) {
                    scanTimedOut = true
                    AppLog.w(
                        TAG,
                        "Р СџР ВµРЎР‚Р ВµР В±Р С•РЎР‚ Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р… Р С—Р С• Р Р†РЎР‚Р ВµР СР ВµР Р…Р С‘ (${SCAN_BUDGET_MS / 1000} РЎРѓ, " +
                            "Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р ВµР Р…Р С• $candidateNo Р С‘Р В· ${candidates.size}). " +
                            "Р СџРЎР‚Р С•Р В±РЎС“РЎР‹ fallback, Р Т‘Р В°Р В»РЎРЉРЎв‚¬Р Вµ Р С—Р С•Р Т‘РЎвЂ¦Р Р†Р В°РЎвЂљР С‘РЎвЂљ AutoRotator."
                    )
                    break
                }

                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ РЎРѓР В°Р С (code=$code)")
                }
                // Р СџРЎР‚Р С•Р С–РЎР‚Р ВµРЎРѓРЎРѓ Р Р† Р С”Р В°РЎР‚РЎвЂљР С•РЎвЂЎР С”Р Вµ РЎРѓР С•РЎРѓРЎвЂљР С•РЎРЏР Р…Р С‘РЎРЏ: Р Р†Р С‘Р Т‘Р Р…Р С•, РЎвЂЎРЎвЂљР С• Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚ Р С‘Р Т‘РЎвЂРЎвЂљ,
                // Р В° Р Р…Р Вµ Р’В«Р В·Р В°Р Р†Р С‘РЎРѓР В»Р С• Р Р…Р В° Р С—Р С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘Р С‘Р’В».
                VpnRuntime.update {
                    it.copy(presetName = "Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚Р С”Р В° $candidateNo/${candidates.size}")
                }

                try {
                    AppLog.i(
                        TAG,
                        "Р СџРЎР‚Р С•Р В±РЎС“Р ВµР С $candidateNo/${candidates.size} ${strategy.name}: " +
                            EngineConfig.argsPreview(strategy, protectArg, quicFakePath)
                    )
                    proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFakePath, denyUdp = denyUdpFor(strategy)))
                    byeDpi = proxy

                    if (!proxy.awaitSocksReady(4_000)) {
                        AppLog.w(
                            TAG,
                            "${strategy.name}: SOCKS-Р С—Р С•РЎР‚РЎвЂљ Р Р…Р Вµ Р С•РЎвЂљР С”РЎР‚РЎвЂ№Р В»РЎРѓРЎРЏ РІР‚вЂќ ${proxy.failureSummary()}"
                        )
                        proxy.stop()
                        byeDpi = null
                        continue
                    }

                    /*
                     * Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµР С API YouTube. Р СљР ВµР Т‘Р С‘Р В°-РЎвЂ¦Р С•РЎРѓРЎвЂљ
                     * redirector.googlevideo.com РЎРѓРЎР‹Р Т‘Р В° Р Р…Р Вµ Р С–Р С•Р Т‘Р С‘РЎвЂљРЎРѓРЎРЏ: Р Р…Р В° РЎвЂЎР В°РЎРѓРЎвЂљР С‘
                     * РЎРѓР ВµРЎвЂљР ВµР в„– Р С•Р Р… Р Р…Р Вµ Р С•РЎвЂљР Р†Р ВµРЎвЂЎР В°Р ВµРЎвЂљ Р Р…Р В° TLS, РЎвЂ¦Р С•РЎвЂљРЎРЏ Р Р†Р С‘Р Т‘Р ВµР С• Р С–РЎР‚РЎС“Р В·Р С‘РЎвЂљРЎРѓРЎРЏ
                     * РЎвЂЎР ВµРЎР‚Р ВµР В· Р Т‘РЎР‚РЎС“Р С–Р С‘Р Вµ googlevideo-РЎвЂ¦Р С•РЎРѓРЎвЂљРЎвЂ№. Р ВР В·-Р В·Р В° Р Р…Р ВµР С–Р С• Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ
                     * Р Р†РЎвЂ№Р В±Р С‘РЎР‚Р В°Р В»Р С• OOB3/fallback Р С‘ РЎвЂљРЎР‚Р В°РЎвЂљР С‘Р В»Р С• Р С—Р С• 5 РЎРѓР ВµР С”РЎС“Р Р…Р Т‘ Р Р…Р В°
                     * Р С”Р В°Р В¶Р Т‘Р С•Р С–Р С• Р С”Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљР В°.
                     */
                    var apiResult = proxy.probeTlsHostname(
                        "youtubei.googleapis.com", 443, SELECT_PROBE_TIMEOUT_MS
                    )
                    /*
                     * Р СџР ВµРЎР‚Р Р†Р В°РЎРЏ Р С—РЎР‚Р С•Р В±Р В° РЎРѓРЎР‚Р В°Р В·РЎС“ Р С—Р С•РЎРѓР В»Р Вµ РЎРѓРЎвЂљР В°РЎР‚РЎвЂљР В° ciadpi Р С‘Р Р…Р С•Р С–Р Т‘Р В° Р В»Р С•Р Р†Р С‘РЎвЂљ
                     * РЎвЂљР В°Р в„–Р СР В°РЎС“РЎвЂљ (Р В»Р С•Р С– 0.9.7: AUTOPILOT_CUSTOM Р Р…Р Вµ Р С—РЎР‚Р С•РЎв‚¬РЎвЂР В», Р В°
                     * PER_HOST_YT РЎРѓР В»Р ВµР Т‘Р С•Р С РІР‚вЂќ РЎРѓРЎР‚Р В°Р В·РЎС“ OK). Р СџР С•Р Р†РЎвЂљР С•РЎР‚РЎРЏР ВµР С Р С•Р Т‘Р С‘Р Р… РЎР‚Р В°Р В·,
                     * Р С‘Р Р…Р В°РЎвЂЎР Вµ РЎР‚Р В°Р В±Р С•РЎвЂЎР С‘Р в„– Р С—РЎР‚Р ВµРЎРѓР ВµРЎвЂљ Р С•РЎвЂљР В±РЎР‚Р В°РЎРѓРЎвЂ№Р Р†Р В°Р ВµРЎвЂљРЎРѓРЎРЏ Р В·РЎР‚РЎРЏ.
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
                            "${strategy.name}: ${apiResult.failure} РІР‚вЂќ РЎРЊРЎвЂљР С• РЎРѓР ВµРЎвЂљРЎРЉ/DNS, " +
                                "Р В° Р Р…Р Вµ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ. Р СџР ВµРЎР‚Р ВµР В±Р С•РЎР‚ Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…: ${apiResult.detail}"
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
                    AppLog.w(TAG, "${strategy.name}: Р С•РЎв‚¬Р С‘Р В±Р С”Р В° Р В·Р В°Р С—РЎС“РЎРѓР С”Р В°/Р С—РЎР‚Р С•Р В±РЎвЂ№: ${e.message}")
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    byeDpi = null
                }
            }

            if (chosen?.name == "PER_HOST_YT_TLSREC") {
                // Р Р€ РЎРЊРЎвЂљР С•Р С–Р С• Р С”Р В°Р Р…Р Т‘Р С‘Р Т‘Р В°РЎвЂљР В° media-Р С–РЎР‚РЎС“Р С—Р С—Р В° РІР‚вЂќ TLS-record (Р С‘Р Р…Р Т‘Р ВµР С”РЎРѓ 1).
                // Р вЂ”Р В°Р С—Р С•Р СР С‘Р Р…Р В°Р ВµР С, РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р С—Р С•РЎРѓР В»Р ВµР Т‘РЎС“РЎР‹РЎвЂ°Р С‘Р Вµ РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘Р С‘ Р Р…Р Вµ Р Р†Р ВµРЎР‚Р Р…РЎС“Р В»Р С‘ split.
                ytMediaIndex = 1
            }

            if (chosen == null && networkFailure != null) {
                throw EngineException(
                    "Р СњР ВµРЎвЂљ DNS/Р СР В°РЎР‚РЎв‚¬РЎР‚РЎС“РЎвЂљР В° (${networkFailure.failure}): " +
                        "${networkFailure.detail}. Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЉРЎвЂљР Вµ Р С‘Р Р…РЎвЂљР ВµРЎР‚Р Р…Р ВµРЎвЂљ Р С‘ DNS; " +
                        "Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘Р в„– Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…, РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р Р…Р Вµ РЎвЂљРЎР‚Р В°РЎвЂљР С‘РЎвЂљРЎРЉ Р Р†РЎР‚Р ВµР СРЎРЏ."
                )
            }

            if (chosen == null) {
                // Р СњР С‘ Р С•Р Т‘Р Р…Р В° Р Р…Р С•Р Р†Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ Р Р…Р Вµ Р С—РЎР‚Р С•РЎв‚¬Р В»Р В° YouTube. Р вЂ”Р В°Р С—РЎС“РЎРѓР С”Р В°Р ВµР С
                // Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р ВµР Р…Р Р…РЎвЂ№Р в„– fallback, РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р Р…Р Вµ Р С•РЎРѓРЎвЂљР В°Р Р†Р С‘РЎвЂљРЎРЉ Р С—Р С•Р В»РЎРЉР В·Р С•Р Р†Р В°РЎвЂљР ВµР В»РЎРЏ
                // Р Р†Р С•Р С•Р В±РЎвЂ°Р Вµ Р В±Р ВµР В· РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЏ.
                /*
                 * Fallback РЎРѓР С•Р В±Р С‘РЎР‚Р В°Р ВµР С Р С‘Р В· Р СћР вЂўР С™Р Р€Р В©Р ВР Тђ Р С‘Р Р…Р Т‘Р ВµР С”РЎРѓР С•Р Р† Р С–РЎР‚РЎС“Р С—Р С—, Р В° Р Р…Р Вµ Р С‘Р В· Р Р…РЎС“Р В»Р ВµР в„–:
                 * Р С‘Р Р…Р В°РЎвЂЎР Вµ Р С—Р С•РЎРѓР В»Р Вµ Р Р…Р ВµРЎС“Р Т‘Р В°РЎвЂЎР Р…Р С•Р С–Р С• РЎРѓРЎвЂљР В°РЎР‚РЎвЂљР В° РЎвЂљР ВµРЎР‚РЎРЏР В»Р С‘РЎРѓРЎРЉ Р С—Р С•Р Т‘Р С•Р В±РЎР‚Р В°Р Р…Р Р…РЎвЂ№Р Вµ
                 * Discord/X/media-Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљРЎвЂ№ (Р В»Р С•Р С– 0.9.9: PER_HOST_YT РЎРѓ dc=0,
                 * Discord Р Р…Р Вµ РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р В» Р Т‘Р С• РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘Р С‘).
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
                    "Р СњР С‘ Р С•Р Т‘Р Р…Р В° РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ Р Р…Р Вµ Р С—РЎР‚Р С•РЎв‚¬Р В»Р В° TLS-Р С—РЎР‚Р С•Р В±РЎС“ YouTube" +
                        (if (scanTimedOut) " (Р С—Р ВµРЎР‚Р ВµР В±Р С•РЎР‚ Р С—РЎР‚Р ВµРЎР‚Р Р†Р В°Р Р… Р С—Р С• РЎвЂљР В°Р в„–Р СР В°РЎС“РЎвЂљРЎС“)" else "") +
                        ". Р вЂ”Р В°Р С—РЎС“РЎРѓР С”Р В°Р ВµР С ${fallback.name} Р С”Р В°Р С” fallback, " +
                        "Р Т‘Р В°Р В»РЎРЉРЎв‚¬Р Вµ Р С—Р С•Р Т‘Р В±Р С•РЎР‚ Р С—РЎР‚Р С•Р Т‘Р С•Р В»Р В¶Р С‘РЎвЂљ AutoRotator."
                )
                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ РЎРѓР В°Р С (code=$code)")
                }
                proxy.start(EngineConfig.byedpiArgs(fallback, protectArg, quicFakePath, denyUdp = denyUdpFor(fallback)))
                if (!proxy.awaitSocksReady(5_000)) {
                    val summary = proxy.failureSummary()
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    throw EngineException(
                        "ciadpi Р Р…Р Вµ Р С•РЎвЂљР С”РЎР‚РЎвЂ№Р В» SOCKS-Р С—Р С•РЎР‚РЎвЂљ " +
                            "${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}: $summary"
                    )
                }
                chosen = fallback
                byeDpi = proxy
            }

            val selected = chosen ?: throw EngineException("Р СњР Вµ Р Р†РЎвЂ№Р В±РЎР‚Р В°Р Р…Р В° РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ")
            activeStrategy = selected
            AppLog.i(
                TAG,
                "Р вЂ™РЎвЂ№Р В±РЎР‚Р В°Р Р…Р В° РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ ${selected.name}: " +
                    EngineConfig.argsPreview(selected, protectArg, quicFakePath)
            )

            if (stopping) return

            // 3. Р РЋР С•Р В·Р Т‘Р В°РЎвЂР С TUN. Р вЂ™Р ВµРЎРѓРЎРЉ РЎвЂљРЎР‚Р В°РЎвЂћР С‘Р С”, Р С”РЎР‚Р С•Р СР Вµ Р Р…Р В°РЎв‚¬Р ВµР С–Р С• UID, Р С‘Р Т‘РЎвЂРЎвЂљ Р Р† Р Р…Р ВµР С–Р С•.
            //    Р СџРЎР‚Р С‘ null РІР‚вЂќ Р С•Р Т‘Р Р…Р В° Р С—Р С•Р Р†РЎвЂљР С•РЎР‚Р Р…Р В°РЎРЏ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р В° Р С‘ Р С—Р С•Р Р…РЎРЏРЎвЂљР Р…Р В°РЎРЏ Р С•РЎв‚¬Р С‘Р В±Р С”Р В°.
            var pfd = establishTunnel()

            /*
             * Р вЂўРЎРѓР В»Р С‘ Р СРЎвЂ№ Р Р†Р С”Р В»РЎР‹РЎвЂЎР С‘Р В»Р С‘ РЎРѓР ВµР В±РЎРЏ Р Р† VPN РЎР‚Р В°Р Т‘Р С‘ Р С—РЎР‚Р С•Р С”РЎРѓР С‘, Р С•Р В±РЎРЏР В·Р В°Р Р…Р В° РЎР‚Р В°Р В±Р С•РЎвЂљР В°РЎвЂљРЎРЉ
             * Р В·Р В°РЎвЂ°Р С‘РЎвЂљР В° РЎРѓР С•Р С”Р ВµРЎвЂљР С•Р Р†. Р ВР Р…Р В°РЎвЂЎР Вµ Р С‘РЎРѓРЎвЂ¦Р С•Р Т‘РЎРЏРЎвЂ°Р С‘Р Вµ ciadpi РЎС“Р в„–Р Т‘РЎС“РЎвЂљ Р С•Р В±РЎР‚Р В°РЎвЂљР Р…Р С• Р Р† TUN
             * Р С‘ Р С—Р С•Р В»РЎС“РЎвЂЎР С‘РЎвЂљРЎРѓРЎРЏ Р С—Р ВµРЎвЂљР В»РЎРЏ: Р С‘Р Р…РЎвЂљР ВµРЎР‚Р Р…Р ВµРЎвЂљ Р’В«Р ВµРЎРѓРЎвЂљРЎРЉР’В», Р Р…Р С• Р Р…Р С‘РЎвЂЎР ВµР С–Р С• Р Р…Р Вµ Р С•РЎвЂљР С”РЎР‚РЎвЂ№Р Р†Р В°Р ВµРЎвЂљРЎРѓРЎРЏ.
             * Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµР С protect() Р Р…Р В° Р Р…Р В°РЎРѓРЎвЂљР С•РЎРЏРЎвЂ°Р ВµР С РЎРѓР С•Р С”Р ВµРЎвЂљР Вµ РЎРѓРЎР‚Р В°Р В·РЎС“ Р С—Р С•РЎРѓР В»Р Вµ establish
             * Р С‘ Р С—РЎР‚Р С‘ Р Р…Р ВµРЎС“Р Т‘Р В°РЎвЂЎР Вµ Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В·Р Т‘Р В°РЎвЂР С TUN РЎС“Р В¶Р Вµ Р В±Р ВµР В· РЎРѓР ВµР В±РЎРЏ.
             */
            if (TelegramPrefs.viaBypass() && protectServer != null &&
                !forceExcludeSelf && !canProtectSockets()
            ) {
                AppLog.w(
                    TAG,
                    "protect() Р Р…Р Вµ РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ РІР‚вЂќ Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В·Р Т‘Р В°РЎР‹ TUN Р В±Р ВµР В· Р Р†Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘РЎРЏ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ " +
                        "Р Р† VPN (Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Р С—Р С•Р в„–Р Т‘РЎвЂРЎвЂљ Р Р…Р В°Р С—РЎР‚РЎРЏР СРЎС“РЎР‹)"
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
            AppLog.i(TAG, "TUN РЎРѓР С•Р В·Р Т‘Р В°Р Р…, fd=${pfd.fd}")
            AppLog.i(
                TAG,
                "Р СљР В°РЎР‚РЎв‚¬РЎР‚РЎС“РЎвЂљ: Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р Р† VPN=${TelegramPrefs.viaBypass() && !forceExcludeSelf}, " +
                    "protect=${protectServer != null}, " +
                    "mapdns=${supercellMapDns.size} Р В·Р В°Р С—Р С‘РЎРѓР ВµР в„–, " +
                    "DNS=${if (supercellMapDns.isNotEmpty()) VpnConfig.MAPDNS_ADDRESS else "Р С—РЎС“Р В±Р В»Р С‘РЎвЂЎР Р…РЎвЂ№Р в„–"}"
            )

            if (stopping) return

            // 4. Р вЂ”Р В°Р С—РЎС“РЎРѓР С”Р В°Р ВµР С tun2socks.
            val socks = Tun2Socks()
            socks.onStopped = { code ->
                onEngineFailed("hev Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ РЎРѓР В°Р С (code=$code)")
            }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks

            // Р вЂќР В°РЎвЂР С hev РЎв‚¬Р В°Р Р…РЎРѓ РЎРѓРЎР‚Р В°Р В·РЎС“ РЎРѓР С•Р С•Р В±РЎвЂ°Р С‘РЎвЂљРЎРЉ Р С•Р В± Р С•РЎв‚¬Р С‘Р В±Р С”Р Вµ (Р Р…Р В°Р С—РЎР‚Р С‘Р СР ВµРЎР‚, Р С”РЎР‚Р С‘Р Р†Р С•Р в„– Р С”Р С•Р Р…РЎвЂћР С‘Р С–).
            Thread.sleep(200)
            if (!socks.isRunning) {
                throw EngineException("hev Р Р…Р Вµ Р В·Р В°Р С—РЎС“РЎРѓРЎвЂљР С‘Р В»РЎРѓРЎРЏ. Р РЋР СР С•РЎвЂљРЎР‚Р С‘РЎвЂљР Вµ hev.log Р С‘ Logcat (ZapretHev).")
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
            // Р СћРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ Р С—Р С•Р Т‘Р Р…РЎРЏР В»РЎРѓРЎРЏ РІР‚вЂќ РЎРѓРЎвЂљР В°РЎР‚Р В°РЎРЏ Р С•РЎв‚¬Р С‘Р В±Р С”Р В° Р В±Р С•Р В»РЎРЉРЎв‚¬Р Вµ Р Р…Р Вµ Р В°Р С”РЎвЂљРЎС“Р В°Р В»РЎРЉР Р…Р В°.
            NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)
            AppLog.i(TAG, "VPN РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ: TUN РІвЂ вЂ™ hev РІвЂ вЂ™ SOCKS5 РІвЂ вЂ™ ciadpi (${selected.name})")
            /*
             * Р вЂўРЎРѓР В»Р С‘ Р С—РЎР‚Р С•Р С”РЎРѓР С‘ РЎС“Р В¶Р Вµ Р В·Р В°Р С—РЎС“РЎвЂ°Р ВµР Р…, Р ВµР С–Р С• РЎРѓРЎвЂљР В°РЎР‚РЎвЂ№Р Вµ РЎРѓР С•Р ВµР Т‘Р С‘Р Р…Р ВµР Р…Р С‘РЎРЏ РЎС“РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…РЎвЂ№
             * Р Р…Р В°Р С—РЎР‚РЎРЏР СРЎС“РЎР‹. Р СћР ВµР С—Р ВµРЎР‚РЎРЉ Р СР В°РЎР‚РЎв‚¬РЎР‚РЎС“РЎвЂљ Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– РІР‚вЂќ Р С—РЎР‚Р С•РЎРѓР С‘Р С Р С—Р ВµРЎР‚Р ВµР С—Р С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР С‘РЎвЂљРЎРЉРЎРѓРЎРЏ.
             */
            if (TelegramPrefs.viaBypass()) {
                TelegramProxyService.reload(this)
            }
            if (AutopilotStore.isManual()) {
                // Р В РЎС“РЎвЂЎР Р…Р С•Р в„– Р С—РЎР‚Р ВµРЎРѓР ВµРЎвЂљ: Р С—Р С•Р В»РЎРЉР В·Р С•Р Р†Р В°РЎвЂљР ВµР В»РЎРЉ Р Р†РЎвЂ№Р В±РЎР‚Р В°Р В» РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎР‹ РЎРѓР В°Р С, Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“
                // Р С”Р В°Р Р…Р В°РЎР‚Р ВµР в„–Р С”Р С‘ Р Р…Р Вµ Р Т‘Р С•Р В»Р В¶Р Р…РЎвЂ№ Р ВµРЎвЂ Р С—Р С•Р Т‘Р СР ВµР Р…РЎРЏРЎвЂљРЎРЉ. Р вЂќР С‘Р В°Р С–Р Р…Р С•РЎРѓРЎвЂљР С‘Р С”Р В° Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљР В°
                // Р С—РЎР‚Р С‘ РЎРЊРЎвЂљР С•Р С РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ Р С”Р В°Р С” Р С•Р В±РЎвЂ№РЎвЂЎР Р…Р С•.
                AppLog.i(
                    TAG,
                    "Р В РЎС“РЎвЂЎР Р…Р С•Р в„– РЎР‚Р ВµР В¶Р С‘Р С: ${AutopilotStore.manualPreset() ?: "Р С—РЎР‚Р ВµРЎРѓР ВµРЎвЂљ"} РІР‚вЂќ " +
                        "Р В°Р Р†РЎвЂљР С•-РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ Р С•РЎвЂљР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р В°"
                )
            } else {
                startAutoRotator()
            }
        } catch (t: Throwable) {
            val base = t.message ?: t.javaClass.simpleName
            // Р вЂўРЎРѓР В»Р С‘ РЎР‚РЎРЏР Т‘Р С•Р С РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ РЎвЂЎРЎС“Р В¶Р С•Р в„– VPN, Р В±Р С•Р В»РЎРЉРЎв‚¬Р С‘Р Р…РЎРѓРЎвЂљР Р†Р С• РЎРѓР В±Р С•Р ВµР Р† Р С•Р В±РЎР‰РЎРЏРЎРѓР Р…РЎРЏР ВµРЎвЂљРЎРѓРЎРЏ
            // Р С‘Р СР ВµР Р…Р Р…Р С• Р С‘Р С РІР‚вЂќ Р Т‘Р С•Р В±Р В°Р Р†Р В»РЎРЏР ВµР С Р С—Р С•Р Т‘РЎРѓР С”Р В°Р В·Р С”РЎС“ Р С—РЎР‚РЎРЏР СР С• Р Р† РЎРѓР С•Р С•Р В±РЎвЂ°Р ВµР Р…Р С‘Р Вµ Р С•Р В± Р С•РЎв‚¬Р С‘Р В±Р С”Р Вµ.
            val conflict = VpnConflict.check(this)
            val message = if (conflict.detected) {
                base + "\n" + VpnConflict.describe(this, conflict)
            } else {
                base
            }
            AppLog.e(TAG, "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р В·Р В°Р С—РЎС“РЎРѓРЎвЂљР С‘РЎвЂљРЎРЉ Р Т‘Р Р†Р С‘Р В¶Р С•Р С”: $message", t)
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
     * Р вЂњР С•РЎвЂљР С•Р Р†Р С‘РЎвЂљ SOCKS-Р С—Р С•РЎР‚РЎвЂљ Р Р…Р В° РЎРѓР ВµРЎРѓРЎРѓР С‘РЎР‹: РЎС“Р В±Р С‘РЎР‚Р В°Р ВµРЎвЂљ Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘Р Вµ ciadpi Р С‘ Р Р†РЎвЂ№Р В±Р С‘РЎР‚Р В°Р ВµРЎвЂљ
     * РЎРѓР Р†Р С•Р В±Р С•Р Т‘Р Р…РЎвЂ№Р в„– Р С—Р С•РЎР‚РЎвЂљ (1080, Р ВµРЎРѓР В»Р С‘ Р С•Р Р… РЎРѓР Р†Р С•Р В±Р С•Р Т‘Р ВµР Р…).
     *
     * Р СџР С•РЎР‚РЎвЂљ РЎвЂћР С‘Р С”РЎРѓР С‘РЎР‚РЎС“Р ВµРЎвЂљРЎРѓРЎРЏ Р Р† [EngineConfig] Р Т‘Р С• Р В·Р В°Р С—РЎС“РЎРѓР С”Р В° ciadpi, Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“
     * Р В°РЎР‚Р С–РЎС“Р СР ВµР Р…РЎвЂљРЎвЂ№ `-p`, Р С”Р С•Р Р…РЎвЂћР С‘Р С– hev Р С‘ Р Р†РЎРѓР Вµ TLS-Р С—РЎР‚Р С•Р В±РЎвЂ№ Р С‘РЎРѓР С—Р С•Р В»РЎРЉР В·РЎС“РЎР‹РЎвЂљ Р С•Р Т‘Р Р…Р С• Р В·Р Р…Р В°РЎвЂЎР ВµР Р…Р С‘Р Вµ.
     */
    private fun prepareSocksPort() {
        try {
            val stale = StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            if (stale > 0) {
                AppLog.w(TAG, "Р СџР ВµРЎР‚Р ВµР Т‘ РЎРѓРЎвЂљР В°РЎР‚РЎвЂљР С•Р С Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р ВµР Р…Р С• Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘РЎвЂ¦ ciadpi: $stale")
            }
        } catch (t: Throwable) {
            // Р СњР Вµ Р С”РЎР‚Р С‘РЎвЂљР С‘РЎвЂЎР Р…Р С•: Р ВµРЎРѓР В»Р С‘ /proc Р Р…Р ВµР Т‘Р С•РЎРѓРЎвЂљРЎС“Р С—Р ВµР Р…, Р С—РЎР‚Р С•РЎРѓРЎвЂљР С• РЎРѓРЎвЂљР В°РЎР‚РЎвЂљРЎС“Р ВµР С Р С”Р В°Р С” РЎР‚Р В°Р Р…РЎРЉРЎв‚¬Р Вµ.
            AppLog.w(TAG, "Р СџР С•Р С‘РЎРѓР С” Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘РЎвЂ¦ ciadpi Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»РЎРѓРЎРЏ: ${t.message}")
        }

        val port = PortPicker.pickSocksPort(
            EngineConfig.SOCKS_HOST,
            EngineConfig.DEFAULT_SOCKS_PORT
        )
        if (port <= 0) {
            throw EngineException(
                "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—Р С•Р Т‘Р С•Р В±РЎР‚Р В°РЎвЂљРЎРЉ РЎРѓР Р†Р С•Р В±Р С•Р Т‘Р Р…РЎвЂ№Р в„– Р В»Р С•Р С”Р В°Р В»РЎРЉР Р…РЎвЂ№Р в„– Р С—Р С•РЎР‚РЎвЂљ Р Т‘Р В»РЎРЏ SOCKS5. " +
                    "Р вЂ”Р В°Р С”РЎР‚Р С•Р в„–РЎвЂљР Вµ Р Т‘РЎР‚РЎС“Р С–Р С‘Р Вµ Р С”Р С•Р С—Р С‘Р С‘ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ Р С‘ Р С—Р С•Р С—РЎР‚Р С•Р В±РЎС“Р в„–РЎвЂљР Вµ РЎРѓР Р…Р С•Р Р†Р В°."
            )
        }

        if (port != EngineConfig.DEFAULT_SOCKS_PORT) {
            AppLog.w(
                TAG,
                "Р СџР С•РЎР‚РЎвЂљ ${EngineConfig.DEFAULT_SOCKS_PORT} Р В·Р В°Р Р…РЎРЏРЎвЂљ РІР‚вЂќ Р С‘РЎРѓР С—Р С•Р В»РЎРЉР В·РЎС“РЎР‹ $port " +
                    "(ciadpi, hev Р С‘ Р С—РЎР‚Р С•Р В±РЎвЂ№ Р С—Р ВµРЎР‚Р ВµР С”Р В»РЎР‹РЎвЂЎР ВµР Р…РЎвЂ№ Р Р…Р В° Р Р…Р ВµР С–Р С•)"
            )
        }
        EngineConfig.useSocksPort(port)
        AppLog.i(TAG, "SOCKS5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}")
    }

    /**
     * UDP Р Р…Р Вµ Р В·Р В°Р С—РЎР‚Р ВµРЎвЂ°Р В°Р ВµР С: РЎРѓ Р С•РЎвЂљР С”Р В»РЎР‹РЎвЂЎРЎвЂР Р…Р Р…РЎвЂ№Р С mapdns DNS РЎС“РЎвЂ¦Р С•Р Т‘Р С‘РЎвЂљ Р Р…Р В° Р С—РЎС“Р В±Р В»Р С‘РЎвЂЎР Р…РЎвЂ№Р Вµ
     * РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚РЎвЂ№ Р С—Р С• UDP, Р В° -U Р ВµР С–Р С• Р В±РЎвЂ№ РЎС“Р В±Р С‘Р В». Р СџРЎР‚Р С•Р В±Р В»Р ВµР СР В° Р Р†Р С‘Р Т‘Р ВµР С• Р С•Р С”Р В°Р В·Р В°Р В»Р В°РЎРѓРЎРЉ Р Р†
     * fake-IP mapdns (198.18.x.x), Р В° Р Р…Р Вµ Р Р† QUIC.
     */
    private fun denyUdpFor(strategy: EngineConfig.Strategy): Boolean = false

    /** Р РЋР С•РЎвЂ¦РЎР‚Р В°Р Р…РЎвЂР Р…Р Р…РЎвЂ№Р в„– Р Р†РЎвЂ№Р В±Р С•РЎР‚ Р Т‘Р В»РЎРЏ UI: РЎР‚РЎС“РЎвЂЎР Р…Р С•Р в„– Р С—РЎР‚Р ВµРЎРѓР ВµРЎвЂљ, Autopilot #N Р С‘Р В»Р С‘ Р В±Р В°Р В·Р С•Р Р†Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ. */
    private fun storedPresetLabel(): String {
        AutopilotStore.manualPreset()?.let { return it }
        return AutopilotStore.forcedStrategy() ?: EngineConfig.strategies().first().name
    }

    private fun isCellularNetwork(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        // Р вЂўРЎРѓР В»Р С‘ VPN РЎС“Р В¶Р Вµ Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљ, activeNetwork РІР‚вЂќ РЎРЊРЎвЂљР С• Р Р…Р В°РЎв‚¬ TUN РЎРѓ TRANSPORT_VPN.
        // Р СџР С•РЎРЊРЎвЂљР С•Р СРЎС“ РЎРѓР Р…Р В°РЎвЂЎР В°Р В»Р В° РЎРѓР СР С•РЎвЂљРЎР‚Р С‘Р С underlyingNetworks.
        // Р вЂ™РЎвЂ№Р В·РЎвЂ№Р Р†Р В°Р ВµРЎвЂљРЎРѓРЎРЏ Р Т‘Р С• establish(), Р С”Р С•Р С–Р Т‘Р В° activeNetwork РІР‚вЂќ Р ВµРЎвЂ°РЎвЂ РЎРѓР С•РЎвЂљР С•Р Р†Р В°РЎРЏ РЎРѓР ВµРЎвЂљРЎРЉ.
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
                    ProbeResult.fail(ProbeFailure.IO, "ciadpi Р Р…Р Вµ Р В·Р В°Р С—РЎС“РЎвЂ°Р ВµР Р…")
                } else if (host == "pbs.twimg.com") {
                    // Р СљР ВµР Т‘Р С‘Р В° X: Р С”Р В°РЎвЂЎР В°Р ВµР С РЎР‚Р ВµР В°Р В»РЎРЉР Р…РЎС“РЎР‹ РЎРѓРЎвЂљР В°РЎвЂљР С‘Р С”РЎС“ abs.twimg.com, Р В° Р Р…Р Вµ
                    // Р С”Р С•РЎР‚Р ВµР Р…РЎРЉ pbs.twimg.com (РЎвЂљР С•РЎвЂљ Р С•РЎвЂљР Т‘Р В°РЎвЂРЎвЂљ HTTP 400 Р С‘ Р’В«OKР’В» Р Т‘Р В°Р В¶Р Вµ
                    // Р С”Р С•Р С–Р Т‘Р В° Р С”Р В°РЎР‚РЎвЂљР С‘Р Р…Р С”Р С‘ Р Р…Р Вµ Р С–РЎР‚РЎС“Р В·РЎРЏРЎвЂљРЎРѓРЎРЏ). Р вЂќР С•Р СР ВµР Р… Р С—Р ВµРЎР‚Р ВµР Т‘Р В°РЎвЂР С Р Р† SOCKS,
                    // РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С‘РЎвЂљРЎРЉ Р С‘Р СР ВµР Р…Р Р…Р С• per-host Р С–РЎР‚РЎС“Р С—Р С—РЎС“ xm.
                    proxy.probeHttpsHostname(
                        "abs.twimg.com", 443, 6_000, "/favicons/twitter.ico"
                    )
                } else if (host == "discord.com") {
                    // Discord: HTTP /api/v9/gateway Р С•РЎвЂљР Т‘Р В°РЎвЂРЎвЂљ 403/429 Р В·Р В°
                    // Cloudflare Р Т‘Р В°Р В¶Р Вµ Р С—РЎР‚Р С‘ Р В¶Р С‘Р Р†Р С•Р С Discord Р С‘ Р Т‘Р В°РЎвЂРЎвЂљ Р В»Р С•Р В¶Р Р…РЎвЂ№Р в„– FAIL,
                    // Р С‘Р В·-Р В·Р В° Р С”Р С•РЎвЂљР С•РЎР‚Р С•Р С–Р С• Р С”Р В°Р Р…Р В°РЎР‚Р ВµР в„–Р С”Р В° Р В·РЎР‚РЎРЏ Р С”РЎР‚РЎС“РЎвЂљР С‘Р В»Р В° dc. Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµР С TLS
                    // Р С‘, Р С”Р В°Р С” Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ, Р С—РЎР‚Р С•Р В±РЎС“Р ВµР С gateway.discord.gg.
                    val main = proxy.probeTlsHostname("discord.com", 443, 6_000)
                    if (main.ok) {
                        main
                    } else {
                        proxy.probeTlsHostname("gateway.discord.gg", 443, 6_000)
                    }
                } else if (isXHost(host)) {
                    /*
                     * X Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµР С Р Т‘Р В°Р Р…Р Р…РЎвЂ№Р СР С‘, Р В° Р Р…Р Вµ РЎР‚РЎС“Р С”Р С•Р С—Р С•Р В¶Р В°РЎвЂљР С‘Р ВµР С: Р Р† Р В»Р С•Р С–Р В°РЎвЂ¦ 0.6.2
                     * Р С‘ api.x.com, Р С‘ Р СР ВµР Т‘Р С‘Р В° Р С•РЎвЂљР Т‘Р В°Р Р†Р В°Р В»Р С‘ РЎвЂљР С•Р В»РЎРЉР С”Р С• РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚Р Р…РЎвЂ№Р в„– Р С—Р С•Р В»РЎвЂРЎвЂљ
                     * TLS (~340-530 Р В±Р В°Р в„–РЎвЂљ) Р С‘ Р В·Р В°Р С”РЎР‚РЎвЂ№Р Р†Р В°Р В»Р С‘РЎРѓРЎРЉ, Р Р…Р С• startHandshake()
                     * Р С—РЎР‚Р С‘ РЎРЊРЎвЂљР С•Р С Р С—РЎР‚Р С•РЎвЂ¦Р С•Р Т‘Р С‘Р В» Р С‘ РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘Р С‘ Р Р…Р Вµ Р В±РЎвЂ№Р В»Р С•.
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
                    AppLog.w(TAG, "Р В Р С•РЎвЂљР В°РЎвЂљР С•РЎР‚: executor Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…: ${e.message}")
                }
            }
        ).also { it.start() }
    }

    private fun stopAutoRotator() {
        autoRotator?.stop()
        autoRotator = null
    }

    /**
     * Р ТђР С•РЎРѓРЎвЂљРЎвЂ№ X/Twitter, Р Т‘Р В»РЎРЏ Р С”Р С•РЎвЂљР С•РЎР‚РЎвЂ№РЎвЂ¦ Р С”Р В°Р Р…Р В°РЎР‚Р ВµР в„–Р С”Р В° Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµРЎвЂљ РЎР‚Р ВµР В°Р В»РЎРЉР Р…РЎвЂ№Р Вµ Р Т‘Р В°Р Р…Р Р…РЎвЂ№Р Вµ
     * (HTTP-Р С•РЎвЂљР Р†Р ВµРЎвЂљ), Р В° Р Р…Р Вµ РЎвЂљР С•Р В»РЎРЉР С”Р С• TLS-РЎР‚РЎС“Р С”Р С•Р С—Р С•Р В¶Р В°РЎвЂљР С‘Р Вµ.
     */
    private fun isXHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower.endsWith("x.com") ||
            lower.endsWith("twitter.com") ||
            lower.endsWith("t.co") ||
            lower.endsWith("twimg.com")
    }

    /**
     * Р СџР ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎРѓР С”Р В°Р ВµРЎвЂљ РЎвЂљР С•Р В»РЎРЉР С”Р С• ciadpi, Р Р…Р Вµ РЎвЂљРЎР‚Р С•Р С–Р В°РЎРЏ TUN/hev.
     *
     * Р В­РЎвЂљР С• Р С—Р С•Р В·Р Р†Р С•Р В»РЎРЏР ВµРЎвЂљ РЎРѓР СР ВµР Р…Р С‘РЎвЂљРЎРЉ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎР‹ Р В±Р ВµР В· Р С—Р ВµРЎР‚Р ВµРЎРѓР С•Р В·Р Т‘Р В°Р Р…Р С‘РЎРЏ VPN: hev Р С•РЎРѓРЎвЂљР В°РЎвЂРЎвЂљРЎРѓРЎРЏ
     * Р Р…Р В° Р СР ВµРЎРѓРЎвЂљР Вµ, Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ Р С—Р ВµРЎР‚Р ВµР С—Р С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР В°РЎР‹РЎвЂљРЎРѓРЎРЏ Р С” Р Р…Р С•Р Р†Р С•Р СРЎС“ SOCKS-Р С—Р С•РЎР‚РЎвЂљРЎС“.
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
                AppLog.w(TAG, "Р В Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ: Р С•РЎв‚¬Р С‘Р В±Р С”Р В° Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р С‘ ciadpi: ${t.message}")
            }
            byeDpi = null
            // Р вЂўРЎРѓР В»Р С‘ destroyForcibly Р Р…Р Вµ РЎС“РЎРѓР С—Р ВµР В», Р С—РЎР‚Р С•РЎвЂ Р ВµРЎРѓРЎРѓ Р СР С•Р С– Р С•РЎРѓРЎвЂљР В°РЎвЂљРЎРЉРЎРѓРЎРЏ Р С‘ Р Т‘Р ВµРЎР‚Р В¶Р В°РЎвЂљРЎРЉ
            // SOCKS-Р С—Р С•РЎР‚РЎвЂљ. Р СћР С•Р С–Р Т‘Р В° РЎРѓР В»Р ВµР Т‘РЎС“РЎР‹РЎвЂ°Р С‘Р в„– ciadpi РЎС“Р С—Р В°Р В» Р В±РЎвЂ№ РЎРѓ code=255.
            try {
                StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            } catch (t: Throwable) {
                AppLog.w(TAG, "Р В Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ: РЎС“Р В±Р С•РЎР‚Р С”Р В° Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘РЎвЂ¦ ciadpi Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»Р В°РЎРѓРЎРЉ: ${t.message}")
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
            onEngineFailed("ciadpi Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ РЎРѓР В°Р С (code=$code)")
        }

        return try {
            proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFake, denyUdp = denyUdpFor(strategy)))
            if (!proxy.awaitSocksReady(6_000)) {
                AppLog.w(
                    TAG,
                    "Р В Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ: ${strategy.name} Р Р…Р Вµ Р С•РЎвЂљР С”РЎР‚РЎвЂ№Р В» SOCKS-Р С—Р С•РЎР‚РЎвЂљ РІР‚вЂќ ${proxy.failureSummary()}"
                )
                proxy.stop()
                false
            } else {
                byeDpi = proxy
                AppLog.i(TAG, "Р В Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ: ciadpi Р С—Р ВµРЎР‚Р ВµР В·Р В°Р С—РЎС“РЎвЂ°Р ВµР Р… РЎРѓР С• РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘Р ВµР в„– ${strategy.name}")
                true
            }
        } catch (t: Throwable) {
            AppLog.e(TAG, "Р В Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ: Р С•РЎв‚¬Р С‘Р В±Р С”Р В° Р В·Р В°Р С—РЎС“РЎРѓР С”Р В° ${strategy.name}: ${t.message}", t)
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
            // Р вЂ™Р С• Р Р†РЎР‚Р ВµР СРЎРЏ Р Т‘Р С‘Р В°Р С–Р Р…Р С•РЎРѓРЎвЂљР С‘Р С”Р С‘ Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљР В° Р В¶Р С‘Р Р†Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ Р Т‘Р С•Р В»Р В¶Р Р…Р В° Р В±РЎвЂ№РЎвЂљРЎРЉ
            // Р Р…Р ВµР С‘Р В·Р СР ВµР Р…Р Р…Р С•Р в„–: Р С‘Р Р…Р В°РЎвЂЎР Вµ РЎвЂљР В°Р В±Р В»Р С‘РЎвЂ Р В° Р С‘ Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С”Р В° Р СР ВµРЎР‚РЎРЏРЎР‹РЎвЂљРЎРѓРЎРЏ Р Р…Р В° РЎР‚Р В°Р В·Р Р…РЎвЂ№РЎвЂ¦
            // РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏРЎвЂ¦, Р В° restartByeDpi РЎС“Р В±Р С‘Р Р†Р В°Р ВµРЎвЂљ Р Р†РЎР‚Р ВµР СР ВµР Р…Р Р…РЎвЂ№Р в„– ciadpi.
            AppLog.i(TAG, "Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ: Р С‘Р Т‘РЎвЂРЎвЂљ Р Т‘Р С‘Р В°Р С–Р Р…Р С•РЎРѓРЎвЂљР С‘Р С”Р В°, РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ $key Р С•РЎвЂљР В»Р С•Р В¶Р ВµР Р…Р В°")
            return
        }

        rotateInProgress = true
        try {
            val current = activeStrategy ?: return
            if (current.name == "AUTOPILOT_CUSTOM") {
                // Р С™Р В°РЎРѓРЎвЂљР С•Р СР Р…РЎС“РЎР‹ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎР‹ Р Р†РЎвЂ№Р В±РЎР‚Р В°Р В» Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ Р С—Р С•РЎРѓР В»Р Вµ РЎР‚Р ВµР В°Р В»РЎРЉР Р…РЎвЂ№РЎвЂ¦
                // Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С•Р С”. Р С’Р Р†РЎвЂљР С•-РЎР‚Р С•РЎвЂљР В°РЎвЂ Р С‘РЎРЏ Р Р…Р Вµ Р Т‘Р С•Р В»Р В¶Р Р…Р В° Р С—Р С•Р Т‘Р СР ВµР Р…РЎРЏРЎвЂљРЎРЉ Р ВµРЎвЂ Р С•Р В±РЎР‚Р В°РЎвЂљР Р…Р С•
                // Р Р…Р В° PER_HOST_YT: Р С‘Р Р…Р В°РЎвЂЎР Вµ Р Р† Р С–Р В»Р В°Р Р†Р Р…Р С•Р С Р СР ВµР Р…РЎР‹ РЎРѓР Р…Р С•Р Р†Р В° Р С—Р С•РЎРЏР Р†Р В»РЎРЏР ВµРЎвЂљРЎРѓРЎРЏ
                // РЎРѓРЎвЂљР В°РЎР‚РЎвЂ№Р в„– Р С—РЎР‚Р ВµРЎРѓР ВµРЎвЂљ, РЎвЂ¦Р С•РЎвЂљРЎРЏ Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ РЎС“Р В¶Р Вµ Р Р†РЎРѓРЎвЂ Р С—РЎР‚Р С•Р Р†Р ВµРЎР‚Р С‘Р В».
                AppLog.i(TAG, "Р С’Р Р†РЎвЂљР С•Р С—Р С‘Р В»Р С•РЎвЂљ: Р С”Р В°РЎРѓРЎвЂљР С•Р СР Р…Р В°РЎРЏ РЎРѓРЎвЂљРЎР‚Р В°РЎвЂљР ВµР С–Р С‘РЎРЏ Р Р…Р Вµ РЎР‚Р С•РЎвЂљР С‘РЎР‚РЎС“Р ВµРЎвЂљРЎРѓРЎРЏ Р В°Р Р†РЎвЂљР С•Р СР В°РЎвЂљР С‘РЎвЂЎР ВµРЎРѓР С”Р С‘")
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
                AppLog.i(TAG, "AUTO $key: Р С—Р ВµРЎР‚Р ВµР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р Р…Р В° Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ $nextIndex")
            } else {
                AppLog.e(TAG, "AUTO $key: Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ $nextIndex Р Р…Р Вµ Р В·Р В°Р С—РЎС“РЎРѓРЎвЂљР С‘Р В»РЎРѓРЎРЏ, Р Р†Р С•Р В·Р Р†РЎР‚Р В°РЎвЂ°Р В°Р ВµР С РЎвЂљР ВµР С”РЎС“РЎвЂ°Р С‘Р в„–")
                if (restartByeDpi(current, stopExisting = false)) {
                    activeStrategy = current
                    VpnRuntime.update {
                        it.copy(
                            presetName = current.name,
                            lastEvent = "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—РЎР‚Р С‘Р СР ВµР Р…Р С‘РЎвЂљРЎРЉ Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ $nextIndex РІР‚вЂќ Р С•РЎРѓРЎвЂљР В°Р В»РЎРѓРЎРЏ ${current.name}"
                        )
                    }
                    updateNotification()
                } else {
                    onEngineFailed("AUTO: Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљРЎРЉ Р Р…Р С‘ Р Р…Р С•Р Р†РЎвЂ№Р в„–, Р Р…Р С‘ РЎвЂљР ВµР С”РЎС“РЎвЂ°Р С‘Р в„– Р Р†Р В°РЎР‚Р С‘Р В°Р Р…РЎвЂљ")
                }
            }
        } finally {
            rotateInProgress = false
        }
    }

    /**
     * Р С™Р С•Р С—Р С‘РЎР‚РЎС“Р ВµРЎвЂљ QUIC Initial Р С‘Р В· assets Р Р† filesDir: ciadpi Р С—РЎР‚Р С‘Р Р…Р С‘Р СР В°Р ВµРЎвЂљ -l РЎвЂљР С•Р В»РЎРЉР С”Р С•
     * Р С—РЎС“РЎвЂљРЎРЉ Р С” РЎвЂћР В°Р в„–Р В»РЎС“. Р В­РЎвЂљР С• Р Р…РЎС“Р В¶Р Р…Р С• Р Т‘Р В»РЎРЏ UDP-only Р С–РЎР‚РЎС“Р С—Р С—РЎвЂ№ PER_HOST_YT.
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
                AppLog.i(TAG, "QUIC fake Р С–Р С•РЎвЂљР С•Р Р†: ${out.length()} Р В±Р В°Р в„–РЎвЂљ")
                out.absolutePath
            } else {
                AppLog.w(TAG, "QUIC fake Р С—РЎС“РЎРѓРЎвЂљР С•Р в„–; UDP-Р С–РЎР‚РЎС“Р С—Р С—Р В° Р С•РЎвЂљР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р В°")
                null
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "QUIC fake Р Р…Р ВµР Т‘Р С•РЎРѓРЎвЂљРЎС“Р С—Р ВµР Р…: ${e.message}")
            null
        }
    }

    private fun establishTunnel(): ParcelFileDescriptor {
        val foreignVpn = activeVpnTransports()
        if (foreignVpn.isNotEmpty()) {
            AppLog.w(
                TAG,
                "Р С’Р С”РЎвЂљР С‘Р Р†Р ВµР Р… Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– VPN-РЎвЂљРЎР‚Р В°Р Р…РЎРѓР С—Р С•РЎР‚РЎвЂљ: ${foreignVpn.joinToString()}. " +
                    "Р С›Р Р… Р СР С•Р В¶Р ВµРЎвЂљ Р С—Р С•Р СР ВµРЎв‚¬Р В°РЎвЂљРЎРЉ establish()"
            )
        }

        for (attempt in 1..ESTABLISH_ATTEMPTS) {
            if (stopping) throw EngineException("Р РЋР С•Р В·Р Т‘Р В°Р Р…Р С‘Р Вµ TUN Р С—РЎР‚Р ВµРЎР‚Р Р†Р В°Р Р…Р С• Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р С•Р в„– VPN")

            val pfd = createTunnel()
            if (pfd != null) {
                if (attempt > 1) {
                    AppLog.i(TAG, "establish() РЎС“Р Т‘Р В°Р В»РЎРѓРЎРЏ РЎРѓ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р С‘ $attempt")
                }
                return pfd
            }

            AppLog.w(TAG, "establish() Р Р†Р ВµРЎР‚Р Р…РЎС“Р В» null (Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р В° $attempt Р С‘Р В· $ESTABLISH_ATTEMPTS)")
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
     * Р РЋР С•Р В·Р Т‘Р В°РЎвЂРЎвЂљ Р Р…Р С•Р Р†РЎвЂ№Р в„– Builder Р С‘ Р С—РЎвЂ№РЎвЂљР В°Р ВµРЎвЂљРЎРѓРЎРЏ Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљРЎРЉ TUN.
     *
     * Builder РЎРѓР С•Р В·Р Т‘Р В°РЎвЂРЎвЂљРЎРѓРЎРЏ Р В·Р В°Р Р…Р С•Р Р†Р С• Р Р…Р В° Р С”Р В°Р В¶Р Т‘РЎС“РЎР‹ Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”РЎС“: Р С—Р С•Р Р†РЎвЂљР С•РЎР‚Р Р…РЎвЂ№Р в„– establish()
     * Р Р…Р В° РЎвЂљР С•Р С Р В¶Р Вµ Р С•Р В±РЎР‰Р ВµР С”РЎвЂљР Вµ Р С—Р С•РЎРѓР В»Р Вµ null Р Р…Р Вµ Р С–Р В°РЎР‚Р В°Р Р…РЎвЂљР С‘РЎР‚Р С•Р Р†Р В°Р Р…, Р В° Р С—Р С•Р Р†РЎвЂљР С•РЎР‚Р Р…Р С•Р Вµ Р Т‘Р С•Р В±Р В°Р Р†Р В»Р ВµР Р…Р С‘Р Вµ
     * Р СР В°РЎР‚РЎв‚¬РЎР‚РЎС“РЎвЂљР С•Р Р† Р Р…Р В° РЎвЂљР С•Р С Р В¶Р Вµ Builder Р Р…Р Вµ Р Т‘Р В°РЎвЂРЎвЂљ Р С—РЎР‚Р ВµР Т‘РЎРѓР С”Р В°Р В·РЎС“Р ВµР СР С•Р С–Р С• РЎР‚Р ВµР В·РЎС“Р В»РЎРЉРЎвЂљР В°РЎвЂљР В°.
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
             * Р’В«Р вЂ™Р Р…РЎС“РЎвЂљРЎР‚Р ВµР Р…Р Р…Р С‘Р в„–Р’В» DNS mapdns: Р С•Р Р… Р С•РЎвЂљР Р†Р ВµРЎвЂЎР В°Р ВµРЎвЂљ Р В·Р В° Р С‘Р С–РЎР‚Р С•Р Р†РЎвЂ№Р Вµ РЎвЂ¦Р С•РЎРѓРЎвЂљРЎвЂ№
             * Supercell РЎР‚Р ВµР В°Р В»РЎРЉР Р…РЎвЂ№Р СР С‘ Р В°Р Т‘РЎР‚Р ВµРЎРѓР В°Р СР С‘ Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Null's Proxy, Р В°
             * Р С•РЎРѓРЎвЂљР В°Р В»РЎРЉР Р…РЎвЂ№Р С Р С‘Р СР ВµР Р…Р В°Р С Р Р†РЎвЂ№Р Т‘Р В°РЎвЂРЎвЂљ fake-IP, Р С”Р С•РЎвЂљР С•РЎР‚РЎвЂ№Р в„– hev Р С—РЎР‚Р ВµР Р†РЎР‚Р В°РЎвЂ°Р В°Р ВµРЎвЂљ
             * Р С•Р В±РЎР‚Р В°РЎвЂљР Р…Р С• Р Р† Р С‘Р СРЎРЏ Р С—РЎР‚Р С‘ РЎРѓР С•Р ВµР Т‘Р С‘Р Р…Р ВµР Р…Р С‘Р С‘.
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

        // addDisallowedApplication(packageName) РІР‚вЂќ Р С”РЎР‚Р С‘РЎвЂљР С‘РЎвЂЎР Р…Р С•: Р В±Р ВµР В· Р Р…Р ВµР С–Р С• Р С‘РЎРѓРЎвЂ¦Р С•Р Т‘РЎРЏРЎвЂ°Р С‘Р Вµ
        // РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№ hev Р С‘ ciadpi Р С—Р С•Р С—Р В°Р Т‘РЎС“РЎвЂљ Р Р† РЎРѓР С•Р В±РЎРѓРЎвЂљР Р†Р ВµР Р…Р Р…РЎвЂ№Р в„– TUN Р С‘ Р С—Р С•Р В»РЎС“РЎвЂЎР С‘РЎвЂљРЎРѓРЎРЏ Р С—Р ВµРЎвЂљР В»РЎРЏ.
        applyPerAppRules(builder)

        return builder.establish()
    }

    /**
     * Р С’Р С”РЎвЂљР С‘Р Р†Р Р…РЎвЂ№Р Вµ VPN-РЎвЂљРЎР‚Р В°Р Р…РЎРѓР С—Р С•РЎР‚РЎвЂљРЎвЂ№, Р С”РЎР‚Р С•Р СР Вµ Р Р…Р В°РЎв‚¬Р ВµР С–Р С• РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЏ. Р вЂ™РЎвЂ№Р В·РЎвЂ№Р Р†Р В°Р ВµРЎвЂљРЎРѓРЎРЏ Р Т‘Р С•
     * establish(), Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“ Р Р† РЎРѓР С—Р С‘РЎРѓР С”Р Вµ РІР‚вЂќ РЎвЂљР С•Р В»РЎРЉР С”Р С• РЎвЂЎРЎС“Р В¶Р С‘Р Вµ VPN Р С‘Р В»Р С‘ Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘Р в„–
     * РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ Р С—РЎР‚Р ВµР Т‘РЎвЂ№Р Т‘РЎС“РЎвЂ°Р ВµР С–Р С• Р В·Р В°Р С—РЎС“РЎРѓР С”Р В° РЎРЊРЎвЂљР С•Р С–Р С• Р В¶Р Вµ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ.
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
            AppLog.w(TAG, "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—Р ВµРЎР‚Р ВµРЎвЂЎР С‘РЎРѓР В»Р С‘РЎвЂљРЎРЉ VPN-РЎРѓР ВµРЎвЂљР С‘: ${t.message}")
            emptyList()
        }
    }

    /**
     * Р С›Р В±РЎР‰РЎРЏРЎРѓР Р…РЎРЏР ВµРЎвЂљ Р С—Р С•Р В»РЎРЉР В·Р С•Р Р†Р В°РЎвЂљР ВµР В»РЎР‹, РЎвЂЎРЎвЂљР С• Р С‘Р СР ВµР Р…Р Р…Р С• Р С—Р С•Р СР ВµРЎв‚¬Р В°Р В»Р С• Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљРЎРЉ TUN.
     *
     * Р В Р В°Р Р…РЎРЉРЎв‚¬Р Вµ Р Р† РЎРЊРЎвЂљР С•Р в„– РЎРѓР С‘РЎвЂљРЎС“Р В°РЎвЂ Р С‘Р С‘ Р В±РЎвЂ№Р В» РЎвЂљР С•Р В»РЎРЉР С”Р С• РЎвЂљР ВµР С”РЎРѓРЎвЂљ Р’В«establish() Р Р†Р ВµРЎР‚Р Р…РЎС“Р В» nullР’В»,
     * Р С—Р С• Р С”Р С•РЎвЂљР С•РЎР‚Р С•Р СРЎС“ Р Р…Р ВµР В»РЎРЉР В·РЎРЏ Р С—Р С•Р Р…РЎРЏРЎвЂљРЎРЉ, РЎвЂЎРЎвЂљР С• Р Т‘Р ВµР В»Р В°РЎвЂљРЎРЉ.
     */
    private fun establishFailureMessage(foreignVpn: List<String>): String {
        val permissionLost = try {
            // null Р С•Р В·Р Р…Р В°РЎвЂЎР В°Р ВµРЎвЂљ, РЎвЂЎРЎвЂљР С• РЎР‚Р В°Р В·РЎР‚Р ВµРЎв‚¬Р ВµР Р…Р С‘Р Вµ РЎС“Р В¶Р Вµ Р Р†РЎвЂ№Р Т‘Р В°Р Р…Р С• (Р С‘Р В»Р С‘ Р Р…Р Вµ РЎвЂљРЎР‚Р ВµР В±РЎС“Р ВµРЎвЂљРЎРѓРЎРЏ).
            VpnService.prepare(this) != null
        } catch (_: Throwable) {
            false
        }

        // Р ВР СРЎРЏ Р Р†Р С‘Р Р…Р С•Р Р†Р Р…Р С‘Р С”Р В° (AdGuard Р С‘ РЎвЂљ. Р С—.) Р Р†Р В°Р В¶Р Р…Р ВµР Вµ, РЎвЂЎР ВµР С РЎРѓРЎвЂљРЎР‚Р С•Р С”Р В° network.toString().
        val conflict = VpnConflict.check(this)
        val culprit = VpnConflict.culprit(conflict)

        return buildString {
            append("Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С—Р С•Р Т‘Р Р…РЎРЏРЎвЂљРЎРЉ VPN: establish() Р Р†Р ВµРЎР‚Р Р…РЎС“Р В» null ")
            append("($ESTABLISH_ATTEMPTS Р С—Р С•Р С—РЎвЂ№РЎвЂљР С”Р С‘). ")
            when {
                permissionLost -> append(
                    "Р Р€ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ Р Р…Р ВµРЎвЂљ РЎР‚Р В°Р В·РЎР‚Р ВµРЎв‚¬Р ВµР Р…Р С‘РЎРЏ VPN РІР‚вЂќ Р С•Р Р…Р С• Р С•РЎвЂљР С•Р В·Р Р†Р В°Р Р…Р С• Р С‘Р В»Р С‘ РЎРѓР В±РЎР‚Р С•РЎв‚¬Р ВµР Р…Р С•. " +
                        "Р С›РЎвЂљР С”РЎР‚Р С•Р в„–РЎвЂљР Вµ ZapretByeDPI Р С‘ Р Р…Р В°Р В¶Р СР С‘РЎвЂљР Вµ Р’В«Р СџР С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР С‘РЎвЂљРЎРЉР’В», РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р Р†РЎвЂ№Р Т‘Р В°РЎвЂљРЎРЉ Р ВµР С–Р С• Р В·Р В°Р Р…Р С•Р Р†Р С•."
                )
                conflict.detected || foreignVpn.isNotEmpty() -> {
                    append(VpnConflict.blockedText(this@ZapretVpnService, conflict))
                    if (culprit == null && foreignVpn.isNotEmpty()) {
                        append(" Р С’Р С”РЎвЂљР С‘Р Р†Р Р…Р В°РЎРЏ VPN-РЎРѓР ВµРЎвЂљРЎРЉ: ")
                        append(foreignVpn.joinToString())
                        append('.')
                    }
                }
                else -> append(
                    "Р вЂ™Р С•Р В·Р СР С•Р В¶Р Р…РЎвЂ№Р Вµ Р С—РЎР‚Р С‘РЎвЂЎР С‘Р Р…РЎвЂ№: Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– Р В°Р С”РЎвЂљР С‘Р Р†Р Р…РЎвЂ№Р в„– VPN, Р В·Р В°Р Р†Р С‘РЎРѓРЎв‚¬Р С‘Р в„– РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ Р С—РЎР‚Р С•РЎв‚¬Р В»Р С•Р С–Р С• " +
                        "Р В·Р В°Р С—РЎС“РЎРѓР С”Р В° Р С‘Р В»Р С‘ Р С•РЎвЂљР С•Р В·Р Р†Р В°Р Р…Р Р…Р С•Р Вµ РЎР‚Р В°Р В·РЎР‚Р ВµРЎв‚¬Р ВµР Р…Р С‘Р Вµ. Р вЂ”Р В°Р С”РЎР‚Р С•Р в„–РЎвЂљР Вµ Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– VPN Р С‘ Р Р…Р В°Р В¶Р СР С‘РЎвЂљР Вµ " +
                        "Р’В«Р СџР С•Р Т‘Р С”Р В»РЎР‹РЎвЂЎР С‘РЎвЂљРЎРЉР’В» Р ВµРЎвЂ°РЎвЂ РЎР‚Р В°Р В·; Р ВµРЎРѓР В»Р С‘ Р Р…Р Вµ Р С—Р С•Р СР С•Р С–Р В°Р ВµРЎвЂљ РІР‚вЂќ Р С—Р ВµРЎР‚Р ВµР В·Р В°Р С–РЎР‚РЎС“Р В·Р С‘РЎвЂљР Вµ РЎвЂљР ВµР В»Р ВµРЎвЂћР С•Р Р…."
                )
            }
        }
    }

    /**
     * Per-App VPN:
     *   ALL    РІР‚вЂќ Р Р†РЎРѓР Вµ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ;
     *   ONLY   РІР‚вЂќ РЎвЂљР С•Р В»РЎРЉР С”Р С• Р Р†РЎвЂ№Р В±РЎР‚Р В°Р Р…Р Р…РЎвЂ№Р Вµ;
     *   EXCEPT РІР‚вЂќ Р Р†РЎРѓР Вµ, Р С”РЎР‚Р С•Р СР Вµ Р Р†РЎвЂ№Р В±РЎР‚Р В°Р Р…Р Р…РЎвЂ№РЎвЂ¦.
     *
     * Р С›Р В±РЎвЂ№РЎвЂЎР Р…Р С• РЎРѓР В°Р СР С• Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р С‘Р В· VPN (addDisallowedApplication),
     * Р С‘Р Р…Р В°РЎвЂЎР Вµ РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№ hev/ciadpi РЎС“Р в„–Р Т‘РЎС“РЎвЂљ Р Р† РЎРѓР С•Р В±РЎРѓРЎвЂљР Р†Р ВµР Р…Р Р…РЎвЂ№Р в„– TUN. Р СњР С• РЎС“ Telegram-Р С—РЎР‚Р С•Р С”РЎРѓР С‘
     * Р С•Р В±РЎР‚Р В°РЎвЂљР Р…Р В°РЎРЏ Р В·Р В°Р Т‘Р В°РЎвЂЎР В°: Р Р…Р В° Р В·Р В°Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†Р В°Р Р…Р Р…РЎвЂ№РЎвЂ¦ РЎРѓР ВµРЎвЂљРЎРЏРЎвЂ¦ Р ВµР С–Р С• РЎРѓР С•Р ВµР Т‘Р С‘Р Р…Р ВµР Р…Р С‘РЎРЏ Р С” Cloudflare
     * Р Т‘Р С•Р В»Р В¶Р Р…РЎвЂ№ Р С‘Р Т‘РЎвЂљР С‘ РЎвЂЎР ВµРЎР‚Р ВµР В· РЎвЂљР С•РЎвЂљ Р В¶Р Вµ Р С•Р В±РЎвЂ¦Р С•Р Т‘ DPI. Р СџР С•РЎРЊРЎвЂљР С•Р СРЎС“ Р С—РЎР‚Р С‘ Р Р†Р С”Р В»РЎР‹РЎвЂЎРЎвЂР Р…Р Р…Р С•Р в„– Р Р…Р В°РЎРѓРЎвЂљРЎР‚Р С•Р в„–Р С”Р Вµ
     * Р’В«Р С—РЎР‚Р С•Р С”РЎРѓР С‘ РЎвЂЎР ВµРЎР‚Р ВµР В· Р С•Р В±РЎвЂ¦Р С•Р Т‘Р’В» Р СРЎвЂ№ Р СњР вЂў Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР В°Р ВµР С РЎРѓР ВµР В±РЎРЏ, Р В° Р В·Р В°РЎвЂ°Р С‘РЎвЂ°Р В°Р ВµР С РЎС“РЎРЏР В·Р Р†Р С‘Р СРЎвЂ№Р Вµ РЎРѓР С•Р С”Р ВµРЎвЂљРЎвЂ№
     * РЎвЂЎР ВµРЎР‚Р ВµР В· protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ (ciadpi) РІР‚вЂќ Р С•Р Р… Р В·Р В°Р С—РЎС“РЎРѓР С”Р В°Р ВµРЎвЂљРЎРѓРЎРЏ РЎР‚Р В°Р Р…РЎРЉРЎв‚¬Р Вµ РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЏ.
     *
     * Р вЂўРЎРѓР В»Р С‘ protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ Р Р…Р Вµ Р С—Р С•Р Т‘Р Р…РЎРЏР В»РЎРѓРЎРЏ, Р Р†Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С‘Р Вµ РЎРѓР ВµР В±РЎРЏ Р Р† VPN Р Т‘Р В°Р В»Р С• Р В±РЎвЂ№ Р С—Р ВµРЎвЂљР В»РЎР‹,
     * Р С—Р С•РЎРЊРЎвЂљР С•Р СРЎС“ Р Р† РЎРЊРЎвЂљР С•Р С РЎРѓР В»РЎС“РЎвЂЎР В°Р Вµ Р С•РЎвЂљР С”Р В°РЎвЂљРЎвЂ№Р Р†Р В°Р ВµР СРЎРѓРЎРЏ Р С” Р С—РЎР‚Р ВµР В¶Р Р…Р ВµР СРЎС“ Р С—Р С•Р Р†Р ВµР Т‘Р ВµР Р…Р С‘РЎР‹.
     */
    private fun applyPerAppRules(builder: Builder) {
        val mode = AppRules.mode()
        val selected = AppRules.packages().filter { it != packageName }
        val viaBypassWanted = TelegramPrefs.viaBypass()
        val viaBypass = viaBypassWanted && protectServer != null && !forceExcludeSelf
        // Р ВР С–РЎР‚РЎвЂ№ Supercell Р Т‘Р С•Р В»Р В¶Р Р…РЎвЂ№ Р С•РЎРѓРЎвЂљР В°РЎвЂљРЎРЉРЎРѓРЎРЏ Р Р† VPN: Р С‘Р Р…Р В°РЎвЂЎР Вµ mapdns Р Р…Р Вµ РЎРѓР СР С•Р В¶Р ВµРЎвЂљ
        // Р С—Р С•Р Т‘Р СР ВµР Р…Р С‘РЎвЂљРЎРЉ Р С‘Р С Р В°Р Т‘РЎР‚Р ВµРЎРѓ Р С‘Р С–РЎР‚Р С•Р Р†Р С•Р С–Р С• РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚Р В° Р Р…Р В° Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Null's Proxy.
        val keepGames = SupercellDns.enabled()
        if (viaBypassWanted && !viaBypass) {
            AppLog.w(
                TAG,
                "Р СџРЎР‚Р С•Р С”РЎРѓР С‘ РЎвЂЎР ВµРЎР‚Р ВµР В· Р С•Р В±РЎвЂ¦Р С•Р Т‘ Р Р†Р С”Р В»РЎР‹РЎвЂЎРЎвЂР Р…, Р Р…Р С• protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚ Р Р…Р Вµ Р С–Р С•РЎвЂљР С•Р Р† РІР‚вЂќ " +
                    "Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р С•РЎРѓРЎвЂљР В°Р Р…Р ВµРЎвЂљРЎРѓРЎРЏ Р Р†Р Р…Р Вµ VPN (Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Р С—Р С•Р в„–Р Т‘РЎвЂРЎвЂљ Р Р…Р В°Р С—РЎР‚РЎРЏР СРЎС“РЎР‹)"
            )
        }
        if (viaBypass) {
            AppLog.i(
                TAG,
                "Р СџРЎР‚Р С•Р С”РЎРѓР С‘ РЎвЂЎР ВµРЎР‚Р ВµР В· Р С•Р В±РЎвЂ¦Р С•Р Т‘: ZapretByeDPI Р Р†Р С”Р В»РЎР‹РЎвЂЎРЎвЂР Р… Р Р† VPN, " +
                    "РЎРѓР С•Р ВµР Т‘Р С‘Р Р…Р ВµР Р…Р С‘РЎРЏ Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Р С—Р С•Р В»РЎС“РЎвЂЎР В°РЎвЂљ Р С•Р В±РЎвЂ¦Р С•Р Т‘ DPI"
            )
        }

        when (mode) {
            AppMode.ALL -> {
                if (viaBypass) {
                    AppLog.i(TAG, "Per-App: Р Р†РЎРѓР Вµ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ, Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°РЎРЏ Р С—РЎР‚Р С•Р С”РЎРѓР С‘")
                } else {
                    excludeSelf(builder)
                    AppLog.i(TAG, "Per-App: Р Р†РЎРѓР Вµ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ (Р С”РЎР‚Р С•Р СР Вµ РЎРѓР В°Р СР С•Р С–Р С• ZapretByeDPI)")
                }
            }

            AppMode.ONLY -> {
                if (selected.isEmpty()) {
                    AppLog.w(TAG, "Per-App ONLY: РЎРѓР С—Р С‘РЎРѓР С•Р С” Р С—РЎС“РЎРѓРЎвЂљ, Р С•РЎвЂљР С”Р В°РЎвЂљ Р Р† ALL")
                    if (!viaBypass) excludeSelf(builder)
                } else {
                    var added = 0
                    for (pkg in selected) {
                        try {
                            builder.addAllowedApplication(pkg)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: Р Р…Р ВµРЎвЂљ Р С—Р В°Р С”Р ВµРЎвЂљР В° $pkg")
                        }
                    }
                    if (keepGames) {
                        // Р вЂР ВµР В· Р С‘Р С–РЎР‚ Р Р† VPN DNS-Р С•Р В±РЎвЂ¦Р С•Р Т‘ Supercell Р Р…Р Вµ РЎРѓРЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ.
                        for (pkg in SupercellDns.PACKAGES) {
                            if (pkg in selected) continue
                            try {
                                builder.addAllowedApplication(pkg)
                                added++
                                AppLog.i(TAG, "Per-App ONLY: $pkg Р Т‘Р С•Р В±Р В°Р Р†Р В»Р ВµР Р… Р Т‘Р В»РЎРЏ DNS Supercell")
                            } catch (_: PackageManager.NameNotFoundException) {
                                // Р ВР С–РЎР‚Р В° Р Р…Р Вµ РЎС“РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…Р В° РІР‚вЂќ Р Р…Р С‘РЎвЂЎР ВµР С–Р С• РЎРѓРЎвЂљРЎР‚Р В°РЎв‚¬Р Р…Р С•Р С–Р С•.
                            }
                        }
                    }
                    if (viaBypass) {
                        // Р РЋР Р†Р С•Р в„– Р С—Р В°Р С”Р ВµРЎвЂљ РЎвЂљР С•Р В¶Р Вµ Р Т‘Р С•Р В»Р В¶Р ВµР Р… Р С—Р С•Р С—Р В°РЎРѓРЎвЂљРЎРЉ Р Р† allowed-list,
                        // Р С‘Р Р…Р В°РЎвЂЎР Вµ Р С—РЎР‚Р С•Р С”РЎРѓР С‘ Р Р…Р Вµ РЎС“Р Р†Р С‘Р Т‘Р С‘РЎвЂљ РЎвЂљРЎС“Р Р…Р Р…Р ВµР В»РЎРЉ.
                        try {
                            builder.addAllowedApplication(packageName)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р Т‘Р С•Р В±Р В°Р Р†Р С‘РЎвЂљРЎРЉ РЎРѓР Р†Р С•Р в„– Р С—Р В°Р С”Р ВµРЎвЂљ: ${e.message}")
                        }
                    }
                    if (added == 0) {
                        AppLog.w(TAG, "Per-App ONLY: Р Р…Р С‘ Р С•Р Т‘Р С‘Р Р… Р С—Р В°Р С”Р ВµРЎвЂљ Р Р…Р Вµ Р Т‘Р С•Р В±Р В°Р Р†Р В»Р ВµР Р…, Р С•РЎвЂљР С”Р В°РЎвЂљ Р Р† ALL")
                        if (!viaBypass) excludeSelf(builder)
                    } else {
                        AppLog.i(TAG, "Per-App ONLY: Р Р†Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р С—Р В°Р С”Р ВµРЎвЂљР С•Р Р† $added")
                    }
                }
            }

            AppMode.EXCEPT -> {
                if (!viaBypass) excludeSelf(builder)
                var added = 0
                for (pkg in selected) {
                    if (keepGames && pkg in SupercellDns.PACKAGES) {
                        // Р ВР С–РЎР‚РЎС“ Р Р…Р ВµР В»РЎРЉР В·РЎРЏ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР В°РЎвЂљРЎРЉ: Р С‘Р Р…Р В°РЎвЂЎР Вµ Р С•Р Р…Р В° Р Р…Р Вµ Р С—Р С•Р В»РЎС“РЎвЂЎР С‘РЎвЂљ
                        // Р С—Р С•Р Т‘Р СР ВµР Р…РЎвЂР Р…Р Р…РЎвЂ№Р в„– DNS Р С‘ РЎС“Р С—РЎР‚РЎвЂРЎвЂљРЎРѓРЎРЏ Р Р† Р С–Р ВµР С•-Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†Р С”РЎС“.
                        AppLog.w(
                            TAG,
                            "Per-App EXCEPT: $pkg Р С•РЎРѓРЎвЂљР В°Р Р†Р В»Р ВµР Р… Р Р† VPN Р Т‘Р В»РЎРЏ DNS Supercell"
                        )
                        continue
                    }
                    try {
                        builder.addDisallowedApplication(pkg)
                        added++
                    } catch (e: PackageManager.NameNotFoundException) {
                        AppLog.w(TAG, "Per-App: Р Р…Р ВµРЎвЂљ Р С—Р В°Р С”Р ВµРЎвЂљР В° $pkg")
                    }
                }
                AppLog.i(TAG, "Per-App EXCEPT: Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р С—Р В°Р С”Р ВµРЎвЂљР С•Р Р† $added")
            }
        }
    }

    /**
     * Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµРЎвЂљ, РЎвЂЎРЎвЂљР С• VpnService.protect() РЎР‚Р ВµР В°Р В»РЎРЉР Р…Р С• РЎР‚Р В°Р В±Р С•РЎвЂљР В°Р ВµРЎвЂљ.
     *
     * Р СњРЎС“Р В¶Р Р…Р С• Р С—Р ВµРЎР‚Р ВµР Т‘ РЎвЂљР ВµР С, Р С”Р В°Р С” Р Р†Р С”Р В»РЎР‹РЎвЂЎР В°РЎвЂљРЎРЉ РЎРѓР С•Р В±РЎРѓРЎвЂљР Р†Р ВµР Р…Р Р…РЎвЂ№Р в„– UID Р Р† VPN: Р ВµРЎРѓР В»Р С‘ protect
     * Р СР С•Р В»РЎвЂЎР В° Р Р…Р Вµ РЎРѓРЎР‚Р В°Р В±Р В°РЎвЂљРЎвЂ№Р Р†Р В°Р ВµРЎвЂљ, Р С‘РЎРѓРЎвЂ¦Р С•Р Т‘РЎРЏРЎвЂ°Р С‘Р Вµ ciadpi Р В·Р В°Р Р†Р С•РЎР‚Р В°РЎвЂЎР С‘Р Р†Р В°РЎР‹РЎвЂљРЎРѓРЎРЏ Р Р† TUN Р С‘
     * Р С—Р С•Р В»РЎС“РЎвЂЎР В°Р ВµРЎвЂљРЎРѓРЎРЏ Р С—Р ВµРЎвЂљР В»РЎРЏ. Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚РЎРЏР ВµР С Р Р…Р В° Р Р…Р В°РЎРѓРЎвЂљР С•РЎРЏРЎвЂ°Р ВµР С UDP-РЎРѓР С•Р С”Р ВµРЎвЂљР Вµ.
     */
    private fun canProtectSockets(): Boolean = try {
        java.net.DatagramSocket().use { socket ->
            val ok = protect(socket)
            if (!ok) AppLog.w(TAG, "protect(DatagramSocket) Р Р†Р ВµРЎР‚Р Р…РЎС“Р В» false")
            ok
        }
    } catch (t: Throwable) {
        AppLog.w(TAG, "Р СџРЎР‚Р С•Р Р†Р ВµРЎР‚Р С”Р В° protect() Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»Р В°РЎРѓРЎРЉ: ${t.message}")
        false
    }

    private fun excludeSelf(builder: Builder) {        try {
            builder.addDisallowedApplication(packageName)
            AppLog.i(TAG, "Р РЋР Р†Р С•РЎвЂ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С• Р С‘Р В· VPN (Р В·Р В°РЎвЂ°Р С‘РЎвЂљР В° Р С•РЎвЂљ Р С—Р ВµРЎвЂљР В»Р С‘)")
        } catch (e: PackageManager.NameNotFoundException) {
            // Р вЂР ВµР В· РЎРЊРЎвЂљР С•Р С–Р С• hev Р С‘ ciadpi Р СР С•Р С–РЎС“РЎвЂљ РЎС“Р в„–РЎвЂљР С‘ Р Р† РЎРѓР С•Р В±РЎРѓРЎвЂљР Р†Р ВµР Р…Р Р…РЎвЂ№Р в„– TUN.
            AppLog.e(TAG, "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР С‘РЎвЂљРЎРЉ РЎРѓР ВµР В±РЎРЏ Р С‘Р В· VPN: ${e.message}")
            throw EngineException(
                "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С‘РЎРѓР С”Р В»РЎР‹РЎвЂЎР С‘РЎвЂљРЎРЉ Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р Вµ Р С‘Р В· VPN: ${e.message}. " +
                    "Р вЂ”Р В°Р С—РЎС“РЎРѓР С” Р С•РЎвЂљР СР ВµР Р…РЎвЂР Р…, РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р Р…Р Вµ Р С—Р С•Р В»РЎС“РЎвЂЎР С‘РЎвЂљРЎРЉ Р С—Р ВµРЎвЂљР В»РЎР‹."
            )
        }
    }

    // -----------------------------------------------------------------------
    // Р С›РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р В°
    // -----------------------------------------------------------------------

    private fun requestStop(reason: String, keepError: Boolean) {
        stopping = true
        if (!keepError) {
            VpnRuntime.update {
                if (it.phase == VpnPhase.ERROR) it else it.copy(phase = VpnPhase.STOPPING)
            }
        }
        AppLog.i(TAG, "Р С›РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р В° VPN: $reason")
        enqueueStop(keepError)
    }

    private fun enqueueStop(keepError: Boolean) {
        if (!stopEnqueued.compareAndSet(false, true)) return
        try {
            engineExecutor.execute { stopEngineBlocking(keepError) }
        } catch (e: RejectedExecutionException) {
            AppLog.w(TAG, "Executor РЎС“Р В¶Р Вµ Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…: ${e.message}")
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
        // Р С›РЎв‚¬Р С‘Р В±Р С”РЎС“ Р Т‘Р С•Р В»Р В¶Р Р…Р С• Р В±РЎвЂ№РЎвЂљРЎРЉ Р Р†Р С‘Р Т‘Р Р…Р С• Р С‘ Р Р† РЎв‚¬РЎвЂљР С•РЎР‚Р С”Р Вµ, Р В° Р Р…Р Вµ РЎвЂљР С•Р В»РЎРЉР С”Р С• Р Р† Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘Р С‘.
        updateNotification()
        NotificationHelper.notifyProblem(this, NotificationHelper.Target.VPN, message)
        requestStop("Р Т‘Р Р†Р С‘Р В¶Р С•Р С” Р В·Р В°Р Р†Р ВµРЎР‚РЎв‚¬Р С‘Р В»РЎРѓРЎРЏ", keepError = true)
    }

    @Synchronized
    private fun stopEngineBlocking(keepError: Boolean) {
        AppLog.i(TAG, "Р С›РЎРѓРЎвЂљР В°Р Р…Р В°Р Р†Р В»Р С‘Р Р†Р В°Р ВµР С Р Т‘Р Р†Р С‘Р В¶Р С•Р С”РІР‚В¦")
        stopAutoRotator()
        activeStrategy = null

        try {
            tun2Socks?.stop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р С›РЎв‚¬Р С‘Р В±Р С”Р В° Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р С‘ hev: ${t.message}")
        }
        tun2Socks = null

        try {
            byeDpi?.stop()
            NativeEngine.nativeStop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р С›РЎв‚¬Р С‘Р В±Р С”Р В° Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р С‘ ciadpi: ${t.message}")
        }
        byeDpi = null

        try {
            protectServer?.close()
        } catch (t: Throwable) {
            AppLog.w(TAG, "Р С›РЎв‚¬Р С‘Р В±Р С”Р В° Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р С”Р С‘ protect-РЎРѓР ВµРЎР‚Р Р†Р ВµРЎР‚Р В°: ${t.message}")
        }
        protectServer = null

        val fd = tunnel
        tunnel = null
        try {
            fd?.close()
        } catch (e: IOException) {
            AppLog.w(TAG, "Р С›РЎв‚¬Р С‘Р В±Р С”Р В° Р В·Р В°Р С”РЎР‚РЎвЂ№РЎвЂљР С‘РЎРЏ TUN: ${e.message}")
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
        // Р В¤Р С‘Р Р…Р В°Р В»РЎРЉР Р…Р С•Р Вµ РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р Вµ Р’В«Р Р†РЎвЂ№Р С”Р В»РЎР‹РЎвЂЎР ВµР Р…Р С•Р’В»: РЎС“Р В¶Р Вµ Р В±Р ВµР В· ongoing, Р ВµР С–Р С• Р СР С•Р В¶Р Р…Р С•
        // РЎРѓР СР В°РЎвЂ¦Р Р…РЎС“РЎвЂљРЎРЉ. Р СџРЎС“Р В±Р В»Р С‘Р С”РЎС“Р ВµР С Р С—Р С•РЎРѓР В»Р Вµ stopForeground РІР‚вЂќ Р С‘Р Р…Р В°РЎвЂЎР Вµ РЎРѓР С‘РЎРѓРЎвЂљР ВµР СР В° РЎС“Р Т‘Р В°Р В»Р С‘РЎвЂљ
        // Р ВµР С–Р С• Р Р†Р СР ВµРЎРѓРЎвЂљР Вµ РЎРѓ foreground-РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р ВµР С (id РЎвЂљР С•РЎвЂљ Р В¶Р Вµ).
        NotificationHelper.notifyStopped(this, NotificationHelper.Target.VPN)
        stopSelf()
        AppLog.i(TAG, "VPN Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…")
    }

    /**
     * Р РЋР С‘РЎРѓРЎвЂљР ВµР СР В° Р Р†РЎвЂ№Р В·РЎвЂ№Р Р†Р В°Р ВµРЎвЂљ onRevoke(), Р С”Р С•Р С–Р Т‘Р В° Р С—Р С•Р В»РЎРЉР В·Р С•Р Р†Р В°РЎвЂљР ВµР В»РЎРЉ Р С•РЎвЂљР С”Р В»РЎР‹РЎвЂЎР С‘Р В» VPN,
     * Р В·Р В°Р С—РЎС“РЎРѓРЎвЂљР С‘Р В» Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– VPN Р С‘Р В»Р С‘ Р Р†Р С”Р В»РЎР‹РЎвЂЎР С‘Р В» always-on Р Т‘Р В»РЎРЏ Р Т‘РЎР‚РЎС“Р С–Р С•Р С–Р С• Р С—РЎР‚Р С‘Р В»Р С•Р В¶Р ВµР Р…Р С‘РЎРЏ.
     */
    override fun onRevoke() {
        // Р РЋР В°Р СР В°РЎРЏ РЎвЂЎР В°РЎРѓРЎвЂљР В°РЎРЏ Р С—РЎР‚Р С‘РЎвЂЎР С‘Р Р…Р В° Р С•РЎвЂљР В·РЎвЂ№Р Р†Р В° РІР‚вЂќ РЎвЂљР С•Р В»РЎРЉР С”Р С• РЎвЂЎРЎвЂљР С• Р Р†Р С”Р В»РЎР‹РЎвЂЎР С‘Р В»Р С‘ Р Т‘РЎР‚РЎС“Р С–Р С•Р в„– VPN
        // (РЎвЂЎР В°РЎРѓРЎвЂљР С• РЎРЊРЎвЂљР С• Р В±Р В»Р С•Р С”Р С‘РЎР‚Р С•Р Р†РЎвЂ°Р С‘Р С” РЎР‚Р ВµР С”Р В»Р В°Р СРЎвЂ№ РЎРѓР С• РЎРѓР Р†Р С•Р С‘Р С Р В»Р С•Р С”Р В°Р В»РЎРЉР Р…РЎвЂ№Р С VpnService).
        // Р вЂ™ РЎРЊРЎвЂљР С•Р С РЎРѓР В»РЎС“РЎвЂЎР В°Р Вµ Р С—Р С•Р С”Р В°Р В·РЎвЂ№Р Р†Р В°Р ВµР С Р Р…Р Вµ Р’В«Р С•РЎРѓРЎвЂљР В°Р Р…Р С•Р Р†Р В»Р ВµР Р…Р С•Р’В», Р В° Р С—Р С•Р Р…РЎРЏРЎвЂљР Р…РЎС“РЎР‹ Р С•РЎв‚¬Р С‘Р В±Р С”РЎС“,
        // РЎвЂЎРЎвЂљР С•Р В±РЎвЂ№ Р С—РЎР‚Р С‘РЎвЂЎР С‘Р Р…Р В° Р В±РЎвЂ№Р В»Р В° Р Р†Р С‘Р Т‘Р Р…Р В° Р С‘ Р Р…Р В° РЎРЊР С”РЎР‚Р В°Р Р…Р Вµ, Р С‘ Р Р† РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р С‘.
        val conflict = VpnConflict.check(this)
        if (conflict.detected) {
            val reason = VpnConflict.revokedText(this, conflict)
            AppLog.w(TAG, "Р РЋР С‘РЎРѓРЎвЂљР ВµР СР В° Р С•РЎвЂљР С•Р В·Р Р†Р В°Р В»Р В° VPN: $reason")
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
            requestStop("onRevoke: РЎРѓРЎвЂљР С•РЎР‚Р С•Р Р…Р Р…Р С‘Р в„– VPN", keepError = true)
        } else {
            AppLog.w(TAG, "Р РЋР С‘РЎРѓРЎвЂљР ВµР СР В° Р С•РЎвЂљР С•Р В·Р Р†Р В°Р В»Р В° VPN-РЎР‚Р В°Р В·РЎР‚Р ВµРЎв‚¬Р ВµР Р…Р С‘Р Вµ")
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

        AppLog.i(TAG, "Р РЋР В»РЎС“Р В¶Р В±Р В° VPN РЎС“Р Р…Р С‘РЎвЂЎРЎвЂљР С•Р В¶Р ВµР Р…Р В°")
        // Р СџР В»Р С‘РЎвЂљР С”Р В° Р СР С•Р С–Р В»Р В° Р С•РЎРѓРЎвЂљР В°РЎвЂљРЎРЉРЎРѓРЎРЏ Р Р† РЎРѓР С•РЎРѓРЎвЂљР С•РЎРЏР Р…Р С‘Р С‘ Р’В«Р В°Р С”РЎвЂљР С‘Р Р†Р Р…Р С•Р’В» РІР‚вЂќ Р С•Р В±Р Р…Р С•Р Р†Р В»РЎРЏР ВµР С.
        VpnTileService.refresh(this)
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Foreground-РЎРѓР В»РЎС“Р В¶Р В±Р В° Р С‘ РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р Вµ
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
            val message = "startForeground() Р Р…Р Вµ РЎС“Р Т‘Р В°Р В»РЎРѓРЎРЏ: ${e.message}"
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
            AppLog.w(TAG, "Р СњР Вµ РЎС“Р Т‘Р В°Р В»Р С•РЎРѓРЎРЉ Р С•Р В±Р Р…Р С•Р Р†Р С‘РЎвЂљРЎРЉ РЎС“Р Р†Р ВµР Т‘Р С•Р СР В»Р ВµР Р…Р С‘Р Вµ: ${e.message}")
        }
    }
}






