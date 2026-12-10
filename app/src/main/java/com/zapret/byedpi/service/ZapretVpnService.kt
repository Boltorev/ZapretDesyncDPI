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
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * VPN-СЃР»СѓР¶Р±Р° СЌС‚Р°РїР° 2.
 *
 * РЎС…РµРјР°:
 *
 *   РїСЂРёР»РѕР¶РµРЅРёСЏ в†’ TUN (VpnService)
 *              в†’ libhev-socks5-tunnel.so (tun2socks, JNI)
 *              в†’ SOCKS5 127.0.0.1:1080
 *              в†’ libbyedpi.so (ciadpi РєР°Рє РѕС‚РґРµР»СЊРЅС‹Р№ РїСЂРѕС†РµСЃСЃ)
 *              в†’ РёРЅС‚РµСЂРЅРµС‚
 *
 * РћР±С‹С‡РЅРѕ СЃР°РјРѕ РїСЂРёР»РѕР¶РµРЅРёРµ РёСЃРєР»СЋС‡РµРЅРѕ РёР· VPN С‡РµСЂРµР· addDisallowedApplication(),
 * РїРѕСЌС‚РѕРјСѓ РµРіРѕ СЃРѕРєРµС‚С‹ Рё СЃРѕРєРµС‚С‹ РґРѕС‡РµСЂРЅРµРіРѕ ciadpi РЅРµ Р·Р°РІРѕСЂР°С‡РёРІР°СЋС‚СЃСЏ РІ TUN.
 * Р”Р»СЏ ciadpi РґРѕРїРѕР»РЅРёС‚РµР»СЊРЅРѕ СЂР°Р±РѕС‚Р°РµС‚ --protect-path. РСЃРєР»СЋС‡РµРЅРёРµ вЂ” СЂРµР¶РёРј
 * В«Telegram-РїСЂРѕРєСЃРё С‡РµСЂРµР· РѕР±С…РѕРґВ»: С‚РѕРіРґР° РїСЂРёР»РѕР¶РµРЅРёРµ, РЅР°РѕР±РѕСЂРѕС‚, РІРєР»СЋС‡Р°РµС‚СЃСЏ
 * РІ VPN, С‡С‚РѕР±С‹ СЃРѕРµРґРёРЅРµРЅРёСЏ РїСЂРѕРєСЃРё Рє Cloudflare РїРѕР»СѓС‡РёР»Рё РѕР±С…РѕРґ DPI; СЃРѕРєРµС‚С‹
 * ciadpi РІ СЌС‚РѕРј СЂРµР¶РёРјРµ Р·Р°С‰РёС‰Р°РµС‚ protect-СЃРµСЂРІРµСЂ.
 *
 * Р—Р°РїСѓСЃРє/РѕСЃС‚Р°РЅРѕРІРєР° РґРІРёР¶РєР° РІС‹РїРѕР»РЅСЏСЋС‚СЃСЏ РІ РѕС‚РґРµР»СЊРЅРѕРј РѕРґРЅРѕРїРѕС‚РѕС‡РЅРѕРј executor,
 * С‡С‚РѕР±С‹ РЅРµ Р±Р»РѕРєРёСЂРѕРІР°С‚СЊ main thread (РѕР¶РёРґР°РЅРёРµ SOCKS-РїРѕСЂС‚Р°, РѕСЃС‚Р°РЅРѕРІРєР° РїСЂРѕС†РµСЃСЃР°).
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

        /** РЎРєРѕР»СЊРєРѕ СЂР°Р· РїСЂРѕР±СѓРµРј establish(): null Р±С‹РІР°РµС‚ РїСЂРё РіРѕРЅРєРµ СЃ РїСЂРѕС€Р»РѕР№ СЃР»СѓР¶Р±РѕР№. */
        private const val ESTABLISH_ATTEMPTS = 2

        /** РџР°СѓР·Р° РјРµР¶РґСѓ РїРѕРїС‹С‚РєР°РјРё establish(). */
        private const val ESTABLISH_RETRY_DELAY_MS = 700L

        /** РџР°СѓР·Р° РїРµСЂРµРґ РїРѕРІС‚РѕСЂРЅС‹Рј СЃС‚Р°СЂС‚РѕРј РїРѕСЃР»Рµ РїРµСЂРµР·Р°РїСѓСЃРєР° РёР· СѓРІРµРґРѕРјР»РµРЅРёСЏ. */
        private const val RESTART_DELAY_MS = 1200L

        /**
         * Р‘СЋРґР¶РµС‚ РІСЂРµРјРµРЅРё РЅР° РІРµСЃСЊ РїРµСЂРµР±РѕСЂ СЃС‚СЂР°С‚РµРіРёР№ РїСЂРё СЃС‚Р°СЂС‚Рµ.
         * Р”Р°Р»СЊС€Рµ СЃС‚Р°СЂС‚СѓРµРј fallback: Р»СѓС‡С€Рµ Р±С‹СЃС‚СЂРѕ РїРѕР»СѓС‡РёС‚СЊ СЂР°Р±РѕС‡РёР№ С‚СѓРЅРЅРµР»СЊ
         * Рё РґР°С‚СЊ AutoRotator РїРѕРґРѕР±СЂР°С‚СЊ РІР°СЂРёР°РЅС‚, С‡РµРј РјРёРЅСѓС‚Р°РјРё РїРѕРєР°Р·С‹РІР°С‚СЊ
         * В«РџРѕРґРєР»СЋС‡РµРЅРёРµвЂ¦В».
         */
        private const val SCAN_BUDGET_MS = 40_000L

        /** РўР°Р№РјР°СѓС‚ РѕРґРЅРѕР№ TLS-РїСЂРѕР±С‹ РІРѕ РІСЂРµРјСЏ РїРµСЂРµР±РѕСЂР° (2 Р°РґСЂРµСЃР° РЅР° С…РѕСЃС‚). */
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

    /** Р’Р°СЂРёР°РЅС‚ РґР»СЏ РјРµРґРёР° X (pbs/video/abs.twimg.com), СЂРѕС‚РёСЂСѓРµС‚СЃСЏ РѕС‚РґРµР»СЊРЅРѕ. */
    @Volatile
    private var xMediaIndex = 0

    @Volatile
    private var userHosts: List<String> = emptyList()

    /** РЎС‚Р°С‚РёС‡РµСЃРєРёРµ DNS-Р·Р°РїРёСЃРё РґР»СЏ РёРіСЂ Supercell (host -> IPv4 РїСЂРѕРєСЃРё). */
    @Volatile
    private var supercellMapDns: Map<String, String> = emptyMap()

    /**
     * РђРІР°СЂРёР№РЅС‹Р№ РѕС‚РєР°С‚: РІРєР»СЋС‡Р°С‚СЊ СЃРµР±СЏ РІ VPN РЅРµР»СЊР·СЏ (protect РЅРµ СЂР°Р±РѕС‚Р°РµС‚).
     * РўРѕРіРґР° РїРµСЂРµСЃРѕР·РґР°С‘Рј TUN СЃ РѕР±С‹С‡РЅС‹Рј РёСЃРєР»СЋС‡РµРЅРёРµРј СЃРµР±СЏ.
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
        AppLog.i(TAG, "РЎР»СѓР¶Р±Р° VPN СЃРѕР·РґР°РЅР°")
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
                        AppLog.i(TAG, "РЎРµС‚СЊ РґРѕСЃС‚СѓРїРЅР°: $id")
                        return
                    }
                    if (previous == id) return
                    AppLog.w(TAG, "РЎРјРµРЅР° СЃРµС‚Рё: $previous -> $id")
                    DnsResolver.clear()
                    scheduleEngineRestartForNetwork()
                }

                override fun onLost(network: Network) {
                    AppLog.w(TAG, "РЎРµС‚СЊ РїРѕС‚РµСЂСЏРЅР°: $network")
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            manager.registerNetworkCallback(request, callback)
        } catch (t: Throwable) {
            AppLog.w(TAG, "NetworkCallback РЅРµ Р·Р°СЂРµРіРёСЃС‚СЂРёСЂРѕРІР°РЅ: ${t.message}")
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
                    AppLog.i(TAG, "РџРµСЂРµСЃРѕР·РґР°С‘Рј ciadpi РїРѕСЃР»Рµ СЃРјРµРЅС‹ СЃРµС‚Рё")
                    if (restartByeDpi(strategy)) {
                        VpnRuntime.update {
                            it.copy(lastEvent = getString(R.string.event_network_restarted))
                        }
                        updateNotification()
                    } else {
                        AppLog.e(TAG, "РџРѕСЃР»Рµ СЃРјРµРЅС‹ СЃРµС‚Рё ciadpi РЅРµ РїРѕРґРЅСЏР»СЃСЏ")
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    networkRestartScheduled = false
                }
            }
        } catch (e: RejectedExecutionException) {
            networkRestartScheduled = false
            AppLog.w(TAG, "РџРµСЂРµР·Р°РїСѓСЃРє РїРѕСЃР»Рµ СЃРјРµРЅС‹ СЃРµС‚Рё РѕС‚РєР»РѕРЅС‘РЅ: ${e.message}")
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
                requestStop("РєРѕРјР°РЅРґР° STOP", keepError = false)
                return START_NOT_STICKY
            }

            ACTION_START, null -> startTunnel()

            ACTION_RESTART -> {
                // РџРµСЂРµР·Р°РїСѓСЃРє РёР· СѓРІРµРґРѕРјР»РµРЅРёСЏ: РіР°СЃРёРј С‚СѓРЅРЅРµР»СЊ Рё РїРѕРґРЅРёРјР°РµРј Р·Р°РЅРѕРІРѕ.
                AppLog.i(TAG, "РџРµСЂРµР·Р°РїСѓСЃРє РїРѕ РєРѕРјР°РЅРґРµ РёР· СѓРІРµРґРѕРјР»РµРЅРёСЏ")
                requestStop("РїРµСЂРµР·Р°РїСѓСЃРє", keepError = false)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    try {
                        VpnController.start(this)
                    } catch (t: Throwable) {
                        AppLog.w(TAG, "РџРµСЂРµР·Р°РїСѓСЃРє РЅРµ СѓРґР°Р»СЃСЏ: ${t.message}")
                    }
                }, RESTART_DELAY_MS)
                return START_NOT_STICKY
            }

            else -> {
                AppLog.w(TAG, "РќРµРёР·РІРµСЃС‚РЅРѕРµ РґРµР№СЃС‚РІРёРµ: ${intent.action}")
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    // -----------------------------------------------------------------------
    // Р—Р°РїСѓСЃРє
    // -----------------------------------------------------------------------

    private fun startNativeTunnel() {
        try {
            val pfd = establishTunnel()
            tunnel = pfd
            val setRc = NativeEngine.nativeSetService(this)
            AppLog.i(TAG, "NativeEngine setService rc=$setRc protect(-1)=${NativeEngine.nativeProtectFd(-1)}")
            Thread {
                Thread.sleep(6000)
                AppLog.i(TAG, "NativeEngine protect calls=${NativeEngine.nativeProtectCalls()} lastOk=${NativeEngine.nativeProtectLastOk()}")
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
            socks.onStopped = { code -> onEngineFailed("hev Р·Р°РІРµСЂС€РёР»СЃСЏ СЃР°Рј (code=$code)") }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks
            Thread.sleep(200)
            if (!socks.isRunning) throw EngineException("hev РЅРµ Р·Р°РїСѓСЃС‚РёР»СЃСЏ")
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
            AppLog.i(TAG, "VPN СЂР°Р±РѕС‚Р°РµС‚: TUN -> hev -> SOCKS5 -> NativeEngine")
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
            AppLog.d(TAG, "Р—Р°РїСѓСЃРє СѓР¶Рµ РёРґС‘С‚ РёР»Рё С‚СѓРЅРЅРµР»СЊ Р°РєС‚РёРІРµРЅ вЂ” РїСЂРѕРїСѓСЃРєР°РµРј")
            return
        }

        starting = true
        stopping = false
        stopEnqueued.set(false)
        DnsResolver.clear()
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
            "РЎС‚Р°СЂС‚. РљР°РЅРґРёРґР°С‚С‹ СЃС‚СЂР°С‚РµРіРёР№: " +
                EngineConfig.strategies().joinToString { it.name }
        )
        EngineConfig.strategies().forEach { strategy ->
            AppLog.i(
                TAG,
                "РљР°РЅРґРёРґР°С‚ ${strategy.name} runtime: " +
                    EngineConfig.argsPreview(
                        strategy,
                        protectPath = File(filesDir, "ciadpi-protect.sock").absolutePath,
                        quicFakePath = File(filesDir, "quic_initial.bin").absolutePath,
                        socksPort = EngineConfig.SOCKS_PORT
                    )
            )
        }

        // РќРѕРІР°СЏ РїРѕРїС‹С‚РєР° Р·Р°РїСѓСЃРєР° РѕС‚РјРµРЅСЏРµС‚ СЃС‚Р°СЂСѓСЋ РѕС€РёР±РєСѓ: РєСЂР°СЃРЅРѕРµ СѓРІРµРґРѕРјР»РµРЅРёРµ
        // Рѕ РїСЂРѕС€Р»РѕР№ РЅРµСѓРґР°С‡Рµ РЅРµ РґРѕР»Р¶РЅРѕ РІРёСЃРµС‚СЊ РІ С€С‚РѕСЂРєРµ. Р•СЃР»Рё РїРѕРїС‹С‚РєР° СЃРЅРѕРІР°
        // РїСЂРѕРІР°Р»РёС‚СЃСЏ вЂ” РЅРёР¶Рµ РѕРїСѓР±Р»РёРєСѓРµРј СЃРІРµР¶РµРµ.
        NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)

        if (!startForegroundOrFail()) {
            starting = false
            return
        }

        engineExecutor.execute { startEngineBlocking() }
    }

    private fun startEngineBlocking() {
        try {
            if (stopping) return
            forceExcludeSelf = false

            // 0. РџРѕСЂС‚ SOCKS5 Рё СѓР±РѕСЂРєР° РїСЂРѕС€Р»С‹С… РїСЂРѕС†РµСЃСЃРѕРІ.
            //
            // Р Р°РЅСЊС€Рµ РїРѕСЂС‚ Р±С‹Р» РєРѕРЅСЃС‚Р°РЅС‚РѕР№ 1080: РµСЃР»Рё РїСЂРµРґС‹РґСѓС‰РёР№ ciadpi РЅРµ
            // СѓСЃРїРµР» СѓРјРµСЂРµС‚СЊ (РёР»Рё СЂР°Р±РѕС‚Р°Р»Р° РґСЂСѓРіР°СЏ РєРѕРїРёСЏ РїСЂРёР»РѕР¶РµРЅРёСЏ), РЅРѕРІС‹Р№
            // РїР°РґР°Р» СЃ code=255 РЅР° РєР°Р¶РґРѕРј РєР°РЅРґРёРґР°С‚Рµ, Рё СЌС‚Рѕ РІС‹РіР»СЏРґРµР»Рѕ РєР°Рє
            // В«РЅРµ РїРѕРґР±РёСЂР°РµС‚СЃСЏ СЃС‚СЂР°С‚РµРіРёСЏВ».
            prepareSocksPort()

            // РЎС‚РѕСЂРѕРЅРЅРёР№ VPN (С‡Р°С‰Рµ РІСЃРµРіРѕ Р±Р»РѕРєРёСЂРѕРІС‰РёРє СЂРµРєР»Р°РјС‹ РІСЂРѕРґРµ AdGuard)
            // Р·Р°Р±РёСЂР°РµС‚ С‚СЂР°С„РёРє РёР»Рё РѕС‚Р·С‹РІР°РµС‚ РЅР°С€ С‚СѓРЅРЅРµР»СЊ. РЎСЂР°Р·Сѓ РїРёС€РµРј РѕР± СЌС‚РѕРј
            // РІ Р¶СѓСЂРЅР°Р»: РёРЅР°С‡Рµ С‚Р°РєРѕР№ СЃР±РѕР№ РІС‹РіР»СЏРґРёС‚ РєР°Рє В«РѕР±С…РѕРґ РЅРµ СЂР°Р±РѕС‚Р°РµС‚В».
            val conflictAtStart = VpnConflict.check(this)
            if (conflictAtStart.detected) {
                AppLog.w(
                    TAG,
                    "РћР±РЅР°СЂСѓР¶РµРЅ СЃС‚РѕСЂРѕРЅРЅРёР№ VPN" +
                        (VpnConflict.culprit(conflictAtStart)?.let { " ($it)" } ?: "") +
                        " вЂ” РѕРЅ РјРѕР¶РµС‚ РјРµС€Р°С‚СЊ Р·Р°РїСѓСЃРєСѓ РѕР±С…РѕРґР°"
                )
            }

            // 1. protect-СЃРµСЂРІРµСЂ РґРѕР»Р¶РµРЅ Р±С‹С‚СЊ РіРѕС‚РѕРІ СЂР°РЅСЊС€Рµ ciadpi.
            val protectPath = File(filesDir, PROTECT_SOCKET_NAME).absolutePath
            val protector = ProtectServer(this, protectPath)
            val protectStarted = protector.start()
            val protectReady = protectStarted && protector.verify()
            if (protectReady) {
                protectServer = protector
                AppLog.i(TAG, "protect-СЃРµСЂРІРµСЂ РіРѕС‚РѕРІ (self-test OK)")
            } else {
                protector.close()
                protectServer = null
                AppLog.w(
                    TAG,
                    "protect-СЃРµСЂРІРµСЂ РЅРµ РїСЂРѕС€С‘Р» self-test; " +
                        "ciadpi РїРѕР№РґС‘С‚ Р±РµР· --protect-path (Р·Р°С‰РёС‚Р° РїРѕ UID)"
                )
            }

            if (stopping) return

            // 1b. DNS РґР»СЏ Clash of Clans / Clash Royale / Brawl Stars.
            //     РЎРїСЂР°С€РёРІР°РµРј dns.nullsproxy.com РїРѕ DoT/DoH Рё РѕС‚РґР°С‘Рј hev РіРѕС‚РѕРІС‹Рµ
            //     Р·Р°РїРёСЃРё: РёРЅР°С‡Рµ РёРіСЂС‹ РёР· Р Р¤/Р‘РµР»Р°СЂСѓСЃРё СѓРїРёСЂР°СЋС‚СЃСЏ РІ РіРµРѕ-Р±Р»РѕРєРёСЂРѕРІРєСѓ,
            //     Рё РѕР±С‹С‡РЅС‹Р№ РѕР±С…РѕРґ DPI С‚СѓС‚ РЅРµ РїРѕРјРѕРіР°РµС‚.
            val gamesInstalled = SupercellDns.hasInstalledGame(this)
            supercellMapDns = if (SupercellDns.enabled() && gamesInstalled) {
                try {
                    SupercellDns.prepareBlocking()
                } catch (t: Throwable) {
                    AppLog.w(TAG, "DNS Supercell РЅРµ РїРѕРґРіРѕС‚РѕРІР»РµРЅ: ${t.message}")
                    emptyMap()
                }
            } else {
                emptyMap()
            }
            if (SupercellDns.enabled()) {
                if (!gamesInstalled) {
                    AppLog.i(TAG, "DNS Supercell: РёРіСЂС‹ РЅРµ СѓСЃС‚Р°РЅРѕРІР»РµРЅС‹ вЂ” РѕР±С‹С‡РЅС‹Р№ DNS")
                } else if (supercellMapDns.isEmpty()) {
                    AppLog.w(
                        TAG,
                        "DNS Supercell РІРєР»СЋС‡С‘РЅ, РЅРѕ Р·Р°РїРёСЃРё РЅРµ РїРѕР»СѓС‡РµРЅС‹ вЂ” " +
                            "РёРіСЂС‹ РїРѕР№РґСѓС‚ РїРѕ РѕР±С‹С‡РЅРѕРјСѓ DNS"
                    )
                } else {
                    AppLog.i(
                        TAG,
                        "DNS Supercell: ${supercellMapDns.size} Р·Р°РїРёСЃРµР№, " +
                            "mapdns ${VpnConfig.MAPDNS_ADDRESS}"
                    )
                }
            }

            // 2. РџРѕРґР±РёСЂР°РµРј СЃС‚СЂР°С‚РµРіРёСЋ РїРѕ СЂРµР°Р»СЊРЅРѕРјСѓ TLS С‡РµСЂРµР· SOCKS.
            //    РџРѕРєР° VPN РЅРµ РїРѕРґРЅСЏС‚, РїСЂРѕР±Р° РёРґС‘С‚ РЅР°РїСЂСЏРјСѓСЋ Рё РЅРµ Р·Р°РІРёСЃРёС‚ РѕС‚ TUN.
            val protectArg = if (protectReady) protectPath else null
            /*
             * QUIC fake СЃ -a 11 РїРѕРјРѕРіР°РµС‚ РЅР° Wi-Fi, РЅРѕ РЅР° СЃРѕС‚РѕРІС‹С… СЃРµС‚СЏС…
             * YouTube/QUIC С‡Р°СЃС‚Рѕ Рё С‚Р°Рє СЂР°Р±РѕС‚Р°РµС‚, Р° 11 РїРѕРґРґРµР»СЊРЅС‹С… Initial
             * РїРµСЂРµРґ РЅР°СЃС‚РѕСЏС‰РёРј Р»РѕРјР°СЋС‚ РІРёРґРµРѕ. РџРѕСЌС‚РѕРјСѓ РЅР° cellular РІС‹РєР»СЋС‡Р°РµРј.
             */
            /*
             * QUIC fake РІРєР»СЋС‡Р°РµРј РЅР° Р’РЎР•РҐ СЃРµС‚СЏС…, РІРєР»СЋС‡Р°СЏ СЃРѕС‚РѕРІСѓСЋ: РЅР° Wi-Fi
             * fake + media split РѕР¶РёРІРёР» РІРёРґРµРѕ, Р° РЅР° СЃРѕС‚РѕРІРѕР№ РјС‹ РµРіРѕ
             * РІС‹РєР»СЋС‡Р°Р»Рё вЂ” Рё YouTube/Discord/Meta РјРµРґРёР° РІРёСЃРµР»Рё, С…РѕС‚СЏ
             * TCP-API (X) СЂР°Р±РѕС‚Р°Р». 0.7.4.5-Рµ РїСЂР°РІРёР»Рѕ В«РЅР° СЃРѕС‚РѕРІРѕР№ fake
             * Р»РѕРјР°РµС‚ РІРёРґРµРѕВ» Р±РѕР»СЊС€Рµ РЅРµ РїСЂРёРјРµРЅСЏРµРј.
             */
            val quicFakePath = prepareQuicFakeAsset()
            AppLog.i(
                TAG,
                if (quicFakePath == null) {
                    "QUIC fake: РЅРµ СѓРґР°Р»РѕСЃСЊ РїРѕРґРіРѕС‚РѕРІРёС‚СЊ"
                } else {
                    "QUIC fake: РІРєР»СЋС‡С‘РЅ (fake + media split, РІСЃРµ СЃРµС‚Рё)"
                }
            )
            // РџРѕСЂСЏРґРѕРє media-РІР°СЂРёР°РЅС‚РѕРІ РёР·РјРµРЅРёР»СЃСЏ РІ 0.9.3 (-q 1 РїРµСЂРµСЃС‚Р°РІР»РµРЅ
            // РІ РєРѕРЅРµС†): СЃС‚Р°СЂС‹Рµ РёРЅРґРµРєСЃС‹ СѓРєР°Р·С‹РІР°Р»Рё Р±С‹ РЅР° РґСЂСѓРіРёРµ РІР°СЂРёР°РЅС‚С‹,
            // РїРѕСЌС‚РѕРјСѓ СЃР±СЂР°СЃС‹РІР°РµРј РёС… РѕРґРёРЅ СЂР°Р·.
            AutoStateStore.migrateLayout("5", listOf("ym", "yt", "dc", "x", "xm"))
            ytApiIndex = AutoStateStore.load("yt").index
            ytMediaIndex = AutoStateStore.load("ym").index
            discordIndex = AutoStateStore.load("dc").index
            xIndex = AutoStateStore.load("x").index
            xMediaIndex = AutoStateStore.load("xm").index
            userHosts = DomainStore.load(this)
            AppLog.i(TAG, "РџРѕР»СЊР·РѕРІР°С‚РµР»СЊСЃРєРёС… РґРѕРјРµРЅРѕРІ: ${userHosts.size}")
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
             * РљР°СЃС‚РѕРјРЅР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ, СЃРѕС…СЂР°РЅС‘РЅРЅР°СЏ СЃС‚Р°СЂРѕР№ РІРµСЂСЃРёРµР№ (0.9.1 Рё
             * СЂР°РЅСЊС€Рµ), РЅРµ СЃРѕРґРµСЂР¶РёС‚ Meta-РіСЂСѓРїРї, Р° media-РІР°СЂРёР°РЅС‚ С‚Р°Рј РјРѕРі Р±С‹С‚СЊ
             * `-q 1`, РёР·-Р·Р° РєРѕС‚РѕСЂРѕРіРѕ РІРёРґРµРѕ РіСЂСѓР·РёС‚СЃСЏ Р±РµСЃРєРѕРЅРµС‡РЅРѕ. РўР°РєРёРµ
             * Р°СЂРіСѓРјРµРЅС‚С‹ РЅРµ РїСЂРёРјРµРЅСЏРµРј: РїРµСЂРµСЃРѕР±РёСЂР°РµРј per-host СЃС‚СЂР°С‚РµРіРёСЋ.
             */
            if (AutopilotStore.forcedStrategy() == "AUTOPILOT_CUSTOM" &&
                !AutopilotStore.hasValidCustom()
            ) {
                AppLog.w(
                    TAG,
                    "РђРІС‚РѕРїРёР»РѕС‚: РєР°СЃС‚РѕРјРЅР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ СѓСЃС‚Р°СЂРµР»Р° (v${AutopilotStore.customVersion()}), " +
                        "РїРµСЂРµСЃРѕР±РёСЂР°СЋ per-host"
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
                        "РђРІС‚РѕРїРёР»РѕС‚: РєР°СЃС‚РѕРјРЅР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ ${customLabel ?: "AUTOPILOT_CUSTOM"} " +
                            "(${customOptions.size} Р°СЂРіСѓРјРµРЅС‚РѕРІ)"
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
                "РЎРµС‚СЊ: ${diagnostics.network}, DNS: ${diagnostics.dns}, РјР°СЂС€СЂСѓС‚: ${diagnostics.route}"
            )
            if (!diagnostics.ok) {
                AppLog.w(TAG, "РЎРµС‚СЊ/DNS РЅРµ РіРѕС‚РѕРІС‹, РїРѕРІС‚РѕСЂРЅР°СЏ РїСЂРѕРІРµСЂРєР° С‡РµСЂРµР· 1.5 СЃ")
                Thread.sleep(1_500L)
                val retry = NetworkDiagnostics.check(this)
                AppLog.i(
                    TAG,
                    "РџРѕРІС‚РѕСЂРЅР°СЏ РїСЂРѕРІРµСЂРєР° СЃРµС‚Рё: ${retry.network}, DNS=${retry.dns}, route=${retry.route}"
                )
                if (!retry.ok) {
                    throw EngineException(
                        "РЎРµС‚СЊ/DNS РЅРµРґРѕСЃС‚СѓРїРЅС‹ (${retry.network}, DNS=${retry.dns}, " +
                            "route=${retry.route}). РџРµСЂРµР±РѕСЂ СЃС‚СЂР°С‚РµРіРёР№ РЅРµ Р·Р°РїСѓСЃРєР°СЋ."
                    )
                }
            }

            /*
             * РџРµСЂРµР±РѕСЂ РѕРіСЂР°РЅРёС‡РµРЅ РїРѕ РІСЂРµРјРµРЅРё. Р Р°РЅСЊС€Рµ РїСЂРё Р¶С‘СЃС‚РєРѕ Р·Р°Р±Р»РѕРєРёСЂРѕРІР°РЅРЅРѕРј
             * Google РєР°Р¶РґС‹Р№ РєР°РЅРґРёРґР°С‚ С‚СЂР°С‚РёР» ~45 СЃ (8 IP Г— 5 СЃ РЅР° РѕРґРёРЅ С…РѕСЃС‚),
             * Рё 9 РєР°РЅРґРёРґР°С‚РѕРІ РґР°РІР°Р»Рё ~7 РјРёРЅСѓС‚ В«Р±РµСЃРєРѕРЅРµС‡РЅРѕРіРѕ Р·Р°РїСѓСЃРєР°В»
             * (Р»РѕРі 0.6.3, cellular). РўРµРїРµСЂСЊ РїСЂРѕР±Р° Р±РµСЂС‘С‚ 2 Р°РґСЂРµСЃР° РїРѕ 3 СЃ,
             * Р° РІРµСЃСЊ РїРµСЂРµР±РѕСЂ СѓРєР»Р°РґС‹РІР°РµС‚СЃСЏ РІ SCAN_BUDGET_MS; РµСЃР»Рё РЅРёС‡РµРіРѕ
             * РЅРµ РЅР°С€Р»РѕСЃСЊ вЂ” СЃС‚Р°СЂС‚СѓРµРј fallback Рё РґР°С‘Рј СЂР°Р±РѕС‚Р°С‚СЊ AutoRotator.
             */
            val scanStartedAt = System.currentTimeMillis()
            var candidateNo = 0
            var scanTimedOut = false
            val forced = AutopilotStore.forcedStrategy()
            val ordered = if (forced == null) {
                candidates
            } else {
                AppLog.i(TAG, "РђРІС‚РѕРїРёР»РѕС‚: РїРµСЂРІРѕР№ РїСЂРѕР±СѓРµРј $forced")
                candidates.sortedBy { if (it.name == forced) 0 else 1 }
            }
            for (strategy in ordered) {
                if (stopping) return
                candidateNo++
                if (System.currentTimeMillis() - scanStartedAt > SCAN_BUDGET_MS) {
                    scanTimedOut = true
                    AppLog.w(
                        TAG,
                        "РџРµСЂРµР±РѕСЂ РѕСЃС‚Р°РЅРѕРІР»РµРЅ РїРѕ РІСЂРµРјРµРЅРё (${SCAN_BUDGET_MS / 1000} СЃ, " +
                            "РїСЂРѕРІРµСЂРµРЅРѕ $candidateNo РёР· ${candidates.size}). " +
                            "РџСЂРѕР±СѓСЋ fallback, РґР°Р»СЊС€Рµ РїРѕРґС…РІР°С‚РёС‚ AutoRotator."
                    )
                    break
                }

                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р·Р°РІРµСЂС€РёР»СЃСЏ СЃР°Рј (code=$code)")
                }
                // РџСЂРѕРіСЂРµСЃСЃ РІ РєР°СЂС‚РѕС‡РєРµ СЃРѕСЃС‚РѕСЏРЅРёСЏ: РІРёРґРЅРѕ, С‡С‚Рѕ РїРµСЂРµР±РѕСЂ РёРґС‘С‚,
                // Р° РЅРµ В«Р·Р°РІРёСЃР»Рѕ РЅР° РїРѕРґРєР»СЋС‡РµРЅРёРёВ».
                VpnRuntime.update {
                    it.copy(presetName = "РџСЂРѕРІРµСЂРєР° $candidateNo/${candidates.size}")
                }

                try {
                    AppLog.i(
                        TAG,
                        "РџСЂРѕР±СѓРµРј $candidateNo/${candidates.size} ${strategy.name}: " +
                            EngineConfig.argsPreview(strategy, protectArg, quicFakePath)
                    )
                    proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFakePath, denyUdp = denyUdpFor(strategy)))
                    byeDpi = proxy

                    if (!proxy.awaitSocksReady(4_000)) {
                        AppLog.w(
                            TAG,
                            "${strategy.name}: SOCKS-РїРѕСЂС‚ РЅРµ РѕС‚РєСЂС‹Р»СЃСЏ вЂ” ${proxy.failureSummary()}"
                        )
                        proxy.stop()
                        byeDpi = null
                        continue
                    }

                    /*
                     * РџСЂРѕРІРµСЂСЏРµРј API YouTube. РњРµРґРёР°-С…РѕСЃС‚
                     * redirector.googlevideo.com СЃСЋРґР° РЅРµ РіРѕРґРёС‚СЃСЏ: РЅР° С‡Р°СЃС‚Рё
                     * СЃРµС‚РµР№ РѕРЅ РЅРµ РѕС‚РІРµС‡Р°РµС‚ РЅР° TLS, С…РѕС‚СЏ РІРёРґРµРѕ РіСЂСѓР·РёС‚СЃСЏ
                     * С‡РµСЂРµР· РґСЂСѓРіРёРµ googlevideo-С…РѕСЃС‚С‹. РР·-Р·Р° РЅРµРіРѕ РїСЂРёР»РѕР¶РµРЅРёРµ
                     * РІС‹Р±РёСЂР°Р»Рѕ OOB3/fallback Рё С‚СЂР°С‚РёР»Рѕ РїРѕ 5 СЃРµРєСѓРЅРґ РЅР°
                     * РєР°Р¶РґРѕРіРѕ РєР°РЅРґРёРґР°С‚Р°.
                     */
                    var apiResult = proxy.probeTlsHostname(
                        "youtubei.googleapis.com", 443, SELECT_PROBE_TIMEOUT_MS
                    )
                    /*
                     * РџРµСЂРІР°СЏ РїСЂРѕР±Р° СЃСЂР°Р·Сѓ РїРѕСЃР»Рµ СЃС‚Р°СЂС‚Р° ciadpi РёРЅРѕРіРґР° Р»РѕРІРёС‚
                     * С‚Р°Р№РјР°СѓС‚ (Р»РѕРі 0.9.7: AUTOPILOT_CUSTOM РЅРµ РїСЂРѕС€С‘Р», Р°
                     * PER_HOST_YT СЃР»РµРґРѕРј вЂ” СЃСЂР°Р·Сѓ OK). РџРѕРІС‚РѕСЂСЏРµРј РѕРґРёРЅ СЂР°Р·,
                     * РёРЅР°С‡Рµ СЂР°Р±РѕС‡РёР№ РїСЂРµСЃРµС‚ РѕС‚Р±СЂР°СЃС‹РІР°РµС‚СЃСЏ Р·СЂСЏ.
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
                            "${strategy.name}: ${apiResult.failure} вЂ” СЌС‚Рѕ СЃРµС‚СЊ/DNS, " +
                                "Р° РЅРµ СЃС‚СЂР°С‚РµРіРёСЏ. РџРµСЂРµР±РѕСЂ РѕСЃС‚Р°РЅРѕРІР»РµРЅ: ${apiResult.detail}"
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
                    AppLog.w(TAG, "${strategy.name}: РѕС€РёР±РєР° Р·Р°РїСѓСЃРєР°/РїСЂРѕР±С‹: ${e.message}")
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    byeDpi = null
                }
            }

            if (chosen?.name == "PER_HOST_YT_TLSREC") {
                // РЈ СЌС‚РѕРіРѕ РєР°РЅРґРёРґР°С‚Р° media-РіСЂСѓРїРїР° вЂ” TLS-record (РёРЅРґРµРєСЃ 1).
                // Р—Р°РїРѕРјРёРЅР°РµРј, С‡С‚РѕР±С‹ РїРѕСЃР»РµРґСѓСЋС‰РёРµ СЂРѕС‚Р°С†РёРё РЅРµ РІРµСЂРЅСѓР»Рё split.
                ytMediaIndex = 1
            }

            if (chosen == null && networkFailure != null) {
                throw EngineException(
                    "РќРµС‚ DNS/РјР°СЂС€СЂСѓС‚Р° (${networkFailure.failure}): " +
                        "${networkFailure.detail}. РџСЂРѕРІРµСЂСЊС‚Рµ РёРЅС‚РµСЂРЅРµС‚ Рё DNS; " +
                        "РїРµСЂРµР±РѕСЂ СЃС‚СЂР°С‚РµРіРёР№ РѕСЃС‚Р°РЅРѕРІР»РµРЅ, С‡С‚РѕР±С‹ РЅРµ С‚СЂР°С‚РёС‚СЊ РІСЂРµРјСЏ."
                )
            }

            if (chosen == null) {
                // РќРё РѕРґРЅР° РЅРѕРІР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ РЅРµ РїСЂРѕС€Р»Р° YouTube. Р—Р°РїСѓСЃРєР°РµРј
                // РїСЂРѕРІРµСЂРµРЅРЅС‹Р№ fallback, С‡С‚РѕР±С‹ РЅРµ РѕСЃС‚Р°РІРёС‚СЊ РїРѕР»СЊР·РѕРІР°С‚РµР»СЏ
                // РІРѕРѕР±С‰Рµ Р±РµР· С‚СѓРЅРЅРµР»СЏ.
                /*
                 * Fallback СЃРѕР±РёСЂР°РµРј РёР· РўР•РљРЈР©РРҐ РёРЅРґРµРєСЃРѕРІ РіСЂСѓРїРї, Р° РЅРµ РёР· РЅСѓР»РµР№:
                 * РёРЅР°С‡Рµ РїРѕСЃР»Рµ РЅРµСѓРґР°С‡РЅРѕРіРѕ СЃС‚Р°СЂС‚Р° С‚РµСЂСЏР»РёСЃСЊ РїРѕРґРѕР±СЂР°РЅРЅС‹Рµ
                 * Discord/X/media-РІР°СЂРёР°РЅС‚С‹ (Р»РѕРі 0.9.9: PER_HOST_YT СЃ dc=0,
                 * Discord РЅРµ СЂР°Р±РѕС‚Р°Р» РґРѕ СЂРѕС‚Р°С†РёРё).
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
                    "РќРё РѕРґРЅР° СЃС‚СЂР°С‚РµРіРёСЏ РЅРµ РїСЂРѕС€Р»Р° TLS-РїСЂРѕР±Сѓ YouTube" +
                        (if (scanTimedOut) " (РїРµСЂРµР±РѕСЂ РїСЂРµСЂРІР°РЅ РїРѕ С‚Р°Р№РјР°СѓС‚Сѓ)" else "") +
                        ". Р—Р°РїСѓСЃРєР°РµРј ${fallback.name} РєР°Рє fallback, " +
                        "РґР°Р»СЊС€Рµ РїРѕРґР±РѕСЂ РїСЂРѕРґРѕР»Р¶РёС‚ AutoRotator."
                )
                val proxy = ByeDpiProcess(this)
                proxy.onUnexpectedExit = { code ->
                    onEngineFailed("ciadpi Р·Р°РІРµСЂС€РёР»СЃСЏ СЃР°Рј (code=$code)")
                }
                proxy.start(EngineConfig.byedpiArgs(fallback, protectArg, quicFakePath, denyUdp = denyUdpFor(fallback)))
                if (!proxy.awaitSocksReady(5_000)) {
                    val summary = proxy.failureSummary()
                    try {
                        proxy.stop()
                    } catch (_: Throwable) {
                    }
                    throw EngineException(
                        "ciadpi РЅРµ РѕС‚РєСЂС‹Р» SOCKS-РїРѕСЂС‚ " +
                            "${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}: $summary"
                    )
                }
                chosen = fallback
                byeDpi = proxy
            }

            val selected = chosen ?: throw EngineException("РќРµ РІС‹Р±СЂР°РЅР° СЃС‚СЂР°С‚РµРіРёСЏ")
            activeStrategy = selected
            AppLog.i(
                TAG,
                "Р’С‹Р±СЂР°РЅР° СЃС‚СЂР°С‚РµРіРёСЏ ${selected.name}: " +
                    EngineConfig.argsPreview(selected, protectArg, quicFakePath)
            )

            if (stopping) return

            // 3. РЎРѕР·РґР°С‘Рј TUN. Р’РµСЃСЊ С‚СЂР°С„РёРє, РєСЂРѕРјРµ РЅР°С€РµРіРѕ UID, РёРґС‘С‚ РІ РЅРµРіРѕ.
            //    РџСЂРё null вЂ” РѕРґРЅР° РїРѕРІС‚РѕСЂРЅР°СЏ РїРѕРїС‹С‚РєР° Рё РїРѕРЅСЏС‚РЅР°СЏ РѕС€РёР±РєР°.
            var pfd = establishTunnel()

            /*
             * Р•СЃР»Рё РјС‹ РІРєР»СЋС‡РёР»Рё СЃРµР±СЏ РІ VPN СЂР°РґРё РїСЂРѕРєСЃРё, РѕР±СЏР·Р°РЅР° СЂР°Р±РѕС‚Р°С‚СЊ
             * Р·Р°С‰РёС‚Р° СЃРѕРєРµС‚РѕРІ. РРЅР°С‡Рµ РёСЃС…РѕРґСЏС‰РёРµ ciadpi СѓР№РґСѓС‚ РѕР±СЂР°С‚РЅРѕ РІ TUN
             * Рё РїРѕР»СѓС‡РёС‚СЃСЏ РїРµС‚Р»СЏ: РёРЅС‚РµСЂРЅРµС‚ В«РµСЃС‚СЊВ», РЅРѕ РЅРёС‡РµРіРѕ РЅРµ РѕС‚РєСЂС‹РІР°РµС‚СЃСЏ.
             * РџСЂРѕРІРµСЂСЏРµРј protect() РЅР° РЅР°СЃС‚РѕСЏС‰РµРј СЃРѕРєРµС‚Рµ СЃСЂР°Р·Сѓ РїРѕСЃР»Рµ establish
             * Рё РїСЂРё РЅРµСѓРґР°С‡Рµ РїРµСЂРµСЃРѕР·РґР°С‘Рј TUN СѓР¶Рµ Р±РµР· СЃРµР±СЏ.
             */
            if (TelegramPrefs.viaBypass() && protectServer != null &&
                !forceExcludeSelf && !canProtectSockets()
            ) {
                AppLog.w(
                    TAG,
                    "protect() РЅРµ СЂР°Р±РѕС‚Р°РµС‚ вЂ” РїРµСЂРµСЃРѕР·РґР°СЋ TUN Р±РµР· РІРєР»СЋС‡РµРЅРёСЏ РїСЂРёР»РѕР¶РµРЅРёСЏ " +
                        "РІ VPN (РїСЂРѕРєСЃРё РїРѕР№РґС‘С‚ РЅР°РїСЂСЏРјСѓСЋ)"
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
            AppLog.i(TAG, "TUN СЃРѕР·РґР°РЅ, fd=${pfd.fd}")
            AppLog.i(
                TAG,
                "РњР°СЂС€СЂСѓС‚: РїСЂРёР»РѕР¶РµРЅРёРµ РІ VPN=${TelegramPrefs.viaBypass() && !forceExcludeSelf}, " +
                    "protect=${protectServer != null}, " +
                    "mapdns=${supercellMapDns.size} Р·Р°РїРёСЃРµР№, " +
                    "DNS=${if (supercellMapDns.isNotEmpty()) VpnConfig.MAPDNS_ADDRESS else "РїСѓР±Р»РёС‡РЅС‹Р№"}"
            )

            if (stopping) return

            // 4. Р—Р°РїСѓСЃРєР°РµРј tun2socks.
            val socks = Tun2Socks()
            socks.onStopped = { code ->
                onEngineFailed("hev Р·Р°РІРµСЂС€РёР»СЃСЏ СЃР°Рј (code=$code)")
            }
            socks.start(
                pfd.fd,
                EngineConfig.tun2SocksConfig(
                    filesDir,
                    if (SupercellDns.enabled()) supercellMapDns else emptyMap()
                )
            )
            tun2Socks = socks

            // Р”Р°С‘Рј hev С€Р°РЅСЃ СЃСЂР°Р·Сѓ СЃРѕРѕР±С‰РёС‚СЊ РѕР± РѕС€РёР±РєРµ (РЅР°РїСЂРёРјРµСЂ, РєСЂРёРІРѕР№ РєРѕРЅС„РёРі).
            Thread.sleep(200)
            if (!socks.isRunning) {
                throw EngineException("hev РЅРµ Р·Р°РїСѓСЃС‚РёР»СЃСЏ. РЎРјРѕС‚СЂРёС‚Рµ hev.log Рё Logcat (ZapretHev).")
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
            // РўСѓРЅРЅРµР»СЊ РїРѕРґРЅСЏР»СЃСЏ вЂ” СЃС‚Р°СЂР°СЏ РѕС€РёР±РєР° Р±РѕР»СЊС€Рµ РЅРµ Р°РєС‚СѓР°Р»СЊРЅР°.
            NotificationHelper.clearProblem(this, NotificationHelper.Target.VPN)
            AppLog.i(TAG, "VPN СЂР°Р±РѕС‚Р°РµС‚: TUN в†’ hev в†’ SOCKS5 в†’ ciadpi (${selected.name})")
            /*
             * Р•СЃР»Рё РїСЂРѕРєСЃРё СѓР¶Рµ Р·Р°РїСѓС‰РµРЅ, РµРіРѕ СЃС‚Р°СЂС‹Рµ СЃРѕРµРґРёРЅРµРЅРёСЏ СѓСЃС‚Р°РЅРѕРІР»РµРЅС‹
             * РЅР°РїСЂСЏРјСѓСЋ. РўРµРїРµСЂСЊ РјР°СЂС€СЂСѓС‚ РґСЂСѓРіРѕР№ вЂ” РїСЂРѕСЃРёРј РїРµСЂРµРїРѕРґРєР»СЋС‡РёС‚СЊСЃСЏ.
             */
            if (TelegramPrefs.viaBypass()) {
                TelegramProxyService.reload(this)
            }
            if (AutopilotStore.isManual()) {
                // Р СѓС‡РЅРѕР№ РїСЂРµСЃРµС‚: РїРѕР»СЊР·РѕРІР°С‚РµР»СЊ РІС‹Р±СЂР°Р» СЃС‚СЂР°С‚РµРіРёСЋ СЃР°Рј, РїРѕСЌС‚РѕРјСѓ
                // РєР°РЅР°СЂРµР№РєРё РЅРµ РґРѕР»Р¶РЅС‹ РµС‘ РїРѕРґРјРµРЅСЏС‚СЊ. Р”РёР°РіРЅРѕСЃС‚РёРєР° РђРІС‚РѕРїРёР»РѕС‚Р°
                // РїСЂРё СЌС‚РѕРј СЂР°Р±РѕС‚Р°РµС‚ РєР°Рє РѕР±С‹С‡РЅРѕ.
                AppLog.i(
                    TAG,
                    "Р СѓС‡РЅРѕР№ СЂРµР¶РёРј: ${AutopilotStore.manualPreset() ?: "РїСЂРµСЃРµС‚"} вЂ” " +
                        "Р°РІС‚Рѕ-СЂРѕС‚Р°С†РёСЏ РѕС‚РєР»СЋС‡РµРЅР°"
                )
            } else {
                startAutoRotator()
            }
        } catch (t: Throwable) {
            val base = t.message ?: t.javaClass.simpleName
            // Р•СЃР»Рё СЂСЏРґРѕРј СЂР°Р±РѕС‚Р°РµС‚ С‡СѓР¶РѕР№ VPN, Р±РѕР»СЊС€РёРЅСЃС‚РІРѕ СЃР±РѕРµРІ РѕР±СЉСЏСЃРЅСЏРµС‚СЃСЏ
            // РёРјРµРЅРЅРѕ РёРј вЂ” РґРѕР±Р°РІР»СЏРµРј РїРѕРґСЃРєР°Р·РєСѓ РїСЂСЏРјРѕ РІ СЃРѕРѕР±С‰РµРЅРёРµ РѕР± РѕС€РёР±РєРµ.
            val conflict = VpnConflict.check(this)
            val message = if (conflict.detected) {
                base + "\n" + VpnConflict.describe(this, conflict)
            } else {
                base
            }
            AppLog.e(TAG, "РќРµ СѓРґР°Р»РѕСЃСЊ Р·Р°РїСѓСЃС‚РёС‚СЊ РґРІРёР¶РѕРє: $message", t)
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
     * Р“РѕС‚РѕРІРёС‚ SOCKS-РїРѕСЂС‚ РЅР° СЃРµСЃСЃРёСЋ: СѓР±РёСЂР°РµС‚ Р·Р°РІРёСЃС€РёРµ ciadpi Рё РІС‹Р±РёСЂР°РµС‚
     * СЃРІРѕР±РѕРґРЅС‹Р№ РїРѕСЂС‚ (1080, РµСЃР»Рё РѕРЅ СЃРІРѕР±РѕРґРµРЅ).
     *
     * РџРѕСЂС‚ С„РёРєСЃРёСЂСѓРµС‚СЃСЏ РІ [EngineConfig] РґРѕ Р·Р°РїСѓСЃРєР° ciadpi, РїРѕСЌС‚РѕРјСѓ
     * Р°СЂРіСѓРјРµРЅС‚С‹ `-p`, РєРѕРЅС„РёРі hev Рё РІСЃРµ TLS-РїСЂРѕР±С‹ РёСЃРїРѕР»СЊР·СѓСЋС‚ РѕРґРЅРѕ Р·РЅР°С‡РµРЅРёРµ.
     */
    private fun prepareSocksPort() {
        try {
            val stale = StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            if (stale > 0) {
                AppLog.w(TAG, "РџРµСЂРµРґ СЃС‚Р°СЂС‚РѕРј Р·Р°РІРµСЂС€РµРЅРѕ Р·Р°РІРёСЃС€РёС… ciadpi: $stale")
            }
        } catch (t: Throwable) {
            // РќРµ РєСЂРёС‚РёС‡РЅРѕ: РµСЃР»Рё /proc РЅРµРґРѕСЃС‚СѓРїРµРЅ, РїСЂРѕСЃС‚Рѕ СЃС‚Р°СЂС‚СѓРµРј РєР°Рє СЂР°РЅСЊС€Рµ.
            AppLog.w(TAG, "РџРѕРёСЃРє Р·Р°РІРёСЃС€РёС… ciadpi РЅРµ СѓРґР°Р»СЃСЏ: ${t.message}")
        }

        val port = PortPicker.pickSocksPort(
            EngineConfig.SOCKS_HOST,
            EngineConfig.DEFAULT_SOCKS_PORT
        )
        if (port <= 0) {
            throw EngineException(
                "РќРµ СѓРґР°Р»РѕСЃСЊ РїРѕРґРѕР±СЂР°С‚СЊ СЃРІРѕР±РѕРґРЅС‹Р№ Р»РѕРєР°Р»СЊРЅС‹Р№ РїРѕСЂС‚ РґР»СЏ SOCKS5. " +
                    "Р—Р°РєСЂРѕР№С‚Рµ РґСЂСѓРіРёРµ РєРѕРїРёРё РїСЂРёР»РѕР¶РµРЅРёСЏ Рё РїРѕРїСЂРѕР±СѓР№С‚Рµ СЃРЅРѕРІР°."
            )
        }

        if (port != EngineConfig.DEFAULT_SOCKS_PORT) {
            AppLog.w(
                TAG,
                "РџРѕСЂС‚ ${EngineConfig.DEFAULT_SOCKS_PORT} Р·Р°РЅСЏС‚ вЂ” РёСЃРїРѕР»СЊР·СѓСЋ $port " +
                    "(ciadpi, hev Рё РїСЂРѕР±С‹ РїРµСЂРµРєР»СЋС‡РµРЅС‹ РЅР° РЅРµРіРѕ)"
            )
        }
        EngineConfig.useSocksPort(port)
        AppLog.i(TAG, "SOCKS5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT}")
    }

    /**
     * UDP РЅРµ Р·Р°РїСЂРµС‰Р°РµРј: СЃ РѕС‚РєР»СЋС‡С‘РЅРЅС‹Рј mapdns DNS СѓС…РѕРґРёС‚ РЅР° РїСѓР±Р»РёС‡РЅС‹Рµ
     * СЃРµСЂРІРµСЂС‹ РїРѕ UDP, Р° -U РµРіРѕ Р±С‹ СѓР±РёР». РџСЂРѕР±Р»РµРјР° РІРёРґРµРѕ РѕРєР°Р·Р°Р»Р°СЃСЊ РІ
     * fake-IP mapdns (198.18.x.x), Р° РЅРµ РІ QUIC.
     */
    private fun denyUdpFor(strategy: EngineConfig.Strategy): Boolean = false

    /** РЎРѕС…СЂР°РЅС‘РЅРЅС‹Р№ РІС‹Р±РѕСЂ РґР»СЏ UI: СЂСѓС‡РЅРѕР№ РїСЂРµСЃРµС‚, Autopilot #N РёР»Рё Р±Р°Р·РѕРІР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ. */
    private fun storedPresetLabel(): String {
        AutopilotStore.manualPreset()?.let { return it }
        return AutopilotStore.forcedStrategy() ?: EngineConfig.strategies().first().name
    }

    private fun isCellularNetwork(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return false
        // Р•СЃР»Рё VPN СѓР¶Рµ РїРѕРґРЅСЏС‚, activeNetwork вЂ” СЌС‚Рѕ РЅР°С€ TUN СЃ TRANSPORT_VPN.
        // РџРѕСЌС‚РѕРјСѓ СЃРЅР°С‡Р°Р»Р° СЃРјРѕС‚СЂРёРј underlyingNetworks.
        // Р’С‹Р·С‹РІР°РµС‚СЃСЏ РґРѕ establish(), РєРѕРіРґР° activeNetwork вЂ” РµС‰С‘ СЃРѕС‚РѕРІР°СЏ СЃРµС‚СЊ.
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
                    ProbeResult.fail(ProbeFailure.IO, "ciadpi РЅРµ Р·Р°РїСѓС‰РµРЅ")
                } else if (host == "pbs.twimg.com") {
                    // РњРµРґРёР° X: РєР°С‡Р°РµРј СЂРµР°Р»СЊРЅСѓСЋ СЃС‚Р°С‚РёРєСѓ abs.twimg.com, Р° РЅРµ
                    // РєРѕСЂРµРЅСЊ pbs.twimg.com (С‚РѕС‚ РѕС‚РґР°С‘С‚ HTTP 400 Рё В«OKВ» РґР°Р¶Рµ
                    // РєРѕРіРґР° РєР°СЂС‚РёРЅРєРё РЅРµ РіСЂСѓР·СЏС‚СЃСЏ). Р”РѕРјРµРЅ РїРµСЂРµРґР°С‘Рј РІ SOCKS,
                    // С‡С‚РѕР±С‹ РїСЂРѕРІРµСЂРёС‚СЊ РёРјРµРЅРЅРѕ per-host РіСЂСѓРїРїСѓ xm.
                    proxy.probeHttpsHostname(
                        "abs.twimg.com", 443, 6_000, "/favicons/twitter.ico"
                    )
                } else if (host == "discord.com") {
                    // Discord: HTTP /api/v9/gateway РѕС‚РґР°С‘С‚ 403/429 Р·Р°
                    // Cloudflare РґР°Р¶Рµ РїСЂРё Р¶РёРІРѕРј Discord Рё РґР°С‘С‚ Р»РѕР¶РЅС‹Р№ FAIL,
                    // РёР·-Р·Р° РєРѕС‚РѕСЂРѕРіРѕ РєР°РЅР°СЂРµР№РєР° Р·СЂСЏ РєСЂСѓС‚РёР»Р° dc. РџСЂРѕРІРµСЂСЏРµРј TLS
                    // Рё, РєР°Рє РђРІС‚РѕРїРёР»РѕС‚, РїСЂРѕР±СѓРµРј gateway.discord.gg.
                    val main = proxy.probeTlsHostname("discord.com", 443, 6_000)
                    if (main.ok) {
                        main
                    } else {
                        proxy.probeTlsHostname("gateway.discord.gg", 443, 6_000)
                    }
                } else if (isXHost(host)) {
                    /*
                     * X РїСЂРѕРІРµСЂСЏРµРј РґР°РЅРЅС‹РјРё, Р° РЅРµ СЂСѓРєРѕРїРѕР¶Р°С‚РёРµРј: РІ Р»РѕРіР°С… 0.6.2
                     * Рё api.x.com, Рё РјРµРґРёР° РѕС‚РґР°РІР°Р»Рё С‚РѕР»СЊРєРѕ СЃРµСЂРІРµСЂРЅС‹Р№ РїРѕР»С‘С‚
                     * TLS (~340-530 Р±Р°Р№С‚) Рё Р·Р°РєСЂС‹РІР°Р»РёСЃСЊ, РЅРѕ startHandshake()
                     * РїСЂРё СЌС‚РѕРј РїСЂРѕС…РѕРґРёР» Рё СЂРѕС‚Р°С†РёРё РЅРµ Р±С‹Р»Рѕ.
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
                    AppLog.w(TAG, "Р РѕС‚Р°С‚РѕСЂ: executor РѕСЃС‚Р°РЅРѕРІР»РµРЅ: ${e.message}")
                }
            }
        ).also { it.start() }
    }

    private fun stopAutoRotator() {
        autoRotator?.stop()
        autoRotator = null
    }

    /**
     * РҐРѕСЃС‚С‹ X/Twitter, РґР»СЏ РєРѕС‚РѕСЂС‹С… РєР°РЅР°СЂРµР№РєР° РїСЂРѕРІРµСЂСЏРµС‚ СЂРµР°Р»СЊРЅС‹Рµ РґР°РЅРЅС‹Рµ
     * (HTTP-РѕС‚РІРµС‚), Р° РЅРµ С‚РѕР»СЊРєРѕ TLS-СЂСѓРєРѕРїРѕР¶Р°С‚РёРµ.
     */
    private fun isXHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower.endsWith("x.com") ||
            lower.endsWith("twitter.com") ||
            lower.endsWith("t.co") ||
            lower.endsWith("twimg.com")
    }

    /**
     * РџРµСЂРµР·Р°РїСѓСЃРєР°РµС‚ С‚РѕР»СЊРєРѕ ciadpi, РЅРµ С‚СЂРѕРіР°СЏ TUN/hev.
     *
     * Р­С‚Рѕ РїРѕР·РІРѕР»СЏРµС‚ СЃРјРµРЅРёС‚СЊ СЃС‚СЂР°С‚РµРіРёСЋ Р±РµР· РїРµСЂРµСЃРѕР·РґР°РЅРёСЏ VPN: hev РѕСЃС‚Р°С‘С‚СЃСЏ
     * РЅР° РјРµСЃС‚Рµ, РїСЂРёР»РѕР¶РµРЅРёСЏ РїРµСЂРµРїРѕРґРєР»СЋС‡Р°СЋС‚СЃСЏ Рє РЅРѕРІРѕРјСѓ SOCKS-РїРѕСЂС‚Сѓ.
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
                AppLog.w(TAG, "Р РѕС‚Р°С†РёСЏ: РѕС€РёР±РєР° РѕСЃС‚Р°РЅРѕРІРєРё ciadpi: ${t.message}")
            }
            byeDpi = null
            // Р•СЃР»Рё destroyForcibly РЅРµ СѓСЃРїРµР», РїСЂРѕС†РµСЃСЃ РјРѕРі РѕСЃС‚Р°С‚СЊСЃСЏ Рё РґРµСЂР¶Р°С‚СЊ
            // SOCKS-РїРѕСЂС‚. РўРѕРіРґР° СЃР»РµРґСѓСЋС‰РёР№ ciadpi СѓРїР°Р» Р±С‹ СЃ code=255.
            try {
                StaleProcesses.killAll(ByeDpiProcess.BINARY_NAME)
            } catch (t: Throwable) {
                AppLog.w(TAG, "Р РѕС‚Р°С†РёСЏ: СѓР±РѕСЂРєР° Р·Р°РІРёСЃС€РёС… ciadpi РЅРµ СѓРґР°Р»Р°СЃСЊ: ${t.message}")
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
            onEngineFailed("ciadpi Р·Р°РІРµСЂС€РёР»СЃСЏ СЃР°Рј (code=$code)")
        }

        return try {
            proxy.start(EngineConfig.byedpiArgs(strategy, protectArg, quicFake, denyUdp = denyUdpFor(strategy)))
            if (!proxy.awaitSocksReady(6_000)) {
                AppLog.w(
                    TAG,
                    "Р РѕС‚Р°С†РёСЏ: ${strategy.name} РЅРµ РѕС‚РєСЂС‹Р» SOCKS-РїРѕСЂС‚ вЂ” ${proxy.failureSummary()}"
                )
                proxy.stop()
                false
            } else {
                byeDpi = proxy
                AppLog.i(TAG, "Р РѕС‚Р°С†РёСЏ: ciadpi РїРµСЂРµР·Р°РїСѓС‰РµРЅ СЃРѕ СЃС‚СЂР°С‚РµРіРёРµР№ ${strategy.name}")
                true
            }
        } catch (t: Throwable) {
            AppLog.e(TAG, "Р РѕС‚Р°С†РёСЏ: РѕС€РёР±РєР° Р·Р°РїСѓСЃРєР° ${strategy.name}: ${t.message}", t)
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
            // Р’Рѕ РІСЂРµРјСЏ РґРёР°РіРЅРѕСЃС‚РёРєРё РђРІС‚РѕРїРёР»РѕС‚Р° Р¶РёРІР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ РґРѕР»Р¶РЅР° Р±С‹С‚СЊ
            // РЅРµРёР·РјРµРЅРЅРѕР№: РёРЅР°С‡Рµ С‚Р°Р±Р»РёС†Р° Рё РїСЂРѕРІРµСЂРєР° РјРµСЂСЏСЋС‚СЃСЏ РЅР° СЂР°Р·РЅС‹С…
            // СЃС‚СЂР°С‚РµРіРёСЏС…, Р° restartByeDpi СѓР±РёРІР°РµС‚ РІСЂРµРјРµРЅРЅС‹Р№ ciadpi.
            AppLog.i(TAG, "РђРІС‚РѕРїРёР»РѕС‚: РёРґС‘С‚ РґРёР°РіРЅРѕСЃС‚РёРєР°, СЂРѕС‚Р°С†РёСЏ $key РѕС‚Р»РѕР¶РµРЅР°")
            return
        }

        rotateInProgress = true
        try {
            val current = activeStrategy ?: return
            if (current.name == "AUTOPILOT_CUSTOM") {
                // РљР°СЃС‚РѕРјРЅСѓСЋ СЃС‚СЂР°С‚РµРіРёСЋ РІС‹Р±СЂР°Р» РђРІС‚РѕРїРёР»РѕС‚ РїРѕСЃР»Рµ СЂРµР°Р»СЊРЅС‹С…
                // РїСЂРѕРІРµСЂРѕРє. РђРІС‚Рѕ-СЂРѕС‚Р°С†РёСЏ РЅРµ РґРѕР»Р¶РЅР° РїРѕРґРјРµРЅСЏС‚СЊ РµС‘ РѕР±СЂР°С‚РЅРѕ
                // РЅР° PER_HOST_YT: РёРЅР°С‡Рµ РІ РіР»Р°РІРЅРѕРј РјРµРЅСЋ СЃРЅРѕРІР° РїРѕСЏРІР»СЏРµС‚СЃСЏ
                // СЃС‚Р°СЂС‹Р№ РїСЂРµСЃРµС‚, С…РѕС‚СЏ РђРІС‚РѕРїРёР»РѕС‚ СѓР¶Рµ РІСЃС‘ РїСЂРѕРІРµСЂРёР».
                AppLog.i(TAG, "РђРІС‚РѕРїРёР»РѕС‚: РєР°СЃС‚РѕРјРЅР°СЏ СЃС‚СЂР°С‚РµРіРёСЏ РЅРµ СЂРѕС‚РёСЂСѓРµС‚СЃСЏ Р°РІС‚РѕРјР°С‚РёС‡РµСЃРєРё")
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
                AppLog.i(TAG, "AUTO $key: РїРµСЂРµРєР»СЋС‡РµРЅРѕ РЅР° РІР°СЂРёР°РЅС‚ $nextIndex")
            } else {
                AppLog.e(TAG, "AUTO $key: РІР°СЂРёР°РЅС‚ $nextIndex РЅРµ Р·Р°РїСѓСЃС‚РёР»СЃСЏ, РІРѕР·РІСЂР°С‰Р°РµРј С‚РµРєСѓС‰РёР№")
                if (restartByeDpi(current, stopExisting = false)) {
                    activeStrategy = current
                    VpnRuntime.update {
                        it.copy(
                            presetName = current.name,
                            lastEvent = "РќРµ СѓРґР°Р»РѕСЃСЊ РїСЂРёРјРµРЅРёС‚СЊ РІР°СЂРёР°РЅС‚ $nextIndex вЂ” РѕСЃС‚Р°Р»СЃСЏ ${current.name}"
                        )
                    }
                    updateNotification()
                } else {
                    onEngineFailed("AUTO: РЅРµ СѓРґР°Р»РѕСЃСЊ РїРѕРґРЅСЏС‚СЊ РЅРё РЅРѕРІС‹Р№, РЅРё С‚РµРєСѓС‰РёР№ РІР°СЂРёР°РЅС‚")
                }
            }
        } finally {
            rotateInProgress = false
        }
    }

    /**
     * РљРѕРїРёСЂСѓРµС‚ QUIC Initial РёР· assets РІ filesDir: ciadpi РїСЂРёРЅРёРјР°РµС‚ -l С‚РѕР»СЊРєРѕ
     * РїСѓС‚СЊ Рє С„Р°Р№Р»Сѓ. Р­С‚Рѕ РЅСѓР¶РЅРѕ РґР»СЏ UDP-only РіСЂСѓРїРїС‹ PER_HOST_YT.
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
                AppLog.i(TAG, "QUIC fake РіРѕС‚РѕРІ: ${out.length()} Р±Р°Р№С‚")
                out.absolutePath
            } else {
                AppLog.w(TAG, "QUIC fake РїСѓСЃС‚РѕР№; UDP-РіСЂСѓРїРїР° РѕС‚РєР»СЋС‡РµРЅР°")
                null
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "QUIC fake РЅРµРґРѕСЃС‚СѓРїРµРЅ: ${e.message}")
            null
        }
    }

    private fun establishTunnel(): ParcelFileDescriptor {
        val foreignVpn = activeVpnTransports()
        if (foreignVpn.isNotEmpty()) {
            AppLog.w(
                TAG,
                "РђРєС‚РёРІРµРЅ РґСЂСѓРіРѕР№ VPN-С‚СЂР°РЅСЃРїРѕСЂС‚: ${foreignVpn.joinToString()}. " +
                    "РћРЅ РјРѕР¶РµС‚ РїРѕРјРµС€Р°С‚СЊ establish()"
            )
        }

        for (attempt in 1..ESTABLISH_ATTEMPTS) {
            if (stopping) throw EngineException("РЎРѕР·РґР°РЅРёРµ TUN РїСЂРµСЂРІР°РЅРѕ РѕСЃС‚Р°РЅРѕРІРєРѕР№ VPN")

            val pfd = createTunnel()
            if (pfd != null) {
                if (attempt > 1) {
                    AppLog.i(TAG, "establish() СѓРґР°Р»СЃСЏ СЃ РїРѕРїС‹С‚РєРё $attempt")
                }
                return pfd
            }

            AppLog.w(TAG, "establish() РІРµСЂРЅСѓР» null (РїРѕРїС‹С‚РєР° $attempt РёР· $ESTABLISH_ATTEMPTS)")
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
     * РЎРѕР·РґР°С‘С‚ РЅРѕРІС‹Р№ Builder Рё РїС‹С‚Р°РµС‚СЃСЏ РїРѕРґРЅСЏС‚СЊ TUN.
     *
     * Builder СЃРѕР·РґР°С‘С‚СЃСЏ Р·Р°РЅРѕРІРѕ РЅР° РєР°Р¶РґСѓСЋ РїРѕРїС‹С‚РєСѓ: РїРѕРІС‚РѕСЂРЅС‹Р№ establish()
     * РЅР° С‚РѕРј Р¶Рµ РѕР±СЉРµРєС‚Рµ РїРѕСЃР»Рµ null РЅРµ РіР°СЂР°РЅС‚РёСЂРѕРІР°РЅ, Р° РїРѕРІС‚РѕСЂРЅРѕРµ РґРѕР±Р°РІР»РµРЅРёРµ
     * РјР°СЂС€СЂСѓС‚РѕРІ РЅР° С‚РѕРј Р¶Рµ Builder РЅРµ РґР°С‘С‚ РїСЂРµРґСЃРєР°Р·СѓРµРјРѕРіРѕ СЂРµР·СѓР»СЊС‚Р°С‚Р°.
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
             * В«Р’РЅСѓС‚СЂРµРЅРЅРёР№В» DNS mapdns: РѕРЅ РѕС‚РІРµС‡Р°РµС‚ Р·Р° РёРіСЂРѕРІС‹Рµ С…РѕСЃС‚С‹
             * Supercell СЂРµР°Р»СЊРЅС‹РјРё Р°РґСЂРµСЃР°РјРё РїСЂРѕРєСЃРё Null's Proxy, Р°
             * РѕСЃС‚Р°Р»СЊРЅС‹Рј РёРјРµРЅР°Рј РІС‹РґР°С‘С‚ fake-IP, РєРѕС‚РѕСЂС‹Р№ hev РїСЂРµРІСЂР°С‰Р°РµС‚
             * РѕР±СЂР°С‚РЅРѕ РІ РёРјСЏ РїСЂРё СЃРѕРµРґРёРЅРµРЅРёРё.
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

        // addDisallowedApplication(packageName) вЂ” РєСЂРёС‚РёС‡РЅРѕ: Р±РµР· РЅРµРіРѕ РёСЃС…РѕРґСЏС‰РёРµ
        // СЃРѕРєРµС‚С‹ hev Рё ciadpi РїРѕРїР°РґСѓС‚ РІ СЃРѕР±СЃС‚РІРµРЅРЅС‹Р№ TUN Рё РїРѕР»СѓС‡РёС‚СЃСЏ РїРµС‚Р»СЏ.
        applyPerAppRules(builder)

        return builder.establish()
    }

    /**
     * РђРєС‚РёРІРЅС‹Рµ VPN-С‚СЂР°РЅСЃРїРѕСЂС‚С‹, РєСЂРѕРјРµ РЅР°С€РµРіРѕ С‚СѓРЅРЅРµР»СЏ. Р’С‹Р·С‹РІР°РµС‚СЃСЏ РґРѕ
     * establish(), РїРѕСЌС‚РѕРјСѓ РІ СЃРїРёСЃРєРµ вЂ” С‚РѕР»СЊРєРѕ С‡СѓР¶РёРµ VPN РёР»Рё Р·Р°РІРёСЃС€РёР№
     * С‚СѓРЅРЅРµР»СЊ РїСЂРµРґС‹РґСѓС‰РµРіРѕ Р·Р°РїСѓСЃРєР° СЌС‚РѕРіРѕ Р¶Рµ РїСЂРёР»РѕР¶РµРЅРёСЏ.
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
            AppLog.w(TAG, "РќРµ СѓРґР°Р»РѕСЃСЊ РїРµСЂРµС‡РёСЃР»РёС‚СЊ VPN-СЃРµС‚Рё: ${t.message}")
            emptyList()
        }
    }

    /**
     * РћР±СЉСЏСЃРЅСЏРµС‚ РїРѕР»СЊР·РѕРІР°С‚РµР»СЋ, С‡С‚Рѕ РёРјРµРЅРЅРѕ РїРѕРјРµС€Р°Р»Рѕ РїРѕРґРЅСЏС‚СЊ TUN.
     *
     * Р Р°РЅСЊС€Рµ РІ СЌС‚РѕР№ СЃРёС‚СѓР°С†РёРё Р±С‹Р» С‚РѕР»СЊРєРѕ С‚РµРєСЃС‚ В«establish() РІРµСЂРЅСѓР» nullВ»,
     * РїРѕ РєРѕС‚РѕСЂРѕРјСѓ РЅРµР»СЊР·СЏ РїРѕРЅСЏС‚СЊ, С‡С‚Рѕ РґРµР»Р°С‚СЊ.
     */
    private fun establishFailureMessage(foreignVpn: List<String>): String {
        val permissionLost = try {
            // null РѕР·РЅР°С‡Р°РµС‚, С‡С‚Рѕ СЂР°Р·СЂРµС€РµРЅРёРµ СѓР¶Рµ РІС‹РґР°РЅРѕ (РёР»Рё РЅРµ С‚СЂРµР±СѓРµС‚СЃСЏ).
            VpnService.prepare(this) != null
        } catch (_: Throwable) {
            false
        }

        // РРјСЏ РІРёРЅРѕРІРЅРёРєР° (AdGuard Рё С‚. Рї.) РІР°Р¶РЅРµРµ, С‡РµРј СЃС‚СЂРѕРєР° network.toString().
        val conflict = VpnConflict.check(this)
        val culprit = VpnConflict.culprit(conflict)

        return buildString {
            append("РќРµ СѓРґР°Р»РѕСЃСЊ РїРѕРґРЅСЏС‚СЊ VPN: establish() РІРµСЂРЅСѓР» null ")
            append("($ESTABLISH_ATTEMPTS РїРѕРїС‹С‚РєРё). ")
            when {
                permissionLost -> append(
                    "РЈ РїСЂРёР»РѕР¶РµРЅРёСЏ РЅРµС‚ СЂР°Р·СЂРµС€РµРЅРёСЏ VPN вЂ” РѕРЅРѕ РѕС‚РѕР·РІР°РЅРѕ РёР»Рё СЃР±СЂРѕС€РµРЅРѕ. " +
                        "РћС‚РєСЂРѕР№С‚Рµ ZapretByeDPI Рё РЅР°Р¶РјРёС‚Рµ В«РџРѕРґРєР»СЋС‡РёС‚СЊВ», С‡С‚РѕР±С‹ РІС‹РґР°С‚СЊ РµРіРѕ Р·Р°РЅРѕРІРѕ."
                )
                conflict.detected || foreignVpn.isNotEmpty() -> {
                    append(VpnConflict.blockedText(this@ZapretVpnService, conflict))
                    if (culprit == null && foreignVpn.isNotEmpty()) {
                        append(" РђРєС‚РёРІРЅР°СЏ VPN-СЃРµС‚СЊ: ")
                        append(foreignVpn.joinToString())
                        append('.')
                    }
                }
                else -> append(
                    "Р’РѕР·РјРѕР¶РЅС‹Рµ РїСЂРёС‡РёРЅС‹: РґСЂСѓРіРѕР№ Р°РєС‚РёРІРЅС‹Р№ VPN, Р·Р°РІРёСЃС€РёР№ С‚СѓРЅРЅРµР»СЊ РїСЂРѕС€Р»РѕРіРѕ " +
                        "Р·Р°РїСѓСЃРєР° РёР»Рё РѕС‚РѕР·РІР°РЅРЅРѕРµ СЂР°Р·СЂРµС€РµРЅРёРµ. Р—Р°РєСЂРѕР№С‚Рµ РґСЂСѓРіРѕР№ VPN Рё РЅР°Р¶РјРёС‚Рµ " +
                        "В«РџРѕРґРєР»СЋС‡РёС‚СЊВ» РµС‰С‘ СЂР°Р·; РµСЃР»Рё РЅРµ РїРѕРјРѕРіР°РµС‚ вЂ” РїРµСЂРµР·Р°РіСЂСѓР·РёС‚Рµ С‚РµР»РµС„РѕРЅ."
                )
            }
        }
    }

    /**
     * Per-App VPN:
     *   ALL    вЂ” РІСЃРµ РїСЂРёР»РѕР¶РµРЅРёСЏ;
     *   ONLY   вЂ” С‚РѕР»СЊРєРѕ РІС‹Р±СЂР°РЅРЅС‹Рµ;
     *   EXCEPT вЂ” РІСЃРµ, РєСЂРѕРјРµ РІС‹Р±СЂР°РЅРЅС‹С….
     *
     * РћР±С‹С‡РЅРѕ СЃР°РјРѕ РїСЂРёР»РѕР¶РµРЅРёРµ РёСЃРєР»СЋС‡РµРЅРѕ РёР· VPN (addDisallowedApplication),
     * РёРЅР°С‡Рµ СЃРѕРєРµС‚С‹ hev/ciadpi СѓР№РґСѓС‚ РІ СЃРѕР±СЃС‚РІРµРЅРЅС‹Р№ TUN. РќРѕ Сѓ Telegram-РїСЂРѕРєСЃРё
     * РѕР±СЂР°С‚РЅР°СЏ Р·Р°РґР°С‡Р°: РЅР° Р·Р°Р±Р»РѕРєРёСЂРѕРІР°РЅРЅС‹С… СЃРµС‚СЏС… РµРіРѕ СЃРѕРµРґРёРЅРµРЅРёСЏ Рє Cloudflare
     * РґРѕР»Р¶РЅС‹ РёРґС‚Рё С‡РµСЂРµР· С‚РѕС‚ Р¶Рµ РѕР±С…РѕРґ DPI. РџРѕСЌС‚РѕРјСѓ РїСЂРё РІРєР»СЋС‡С‘РЅРЅРѕР№ РЅР°СЃС‚СЂРѕР№РєРµ
     * В«РїСЂРѕРєСЃРё С‡РµСЂРµР· РѕР±С…РѕРґВ» РјС‹ РќР• РёСЃРєР»СЋС‡Р°РµРј СЃРµР±СЏ, Р° Р·Р°С‰РёС‰Р°РµРј СѓСЏР·РІРёРјС‹Рµ СЃРѕРєРµС‚С‹
     * С‡РµСЂРµР· protect-СЃРµСЂРІРµСЂ (ciadpi) вЂ” РѕРЅ Р·Р°РїСѓСЃРєР°РµС‚СЃСЏ СЂР°РЅСЊС€Рµ С‚СѓРЅРЅРµР»СЏ.
     *
     * Р•СЃР»Рё protect-СЃРµСЂРІРµСЂ РЅРµ РїРѕРґРЅСЏР»СЃСЏ, РІРєР»СЋС‡РµРЅРёРµ СЃРµР±СЏ РІ VPN РґР°Р»Рѕ Р±С‹ РїРµС‚Р»СЋ,
     * РїРѕСЌС‚РѕРјСѓ РІ СЌС‚РѕРј СЃР»СѓС‡Р°Рµ РѕС‚РєР°С‚С‹РІР°РµРјСЃСЏ Рє РїСЂРµР¶РЅРµРјСѓ РїРѕРІРµРґРµРЅРёСЋ.
     */
    private fun applyPerAppRules(builder: Builder) {
        val mode = AppRules.mode()
        val selected = AppRules.packages().filter { it != packageName }
        val viaBypassWanted = TelegramPrefs.viaBypass()
        val viaBypass = viaBypassWanted && protectServer != null && !forceExcludeSelf
        // РРіСЂС‹ Supercell РґРѕР»Р¶РЅС‹ РѕСЃС‚Р°С‚СЊСЃСЏ РІ VPN: РёРЅР°С‡Рµ mapdns РЅРµ СЃРјРѕР¶РµС‚
        // РїРѕРґРјРµРЅРёС‚СЊ РёРј Р°РґСЂРµСЃ РёРіСЂРѕРІРѕРіРѕ СЃРµСЂРІРµСЂР° РЅР° РїСЂРѕРєСЃРё Null's Proxy.
        val keepGames = SupercellDns.enabled()
        if (viaBypassWanted && !viaBypass) {
            AppLog.w(
                TAG,
                "РџСЂРѕРєСЃРё С‡РµСЂРµР· РѕР±С…РѕРґ РІРєР»СЋС‡С‘РЅ, РЅРѕ protect-СЃРµСЂРІРµСЂ РЅРµ РіРѕС‚РѕРІ вЂ” " +
                    "РїСЂРёР»РѕР¶РµРЅРёРµ РѕСЃС‚Р°РЅРµС‚СЃСЏ РІРЅРµ VPN (РїСЂРѕРєСЃРё РїРѕР№РґС‘С‚ РЅР°РїСЂСЏРјСѓСЋ)"
            )
        }
        if (viaBypass) {
            AppLog.i(
                TAG,
                "РџСЂРѕРєСЃРё С‡РµСЂРµР· РѕР±С…РѕРґ: ZapretByeDPI РІРєР»СЋС‡С‘РЅ РІ VPN, " +
                    "СЃРѕРµРґРёРЅРµРЅРёСЏ РїСЂРѕРєСЃРё РїРѕР»СѓС‡Р°С‚ РѕР±С…РѕРґ DPI"
            )
        }

        when (mode) {
            AppMode.ALL -> {
                if (viaBypass) {
                    AppLog.i(TAG, "Per-App: РІСЃРµ РїСЂРёР»РѕР¶РµРЅРёСЏ, РІРєР»СЋС‡Р°СЏ РїСЂРѕРєСЃРё")
                } else {
                    excludeSelf(builder)
                    AppLog.i(TAG, "Per-App: РІСЃРµ РїСЂРёР»РѕР¶РµРЅРёСЏ (РєСЂРѕРјРµ СЃР°РјРѕРіРѕ ZapretByeDPI)")
                }
            }

            AppMode.ONLY -> {
                if (selected.isEmpty()) {
                    AppLog.w(TAG, "Per-App ONLY: СЃРїРёСЃРѕРє РїСѓСЃС‚, РѕС‚РєР°С‚ РІ ALL")
                    if (!viaBypass) excludeSelf(builder)
                } else {
                    var added = 0
                    for (pkg in selected) {
                        try {
                            builder.addAllowedApplication(pkg)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: РЅРµС‚ РїР°РєРµС‚Р° $pkg")
                        }
                    }
                    if (keepGames) {
                        // Р‘РµР· РёРіСЂ РІ VPN DNS-РѕР±С…РѕРґ Supercell РЅРµ СЃСЂР°Р±РѕС‚Р°РµС‚.
                        for (pkg in SupercellDns.PACKAGES) {
                            if (pkg in selected) continue
                            try {
                                builder.addAllowedApplication(pkg)
                                added++
                                AppLog.i(TAG, "Per-App ONLY: $pkg РґРѕР±Р°РІР»РµРЅ РґР»СЏ DNS Supercell")
                            } catch (_: PackageManager.NameNotFoundException) {
                                // РРіСЂР° РЅРµ СѓСЃС‚Р°РЅРѕРІР»РµРЅР° вЂ” РЅРёС‡РµРіРѕ СЃС‚СЂР°С€РЅРѕРіРѕ.
                            }
                        }
                    }
                    if (viaBypass) {
                        // РЎРІРѕР№ РїР°РєРµС‚ С‚РѕР¶Рµ РґРѕР»Р¶РµРЅ РїРѕРїР°СЃС‚СЊ РІ allowed-list,
                        // РёРЅР°С‡Рµ РїСЂРѕРєСЃРё РЅРµ СѓРІРёРґРёС‚ С‚СѓРЅРЅРµР»СЊ.
                        try {
                            builder.addAllowedApplication(packageName)
                            added++
                        } catch (e: PackageManager.NameNotFoundException) {
                            AppLog.w(TAG, "Per-App: РЅРµ СѓРґР°Р»РѕСЃСЊ РґРѕР±Р°РІРёС‚СЊ СЃРІРѕР№ РїР°РєРµС‚: ${e.message}")
                        }
                    }
                    if (added == 0) {
                        AppLog.w(TAG, "Per-App ONLY: РЅРё РѕРґРёРЅ РїР°РєРµС‚ РЅРµ РґРѕР±Р°РІР»РµРЅ, РѕС‚РєР°С‚ РІ ALL")
                        if (!viaBypass) excludeSelf(builder)
                    } else {
                        AppLog.i(TAG, "Per-App ONLY: РІРєР»СЋС‡РµРЅРѕ РїР°РєРµС‚РѕРІ $added")
                    }
                }
            }

            AppMode.EXCEPT -> {
                if (!viaBypass) excludeSelf(builder)
                var added = 0
                for (pkg in selected) {
                    if (keepGames && pkg in SupercellDns.PACKAGES) {
                        // РРіСЂСѓ РЅРµР»СЊР·СЏ РёСЃРєР»СЋС‡Р°С‚СЊ: РёРЅР°С‡Рµ РѕРЅР° РЅРµ РїРѕР»СѓС‡РёС‚
                        // РїРѕРґРјРµРЅС‘РЅРЅС‹Р№ DNS Рё СѓРїСЂС‘С‚СЃСЏ РІ РіРµРѕ-Р±Р»РѕРєРёСЂРѕРІРєСѓ.
                        AppLog.w(
                            TAG,
                            "Per-App EXCEPT: $pkg РѕСЃС‚Р°РІР»РµРЅ РІ VPN РґР»СЏ DNS Supercell"
                        )
                        continue
                    }
                    try {
                        builder.addDisallowedApplication(pkg)
                        added++
                    } catch (e: PackageManager.NameNotFoundException) {
                        AppLog.w(TAG, "Per-App: РЅРµС‚ РїР°РєРµС‚Р° $pkg")
                    }
                }
                AppLog.i(TAG, "Per-App EXCEPT: РёСЃРєР»СЋС‡РµРЅРѕ РїР°РєРµС‚РѕРІ $added")
            }
        }
    }

    /**
     * РџСЂРѕРІРµСЂСЏРµС‚, С‡С‚Рѕ VpnService.protect() СЂРµР°Р»СЊРЅРѕ СЂР°Р±РѕС‚Р°РµС‚.
     *
     * РќСѓР¶РЅРѕ РїРµСЂРµРґ С‚РµРј, РєР°Рє РІРєР»СЋС‡Р°С‚СЊ СЃРѕР±СЃС‚РІРµРЅРЅС‹Р№ UID РІ VPN: РµСЃР»Рё protect
     * РјРѕР»С‡Р° РЅРµ СЃСЂР°Р±Р°С‚С‹РІР°РµС‚, РёСЃС…РѕРґСЏС‰РёРµ ciadpi Р·Р°РІРѕСЂР°С‡РёРІР°СЋС‚СЃСЏ РІ TUN Рё
     * РїРѕР»СѓС‡Р°РµС‚СЃСЏ РїРµС‚Р»СЏ. РџСЂРѕРІРµСЂСЏРµРј РЅР° РЅР°СЃС‚РѕСЏС‰РµРј UDP-СЃРѕРєРµС‚Рµ.
     */
    private fun canProtectSockets(): Boolean = try {
        java.net.DatagramSocket().use { socket ->
            val ok = protect(socket)
            if (!ok) AppLog.w(TAG, "protect(DatagramSocket) РІРµСЂРЅСѓР» false")
            ok
        }
    } catch (t: Throwable) {
        AppLog.w(TAG, "РџСЂРѕРІРµСЂРєР° protect() РЅРµ СѓРґР°Р»Р°СЃСЊ: ${t.message}")
        false
    }

    private fun excludeSelf(builder: Builder) {        try {
            builder.addDisallowedApplication(packageName)
            AppLog.i(TAG, "РЎРІРѕС‘ РїСЂРёР»РѕР¶РµРЅРёРµ РёСЃРєР»СЋС‡РµРЅРѕ РёР· VPN (Р·Р°С‰РёС‚Р° РѕС‚ РїРµС‚Р»Рё)")
        } catch (e: PackageManager.NameNotFoundException) {
            // Р‘РµР· СЌС‚РѕРіРѕ hev Рё ciadpi РјРѕРіСѓС‚ СѓР№С‚Рё РІ СЃРѕР±СЃС‚РІРµРЅРЅС‹Р№ TUN.
            AppLog.e(TAG, "РќРµ СѓРґР°Р»РѕСЃСЊ РёСЃРєР»СЋС‡РёС‚СЊ СЃРµР±СЏ РёР· VPN: ${e.message}")
            throw EngineException(
                "РќРµ СѓРґР°Р»РѕСЃСЊ РёСЃРєР»СЋС‡РёС‚СЊ РїСЂРёР»РѕР¶РµРЅРёРµ РёР· VPN: ${e.message}. " +
                    "Р—Р°РїСѓСЃРє РѕС‚РјРµРЅС‘РЅ, С‡С‚РѕР±С‹ РЅРµ РїРѕР»СѓС‡РёС‚СЊ РїРµС‚Р»СЋ."
            )
        }
    }

    // -----------------------------------------------------------------------
    // РћСЃС‚Р°РЅРѕРІРєР°
    // -----------------------------------------------------------------------

    private fun requestStop(reason: String, keepError: Boolean) {
        stopping = true
        if (!keepError) {
            VpnRuntime.update {
                if (it.phase == VpnPhase.ERROR) it else it.copy(phase = VpnPhase.STOPPING)
            }
        }
        AppLog.i(TAG, "РћСЃС‚Р°РЅРѕРІРєР° VPN: $reason")
        enqueueStop(keepError)
    }

    private fun enqueueStop(keepError: Boolean) {
        if (!stopEnqueued.compareAndSet(false, true)) return
        try {
            engineExecutor.execute { stopEngineBlocking(keepError) }
        } catch (e: RejectedExecutionException) {
            AppLog.w(TAG, "Executor СѓР¶Рµ РѕСЃС‚Р°РЅРѕРІР»РµРЅ: ${e.message}")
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
        // РћС€РёР±РєСѓ РґРѕР»Р¶РЅРѕ Р±С‹С‚СЊ РІРёРґРЅРѕ Рё РІ С€С‚РѕСЂРєРµ, Р° РЅРµ С‚РѕР»СЊРєРѕ РІ РїСЂРёР»РѕР¶РµРЅРёРё.
        updateNotification()
        NotificationHelper.notifyProblem(this, NotificationHelper.Target.VPN, message)
        requestStop("РґРІРёР¶РѕРє Р·Р°РІРµСЂС€РёР»СЃСЏ", keepError = true)
    }

    @Synchronized
    private fun stopEngineBlocking(keepError: Boolean) {
        AppLog.i(TAG, "РћСЃС‚Р°РЅР°РІР»РёРІР°РµРј РґРІРёР¶РѕРєвЂ¦")
        stopAutoRotator()
        activeStrategy = null

        try {
            tun2Socks?.stop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "РћС€РёР±РєР° РѕСЃС‚Р°РЅРѕРІРєРё hev: ${t.message}")
        }
        tun2Socks = null

        try {
            byeDpi?.stop()
            NativeEngine.nativeStop()
        } catch (t: Throwable) {
            AppLog.w(TAG, "РћС€РёР±РєР° РѕСЃС‚Р°РЅРѕРІРєРё ciadpi: ${t.message}")
        }
        byeDpi = null

        try {
            protectServer?.close()
        } catch (t: Throwable) {
            AppLog.w(TAG, "РћС€РёР±РєР° РѕСЃС‚Р°РЅРѕРІРєРё protect-СЃРµСЂРІРµСЂР°: ${t.message}")
        }
        protectServer = null

        val fd = tunnel
        tunnel = null
        try {
            fd?.close()
        } catch (e: IOException) {
            AppLog.w(TAG, "РћС€РёР±РєР° Р·Р°РєСЂС‹С‚РёСЏ TUN: ${e.message}")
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
        // Р¤РёРЅР°Р»СЊРЅРѕРµ СѓРІРµРґРѕРјР»РµРЅРёРµ В«РІС‹РєР»СЋС‡РµРЅРѕВ»: СѓР¶Рµ Р±РµР· ongoing, РµРіРѕ РјРѕР¶РЅРѕ
        // СЃРјР°С…РЅСѓС‚СЊ. РџСѓР±Р»РёРєСѓРµРј РїРѕСЃР»Рµ stopForeground вЂ” РёРЅР°С‡Рµ СЃРёСЃС‚РµРјР° СѓРґР°Р»РёС‚
        // РµРіРѕ РІРјРµСЃС‚Рµ СЃ foreground-СѓРІРµРґРѕРјР»РµРЅРёРµРј (id С‚РѕС‚ Р¶Рµ).
        NotificationHelper.notifyStopped(this, NotificationHelper.Target.VPN)
        stopSelf()
        AppLog.i(TAG, "VPN РѕСЃС‚Р°РЅРѕРІР»РµРЅ")
    }

    /**
     * РЎРёСЃС‚РµРјР° РІС‹Р·С‹РІР°РµС‚ onRevoke(), РєРѕРіРґР° РїРѕР»СЊР·РѕРІР°С‚РµР»СЊ РѕС‚РєР»СЋС‡РёР» VPN,
     * Р·Р°РїСѓСЃС‚РёР» РґСЂСѓРіРѕР№ VPN РёР»Рё РІРєР»СЋС‡РёР» always-on РґР»СЏ РґСЂСѓРіРѕРіРѕ РїСЂРёР»РѕР¶РµРЅРёСЏ.
     */
    override fun onRevoke() {
        // РЎР°РјР°СЏ С‡Р°СЃС‚Р°СЏ РїСЂРёС‡РёРЅР° РѕС‚Р·С‹РІР° вЂ” С‚РѕР»СЊРєРѕ С‡С‚Рѕ РІРєР»СЋС‡РёР»Рё РґСЂСѓРіРѕР№ VPN
        // (С‡Р°СЃС‚Рѕ СЌС‚Рѕ Р±Р»РѕРєРёСЂРѕРІС‰РёРє СЂРµРєР»Р°РјС‹ СЃРѕ СЃРІРѕРёРј Р»РѕРєР°Р»СЊРЅС‹Рј VpnService).
        // Р’ СЌС‚РѕРј СЃР»СѓС‡Р°Рµ РїРѕРєР°Р·С‹РІР°РµРј РЅРµ В«РѕСЃС‚Р°РЅРѕРІР»РµРЅРѕВ», Р° РїРѕРЅСЏС‚РЅСѓСЋ РѕС€РёР±РєСѓ,
        // С‡С‚РѕР±С‹ РїСЂРёС‡РёРЅР° Р±С‹Р»Р° РІРёРґРЅР° Рё РЅР° СЌРєСЂР°РЅРµ, Рё РІ СѓРІРµРґРѕРјР»РµРЅРёРё.
        val conflict = VpnConflict.check(this)
        if (conflict.detected) {
            val reason = VpnConflict.revokedText(this, conflict)
            AppLog.w(TAG, "РЎРёСЃС‚РµРјР° РѕС‚РѕР·РІР°Р»Р° VPN: $reason")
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
            requestStop("onRevoke: СЃС‚РѕСЂРѕРЅРЅРёР№ VPN", keepError = true)
        } else {
            AppLog.w(TAG, "РЎРёСЃС‚РµРјР° РѕС‚РѕР·РІР°Р»Р° VPN-СЂР°Р·СЂРµС€РµРЅРёРµ")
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

        AppLog.i(TAG, "РЎР»СѓР¶Р±Р° VPN СѓРЅРёС‡С‚РѕР¶РµРЅР°")
        // РџР»РёС‚РєР° РјРѕРіР»Р° РѕСЃС‚Р°С‚СЊСЃСЏ РІ СЃРѕСЃС‚РѕСЏРЅРёРё В«Р°РєС‚РёРІРЅРѕВ» вЂ” РѕР±РЅРѕРІР»СЏРµРј.
        VpnTileService.refresh(this)
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Foreground-СЃР»СѓР¶Р±Р° Рё СѓРІРµРґРѕРјР»РµРЅРёРµ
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
            val message = "startForeground() РЅРµ СѓРґР°Р»СЃСЏ: ${e.message}"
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
            AppLog.w(TAG, "РќРµ СѓРґР°Р»РѕСЃСЊ РѕР±РЅРѕРІРёС‚СЊ СѓРІРµРґРѕРјР»РµРЅРёРµ: ${e.message}")
        }
    }
}



