package com.zapret.byedpi.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Экспериментальный WARP-фолбэк (Cloudflare MASQUE, HTTP/3 CONNECT).
 *
 * Ключи создаются локально на устройстве (нативный код), регистрация и
 * привязка ключа выполняются напрямую в Cloudflare API. Приватный ключ
 * хранится только в приватных настройках приложения и не попадает в
 * резервную копию.
 *
 * По умолчанию функция выключена. Движок использует WARP только для тех
 * хостов, где обычный обход DPI не сработал.
 */
object WarpManager {
    private const val TAG = "Warp"

    private const val KEY_ENABLED = "warp.enabled"
    private const val KEY_ENDPOINT = "warp.endpoint"
    private const val KEY_SNI = "warp.sni"
    private const val KEY_CERT = "warp.client_cert"
    private const val KEY_KEY = "warp.client_key"
    private const val KEY_PEER = "warp.peer_public_key"
    private const val KEY_DEVICE_ID = "warp.device_id"
    private const val KEY_ADDR_V4 = "warp.addr_v4"
    private const val KEY_REGISTERED_AT = "warp.registered_at"
    private const val KEY_PORTS = "warp.ports"
    private const val KEY_FORCE_DOMAINS = "warp.force_domains"
    private const val KEY_FORCE_APPS = "warp.force_apps"
    private const val KEY_FORCE_APP_MODE = "warp.force_app_mode"
    private const val DEFAULT_PORTS = "443,500,1701,4500,4443,8443,8095"

    private const val API_BASE = "https://api.cloudflareclient.com/v0a4471"
    private const val CLIENT_VERSION = "a-6.35-4471"
    private const val USER_AGENT = "WARP for Android"
    private const val SNI = "consumer-masque-proxy.cloudflareclient.com"

    /** Префикс ключей WARP: не экспортируется в резервную копию. */
    const val PREF_PREFIX = "warp."

    fun isEnabled(): Boolean = Prefs.getBool(KEY_ENABLED, false)

    fun setEnabled(value: Boolean) = Prefs.putBool(KEY_ENABLED, value)

    fun hasConfig(): Boolean =
        Prefs.getString(KEY_ENDPOINT).isNotBlank() &&
            Prefs.getString(KEY_CERT).isNotBlank() &&
            Prefs.getString(KEY_KEY).isNotBlank() &&
            Prefs.getString(KEY_PEER).isNotBlank()

    fun registeredAt(): Long =
        Prefs.getString(KEY_REGISTERED_AT, "0").toLongOrNull() ?: 0L

    fun endpoint(): String = Prefs.getString(KEY_ENDPOINT)

    /**
     * Отдельный список доменов для ручной проверки WARP. Такие хосты идут
     * строго через WARP, без обычного обхода DPI и без fallback на bypass.
     */
    fun forceDomainsText(): String = Prefs.getString(KEY_FORCE_DOMAINS, "")

    fun forceDomains(): List<String> = DomainStore.normalize(forceDomainsText())

    fun setForceDomainsText(text: String): Int {
        val domains = DomainStore.normalize(text)
        Prefs.putString(KEY_FORCE_DOMAINS, domains.joinToString("\n"))
        return domains.size
    }

    /**
     * Приложения для тестового режима WARP. Только при явно включённом
     * isForceAppMode() и непустом списке VPN захватывает лишь эти
     * приложения, а весь их TCP-трафик идёт через WARP (остальные
     * приложения работают напрямую). По умолчанию режим выключен.
     */
    fun forceApps(): Set<String> =
        Prefs.getString(KEY_FORCE_APPS, "")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun setForceApps(packages: Set<String>) {
        Prefs.putString(
            KEY_FORCE_APPS,
            packages.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .joinToString("\n")
        )
    }

    /** Явный, по умолчанию выключенный тестовый режим «только выбранные приложения». */
    fun isForceAppMode(): Boolean = Prefs.getBool(KEY_FORCE_APP_MODE, false)

    fun setForceAppMode(value: Boolean) = Prefs.putBool(KEY_FORCE_APP_MODE, value)

    fun isForceAllActive(): Boolean =
        isEnabled() && hasConfig() && isForceAppMode() && forceApps().isNotEmpty()

    /** Секция [warp] для TOML-конфигурации нативного движка. */
    fun tomlSection(): String {
        if (!isEnabled() || !hasConfig()) return ""
        return buildString {
            appendLine()
            appendLine("[warp]")
            appendLine("enabled = true")
            appendLine("endpoint = \"${Prefs.getString(KEY_ENDPOINT)}\"")
            appendLine("ports = \"${Prefs.getString(KEY_PORTS, DEFAULT_PORTS)}\"")
            appendLine("sni = \"${Prefs.getString(KEY_SNI, SNI)}\"")
            appendLine("client_cert = \"${Prefs.getString(KEY_CERT)}\"")
            appendLine("client_key = \"${Prefs.getString(KEY_KEY)}\"")
            appendLine("peer_public_key = \"${Prefs.getString(KEY_PEER)}\"")
            val domains = forceDomains()
            if (domains.isNotEmpty()) {
                appendLine(
                    "force_hosts = [" +
                        domains.joinToString(", ") { "\"$it\"" } +
                        "]"
                )
            }
            if (isForceAllActive()) {
                appendLine("force_all = true")
            }
        }
    }

    /**
     * Регистрирует устройство в Cloudflare и сохраняет ключи, если их ещё нет.
     * Блокирующий вызов: запускать с IO-диспетчера.
     */
    @Throws(Exception::class)
    fun ensureRegistered() {
        if (hasConfig()) return
        val identityRaw = NativeEngine.nativeWarpGenerateIdentity()
        if (identityRaw.isNullOrBlank()) {
            throw IllegalStateException("не удалось создать локальную пару ключей")
        }
        val identity = JSONObject(identityRaw)
        val publicKey = identity.getString("public_key_b64")
        val cert = identity.getString("cert_der_b64")
        val key = identity.getString("key_der_b64")

        var lastError: Throwable? = null
        for (mode in WarpRegisterProxy.Mode.values()) {
            val proxy = WarpRegisterProxy.start(mode)
            try {
                apiProxy = WarpRegisterProxy.proxyFor(proxy)
                AppLog.i(TAG, "WARP registration via ${mode.label}")
                val registration = apiRequest(
                    "$API_BASE/reg",
                    "POST",
                    registrationBody(),
                    null
                )
                val deviceId = registration.getString("id")
                val token = registration.getString("token")

                val enroll = JSONObject().apply {
                    put("key", publicKey)
                    put("key_type", "secp256r1")
                    put("tunnel_type", "masque")
                    put("name", "ZapretDesyncDPI")
                }
                val enrolled = apiRequest("$API_BASE/reg/$deviceId", "PATCH", enroll, token)
                saveConfig(cert, key, enrolled, deviceId)
                lastError = null
                break
            } catch (t: Throwable) {
                lastError = t
                AppLog.w(TAG, "WARP registration via ${mode.label} failed: ${t.message}")
            } finally {
                apiProxy = null
                proxy.close()
            }
        }
        if (lastError != null) throw lastError
    }

    @Volatile
    private var apiProxy: java.net.Proxy? = null

    private fun saveConfig(cert: String, key: String, enrolled: JSONObject, deviceId: String) {
        val config = enrolled.getJSONObject("config")
        val peer = config.getJSONArray("peers").getJSONObject(0)
        val peerB64 = peer.getString("public_key")
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        if (peerB64.isEmpty()) throw IllegalStateException("Cloudflare не вернул ключ шлюза")

        val endpoint = peer.getJSONObject("endpoint")
        val portList = mutableListOf(443)
        val ports = endpoint.optJSONArray("ports")
        if (ports != null) {
            for (i in 0 until ports.length()) {
                val p = ports.optInt(i, 0)
                if (p > 0 && p !in portList) portList.add(p)
            }
        }
        var v4 = endpoint.optString("v4", "").substringBefore(":")
        if (!isIpv4(v4)) {
            val host = endpoint.optString("host", "engage.cloudflareclient.com:2408")
                .substringBefore(":")
            val resolved = InetAddress.getByName(host).hostAddress ?: ""
            v4 = resolved.substringBefore(":")
        }
        if (!isIpv4(v4)) throw IllegalStateException("Cloudflare не вернул IPv4-адрес шлюза")
        val addrV4 = config.getJSONObject("interface")
            .getJSONObject("addresses")
            .optString("v4", "")

        Prefs.putString(KEY_ENDPOINT, "$v4:${portList.first()}")
        Prefs.putString(KEY_PORTS, portList.joinToString(","))
        Prefs.putString(KEY_SNI, SNI)
        Prefs.putString(KEY_CERT, cert)
        Prefs.putString(KEY_KEY, key)
        Prefs.putString(KEY_PEER, peerB64)
        Prefs.putString(KEY_DEVICE_ID, deviceId)
        Prefs.putString(KEY_ADDR_V4, addrV4)
        Prefs.putString(KEY_REGISTERED_AT, System.currentTimeMillis().toString())
        AppLog.i(TAG, "WARP device registered: $deviceId endpoint=$v4 ports=${portList.joinToString(",")}")
    }

    private fun isIpv4(value: String): Boolean {
        val parts = value.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            val n = p.toIntOrNull()
            n != null && n in 0..255
        }
    }

    private fun registrationBody(): JSONObject {
        val timestampFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
        timestampFormat.timeZone = TimeZone.getTimeZone("UTC")
        val model = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "PC"
        val serial = UUID.randomUUID().toString().replace("-", "").take(16)
        // Публичный ключ для первичной регистрации WireGuard-заглушки:
        // Cloudflare принимает случайные 32 байта в base64, после чего мы
        // привязываем к устройству собственный P-256 ключ MASQUE.
        val placeholder = android.util.Base64.encodeToString(
            ByteArray(32).also { java.security.SecureRandom().nextBytes(it) },
            android.util.Base64.NO_WRAP
        )
        return JSONObject().apply {
            put("key", placeholder)
            put("install_id", "")
            put("fcm_token", "")
            put("tos", timestampFormat.format(Date()))
            put("model", model)
            put("serial_number", serial)
            put("os_version", "")
            put("key_type", "curve25519")
            put("tunnel_type", "wireguard")
            put("locale", "en_US")
        }
    }

    @Throws(Exception::class)
    private fun apiRequest(
        url: String,
        method: String,
        body: JSONObject,
        token: String?
    ): JSONObject {
        val proxy = apiProxy
        val connection = (if (proxy != null) URL(url).openConnection(proxy) else URL(url).openConnection())
            as HttpURLConnection
        try {
            val payload = body.toString().toByteArray(Charsets.UTF_8)
            connection.requestMethod = method
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.doOutput = true
            connection.useCaches = false
            // Без фиксированной длины HttpURLConnection шлёт chunked-тело,
            // которое API Cloudflare не разбирает и соединение висит до таймаута.
            connection.setFixedLengthStreamingMode(payload.size)
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("CF-Client-Version", CLIENT_VERSION)
            connection.setRequestProperty("Connection", "Keep-Alive")
            if (!token.isNullOrEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { out ->
                out.write(payload)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: ${text.take(200)}")
            }
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }
}
