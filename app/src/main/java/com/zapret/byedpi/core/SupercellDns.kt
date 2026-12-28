package com.zapret.byedpi.core

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.random.Random

/**
 * DNS-обход региональных ограничений Supercell.
 *
 * Clash of Clans, Clash Royale и Brawl Stars проверяют страну по IP и
 * отказывают игрокам из России и Беларуси. Служба dns.nullsproxy.com
 * подменяет A-записи игровых серверов на адреса своих прокси-серверов
 * (Швейцария/Нидерланды), и игра подключается уже через них.
 *
 * Здесь то же самое делается без правки настроек телефона:
 *
 *  1. при старте обхода приложение спрашивает dns.nullsproxy.com по DoT
 *     (с fallback на DoH) и кэширует A-записи игровых хостов;
 *  2. нативный UDP-релей RustRoute получает эти записи в секции
 *     `[supercell_dns]` TOML-конфига и отвечает ими ТОЛЬКО на DNS-запросы
 *     игровых имён Supercell (A — адреса прокси, AAAA и прочее — NODATA);
 *  3. остальные DNS-запросы релей пересылает в обычные вышестоящие
 *     резолверы, не подменяя их и не используя fake-IP.
 *
 * Записи кэшируются в настройках, чтобы старт VPN не зависел от сети.
 */
object SupercellDns {

    private const val TAG = "SupercellDns"

    /** Включает подмену DNS для игр Supercell. */
    private const val KEY_ENABLED = "supercell_dns_enabled"

    /**
     * Однократная миграция: mapdns отдаёт fake-IP (198.18.x.x) всем именам,
     * кроме игровых. В логах 0.9.14/0.9.15 YouTube-плеер подключался к
     * 198.18.0.16 и получал мёртвое соединение — видео грузилось бесконечно.
     * Отключаем DNS для игр один раз; кто играет — включит обратно в настройках.
     */
    private const val KEY_MAPDNS_MIGRATED = "supercell_dns_mapdns_off_v1"

    /** Кэш вида «host=ip1,ip2» по строкам. */
    private const val KEY_CACHE = "supercell_dns_cache"

    /** Время последнего успешного обновления кэша (мс). */
    private const val KEY_CACHE_AT = "supercell_dns_cache_at"

    /** DoT-сервер Null's Proxy DNS. */
    const val SERVER = "dns.nullsproxy.com"

    private const val SERVER_PORT = 853
    private const val QUERY_TIMEOUT_MS = 3_000

    /** Общий бюджет на обновление записей при старте VPN. */
    private const val REFRESH_BUDGET_MS = 8_000L

    private const val CACHE_TTL_MS = 12 * 60 * 60_000L

    /**
     * Игровые хосты Supercell. Именно к ним подключаются клиенты игр;
     * nullsproxy отвечает на них адресом своего прокси.
     */
    private val HOSTS = listOf(
        "game.clashofclans.com",
        "gamea.clashofclans.com",
        "game.clashroyaleapp.com",
        "gamea.clashroyaleapp.com",
        "game.brawlstarsgame.com"
    )

    /**
     * Пакеты игр. Их нельзя исключать из VPN, пока включён этот DNS:
     * иначе подмена адресов до них не дойдёт.
     */
    val PACKAGES = listOf(
        "com.supercell.clashofclans",
        "com.supercell.clashroyale",
        "com.supercell.brawlstars"
    )

    private val cache = ConcurrentHashMap<String, List<String>>()

    @Volatile
    private var loaded = false

    /** Включена ли подмена DNS для игр. По умолчанию — да. */
    fun enabled(): Boolean {
        if (!Prefs.getBool(KEY_MAPDNS_MIGRATED, false)) {
            Prefs.putBool(KEY_MAPDNS_MIGRATED, true)
            Prefs.putBool(KEY_ENABLED, false)
            AppLog.w(
                TAG,
                "DNS Supercell отключён один раз: mapdns fake-IP ломал YouTube " +
                    "(198.18.x.x). Включите вручную, если нужны игры."
            )
        }
        return Prefs.getBool(KEY_ENABLED, false)
    }

    /**
     * Установлена ли хотя бы одна игра Supercell.
     *
     * Если игр нет, незачем включать mapdns и менять DNS всему телефону —
     * приложение продолжит работать с обычными DNS-серверами.
     */
    fun hasInstalledGame(context: android.content.Context): Boolean {
        for (pkg in PACKAGES) {
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                return true
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                // не установлена — проверяем следующую
            } catch (_: Throwable) {
                // не смогли проверить — не считаем это поводом ломать DNS
            }
        }
        return false
    }

    fun setEnabled(value: Boolean) {
        Prefs.putBool(KEY_ENABLED, value)
        AppLog.i(TAG, "DNS для игр Supercell: ${if (value) "включён" else "выключен"}")
    }

    data class Status(
        val enabled: Boolean,
        val records: Int,
        val total: Int,
        val updatedAt: Long,
        val complete: Boolean
    )

    fun hostCount(): Int = HOSTS.size

    /** Текущее состояние кэша для настроек и экрана диагностики. */
    fun status(): Status {
        loadCacheIfNeeded()
        val records = HOSTS.count { !cache[it].isNullOrEmpty() }
        val updatedAt = Prefs.getString(KEY_CACHE_AT, "0").toLongOrNull() ?: 0L
        return Status(
            enabled = enabled(),
            records = records,
            total = HOSTS.size,
            updatedAt = updatedAt,
            complete = records == HOSTS.size
        )
    }

    /** Принудительное обновление записей из настроек (кнопка «Обновить DNS»). */
    fun refreshNow(): Map<String, List<String>> {
        loadCacheIfNeeded()
        refreshBlocking()
        return snapshot()
    }

    /**
     * Готовит записи к запуску обхода.
     *
     * Возвращает «host -> все IPv4» для нативного UDP-релея (только эти
     * игровые имена получают адреса Null's Proxy). Если кэш устарел —
     * обновляем через DoT/DoH до старта туннеля.
     */
    fun prepareBlocking(): Map<String, List<String>> {
        if (!enabled()) return emptyMap()
        loadCacheIfNeeded()
        val age = System.currentTimeMillis() -
            (Prefs.getString(KEY_CACHE_AT, "0").toLongOrNull() ?: 0L)
        // Частичный кэш (например, после обрыва на первом хосте) тоже
        // считаем устаревшим: иначе остальные игры получат реальные IP.
        val incomplete = HOSTS.any { cache[it].isNullOrEmpty() }
        val stale = incomplete || age > CACHE_TTL_MS

        if (stale) {
            refreshBlocking()
        }
        return snapshot()
    }

    /** Текущие записи host -> список IPv4 (для нативного UDP-релея). */
    fun snapshot(): Map<String, List<String>> {
        loadCacheIfNeeded()
        val result = LinkedHashMap<String, List<String>>()
        for (host in HOSTS) {
            val ips = cache[host].orEmpty()
            if (ips.isNotEmpty()) result[host] = ips.toList()
        }
        return result
    }

    /** Принудительно обновляет кэш (например, после смены сети). */
    fun invalidate() {
        Prefs.putString(KEY_CACHE_AT, "0")
    }

    private fun loadCacheIfNeeded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val raw = Prefs.getString(KEY_CACHE, "")
            for (line in raw.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val host = line.substring(0, eq).trim().lowercase()
                val ips = line.substring(eq + 1)
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (host.isNotEmpty() && ips.isNotEmpty()) cache[host] = ips
            }
            loaded = true
        }
    }

    @Synchronized
    private fun refreshBlocking() {
        val deadline = System.currentTimeMillis() + REFRESH_BUDGET_MS
        // Все пять хостов спрашиваем параллельно: последовательный обход
        // на медленной сети/DoT не укладывался в общий бюджет, и в кэш
        // попадали только первые один-два хоста. Остальные игры потом
        // получали реальные IP и упирались в гео-блокировку.
        val pool = Executors.newFixedThreadPool(HOSTS.size) { runnable ->
            Thread(runnable, "supercell-dns").apply { isDaemon = true }
        }
        val fresh = LinkedHashMap<String, List<String>>()
        try {
            val futures = HOSTS.associateWith { host ->
                pool.submit(Callable { queryDot(host, deadline) })
            }
            for (host in HOSTS) {
                val ips = try {
                    futures.getValue(host).get(REFRESH_BUDGET_MS + 500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                    emptyList()
                }
                if (ips.isNotEmpty()) fresh[host] = ips
            }
        } finally {
            pool.shutdownNow()
        }
        if (fresh.isEmpty()) {
            AppLog.w(TAG, "DoT/DoH $SERVER не ответил — оставляю прошлый кэш")
            return
        }
        synchronized(this) {
            // Не удаляем прошлые записи: если один из хостов не ответил,
            // его старый рабочий адрес всё ещё лучше реального IP игры.
            for ((host, ips) in fresh) cache[host] = ips
        }
        val missing = HOSTS.filter { cache[it].isNullOrEmpty() }
        saveCache(complete = missing.isEmpty())
        AppLog.i(
            TAG,
            "DNS Supercell обновлён: " +
                fresh.entries.joinToString { "${it.key} -> ${it.value.first()}" }
        )
        if (missing.isNotEmpty()) {
            AppLog.w(TAG, "DNS Supercell: нет записей для ${missing.joinToString()}")
        }
    }

    private fun saveCache(complete: Boolean) {
        val raw = cache.entries.joinToString("\n") { (host, ips) -> "$host=${ips.joinToString(",")}" }
        Prefs.putString(KEY_CACHE, raw)
        // Время последнего полного обновления: частичный кэш должен
        // перепроверяться при следующем старте, а не жить 12 часов.
        Prefs.putString(
            KEY_CACHE_AT,
            if (complete) System.currentTimeMillis().toString() else "0"
        )
    }

    // -----------------------------------------------------------------------
    // DNS over TLS
    // -----------------------------------------------------------------------

    /** Спрашивает A-записи хоста у Null's Proxy DNS по DoT. */
    private fun queryDot(host: String, deadline: Long): List<String> {
        val servers = try {
            InetAddress.getAllByName(SERVER)
                .filterIsInstance<java.net.Inet4Address>()
                .mapNotNull { it.hostAddress }
                .filter { it.isNotEmpty() }
        } catch (t: Throwable) {
            AppLog.w(TAG, "Не удалось разрешить $SERVER: ${t.message}")
            emptyList()
        }
        if (servers.isEmpty()) return queryDoh(host, deadline)

        val id = Random.nextInt(1, 0xffff)
        val query = buildQuery(id, host)
        for (server in servers.take(2)) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining < 300) break
            try {
                val answers = queryTls(server, query, id, remaining.coerceAtMost(QUERY_TIMEOUT_MS.toLong()))
                if (answers.isNotEmpty()) return answers
            } catch (t: Throwable) {
                AppLog.w(TAG, "DoT $server для $host: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        // DoT может быть закрыт оператором — Null's Proxy поддерживает и DoH.
        return queryDoh(host, deadline)
    }

    /**
     * Резервный путь: DNS over HTTPS.
     *
     * Null's Proxy отдаёт JSON по https://dns.nullsproxy.com/dns-query.
     * DoH идёт по 443 на адрес Null's, а не на Cloudflare, поэтому может
     * работать там, где DoT-порт 853 закрыт.
     */
    private fun queryDoh(host: String, deadline: Long): List<String> {
        val remaining = deadline - System.currentTimeMillis()
        if (remaining < 500) return emptyList()
        val url = "https://$SERVER/dns-query?name=${java.net.URLEncoder.encode(host, "UTF-8")}&type=A"
        return try {
            val connection = java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
            connection.connectTimeout = remaining.coerceAtMost(QUERY_TIMEOUT_MS.toLong()).toInt()
            connection.readTimeout = connection.connectTimeout
            connection.setRequestProperty("Accept", "application/dns-json")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val ips = Regex("\"data\"\\s*:\\s*\"([0-9]{1,3}(?:\\.[0-9]{1,3}){3})\"")
                .findAll(body)
                .map { it.groupValues[1] }
                .distinct()
                .toList()
            if (ips.isEmpty()) {
                AppLog.w(TAG, "DoH $SERVER для $host: пустой ответ")
            }
            ips
        } catch (t: Throwable) {
            AppLog.w(TAG, "DoH $SERVER для $host: ${t.javaClass.simpleName}: ${t.message}")
            emptyList()
        }
    }

    private fun queryTls(server: String, query: ByteArray, id: Int, timeoutMs: Long): List<String> {
        var raw: Socket? = null
        var ssl: SSLSocket? = null
        try {
            val timeout = timeoutMs.toInt()
            raw = Socket()
            raw.connect(InetSocketAddress(server, SERVER_PORT), timeout)
            raw.soTimeout = timeout
            // createSocket(Socket, host, port, autoClose) сам выставляет SNI
            // и проверяет сертификат на имя dns.nullsproxy.com.
            ssl = SSLContext.getDefault()
                .socketFactory
                .createSocket(raw, SERVER, SERVER_PORT, true) as SSLSocket
            ssl.soTimeout = timeout
            ssl.startHandshake()

            val out = ssl.outputStream
            out.write((query.size ushr 8) and 0xff)
            out.write(query.size and 0xff)
            out.write(query)
            out.flush()

            val input = ssl.inputStream
            val length = readFully(input, 2) ?: return emptyList()
            val size = ((length[0].toInt() and 0xff) shl 8) or (length[1].toInt() and 0xff)
            if (size <= 0 || size > 4096) return emptyList()
            val response = readFully(input, size) ?: return emptyList()
            return parseA(response, id)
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

    private fun readFully(input: java.io.InputStream, size: Int): ByteArray? {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(buffer, offset, size - offset)
            if (read <= 0) return null
            offset += read
        }
        return buffer
    }

    private fun buildQuery(id: Int, host: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write((id ushr 8) and 0xff)
        out.write(id and 0xff)
        out.write(0x01); out.write(0x00) // RD
        out.write(0x00); out.write(0x01) // QDCOUNT
        out.write(0x00); out.write(0x00) // ANCOUNT
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        for (label in host.split('.').filter { it.isNotEmpty() }) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write(0x00); out.write(0x01) // A
        out.write(0x00); out.write(0x01) // IN
        return out.toByteArray()
    }

    private fun parseA(data: ByteArray, expectedId: Int): List<String> {
        if (data.size < 12) return emptyList()
        val id = ((data[0].toInt() and 0xff) shl 8) or (data[1].toInt() and 0xff)
        if (id != expectedId) return emptyList()
        val flags = ((data[2].toInt() and 0xff) shl 8) or (data[3].toInt() and 0xff)
        if (flags and 0x8000 == 0) return emptyList()
        val qd = ((data[4].toInt() and 0xff) shl 8) or (data[5].toInt() and 0xff)
        val an = ((data[6].toInt() and 0xff) shl 8) or (data[7].toInt() and 0xff)
        var offset = 12
        repeat(qd) {
            offset = skipName(data, offset)
            if (offset + 4 > data.size) return emptyList()
            offset += 4
        }
        val result = mutableListOf<String>()
        repeat(an) {
            offset = skipName(data, offset)
            if (offset + 10 > data.size) return emptyList()
            val type = ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
            val klass = ((data[offset + 2].toInt() and 0xff) shl 8) or (data[offset + 3].toInt() and 0xff)
            val rdLength =
                ((data[offset + 8].toInt() and 0xff) shl 8) or (data[offset + 9].toInt() and 0xff)
            offset += 10
            if (offset + rdLength > data.size) return emptyList()
            if (type == 1 && klass == 1 && rdLength == 4) {
                result += "${data[offset].toInt() and 0xff}.${data[offset + 1].toInt() and 0xff}." +
                    "${data[offset + 2].toInt() and 0xff}.${data[offset + 3].toInt() and 0xff}"
            }
            offset += rdLength
        }
        return result.distinct()
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var offset = start
        while (offset < data.size) {
            val len = data[offset].toInt() and 0xff
            if (len == 0) return offset + 1
            if (len and 0xc0 == 0xc0) return offset + 2
            offset += 1 + len
        }
        return offset
    }
}
