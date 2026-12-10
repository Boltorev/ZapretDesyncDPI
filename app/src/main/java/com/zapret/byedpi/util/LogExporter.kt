package com.zapret.byedpi.util

import android.content.Context
import android.net.Uri
import android.os.Build
import com.zapret.byedpi.BuildConfig
import com.zapret.byedpi.core.AppLog
import com.zapret.byedpi.core.AppRules
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.EngineConfig
import com.zapret.byedpi.core.NetworkDiagnostics
import com.zapret.byedpi.core.Prefs
import com.zapret.byedpi.core.ReportCodec
import com.zapret.byedpi.core.SupercellDns
import com.zapret.byedpi.core.VpnConfig
import com.zapret.byedpi.core.VpnRuntime
import com.zapret.byedpi.nativebridge.HevBridge
import com.zapret.byedpi.telegram.TelegramPrefs
import com.zapret.byedpi.telegram.TelegramRuntime
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * РЎРѕР±РёСЂР°РµС‚ РґРёР°РіРЅРѕСЃС‚РёС‡РµСЃРєРёР№ РѕС‚С‡С‘С‚ Рё СЃРѕС…СЂР°РЅСЏРµС‚ РµРіРѕ С‡РµСЂРµР· SAF
 * (ActivityResultContracts.CreateDocument), Р±РµР· СЂР°Р·СЂРµС€РµРЅРёР№ РЅР° С…СЂР°РЅРёР»РёС‰Рµ.
 *
 * Р’ РѕС‚С‡С‘С‚ РїРѕРїР°РґР°РµС‚:
 *  - СѓСЃС‚СЂРѕР№СЃС‚РІРѕ Рё РІРµСЂСЃРёСЏ РїСЂРёР»РѕР¶РµРЅРёСЏ;
 *  - С‚РµРєСѓС‰РµРµ СЃРѕСЃС‚РѕСЏРЅРёРµ VPN, РІС‹Р±СЂР°РЅРЅС‹Р№ РїСЂРµСЃРµС‚/РґРІРёР¶РѕРє;
 *  - РїСЂРѕРІРµСЂРєР° Р·Р°РіСЂСѓР·РєРё hev Рё СЃС‚Р°С‚РёСЃС‚РёРєР° TUN;
 *  - СЃРїРёСЃРѕРє РЅР°С‚РёРІРЅС‹С… Р±РёР±Р»РёРѕС‚РµРє;
 *  - РїРѕР»РЅС‹Р№ AppLog (РґРѕ 500 СЃС‚СЂРѕРє) Рё С…РІРѕСЃС‚С‹ ciadpi.log / hev.log.
 */
object LogExporter {
    private const val MAX_TAIL_BYTES = 300_000

    /**
     * РРјСЏ С„Р°Р№Р»Р° РѕС‚С‡С‘С‚Р°. Р’РµСЂСЃРёСЏ РїСЂРёР»РѕР¶РµРЅРёСЏ РІ РёРјРµРЅРё РЅСѓР¶РЅР°, С‡С‚РѕР±С‹ РїРѕ РїСЂРёСЃР»Р°РЅРЅРѕРјСѓ
     * Р»РѕРіСѓ СЃСЂР°Р·Сѓ Р±С‹Р»Рѕ РїРѕРЅСЏС‚РЅРѕ, РЅР° РєР°РєРѕР№ СЃР±РѕСЂРєРµ РѕРЅ СЃРЅСЏС‚:
     * `zapret-log-0.6.5-20261128-202725.txt`.
     */
    fun suggestFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val version = appVersionName().replace(Regex("[^0-9A-Za-z._-]"), "_")
        return "zapret-log-$version-$stamp.txt"
    }

    private fun appVersionName(): String = try {
        BuildConfig.VERSION_NAME
    } catch (_: Throwable) {
        "unknown"
    }

    suspend fun write(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val report = buildReport(context)
            context.contentResolver.openOutputStream(uri, "w")?.use { stream ->
                stream.write(report.toByteArray(Charsets.UTF_8))
                stream.flush()
            } ?: return@withContext false
            true
        } catch (t: Throwable) {
            AppLog.e("LogExporter", "РќРµ СѓРґР°Р»РѕСЃСЊ СЃРѕС…СЂР°РЅРёС‚СЊ РѕС‚С‡С‘С‚: ${t.message}", t)
            false
        }
    }

    fun buildReport(context: Context): String {
        val state = VpnRuntime.state.value
        val stats = HevBridge.statsOrNull()

        return buildString {
            appendLine("ZapretByeDPI вЂ” РґРёР°РіРЅРѕСЃС‚РёС‡РµСЃРєРёР№ РѕС‚С‡С‘С‚")
            appendLine("generated: ${Date()}")
            appendLine()

            appendLine("=== РџСЂРёР»РѕР¶РµРЅРёРµ ===")
            appendLine("package: ${context.packageName}")
            appendLine("version: ${appVersion(context)}")
            appendLine()

            appendLine("=== РЈСЃС‚СЂРѕР№СЃС‚РІРѕ ===")
            appendLine("manufacturer: ${Build.MANUFACTURER}")
            appendLine("model: ${Build.MODEL}")
            appendLine("android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("abis: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine()

            val diagnostics = NetworkDiagnostics.check(context)
            appendLine("=== РЎРµС‚СЊ ===")
            appendLine("network: ${diagnostics.network}")
            appendLine("dns: ${diagnostics.dns}")
            appendLine("route: ${diagnostics.route}")
            appendLine("ok: ${diagnostics.ok}")
            appendLine()

            appendLine("=== РЎРѕСЃС‚РѕСЏРЅРёРµ VPN ===")
            appendLine("phase: ${state.phase}")
            appendLine("preset: ${state.presetName} (prefs=${Prefs.presetName})")
            appendLine("engine: ${state.engineLabel}")
            appendLine("tun: ${state.tunName}")
            appendLine("socks5: ${EngineConfig.SOCKS_HOST}:${EngineConfig.SOCKS_PORT} " +
                "(default ${EngineConfig.DEFAULT_SOCKS_PORT})")
            appendLine("startedAt: ${state.startedAt}")
            appendLine("rotations: ${state.rotationCount}")
            appendLine("autostate.yt: ${Prefs.getString("autostate.yt")}")
            appendLine("autostate.ym: ${Prefs.getString("autostate.ym")}")
            appendLine("autostate.dc: ${Prefs.getString("autostate.dc")}")
            appendLine("autostate.x: ${Prefs.getString("autostate.x")}")
            appendLine("autostate.xm: ${Prefs.getString("autostate.xm")}")
            appendLine("autopilot.diagnosis: ${AutopilotStore.lastDiagnosis()}")
            appendLine("autopilot.recommended: ${AutopilotStore.lastRecommended()}")
            appendLine("autopilot.forced: ${AutopilotStore.forcedStrategy()}")
            appendLine("autopilot.custom: ${AutopilotStore.customLabel()}")
            appendLine("autopilot.customVersion: ${AutopilotStore.customVersion()} " +
                "(current ${AutopilotStore.CUSTOM_VERSION})")
            appendLine("autopilot.customArgs: ${AutopilotStore.customOptions().size}")
            appendLine("autopilot.mode: ${AutopilotStore.mode()}")
            appendLine("autopilot.manualPreset: ${AutopilotStore.manualPreset()}")
            appendLine("autopilot.checks:")
            AutopilotStore.lastChecks().lineSequence()
                .filter { it.isNotBlank() }
                .forEach { appendLine("  $it") }
            appendLine("autopilot.services:")
            val autopilotReports = ReportCodec.decode(AutopilotStore.lastRows())
            if (autopilotReports.isEmpty()) {
                appendLine("  (РЅРµС‚ РґР°РЅРЅС‹С…)")
            } else {
                ReportCodec.readable(autopilotReports).lineSequence()
                    .filter { it.isNotBlank() }
                    .forEach { appendLine("  $it") }
            }
            appendLine("error: ${state.errorMessage}")
            appendLine("ipv6 enabled: ${VpnConfig.ENABLE_IPV6}")
            appendLine("per-app mode: ${AppRules.mode()}")
            appendLine("per-app packages: ${AppRules.packages().size}")
            appendLine("user hosts: ${DomainStore.load(context).size}")
            val supercellDns = SupercellDns.snapshot()
            appendLine(
                "supercell dns: enabled=${SupercellDns.enabled()} " +
                    "records=${supercellDns.size} " +
                    supercellDns.entries.joinToString { "${it.key}->${it.value}" }
            )
            appendLine("proxy via bypass: ${TelegramPrefs.viaBypass()}")
            val telegram = TelegramRuntime.state.value
            appendLine("telegram: ${telegram.phase} port=${telegram.port} error=${telegram.error}")
            appendLine("telegram channel: ${telegram.channel}")
            appendLine("telegram probing: ${telegram.probing}")
            appendLine(
                "telegram channel prefs: wifi=${secureLabel(TelegramPrefs.NET_WIFI)} " +
                    "cell=${secureLabel(TelegramPrefs.NET_CELL)} " +
                    "other=${secureLabel(TelegramPrefs.NET_OTHER)} " +
                    "cf=${TelegramPrefs.cfEnabled()}"
            )
            appendLine()

            appendLine("=== hev / native ===")
            appendLine("hev available: ${HevBridge.isAvailable}")
            appendLine("hev load error: ${HevBridge.loadError}")
            if (stats != null && stats.size >= 4) {
                appendLine("tun stats: tx_packets=${stats[0]} tx_bytes=${stats[1]} " +
                    "rx_packets=${stats[2]} rx_bytes=${stats[3]}")
            } else {
                appendLine("tun stats: РЅРµС‚ РґР°РЅРЅС‹С… (hev РЅРµ Р·Р°РїСѓС‰РµРЅ РёР»Рё РЅРµ Р·Р°РіСЂСѓР·РёР»СЃСЏ)")
            }
            appendLine("nativeLibraryDir: ${context.applicationInfo.nativeLibraryDir}")
            listNativeLibs(context)?.forEach { (name, size) ->
                appendLine("  $name ($size bytes)")
            }
            appendLine()

            appendLine("=== РљР°РЅРґРёРґР°С‚С‹ СЃС‚СЂР°С‚РµРіРёР№ (С„Р°РєС‚РёС‡РµСЃРєРёРµ runtime-Р°СЂРіСѓРјРµРЅС‚С‹) ===")
            val protectPath = File(context.filesDir, "ciadpi-protect.sock").absolutePath
            val quicPath = File(context.filesDir, "quic_initial.bin").absolutePath
            appendLine("socks_port=${EngineConfig.SOCKS_PORT}")
            EngineConfig.strategies().forEach { strategy ->
                appendLine(
                    "${strategy.name}: " +
                        EngineConfig.argsPreview(
                            strategy,
                            protectPath = protectPath,
                            quicFakePath = quicPath,
                            socksPort = EngineConfig.SOCKS_PORT
                        )
                )
            }
            appendLine()

            appendLine("=== Р¤Р°Р№Р»С‹ РїСЂРёР»РѕР¶РµРЅРёСЏ ===")
            for (name in listOf("ciadpi.log", "hev.log", "ciadpi-protect.sock")) {
                val file = File(context.filesDir, name)
                appendLine("$name: exists=${file.exists()} size=${if (file.isFile) file.length() else "-"}")
            }
            appendLine()

            appendLine("=== AppLog (${AppLog.entries.value.size}) ===")
            AppLog.entries.value.forEach { entry ->
                appendLine(entry.toDisplayLine())
            }
            appendLine()

            appendLine("=== ciadpi.log (С…РІРѕСЃС‚) ===")
            appendLine(readTail(File(context.filesDir, "ciadpi.log")))
            appendLine()

            appendLine("=== hev.log (С…РІРѕСЃС‚) ===")
            appendLine(readTail(File(context.filesDir, "hev.log")))
            appendLine()

            /*
             * РќР°С‚РёРІРЅС‹Рµ Р»РѕРіРё libtgwsproxy. Р‘РёР±Р»РёРѕС‚РµРєР° РїРёС€РµС‚ Рё РІ stderr, Рё РІ
             * logcat СЃ С‚РµРіРѕРј TgWsProxy; Android РѕС‚РґР°С‘С‚ РїСЂРёР»РѕР¶РµРЅРёСЋ С‚РѕР»СЊРєРѕ РµРіРѕ
             * СЃРѕР±СЃС‚РІРµРЅРЅС‹Рµ Р·Р°РїРёСЃРё. Р•СЃР»Рё РїСЂРѕРёР·РІРѕРґРёС‚РµР»СЊ СЌС‚Рѕ Р·Р°РїСЂРµС‰Р°РµС‚ вЂ” СЃРµРєС†РёСЏ
             * РїСЂРѕСЃС‚Рѕ РѕСЃС‚Р°РЅРµС‚СЃСЏ РїСѓСЃС‚РѕР№, РЅР° СЂР°Р±РѕС‚Сѓ СЌС‚Рѕ РЅРµ РІР»РёСЏРµС‚.
             *
             * РРјРµРЅРЅРѕ Р·РґРµСЃСЊ РІРёРґРЅРѕ, РїРѕС‡РµРјСѓ РїСЂРѕРєСЃРё РЅРµ СЂР°Р±РѕС‚Р°РµС‚ Сѓ РѕРїРµСЂР°С‚РѕСЂР°:
             * В«CF fail ...В», В«handshake 429В», В«ws tls fail ...В», В«РІСЃРµ CF РґРѕРјРµРЅС‹
             * РЅРµРґРѕСЃС‚СѓРїРЅС‹В».
             */
            appendLine("=== TgWsProxy (logcat, С…РІРѕСЃС‚) ===")
            appendLine(readNativeLog())
        }
    }

    private fun secureLabel(kind: String): String = when (TelegramPrefs.secureFor(kind)) {
        true -> "443"
        false -> "80"
        null -> "auto"
    }

    /** Best-effort С‡С‚РµРЅРёРµ РЅР°С‚РёРІРЅРѕРіРѕ Р»РѕРіР°: `logcat -d -s TgWsProxy`. */    private fun readNativeLog(maxLines: Int = 600): String {
        return try {
            val process = ProcessBuilder(
                "logcat", "-d", "-v", "time", "-s", "TgWsProxy"
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            val lines = output.lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) {
                "(РЅРµС‚ Р·Р°РїРёСЃРµР№ TgWsProxy: logcat РЅРµРґРѕСЃС‚СѓРїРµРЅ РёР»Рё РїСЂРѕРєСЃРё РЅРµ Р·Р°РїСѓСЃРєР°Р»СЃСЏ)"
            } else {
                lines.takeLast(maxLines).joinToString("\n")
            }
        } catch (t: Throwable) {
            "(logcat РЅРµРґРѕСЃС‚СѓРїРµРЅ: ${t.message})"
        }
    }

    private fun appVersion(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.versionCode})"
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun listNativeLibs(context: Context): List<Pair<String, Long>>? {
        return try {
            File(context.applicationInfo.nativeLibraryDir)
                .listFiles()
                ?.sortedBy { it.name }
                ?.map { it.name to it.length() }
        } catch (_: Exception) {
            null
        }
    }

    private fun readTail(file: File, maxBytes: Int = MAX_TAIL_BYTES): String {
        if (!file.isFile) return "(С„Р°Р№Р»Р° РЅРµС‚)"
        return try {
            val length = file.length()
            val start = (length - maxBytes).coerceAtLeast(0L)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val size = (length - start).toInt()
                val buffer = ByteArray(size)
                raf.readFully(buffer)
                String(buffer, Charsets.UTF_8)
            }
        } catch (t: Throwable) {
            "(РѕС€РёР±РєР° С‡С‚РµРЅРёСЏ: ${t.message})"
        }
    }
}


