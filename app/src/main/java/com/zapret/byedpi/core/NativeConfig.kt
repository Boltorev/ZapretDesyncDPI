package com.zapret.byedpi.core

import java.util.Locale

/**
 * Сборка TOML-конфигурации для нативного движка RustRoute.
 *
 * Правила:
 *  - белый список — домены, для которых применяется обход (desync);
 *  - чёрный список — домены без desync (имеет приоритет над белым);
 *  - домены вне списков идут без desync;
 *  - per-host пресеты (PER_HOST_YT / PER_HOST_YT_TLSREC) раскладывают
 *    домены по группам сервисов и умеют автоматически перебирать варианты
 *    стратегий под конкретный DPI;
 *  - в auto-режиме для каждого правила добавляются fallbacks: движок сам
 *    пробует их при сбое первого пакета и запоминает удачный вариант;
 *  - [supercell_dns] — статические адреса Null's Proxy только для игровых
 *    доменов Supercell (обрабатываются в UDP-релее движка).
 */
object NativeConfig {
    const val DEFAULT_PRESET = "PER_HOST_YT"

    /** Группы сервисов, которые Автопилот подбирает независимо. */
    enum class Group(val key: String, val title: String, val probes: List<String>) {
        YOUTUBE_MEDIA(
            "ym", "YouTube media",
            listOf("redirector.googlevideo.com", "i.ytimg.com")
        ),
        YOUTUBE_API(
            "yt", "YouTube API",
            listOf("www.youtube.com", "youtubei.googleapis.com")
        ),
        DISCORD(
            "dc", "Discord",
            listOf("discord.com", "cdn.discordapp.com")
        ),
        X_API(
            "x", "X API",
            listOf("x.com", "api.x.com")
        ),
        X_MEDIA(
            "xm", "X media",
            listOf("pbs.twimg.com", "abs.twimg.com")
        ),
        META(
            "meta", "Meta",
            listOf("www.instagram.com", "www.facebook.com")
        )
    }

    /** Выбранные индексы вариантов по группам (сохраняются между запусками). */
    data class VariantIndices(
        val media: Int = 0,
        val api: Int = 0,
        val discord: Int = 0,
        val x: Int = 0,
        val xMedia: Int = 0,
        val meta: Int = 0
    ) {
        fun get(group: Group): Int = when (group) {
            Group.YOUTUBE_MEDIA -> media
            Group.YOUTUBE_API -> api
            Group.DISCORD -> discord
            Group.X_API -> x
            Group.X_MEDIA -> xMedia
            Group.META -> meta
        }

        fun with(group: Group, index: Int): VariantIndices = when (group) {
            Group.YOUTUBE_MEDIA -> copy(media = index)
            Group.YOUTUBE_API -> copy(api = index)
            Group.DISCORD -> copy(discord = index)
            Group.X_API -> copy(x = index)
            Group.X_MEDIA -> copy(xMedia = index)
            Group.META -> copy(meta = index)
        }

        fun describe(): String =
            "ym=$media yt=$api dc=$discord x=$x xm=$xMedia meta=$meta"
    }

    data class Prim(
        val type: String,
        val pos: Int? = null,
        val ttl: Int? = null,
        val payloadHex: String? = null,
        val repeats: Int? = null,
        val byte: Int? = null,
        val positions: List<Int>? = null,
        val sni: String? = null,
        val randomize: Boolean? = null
    ) {
        fun toToml(): String = buildString {
            append("{ type = \"")
            append(type)
            append("\"")
            if (pos != null) append(", pos = $pos")
            if (ttl != null) append(", ttl = $ttl")
            if (payloadHex != null) append(", payload_hex = \"$payloadHex\"")
            if (repeats != null) append(", repeats = $repeats")
            // 0xff — историческое значение по умолчанию; не раздуваем TOML.
            if (byte != null && byte != 0xff) append(", byte = $byte")
            if (positions != null) {
                append(", positions = [")
                append(positions.joinToString(", "))
                append("]")
            }
            if (sni != null) append(", sni = \"$sni\"")
            if (randomize == true) append(", randomize = true")
            append(" }")
        }
    }

    private val OOB3 = Prim("oob", pos = 3)
    private val OOB3_BYTE_A = Prim("oob", pos = 3, byte = 0x61)
    private val OOB_FIXED3 = Prim("oob_fixed", pos = 3)
    private val OOB_FIXED4 = Prim("oob_fixed", pos = 4)
    private val SPLIT1 = Prim("split", pos = 1)
    private val SPLIT2 = Prim("split", pos = 2)
    private val DISORDER1 = Prim("disorder", pos = 1)
    private val TLSREC3 = Prim("tlsrec", pos = 3)
    private val DISOOB3 = Prim("disoob", pos = 3)
    private val TLSREC_N_13 = Prim("tlsrec_n", positions = listOf(1, 3))
    private val SPLIT_N_12 = Prim("split_n", positions = listOf(1, 2))
    private val DISORDER_N_13 = Prim("disorder_n", positions = listOf(1, 3))
    private val FAKE_STATIC = Prim(
        type = "fake",
        ttl = 8,
        payloadHex = FAKE_CLIENT_HELLO_HEX,
        repeats = 1
    )
    private val FAKE_HELLO_GOOGLE = Prim(
        type = "fake_hello",
        ttl = 8,
        repeats = 1,
        sni = "www.google.com",
        randomize = true
    )
    private val FAKE_HELLO_MICROSOFT = Prim(
        type = "fake_hello",
        ttl = 3,
        repeats = 1,
        sni = "www.microsoft.com",
        randomize = true
    )

    /**
     * Варианты стратегий по группам.
     *
     * Индекс 0 каждой группы — исторический рабочий профиль, поэтому
     * существующие ожидания и поведение по умолчанию не меняются.
     */
    private val mediaVariants: List<List<Prim>> = listOf(
        listOf(SPLIT1),
        listOf(TLSREC3),
        listOf(DISORDER1),
        listOf(SPLIT_N_12),
        listOf(DISOOB3),
        listOf(DISORDER_N_13),
        listOf(TLSREC_N_13),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(OOB_FIXED4),
        listOf(SPLIT2)
    )

    private val apiVariants: List<List<Prim>> = listOf(
        listOf(OOB3),
        listOf(OOB_FIXED3),
        listOf(OOB_FIXED4),
        listOf(SPLIT1),
        listOf(TLSREC3),
        listOf(DISORDER1),
        listOf(DISOOB3),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(DISORDER_N_13),
        listOf(OOB3_BYTE_A)
    )

    private val discordVariants: List<List<Prim>> = listOf(
        listOf(OOB3),
        listOf(DISOOB3),
        listOf(DISORDER_N_13),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(SPLIT1),
        listOf(TLSREC3),
        listOf(DISORDER1),
        listOf(OOB_FIXED4),
        listOf(SPLIT_N_12),
        listOf(OOB3_BYTE_A)
    )

    private val xApiVariants: List<List<Prim>> = listOf(
        listOf(OOB3),
        listOf(OOB_FIXED3),
        listOf(DISOOB3),
        listOf(DISORDER_N_13),
        listOf(TLSREC3),
        listOf(SPLIT1),
        listOf(DISORDER1),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(OOB_FIXED4),
        listOf(TLSREC_N_13),
        listOf(SPLIT_N_12)
    )

    private val xMediaVariants: List<List<Prim>> = listOf(
        listOf(OOB_FIXED3),
        listOf(OOB_FIXED4),
        listOf(OOB3),
        listOf(DISOOB3),
        listOf(SPLIT1),
        listOf(TLSREC3),
        listOf(DISORDER1),
        listOf(DISORDER_N_13),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(TLSREC_N_13),
        listOf(SPLIT_N_12)
    )

    private val metaVariants: List<List<Prim>> = listOf(
        listOf(DISOOB3),
        listOf(OOB3),
        listOf(SPLIT1),
        listOf(TLSREC3),
        listOf(DISORDER_N_13),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(DISORDER1),
        listOf(OOB_FIXED4),
        listOf(SPLIT_N_12),
        listOf(OOB3_BYTE_A)
    )

    private val genericVariants: List<List<Prim>> = listOf(
        listOf(OOB3),
        listOf(SPLIT1),
        listOf(DISORDER1),
        listOf(TLSREC3),
        listOf(DISOOB3),
        listOf(FAKE_HELLO_GOOGLE),
        listOf(DISORDER_N_13),
        listOf(TLSREC_N_13),
        listOf(SPLIT_N_12),
        listOf(OOB_FIXED4)
    )

    private fun variantsFor(group: Group): List<List<Prim>> = when (group) {
        Group.YOUTUBE_MEDIA -> mediaVariants
        Group.YOUTUBE_API -> apiVariants
        Group.DISCORD -> discordVariants
        Group.X_API -> xApiVariants
        Group.X_MEDIA -> xMediaVariants
        Group.META -> metaVariants
    }

    fun variantCount(group: Group): Int = variantsFor(group).size

    fun variantLabel(group: Group, index: Int): String {
        val variant = variantsFor(group)[index.mod(variantCount(group))]
        return variant.joinToString("+") { it.type + (it.pos?.let { p -> ":$p" } ?: "") }
    }

    /** Выбранный вариант первым, затем остальные в исходном порядке. */
    fun orderedVariants(group: Group, selected: Int): List<List<Prim>> {
        val variants = variantsFor(group)
        val chosen = selected.mod(variants.size)
        return listOf(variants[chosen]) + variants.filterIndexed { index, _ -> index != chosen }
    }

    /** Определяем группу по домену (самый специфичный суффикс). */
    private fun domainMatches(domain: String, base: String): Boolean =
        domain == base || domain.endsWith(".$base")

    private fun groupFor(domain: String): Group? {
        if (xMediaHosts.any { domainMatches(domain, it) }) return Group.X_MEDIA
        if (xApiHosts.any { domainMatches(domain, it) }) return Group.X_API
        if (metaHosts.any { domainMatches(domain, it) }) return Group.META
        if (discordHosts.any { domainMatches(domain, it) }) return Group.DISCORD
        if (youtubeApiHosts.any { domainMatches(domain, it) }) return Group.YOUTUBE_API
        if (youtubeMediaHosts.any { domainMatches(domain, it) }) return Group.YOUTUBE_MEDIA
        return null
    }

    private val youtubeApiHosts = listOf(
        "youtubei.googleapis.com",
        "youtube.googleapis.com",
        "youtube.com",
        "youtube-nocookie.com",
        "youtu.be",
        "yt.be",
        "gstatic.com",
        "youtubeembeddedplayer.googleapis.com",
        "youtubekids.com",
        "fonts.googleapis.com",
        "jnn-pa.googleapis.com",
        "play.google.com",
        "wide-youtube.l.google.com",
        "youtube-ui.l.google.com",
        "yt-video-upload.l.google.com",
        "ytimg.l.google.com"
    )

    private val youtubeMediaHosts = listOf(
        "googlevideo.com",
        "redirector.googlevideo.com",
        "ytimg.com",
        "ggpht.com",
        "googleusercontent.com",
        "yt3.ggpht.com",
        "yt4.ggpht.com",
        "yt3.googleusercontent.com"
    )

    private val discordHosts = listOf(
        "discord.com",
        "discord.gg",
        "discord.app",
        "discord.co",
        "discord.design",
        "discord.dev",
        "discord.gift",
        "discord.gifts",
        "discord.media",
        "discord.new",
        "discord.store",
        "discord.status",
        "discord-activities.com",
        "discordactivities.com",
        "discordapp.com",
        "discordapp.net",
        "discordcdn.com",
        "discordmerch.com",
        "discordpartygames.com",
        "discordsays.com",
        "discordsez.com",
        "discordstatus.com",
        "dis.gd"
    )

    private val xApiHosts = listOf(
        "x.com",
        "api.x.com",
        "mobile.x.com",
        "twitter.com",
        "api.twitter.com",
        "mobile.twitter.com",
        "t.co",
        "twttr.com",
        "twttr.net",
        "pscp.tv",
        "periscope.tv",
        "cms-twdigitalassets.com"
    )

    private val xMediaHosts = listOf(
        "twimg.com",
        "pbs.twimg.com",
        "video.twimg.com",
        "abs.twimg.com"
    )

    private val metaHosts = listOf(
        "instagram.com",
        "cdninstagram.com",
        "facebook.com",
        "fbcdn.net",
        "fb.com",
        "fbsbx.com",
        "messenger.com",
        "whatsapp.com",
        "whatsapp.net",
        "wa.me",
        "threads.net",
        "threads.com",
        "ig.me",
        "instagr.am"
    )

    private val xSpecials = listOf("api.x.com", "chat-ws.x.com")

    private data class RuleSpec(
        val primitives: List<Prim>,
        val fallbacks: List<List<Prim>> = emptyList()
    )

    private data class Preset(
        val name: String,
        val default: List<Prim> = emptyList(),
        val specials: Map<String, List<Prim>> = emptyMap(),
        val perHost: Boolean = false
    )

    private val PRESETS: LinkedHashMap<String, Preset> = linkedMapOf(
        "PER_HOST_YT" to Preset(name = "PER_HOST_YT", perHost = true),
        "PER_HOST_YT_TLSREC" to Preset(name = "PER_HOST_YT_TLSREC", perHost = true),
        "SPLIT1" to Preset("SPLIT1", listOf(SPLIT1)),
        "TLSREC" to Preset("TLSREC", listOf(TLSREC3)),
        "TLSREC_MULTI" to Preset("TLSREC_MULTI", listOf(TLSREC_N_13)),
        "DISOOB3" to Preset("DISOOB3", listOf(DISOOB3)),
        "DISORDER1" to Preset("DISORDER1", listOf(DISORDER1)),
        "DISORDER_N" to Preset("DISORDER_N", listOf(DISORDER_N_13)),
        "OOB3" to Preset("OOB3", listOf(OOB3)),
        "OOB_FIXED4" to Preset("OOB_FIXED4", listOf(OOB_FIXED4)),
        "FAKE" to Preset("FAKE", listOf(FAKE_STATIC)),
        "FAKE_DYNAMIC" to Preset("FAKE_DYNAMIC", listOf(FAKE_HELLO_GOOGLE, FAKE_HELLO_MICROSOFT)),
        "FAKE_MD5" to Preset("FAKE_MD5", listOf(FAKE_STATIC)),
        "MULTIDISORDER" to Preset("MULTIDISORDER", listOf(DISORDER_N_13))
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

    private fun perHostRule(
        domain: String,
        presetName: String,
        indices: VariantIndices,
        autoFallbacks: Boolean
    ): RuleSpec {
        val group = groupFor(domain)
        if (group == null) {
            val ordered = if (autoFallbacks) {
                listOf(genericVariants.first()) + genericVariants.drop(1)
            } else {
                listOf(genericVariants.first())
            }
            return RuleSpec(ordered.first(), if (autoFallbacks) ordered.drop(1) else emptyList())
        }
        val baseIndex = if (presetName == "PER_HOST_YT_TLSREC" && group == Group.YOUTUBE_MEDIA) {
            1
        } else {
            indices.get(group)
        }
        // X API specials (Cronet/DoH) historically need absolute OOB at byte 3.
        if (group == Group.X_API && baseIndex.mod(variantCount(group)) == 0 &&
            (domain == "api.x.com" || domain == "chat-ws.x.com")
        ) {
            val primary = listOf(OOB_FIXED3)
            val fallbacks = if (autoFallbacks) {
                orderedVariants(group, baseIndex).filter { it != primary }
            } else {
                emptyList()
            }
            return RuleSpec(primary, fallbacks)
        }
        val ordered = orderedVariants(group, baseIndex)
        return RuleSpec(
            primitives = ordered.first(),
            fallbacks = if (autoFallbacks) ordered.drop(1) else emptyList()
        )
    }

    /**
     * @param hedgingEnabled включать ли гонку стратегий (по умолчанию выкл.)
     * @param maxParallel 2..3, ограничение параллельных попыток
     * @param indices выбранные Автопилотом варианты по группам
     * @param autoFallbacks добавлять fallbacks для адаптивного перебора движком
     */
    fun build(
        presetName: String,
        whitelist: List<String>,
        blacklist: List<String>,
        supercell: Map<String, List<String>> = emptyMap(),
        hedgingEnabled: Boolean = false,
        maxParallel: Int = 2,
        blockDot: Boolean = false,
        indices: VariantIndices = VariantIndices(),
        autoFallbacks: Boolean = false
    ): String {
        val preset = PRESETS[presetName] ?: PRESETS.getValue(DEFAULT_PRESET)
        val rules = LinkedHashMap<String, RuleSpec>()

        // Чёрный список — первым: пустые примитивы = passthrough без desync.
        val blacklistDomains = blacklist.mapNotNull { normalizeDomain(it) }.distinct()
        for (domain in blacklistDomains) {
            rules[domain] = RuleSpec(emptyList())
        }
        // Белый список: домен, уже попавший в чёрный (сам или через
        // родительский домен), не переопределяет его.
        val whitelistDomains = whitelist.mapNotNull { normalizeDomain(it) }.distinct()
        for (domain in whitelistDomains) {
            if (rules.containsKey(domain)) continue
            if (blacklistDomains.any { domain == it || domain.endsWith(".$it") }) continue
            val rule = if (preset.perHost) {
                perHostRule(domain, preset.name, indices, autoFallbacks)
            } else {
                RuleSpec(specialFor(domain, preset.specials) ?: preset.default)
            }
            if (rule.primitives.isNotEmpty()) rules[domain] = rule
        }
        // Спецправила для поддоменов (api.x.com, chat-ws.x.com), даже если в
        // белом списке указан только родитель (x.com). Чёрный список всё
        // равно имеет приоритет: и родитель, и сам поддомен.
        if (preset.perHost) {
            for (base in xSpecials) {
                if (rules.containsKey(base)) continue
                if (blacklistDomains.any { base == it || base.endsWith(".$it") }) continue
                if (!whitelistDomains.any { w -> base == w || base.endsWith(".$w") }) continue
                val rule = perHostRule(base, preset.name, indices, autoFallbacks)
                if (rule.primitives.isNotEmpty()) rules[base] = rule
            }
        }

        return buildString {
            appendLine("schema = 1")
            appendLine("name = \"${preset.name}\"")
            appendLine("position_policy = \"auto\"")
            appendLine("dns_block_dot = ${if (blockDot) "true" else "false"}")
            appendLine("default = []")
            for ((domain, rule) in rules) {
                appendLine()
                appendLine("[hosts.\"$domain\"]")
                appendLine("primitives = [${rule.primitives.joinToString(", ") { it.toToml() }}]")
                if (rule.fallbacks.isNotEmpty()) {
                    val fallbackToml = rule.fallbacks.joinToString(", ") { variant ->
                        "[" + variant.joinToString(", ") { it.toToml() } + "]"
                    }
                    appendLine("fallbacks = [$fallbackToml]")
                }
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
