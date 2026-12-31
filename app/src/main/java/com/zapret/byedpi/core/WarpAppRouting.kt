package com.zapret.byedpi.core

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Маршрутизация приложений из списка «WARP: приложения» параллельно с обычным
 * обходом.
 *
 * hev-socks5-tunnel вызывает [isWarpConnection] для каждой новой TCP/UDP
 * сессии. По 5-tuple из TUN-пакета через ConnectivityManager определяем UID
 * приложения и проверяем, отмечено ли оно для WARP. Отмеченные приложения
 * получают внутреннюю метку SOCKS5 → движок пускает их строго через WARP;
 * остальные приложения идут обычным путём (обход DPI / WARP-фолбэк).
 */
object WarpAppRouting {
    private const val TAG = "WarpAppRoute"
    private const val PROTO_TCP = 6
    private const val PROTO_UDP = 17

    @Volatile private var active = false
    @Volatile private var selected: Set<String> = emptySet()
    @Volatile private var connectivity: ConnectivityManager? = null
    @Volatile private var packageManager: android.content.pm.PackageManager? = null
    private val warned = AtomicBoolean(false)
    private val loggedPackages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun refresh(context: Context) {
        val app = context.applicationContext
        packageManager = app.packageManager
        connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val apps = if (WarpManager.isEnabled() && WarpManager.hasConfig()) {
            WarpManager.forceApps()
        } else {
            emptySet()
        }
        selected = apps
        active = apps.isNotEmpty()
        warned.set(false)
        loggedPackages.clear()
        if (active) {
            AppLog.i(TAG, "WARP app routing active: ${apps.size} package(s), parallel with bypass")
        } else {
            AppLog.i(TAG, "WARP app routing inactive (list empty or WARP off)")
        }
    }

    fun deactivate() {
        active = false
        selected = emptySet()
    }

    fun isWarpConnection(
        protocol: Int,
        localIp: Int,
        localPort: Int,
        remoteIp: Int,
        remotePort: Int
    ): Boolean {
        if (!active || selected.isEmpty()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val cm = connectivity ?: return false
        val pm = packageManager ?: return false
        return try {
            val local = InetSocketAddress(intToAddress(localIp), localPort)
            val remote = InetSocketAddress(intToAddress(remoteIp), remotePort)
            val uid = cm.getConnectionOwnerUid(protocol, local, remote)
            if (uid < 0) return false
            val packages = pm.getPackagesForUid(uid)
            if (packages == null || packages.isEmpty()) return false
            val matched = packages.firstOrNull { it in selected } ?: return false
            if (loggedPackages.add(matched)) {
                AppLog.i(
                    TAG,
                    "WARP route matched package=$matched uid=$uid proto=" +
                        (if (protocol == PROTO_TCP) "tcp" else if (protocol == PROTO_UDP) "udp" else protocol)
                )
            }
            true
        } catch (t: Throwable) {
            if (warned.compareAndSet(false, true)) {
                AppLog.w(TAG, "getConnectionOwnerUid failed: ${t.javaClass.simpleName}: ${t.message}")
            }
            false
        }
    }

    private fun intToAddress(value: Int): InetAddress {
        val bytes = byteArrayOf(
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte()
        )
        return InetAddress.getByAddress(bytes)
    }
}
