package com.zapret.byedpi.core

import java.util.Locale

/**
 * Сборка TOML-конфигурации для нативного движка RustRoute.
 *
 * Правила:
 *  - белый список — домены, для которых применяется обход (desync);
 *  - чёрный список — домены без desync (имеет приоритет над белым);
 *  - домены вне списков идут без desync;
 *  - пресет задаёт примитив по умолчанию для доменов белого списка;
 *    для PER_HOST_YT / PER_HOST_YT_TLSREC есть отдельные правила для
 *    медиа-хостов и X/Twitter;
 *  - [supercell_dns] — статические адреса Null's Proxy только для игровых
 *    доменов Supercell (обрабатываются в UDP-релее движка).
 */
object NativeConfig {
    const val DEFAULT_PRESET = "PER_HOST_YT"

    data class Prim(
        val type: String,
        val pos: Int? = null,
        val ttl: Int? = null,
        val payloadHex: String? = null,
        val repeats: Int? = null
    ) {
        fun toToml(): String = buildString {
            append("{ type = \"")
            append(type)
            append("\"")
            if (pos != null) append(", pos = $pos")
            if (ttl != null) append(", ttl = $ttl")
            if (payloadHex != null) append(", payload_hex = \"$payloadHex\"")
            if (repeats != null) append(", repeats = $repeats")
            append(" }")
        }
    }

    private val OOB3 = Prim("oob", pos = 3)
    private val OOB_FIXED3 = Prim("oob_fixed", pos = 3)
    private val SPLIT1 = Prim("split", pos = 1)
    private val SPLIT2 = Prim("split", pos = 2)
    private val DISORDER1 = Prim("disorder", pos = 1)
    private val TLSREC3 = Prim("tlsrec", pos = 3)
    private val FAKE = Prim(
        type = "fake",
        ttl = 8,
        payloadHex = FAKE_CLIENT_HELLO_HEX,
        repeats = 1
    )

    /**
     * X/Twitter: API, чат и медиа приложения через абсолютный OOB3.
     *
     * На мобильном LTE X-приложение открывает api.x.com, chat-ws.x.com и
     * twimg.com; для них обычный относительный OOB по SNI не проходит
     * рукопожатие (в том числе из-за больших Cronet ClientHello). OOB по
     * абсолютной позиции 3 идёт сразу после type+version TLS-записи и не
     * зависит от размера ClientHello и положения SNI. Проверено на LTE и Wi-Fi.
     *
     * Сам x.com/twitter.com и остальные веб-хосты остаются на относительном
     * OOB3 по SNI: так Chrome открывает x.com и на Wi-Fi, и на LTE, тогда как
     * абсолютный OOB3 на LTE у Chrome зависает.
     */
    private val X_SPECIALS: Map<String, List<Prim>> = mapOf(
        "api.x.com" to listOf(OOB_FIXED3),
        "chat-ws.x.com" to listOf(OOB_FIXED3),
        "twimg.com" to listOf(OOB_FIXED3)
    )

    private data class Preset(
        val name: String,
        val default: List<Prim>,
        val specials: Map<String, List<Prim>> = emptyMap()
    )

    private val PRESETS: LinkedHashMap<String, Preset> = linkedMapOf(
        "PER_HOST_YT" to Preset(
            name = "PER_HOST_YT",
            // Базовый профиль: относительный OOB3 по SNI (YouTube, Discord,
            // Chrome/веб). X API/чат/медиа переопределяются в X_SPECIALS.
            default = listOf(OOB3),
            specials = mapOf(
                "ytimg.com" to listOf(SPLIT1),
                "ggpht.com" to listOf(SPLIT1),
                "googleusercontent.com" to listOf(SPLIT1)
            ) + X_SPECIALS
        ),
        "PER_HOST_YT_TLSREC" to Preset(
            name = "PER_HOST_YT_TLSREC",
            default = listOf(OOB3),
            specials = mapOf(
                "ytimg.com" to listOf(TLSREC3),
                "ggpht.com" to listOf(TLSREC3),
                "googleusercontent.com" to listOf(TLSREC3),
                "googlevideo.com" to listOf(TLSREC3)
            ) + X_SPECIALS
        ),
        "SPLIT1" to Preset("SPLIT1", listOf(SPLIT1)),
        "TLSREC" to Preset("TLSREC", listOf(TLSREC3)),
        "FAKE" to Preset("FAKE", listOf(FAKE)),
        "FAKE_MD5" to Preset("FAKE_MD5", listOf(FAKE)),
        "MULTIDISORDER" to Preset("MULTIDISORDER", listOf(SPLIT1, SPLIT2)),
        "DISORDER1" to Preset("DISORDER1", listOf(DISORDER1)),
        "OOB3" to Preset("OOB3", listOf(OOB3))
    )

    val presetNames: List<String> get() = PRESETS.keys.toList()

    fun isSupported(name: String?): Boolean = name != null && PRESETS.containsKey(name)

    /** Неизвестные/устаревшие имена (например AUTOPILOT_CUSTOM) → пресет по умолчанию. */
    fun resolvePresetName(raw: String?): String =
        raw?.trim()?.takeIf { PRESETS.containsKey(it) } ?: DEFAULT_PRESET

    fun normalizeDomain(raw: String): String? {
        var d = raw.trim().lowercase(Locale.ROOT)
        if (d.isEmpty() || d.startsWith("#")) return null
        d = d.removePrefix("^")
        if (d.startsWith("*.")) d = d.substring(2)
        d = d.trim('.')
        if (d.isEmpty() || d.length > 253) return null
        val valid = d.all { ch ->
            ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_'
        }
        return if (valid) d else null
    }

    private fun specialFor(domain: String, specials: Map<String, List<Prim>>): List<Prim>? {
        var best: Pair<String, List<Prim>>? = null
        for ((base, prims) in specials) {
            if (domain == base || domain.endsWith(".$base")) {
                if (best == null || base.length > best.first.length) {
                    best = base to prims
                }
            }
        }
        return best?.second
    }

    private fun normalizeIpv4(raw: String): String? {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        if (nums.any { it !in 0..255 }) return null
        return nums.joinToString(".")
    }

    /**
     * @param hedgingEnabled включать ли гонку стратегий (по умолчанию выкл.)
     * @param maxParallel 2..3, ограничение параллельных попыток
     */
    fun build(
        presetName: String,
        whitelist: List<String>,
        blacklist: List<String>,
        supercell: Map<String, List<String>> = emptyMap(),
        hedgingEnabled: Boolean = false,
        maxParallel: Int = 2,
        blockDot: Boolean = false
    ): String {
        val preset = PRESETS[presetName] ?: PRESETS.getValue(DEFAULT_PRESET)
        val rules = LinkedHashMap<String, List<Prim>>()

        // Чёрный список — первым: пустые примитивы = passthrough без desync.
        val blacklistDomains = blacklist.mapNotNull { normalizeDomain(it) }.distinct()
        for (domain in blacklistDomains) {
            rules[domain] = emptyList()
        }
        // Белый список: домен, уже попавший в чёрный (сам или через
        // родительский домен), не переопределяет его.
        val whitelistDomains = whitelist.mapNotNull { normalizeDomain(it) }.distinct()
        for (domain in whitelistDomains) {
            if (rules.containsKey(domain)) continue
            if (blacklistDomains.any { domain == it || domain.endsWith(".$it") }) continue
            val prims = specialFor(domain, preset.specials) ?: preset.default
            if (prims.isNotEmpty()) rules[domain] = prims
        }
        // Спецправила для поддоменов (api.x.com, chat-ws.x.com), даже если в
        // белом списке указан только родитель (x.com). Чёрный список всё
        // равно имеет приоритет: и родитель, и сам поддомен.
        for ((rawBase, prims) in preset.specials) {
            val base = normalizeDomain(rawBase) ?: continue
            if (prims.isEmpty() || rules.containsKey(base)) continue
            if (blacklistDomains.any { base == it || base.endsWith(".$it") }) continue
            if (!whitelistDomains.any { w -> w == base || base.endsWith(".$w") }) continue
            rules[base] = prims
        }

        return buildString {
            appendLine("schema = 1")
            appendLine("name = \"${preset.name}\"")
            appendLine("position_policy = \"auto\"")
            appendLine("dns_block_dot = ${if (blockDot) "true" else "false"}")
            appendLine("default = []")
            for ((domain, prims) in rules) {
                appendLine()
                appendLine("[hosts.\"$domain\"]")
                appendLine("primitives = [${prims.joinToString(", ") { it.toToml() }}]")
            }
            appendLine()
            appendLine("[hedging]")
            appendLine("enabled = ${if (hedgingEnabled) "true" else "false"}")
            appendLine("max_parallel = ${maxParallel.coerceIn(2, 3)}")

            val records = LinkedHashMap<String, List<String>>()
            for ((rawHost, rawIps) in supercell) {
                val host = normalizeDomain(rawHost) ?: continue
                val ips = rawIps.mapNotNull { normalizeIpv4(it) }.distinct()
                if (ips.isNotEmpty()) records[host] = ips
            }
            if (records.isNotEmpty()) {
                appendLine()
                appendLine("[supercell_dns]")
                for ((host, ips) in records) {
                    appendLine("\"$host\" = [${ips.joinToString(", ") { "\"$it\"" }}]")
                }
            }
        }.trimEnd() + "\n"
    }

    /** Реалистичный ClientHello (www.google.com) для пресетов FAKE/FAKE_MD5. */
    private const val FAKE_CLIENT_HELLO_HEX =
        "16030102a00100029c03036aaa0217793214bfe256afc8a8b3e12d27d4bfdcf14a7026a03573112fb41832209eae29e0" +
        "fe18ac2fa99e3fcbfb5e08153673ceee7e9ca93d38234de2367072ce0022130113031302c02bc02fcca9cca8c02cc030" +
        "c00ac009c013c014009c009d002f00350100023100000013001100000e7777772e676f6f676c652e636f6d00170000ff" +
        "01000100000a000e000c001d00170018001901000101000b00020100002300000010000e000c02683208687474702f31" +
        "2e310005000501000000000022000a00080403050306030203001200000033006b0069001d0020691516296dadd56888" +
        "272fdeafac3c4ca4e4d8c8fb4187f4764e0efa64c4e9290017004104fe62b908c8c32ab9873784426b5ccdc9ca6238d3" +
        "d9998ac42dc6d0a360b21254418e525ee3abf9c20781dcf8f26a91402fcba4ff6f24c74d77772d6fe077aa92002b0005" +
        "0403040303000d0018001604030503060308040805080604010501060102030201002d00020101001c00024001001b00" +
        "0706000100020003fe0d0119000001000321002062e883d897058abea1f2634ece93848ecfe7ddb2e48706ac1119be0e" +
        "7187f1a600efd86b275ec0a75d424e8cdcf39f1c5162efff5bedc8fdee6fbb889bb1309c6642ab0f6689188b11c16de7" +
        "2aeb963b7f5278dbf86d04f7951aa8f064520739f0a81d0d1636b7180ec84427fef331f0de8c74f5a1d88f6f45976979" +
        "5e2ed4b02c0c1a6fccce90c7ddc66095f3c219de5080bfdef22563152663091fc5df32f5ea9cd2ff994e67a2e51a9485" +
        "e3df36a5834b0a1cafd748c94b8a27dd587f95f26bde2b12d3ec4d69379c139b16b04552387769efaa6519bcc2934db0" +
        "1b7f5b41ffafba5051c3f1270925f5609009b1e5c0c74278543b23197d8e7213b4d3cd63b6c44a283d453e8bdb844f78" +
        "643069e21b"
}
