package com.zapret.byedpi.service

import android.content.Context
import com.zapret.byedpi.core.DnsResolver
import com.zapret.byedpi.telegram.TelegramPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Результат «разбора трафика»: что именно мешает на этой сети.
 *
 * Проверки идут напрямую (приложение исключено из VPN), поэтому это
 * состояние базовой сети, а не выбранной стратегии. Прямые пробы нужны
 * только для диагноза (DNS / IP / SNI / маршрут); вердикт сервисов
 * выставляет [ServiceMatrix] через SOCKS ciadpi.
 */
data class TrafficProfile(
    val directValid: Boolean,
    val dnsSystemOk: Boolean,
    val dnsDohOk: Boolean,
    val dnsMismatch: Boolean,
    val tcpOk: Boolean,
    val tlsSniOk: Boolean,
    val tlsNoSniOk: Boolean,
    val ip: String?,
    val checks: List<AutopilotCheck>,
    /** Резолв через DoH 8.8.8.8 — второй независимый взгляд на DNS. */
    val dnsGoogleOk: Boolean = false,
    /** RTT TCP 443 до 1.1.1.1, мс. */
    val tcpCloudflareMs: Int? = null,
    /** RTT TCP 443 до 8.8.8.8, мс. */
    val tcpGoogleMs: Int? = null,
    /** Время ответа DoH 1.1.1.1, мс. */
    val dohCloudflareMs: Int? = null,
    /** Время ответа DoH 8.8.8.8, мс. */
    val dohGoogleMs: Int? = null,
    /** TCP :53 справочно: оператор может его резать, это не блокировка сервиса. */
    val tcp53Ok: Boolean = false
)

object TrafficProfiler {
    private const val HOST = "youtubei.googleapis.com"
    private const val DOH_CLOUDFLARE = "https://1.1.1.1/dns-query"
    private const val DOH_GOOGLE = "https://8.8.8.8/resolve"
    private const val TIMEOUT_MS = 2_500

    suspend fun run(context: Context): TrafficProfile = withContext(Dispatchers.IO) {
        val directValid = !TelegramPrefs.viaBypass()
        val checks = mutableListOf<AutopilotCheck>()

        val system = DnsResolver.resolve(HOST, TIMEOUT_MS)
        val dohCloudflareAt = System.currentTimeMillis()
        val doh = dohResolve(DOH_CLOUDFLARE, HOST)
        val dohCloudflareMs = (System.currentTimeMillis() - dohCloudflareAt).toInt()
        val dohGoogleAt = System.currentTimeMillis()
        val dohGoogle = dohResolve(DOH_GOOGLE, HOST)
        val dohGoogleMs = (System.currentTimeMillis() - dohGoogleAt).toInt()

        val systemIps = system.addresses.mapNotNull { it.hostAddress }.filter { it.contains('.') }
        val dohIps = doh.ips
        val dnsMismatch = systemIps.isNotEmpty() && dohIps.isNotEmpty() &&
            systemIps.intersect(dohIps.toSet()).isEmpty()

        checks += AutopilotCheck(
            "DNS система",
            system.ok,
            if (system.ok) systemIps.joinToString(", ").ifBlank { "OK" }
            else system.error ?: "не разрешился"
        )
        checks += AutopilotCheck(
            "DNS DoH 1.1.1.1",
            doh.error == null && dohIps.isNotEmpty(),
            if (doh.error != null) doh.error!!
            else if (dohIps.isEmpty()) "нет A-записей"
            else dohIps.joinToString(", ")
        )
        checks += AutopilotCheck(
            "DNS DoH 8.8.8.8",
            dohGoogle.error == null && dohGoogle.ips.isNotEmpty(),
            if (dohGoogle.error != null) dohGoogle.error!!
            else if (dohGoogle.ips.isEmpty()) "нет A-записей"
            else dohGoogle.ips.joinToString(", ")
        )

        if (!directValid) {
            checks += AutopilotCheck(
                "Прямые пробы",
                false,
                "пропущены: приложение включено в VPN"
            )
            return@withContext TrafficProfile(
                directValid = false,
                dnsSystemOk = system.ok,
                dnsDohOk = doh.error == null && dohIps.isNotEmpty(),
                dnsMismatch = dnsMismatch,
                tcpOk = false,
                tlsSniOk = false,
                tlsNoSniOk = false,
                ip = null,
                checks = checks,
                dnsGoogleOk = dohGoogle.error == null && dohGoogle.ips.isNotEmpty(),
                dohCloudflareMs = dohCloudflareMs,
                dohGoogleMs = dohGoogleMs
            )
        }

        val ip = dohIps.firstOrNull() ?: systemIps.firstOrNull()
        val tcpCloudflareMs = tcpConnectMs("1.1.1.1", 443)
        val tcpGoogleDnsMs = tcpConnectMs("8.8.8.8", 443)
        val tcpYoutubeMs = ip?.let { tcpConnectMs(it, 443) }
        val tcpOk = tcpCloudflareMs != null || tcpYoutubeMs != null

        checks += AutopilotCheck(
            "TCP 1.1.1.1:443",
            tcpCloudflareMs != null,
            tcpCloudflareMs?.let { "$it мс" } ?: "нет соединения"
        )
        checks += AutopilotCheck(
            "TCP $HOST",
            tcpYoutubeMs != null,
            when {
                ip == null -> "нет IP"
                tcpYoutubeMs != null -> "открыт ($ip, $tcpYoutubeMs мс)"
                else -> "нет соединения ($ip)"
            }
        )
        // RTT до публичных DNS — справочная строка о качестве пути.
        checks += AutopilotCheck(
            "RTT 1.1.1.1:443",
            tcpCloudflareMs != null,
            tcpCloudflareMs?.let { "$it мс" } ?: "нет соединения"
        )
        checks += AutopilotCheck(
            "RTT 8.8.8.8:443",
            tcpGoogleDnsMs != null,
            tcpGoogleDnsMs?.let { "$it мс" } ?: "нет соединения"
        )
        checks += AutopilotCheck(
            "DoH RTT",
            doh.error == null || dohGoogle.error == null,
            "1.1.1.1: $dohCloudflareMs мс · 8.8.8.8: $dohGoogleMs мс"
        )

        val tcp53 = tcpConnect("1.1.1.1", 53)
        // TCP 53 часто режут отдельно от 443: это не признак блокировки
        // сервиса, поэтому строка всегда «информационная» (ok = true).
        checks += AutopilotCheck(
            "TCP :53 (справочно)",
            true,
            if (tcp53) "открыт" else "закрыт — оператор режет 53, это не блокировка сервиса"
        )

        val tlsSni = ip != null && tlsConnect(ip, HOST)
        val tlsNoSni = ip != null && tlsConnect(ip, null)
        checks += AutopilotCheck(
            "TLS с SNI",
            tlsSni,
            if (tlsSni) "рукопожатие прошло" else "таймаут/сброс"
        )
        checks += AutopilotCheck(
            "TLS без SNI",
            tlsNoSni,
            if (tlsNoSni) "рукопожатие прошло" else "таймаут/сброс"
        )

        TrafficProfile(
            directValid = true,
            dnsSystemOk = system.ok,
            dnsDohOk = doh.error == null && dohIps.isNotEmpty(),
            dnsMismatch = dnsMismatch,
            tcpOk = tcpOk,
            tlsSniOk = tlsSni,
            tlsNoSniOk = tlsNoSni,
            ip = ip,
            checks = checks,
            dnsGoogleOk = dohGoogle.error == null && dohGoogle.ips.isNotEmpty(),
            tcpCloudflareMs = tcpCloudflareMs,
            tcpGoogleMs = tcpGoogleDnsMs,
            dohCloudflareMs = dohCloudflareMs,
            dohGoogleMs = dohGoogleMs,
            tcp53Ok = tcp53
        )
    }

    private data class DohResult(val ips: List<String>, val error: String?)

    private fun dohResolve(baseUrl: String, host: String): DohResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("$baseUrl?name=$host&type=A")
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/dns-json")
            connection.setRequestProperty("User-Agent", "ZapretByeDPI-autopilot")
            if (connection.responseCode !in 200..299) {
                return DohResult(emptyList(), "HTTP ${connection.responseCode}")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val answers = JSONObject(body).optJSONArray("Answer")
            val ips = mutableListOf<String>()
            if (answers != null) {
                for (i in 0 until answers.length()) {
                    val answer = answers.optJSONObject(i) ?: continue
                    if (answer.optInt("type") == 1) {
                        answer.optString("data").takeIf { it.isNotBlank() }?.let { ips += it }
                    }
                }
            }
            DohResult(ips, null)
        } catch (t: Throwable) {
            DohResult(emptyList(), t.message ?: t.javaClass.simpleName)
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    /** TCP-connect с замером времени; null — соединения нет. */
    private fun tcpConnectMs(host: String, port: Int): Int? = try {
        val started = System.currentTimeMillis()
        Socket().use {
            it.connect(InetSocketAddress(host, port), TIMEOUT_MS)
        }
        (System.currentTimeMillis() - started).toInt()
    } catch (_: Throwable) {
        null
    }

    private fun tcpConnect(host: String, port: Int): Boolean = tcpConnectMs(host, port) != null

    private fun tlsConnect(ip: String, sni: String?): Boolean {
        var raw: Socket? = null
        var ssl: SSLSocket? = null
        return try {
            raw = Socket()
            raw.connect(InetSocketAddress(ip, 443), TIMEOUT_MS)
            raw.soTimeout = TIMEOUT_MS
            val factory = SSLContext.getDefault().socketFactory
            ssl = if (sni != null) {
                (factory.createSocket(raw, sni, 443, true) as SSLSocket).apply {
                    sslParameters = sslParameters.apply {
                        endpointIdentificationAlgorithm = "HTTPS"
                    }
                }
            } else {
                // Пустой host — без SNI; нужен, чтобы отличить SNI-фильтр
                // от полной блокировки TLS.
                factory.createSocket(raw, "", 0, true) as SSLSocket
            }
            ssl.soTimeout = TIMEOUT_MS
            ssl.startHandshake()
            true
        } catch (_: Throwable) {
            false
        } finally {
            try {
                ssl?.close()
            } catch (_: Throwable) {
            }
            try {
                raw?.close()
            } catch (_: Throwable) {
            }
        }
    }
}
