package com.zapret.byedpi.core

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * Открытые списки доменов.
 *
 * Белый список (whitelist.txt) — домены, для которых применяется обход DPI.
 * Чёрный список (blacklist.txt) — домены, исключённые из обхода (без desync).
 *
 * При первом запуске файлы создаются из ассетов: в белый список попадают
 * list-general из zapret-discord-youtube и встроенные группы сервисов, в
 * чёрный — list-exclude и прежний встроенный список исключений.
 * Дальше пользователь свободно редактирует оба файла из приложения.
 */
object DomainStore {
    const val WHITELIST_FILE = "whitelist.txt"
    const val BLACKLIST_FILE = "blacklist.txt"

    private const val LEGACY_USER_FILE = "user_hosts.txt"
    private const val WHITELIST_ASSET = "whitelist_default.txt"
    private const val BLACKLIST_ASSET = "blacklist_default.txt"

    @Volatile
    private var exclusions: List<String> = emptyList()

    @Volatile
    private var initialized = false

    /**
     * Создаёт файлы списков из ассетов при первом запуске и переносит
     * старый user_hosts.txt в белый список (раньше он задавал домены
     * для split, теперь это просто домены с обходом).
     */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val dir = context.filesDir
        val whitelistFile = File(dir, WHITELIST_FILE)
        val blacklistFile = File(dir, BLACKLIST_FILE)

        if (!whitelistFile.isFile) {
            val lines = mutableListOf<String>()
            lines += normalize(readAsset(context, WHITELIST_ASSET))
            val legacy = File(dir, LEGACY_USER_FILE)
            if (legacy.isFile) {
                lines += normalize(runCatching { legacy.readText() }.getOrDefault(""))
            }
            whitelistFile.writeText(normalize(lines.joinToString("\n")).joinToString("\n"))
        }
        if (!blacklistFile.isFile) {
            val defaults = normalize(readAsset(context, BLACKLIST_ASSET))
            blacklistFile.writeText(defaults.joinToString("\n"))
        }
        exclusions = normalize(readFile(blacklistFile))
        initialized = true
    }

    private fun ensureInit(context: Context) {
        if (!initialized) init(context)
    }

    private fun readAsset(context: Context, name: String): String = try {
        context.assets.open(name).bufferedReader().use { it.readText() }
    } catch (_: Throwable) {
        ""
    }

    private fun readFile(file: File): String = try {
        if (file.isFile) file.readText() else ""
    } catch (_: Throwable) {
        ""
    }

    /**
     * Нормализует строки списка: нижний регистр, без комментариев,
     * без `^`/`*.`/точек по краям, только допустимые символы домена.
     */
    fun normalize(text: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in text.lineSequence()) {
            val item = sanitize(raw) ?: continue
            seen += item
        }
        return seen.toList()
    }

    private fun sanitize(raw: String): String? {
        val line = raw.trim().lowercase(Locale.ROOT)
        if (line.isEmpty() || line.startsWith("#")) return null
        // Принимаем и скопированную ссылку, и голый домен: убираем схему,
        // путь, query/fragment, логин и порт.
        var domain = line
        val schemePos = domain.indexOf("://")
        if (schemePos >= 0) domain = domain.substring(schemePos + 3)
        if (domain.startsWith("//")) domain = domain.substring(2)
        val pathPos = domain.indexOfAny(charArrayOf('/', '?', '#'))
        if (pathPos >= 0) domain = domain.substring(0, pathPos)
        val atPos = domain.lastIndexOf('@')
        if (atPos >= 0) domain = domain.substring(atPos + 1)
        val colonPos = domain.lastIndexOf(':')
        if (colonPos > 0) {
            val port = domain.substring(colonPos + 1)
            if (port.isNotEmpty() && port.all { it.isDigit() }) {
                domain = domain.substring(0, colonPos)
            }
        }
        if (domain.startsWith("^")) domain = domain.substring(1)
        if (domain.startsWith("*.")) domain = domain.substring(2)
        domain = domain.trim('.')
        if (domain.isEmpty() || domain.length > 253) return null
        val valid = domain.all { ch ->
            ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_'
        }
        return if (valid) domain else null
    }

    // --- Белый список ------------------------------------------------------

    fun whitelistFile(context: Context): File = File(context.filesDir, WHITELIST_FILE)

    fun blacklistFile(context: Context): File = File(context.filesDir, BLACKLIST_FILE)

    fun loadWhitelistText(context: Context): String {
        ensureInit(context)
        return readFile(whitelistFile(context))
    }

    fun loadBlacklistText(context: Context): String {
        ensureInit(context)
        return readFile(blacklistFile(context))
    }

    fun loadWhitelist(context: Context): List<String> = normalize(loadWhitelistText(context))

    fun loadBlacklist(context: Context): List<String> = normalize(loadBlacklistText(context))

    fun saveWhitelist(context: Context, text: String): Int {
        ensureInit(context)
        val domains = normalize(text)
        whitelistFile(context).writeText(domains.joinToString("\n"))
        return domains.size
    }

    fun saveBlacklist(context: Context, text: String): Int {
        ensureInit(context)
        val domains = normalize(text)
        blacklistFile(context).writeText(domains.joinToString("\n"))
        exclusions = domains
        return domains.size
    }

    /** Обновляет оба списка одной операцией (используется экраном доменов). */
    fun saveLists(context: Context, whitelistText: String, blacklistText: String): Pair<Int, Int> {
        val w = saveWhitelist(context, whitelistText)
        val b = saveBlacklist(context, blacklistText)
        return w to b
    }

    // --- Совместимость со старым кодом ------------------------------------

    /** Совместимость: встроенный чёрный список без desync. */
    fun initExclusions(context: Context) = init(context)

    /** Совместимость: текущий чёрный список (без desync). */
    fun exclusions(): List<String> = exclusions

    /** Совместимость: старый «Свои домены» = белый список. */
    fun file(context: Context): File = whitelistFile(context)

    fun loadText(context: Context): String = loadWhitelistText(context)

    fun load(context: Context): List<String> = loadWhitelist(context)

    fun save(context: Context, text: String): Int = saveWhitelist(context, text)
}
