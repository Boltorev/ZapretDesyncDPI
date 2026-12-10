package com.zapret.byedpi.core

import java.io.File

/**
 * Параметры движка этапа 2.
 *
 * На этапе 3 сюда придёт PresetManager и Kotlin-ротатор, а строки аргументов
 * будут собираться из пресетов.
 */
object EngineConfig {
    const val SOCKS_HOST = "127.0.0.1"

    /**
     * Порт SOCKS5, на котором слушает ciadpi.
     *
     * Раньше это была константа 1080. Из-за неё падение предыдущего ciadpi
     * (или чужая копия приложения на том же порту) приводило к `code=255`
     * на каждом старте и бесконечному перезапуску.
     *
     * Теперь при старте VPN порт подбирается через [PortPicker] и
     * фиксируется на всю сессию: он одинаково используется в аргументах
     * ciadpi, в конфиге hev и во всех TLS-пробах. 1080 остаётся
     * предпочтительным, чтобы журнал и внешние инструкции не расходились
     * с реальностью.
     */
    @Volatile
    private var socksPort: Int = DEFAULT_SOCKS_PORT

    /** Порт SOCKS5 текущей сессии. */
    val SOCKS_PORT: Int get() = socksPort

    /** Предпочтительный порт: используется, если свободен. */
    const val DEFAULT_SOCKS_PORT = 1080

    /**
     * Фиксирует порт на сессию. Вызывать только из службы VPN
     * до запуска ciadpi/hev.
     */
    fun useSocksPort(port: Int) {
        socksPort = port
    }

    const val PRESET_LABEL = "SIMPLE"

    /** Сколько ждём, пока ciadpi откроет SOCKS-порт. */
    const val START_TIMEOUT_MS = 10_000L

    /**
     * Кандидаты стратегий.
     *
     * Порядок основан на логе с Xiaomi/Android 15 (ноябрь 2026): split/disorder
     * с позицией `1+s` не проходили YouTube, а стратегия рабочего десктопного
     * zapret2-easy — fake TLS + multidisorder. Поэтому сначала идут fake и
     * disorder по первому байту, а не по SNI:
     *
     *  - FAKE          — fake TLS CH (`-f -1:11`, SNI google/microsoft, TTL 8/3);
     *  - FAKE_MD5      — fake + TCP MD5 Signature (если ядро поддерживает);
     *  - MULTIDISORDER — `-d 1 -d 1+sm` (аналог multidisorder pos=1,midsld);
     *  - DISORDER1     — `-d 1` (оптимальный Linux-вариант из README ByeDPI);
     *  - OOB3          — `-o 3+s`;
     *  - SPLIT1        — `-s 1`;
     *  - TLSREC        — `-r 3+s`.
     *
     * Все опции — реальные опции ByeDPI 0.17.3. Никаких seqovl/hostfake.
     */
    data class Strategy(
        val name: String,
        val options: List<String>
    )

    /**
     * Порядок важен: сначала стратегии, которые не вставляют OOB в длинный
     * ClientHello googlevideo (OOB3 проходит API, но ломает медиа).
     */
    private val strategyOrder = listOf(
        "PER_HOST_YT",
        "PER_HOST_YT_TLSREC",
        "SPLIT1",
        "TLSREC",
        "FAKE",
        "FAKE_MD5",
        "MULTIDISORDER",
        "DISORDER1",
        "OOB3"
    )

    fun strategies(): List<Strategy> {
        val all = listOf(
        // Базовая PER_HOST_YT теперь собирается тем же динамическим
        // конструктором, что и Автопилот: исключения, media-группы,
        // Discord CDN, X media и т.п. Старый статический список оставлен
        // как PER_HOST_YT_LEGACY (в кандидатах не участвует).
        hostRoutedStrategy(),
        hostRoutedStrategy(autoMode = "torst").copy(name = "PER_HOST_YT_AUTO_TORST"),
        Strategy(
            name = "PER_HOST_YT_LEGACY",
            options = listOf(
                // Медиа YouTube: split по первому байту не вставляет OOB
                // в длинный ClientHello googlevideo.
                "-H", ":googlevideo.com",
                "-s", "1",
                "--auto=none",
                // API приложения: OOB3 уже проверен на этом операторе.
                "-H", ":youtubei.googleapis.com",
                "-o", "3+s",
                "--auto=none",
                // Страницы и статика YouTube.
                "-H", ":youtube.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":ytimg.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":ggpht.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":gstatic.com",
                "-o", "3+s",
                "--auto=none",
                // Discord.
                "-H", ":discord.com",
                "-s", "1",
                "--auto=none",
                "-H", ":discordapp.com",
                "-s", "1",
                "--auto=none",
                "-H", ":discord.gg",
                "-s", "1",
                "--auto=none",
                "-H", ":discord.media",
                "-s", "1",
                "--auto=none",
                // X / Twitter: split по первому байту; их DPI не пропускает
                // общий fallback с disorder по SNI.
                "-H", ":x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":api.x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":mobile.x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":api.twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":mobile.twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":t.co",
                "-s", "1",
                "--auto=none",
                "-H", ":twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":pbs.twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":video.twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":abs.twimg.com",
                "-s", "1",
                "--auto=none",
                // Всё остальное.
                "-s", "1+s",
                "-d", "1+s"
            )
        ),
        Strategy(
            name = "PER_HOST_YT_TLSREC",
            options = listOf(
                "-H", ":googlevideo.com",
                "-r", "3+s",
                "--auto=none",
                "-H", ":youtubei.googleapis.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":youtube.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":ytimg.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":ggpht.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":gstatic.com",
                "-o", "3+s",
                "--auto=none",
                "-H", ":discord.com",
                "-s", "1",
                "--auto=none",
                "-H", ":discordapp.com",
                "-s", "1",
                "--auto=none",
                "-H", ":discord.gg",
                "-s", "1",
                "--auto=none",
                "-H", ":discord.media",
                "-s", "1",
                "--auto=none",
                "-H", ":x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":api.x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":mobile.x.com",
                "-s", "1",
                "--auto=none",
                "-H", ":twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":api.twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":mobile.twitter.com",
                "-s", "1",
                "--auto=none",
                "-H", ":t.co",
                "-s", "1",
                "--auto=none",
                "-H", ":twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":pbs.twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":video.twimg.com",
                "-s", "1",
                "--auto=none",
                "-H", ":abs.twimg.com",
                "-s", "1",
                "--auto=none",
                "-s", "1+s",
                "-d", "1+s"
            )
        ),
        Strategy(
            name = "FAKE",
            options = listOf(
                "-f", "-1:11",
                "-t", "8",
                "-Q", "rand",
                "-n", "www.google.com",
                "-n", "www.microsoft.com",
                "--auto=torst",
                "-f", "-1:11",
                "-t", "3",
                "-Q", "rand",
                "-n", "www.google.com",
                "-n", "www.microsoft.com"
            )
        ),
        Strategy(
            name = "FAKE_MD5",
            options = listOf(
                "-f", "-1:11",
                "-t", "8",
                "-Q", "rand",
                "-n", "www.google.com",
                "-n", "www.microsoft.com",
                "-S",
                "--auto=torst",
                "-f", "-1:11",
                "-t", "3",
                "-Q", "rand",
                "-n", "www.google.com",
                "-n", "www.microsoft.com",
                "-S"
            )
        ),
        Strategy(
            name = "MULTIDISORDER",
            options = listOf(
                "-d", "1",
                "-d", "1+sm",
                "--auto=torst",
                "-d", "1",
                "-d", "1+sm"
            )
        ),
        Strategy(
            name = "DISORDER1",
            options = listOf(
                "-d", "1",
                "--auto=torst",
                "-d", "1"
            )
        ),
        Strategy(
            name = "OOB3",
            options = listOf(
                "-o", "3+s",
                "--auto=torst",
                "-o", "3+s"
            )
        ),
        Strategy(
            name = "SPLIT1",
            options = listOf(
                "-s", "1",
                "--auto=torst",
                "-s", "1"
            )
        ),
        Strategy(
            name = "TLSREC",
            options = listOf(
                "-r", "3+s",
                "--auto=torst",
                "-r", "3+s"
            )
        )
        )
        return strategyOrder.mapNotNull { name -> all.firstOrNull { it.name == name } }
    }

    /**
     * Варианты для независимой ротации по ключам.
     *
     * Меняем только нужную группу, не трогая остальные: отвал Discord
     * не должен менять стратегию YouTube и наоборот.
     */
    private val mediaVariants = listOf(
        // На медиа оставляем только варианты, которые не ломают большие
        // загрузки. Fake/OOB/disoob проходят TLS-рукопожатие, но видео и
        // медиа-CD N на них висят (логи 0.9.20: ym=3 fake — видео нет).
        listOf("-s", "1"),
        listOf("-r", "3+s"),
        listOf("-d", "1")
    )

    private val apiVariants = listOf(
        listOf("-o", "3+s"),
        listOf("-s", "1"),
        listOf("-r", "3+s"),
        listOf("-d", "1")
    )

    private val discordVariants = listOf(
        // Сначала новые методы из ByeByeDPI: disoob и комбинация
        // split+disorder+fake с MD5. Старые split/OOB на этом операторе
        // Discord уже не пробивали.
        listOf("-q", "1"),
        listOf("-d", "1", "-s", "1+s", "-r", "1+s", "-f", "-1", "-t", "8", "-S"),
        listOf("-o", "3+s"),
        listOf("-s", "1"),
        listOf("-r", "3+s"),
        listOf("-d", "1")
    )

    /**
     * X/Twitter. `-s 1` оказался недостаточным: соединение устанавливается,
     * но ответа нет. Перебираем OOB/TLS-record/disorder-варианты, пока
     * canary `api.x.com` не начнёт проходить TLS.
     *
     * Порядок переставлен после логов 0.6.2: fake (`-f -1:11 -t 8`) на
     * `api.x.com` проходит рукопожатие (он за Cloudflare), а на медиа-хостах
     * отдаёт только серверный полёт и закрывается. Поэтому fake — последним.
     */
    private val xVariants = listOf(
        listOf("-o", "3+s"),
        listOf("-r", "3+s"),
        listOf("-d", "1"),
        listOf("-s", "1"),
        listOf("-s", "1+s", "-d", "1+s"),
        listOf("-f", "-1:11", "-t", "8", "-Q", "rand",
            "-n", "www.google.com", "-n", "www.microsoft.com")
    )

    /**
     * Медиа X (картинки, видео, аватарки). Отдельный набор вариантов:
     * в логах 0.6.2 именно эти хосты отдавали ~530 байт и закрывались,
     * хотя API при этом «работал». Ротируются независимо от API X.
     */
    private val xMediaVariants = listOf(
        // X media: split даёт «Нет подключения» на ленте, а OOB хотя бы
        // пропускает API/ленту и карточки; остальные — как резерв.
        listOf("-o", "3+s"),
        listOf("-s", "1"),
        listOf("-r", "3+s"),
        listOf("-d", "1")
    )

    /**
     * Meta (Instagram / Facebook / WhatsApp / Threads).
     *
     * На этом операторе общий fallback `-s 1+s -d 1+s` их не пробивал, а
     * `-q 1` (disoob из ByeByeDPI) проходил первым. Meta тестирует только
     * Автопилот: канарейку в AutoRotator не добавляем — в 0.7.4.1 это дало
     * петлю перезапусков.
     */
    private val metaVariants = listOf(
        listOf("-q", "1"),
        listOf("-s", "1"),
        listOf("-o", "3+s"),
        listOf("-d", "1"),
        listOf("-d", "1", "-s", "1+s", "-r", "1+s", "-f", "-1", "-t", "8", "-S")
    )

    /**
     * Все хосты Meta. Группа `:instagram.com` покрывает и www/i/graph,
     * и scontent/video.cdninstagram.com (суффиксное совпадение), остальные
     * перечислены явно, чтобы правило читалось.
     */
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
        // Короткие ссылки Instagram из «Домены.txt».
        "ig.me",
        "instagr.am"
    )

    /** API и веб X/Twitter. */
    private val xApiHosts = listOf(
        "x.com",
        "api.x.com",
        "mobile.x.com",
        "twitter.com",
        "api.twitter.com",
        "mobile.twitter.com",
        "t.co",
        // Из разбора «Домены.txt»: старые технические домены, Live/Spaces
        // и ассеты. В CSP x.com они перечислены как connect-src.
        "twttr.com",
        "twttr.net",
        "pscp.tv",
        "periscope.tv",
        "cms-twdigitalassets.com"
    )

    /** Медиа X: картинки, видео, статика. */
    private val xMediaHosts = listOf(
        "twimg.com",
        "pbs.twimg.com",
        "video.twimg.com",
        "abs.twimg.com"
    )

    val mediaVariantCount: Int get() = mediaVariants.size
    val apiVariantCount: Int get() = apiVariants.size
    val discordVariantCount: Int get() = discordVariants.size
    val xVariantCount: Int get() = xVariants.size
    val xMediaVariantCount: Int get() = xMediaVariants.size
    val metaVariantCount: Int get() = metaVariants.size

    /**
     * Собирает per-host стратегию с выбранными вариантами групп.
     * Индексы берутся по модулю, чтобы ротатор не вылетал за границы.
     */
    fun hostRoutedStrategy(
        mediaIndex: Int = 0,
        apiIndex: Int = 0,
        discordIndex: Int = 0,
        xIndex: Int = 0,
        xMediaIndex: Int = 0,
        metaIndex: Int = 0,
        userHosts: List<String> = emptyList(),
        autoMode: String = "none"
    ): Strategy {
        val media = mediaVariants[mediaIndex.mod(mediaVariants.size)]
        val api = apiVariants[apiIndex.mod(apiVariants.size)]
        val discord = discordVariants[discordIndex.mod(discordVariants.size)]
        val x = xVariants[xIndex.mod(xVariants.size)]
        val xm = xMediaVariants[xMediaIndex.mod(xMediaVariants.size)]
        val meta = metaVariants[metaIndex.mod(metaVariants.size)]

        val options = mutableListOf<String>()
        fun host(name: String, opts: List<String>) {
            options += "-H"
            options += ":$name"
            options += opts
            options += "--auto=$autoMode"
        }

        /*
         * Встроенный чёрный список (AdGuard exclusions): для этих доменов
         * не делаем desync вообще — группа без частей пропускает TLS как есть.
         * `ru` / `xn--p1ai` покрывают все .ru/.рф; банки, госуслуги, VK,
         * Яндекс, маркетплейсы и т.п. идут прямым трафиком через туннель.
         */
        val excluded = DomainStore.exclusions()
        if (excluded.isNotEmpty()) {
            options += "-H"
            options += ":" + excluded.joinToString(" ")
            /*
             * Только TLS/TCP на 443: группа без desync, но не должна
             * перехватывать UDP (иначе QUIC fake ниже не сработает).
             */
            options += "-K"
            options += "t"
            options += "-V"
            options += "443"
            options += "--auto=$autoMode"
        }

        /*
         * redirector получает запросы за медиа-URL. В логах 0.9.14/0.9.15
         * он с media-split/tlsrec не отдаёт данные (`recv: 0/160`), поэтому
         * даём ему отдельную группу с общей комбинацией split+disorder.
         */
        host("redirector.googlevideo.com", listOf("-s", "1+s", "-d", "1+s"))
        host("googlevideo.com", media)
        host("youtubei.googleapis.com", api)
        host("youtube.com", api)
        // Картинки/аватарки — это медиа, а не API: OOB-вариант на них
        // отдаёт рукопожатие и рвёт загрузку (i.ytimg.com в логах 0.9.20).
        host("ytimg.com", media)
        host("ggpht.com", media)
        host("gstatic.com", api)
        // Из «Домены.txt»: второй API-шлюз (TV/embedded), короткие ссылки
        // и CDN аватаров yt3.googleusercontent.com.
        host("youtube.googleapis.com", api)
        host("youtu.be", api)
        host("yt.be", api)
        host("googleusercontent.com", media)
        host("discord.com", discord)
        host("discord.gg", discord)
        /*
         * Медиа Discord (CloudFront): split и OOB обрываются без ответа,
         * поэтому CDN идёт fake-вариантом, как когда-то работал xm.
         */
        val discordCdn = listOf(
            "-f", "-1:11", "-t", "8", "-Q", "rand",
            "-n", "www.google.com", "-n", "www.microsoft.com"
        )
        host("cdn.discordapp.com", discordCdn)
        host("media.discordapp.net", discordCdn)
        host("discord.media", discordCdn)
        host("discordapp.com", discord)
        host("discordapp.net", discord)

        for (name in xApiHosts) {
            host(name, x)
        }
        for (name in xMediaHosts) {
            host(name, xm)
        }

        // Meta: отдельная группа, чтобы её варианты не зависели от X/Discord.
        for (name in metaHosts) {
            host(name, meta)
        }

        // Пользовательские домены: отдельная группа перед общим fallback.
        if (userHosts.isNotEmpty()) {
            options += "-H"
            options += ":" + userHosts.joinToString(" ")
            options += listOf("-s", "1")
            options += "--auto=$autoMode"
        }

        options += listOf("-s", "1+s", "-d", "1+s", "--auto=$autoMode")

        return Strategy("PER_HOST_YT", options)
    }

    /**
     * Запасная стратегия, если ни один кандидат не прошёл HTTPS-пробу.
     *
     * Раньше здесь был SIMPLE без per-host групп. Из-за этого при
     * нестабильной сети на старте приложение оставалось на SIMPLE, и
     * медиа X/Discord не получали своих групп (они шли через общий
     * fallback и не открывались). Теперь запасная — та же PER_HOST_YT:
     * у неё есть и per-host правила, и общий fallback в конце.
     */
    fun fallbackStrategy(
        userHosts: List<String> = emptyList(),
        mediaIndex: Int = 0,
        metaIndex: Int = 0
    ): Strategy =
        hostRoutedStrategy(
            mediaIndex = mediaIndex,
            metaIndex = metaIndex,
            userHosts = userHosts
        )

    /**
     * Полная командная строка ciadpi.
     *
     * -i/-p ограничивают SOCKS-порт локальной петлёй.
     * -x 1 включает подробный лог (он читается в журнал приложения).
     * --protect-path добавляется только если protect-сервер прошёл self-test.
     */
    fun byedpiArgs(
        strategy: Strategy,
        protectPath: String?,
        quicFakePath: String? = null,
        socksPort: Int = SOCKS_PORT,
        denyUdp: Boolean = false
    ): List<String> = buildList {
        add("-i")
        add(SOCKS_HOST)
        add("-p")
        add(socksPort.toString())
        add("-x")
        add("1")
        if (protectPath != null) {
            add("--protect-path")
            add(protectPath)
        }
        if (!VpnConfig.ENABLE_IPV6) {
            // Android-туннель только IPv4. Иначе ciadpi резолвит AAAA и уходит
            // напрямую по IPv6, где YouTube может отдавать 480p/рвать медиа.
            add("-X")
        }
        /*
         * -U — запретить UDP association. YouTube-плеер уходит в QUIC и
         * висит, не откатываясь на TCP (лог 0.9.13: redirector получает
         * только `udp associate`, а видео бесконечно грузится). С -U
         * приложение вынуждено идти по TCP через media-группу.
         */
        if (denyUdp) {
            add("-U")
        }
        // Только 443: не трогаем DoT 853, mtalk 5228 и DNS. Иначе desync
        // случайно ломает Private DNS, который Android гонит через туннель.
        add("-V")
        add("443")

        if (quicFakePath != null &&
            (strategy.name.startsWith("PER_HOST_YT") ||
                strategy.name == "AUTOPILOT_CUSTOM")
        ) {
            /*
             * Отдельная UDP-only группа: QUIC Initial fake.
             * -K u не даёт этой группе перехватывать TCP.
             * -a 11 — 11 поддельных QUIC Initial перед настоящим.
             * -l — реальный QUIC Initial (assets/quic_initial.bin).
             * Без этого YouTube отдаёт страницу, но видео висит на QUIC.
             */
            add("-K")
            add("u")
            add("-a")
            add("11")
            add("-l")
            add(quicFakePath)
            add("--auto=none")
            add("-V")
            add("443")
        }

        for (option in strategy.options) {
            add(option)
            if (option.startsWith("--auto=")) {
                // --auto создаёт новую группу; порт-фильтр не наследуется.
                add("-V")
                add("443")
            }
        }
    }

    fun argsPreview(
        strategy: Strategy,
        protectPath: String? = null,
        quicFakePath: String? = null,
        socksPort: Int = SOCKS_PORT
    ): String =
        byedpiArgs(strategy, protectPath, quicFakePath, socksPort).joinToString(" ")

    /**
     * YAML-конфиг hev-socks5-tunnel.
     *
     * tun-fd не указывается: fd передаётся отдельным аргументом JNI.
     * mtu совпадает с VpnConfig.MTU. log-file пишется в filesDir,
     * чтобы при сбое можно было посмотреть причину.
     */
    fun tun2SocksConfig(
        filesDir: File,
        mapDnsRecords: Map<String, String> = emptyMap()
    ): String {
        val logPath = File(filesDir, "hev.log").absolutePath
        return buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${VpnConfig.MTU}")
            appendLine("misc:")
            appendLine("  task-stack-size: 81920")
            appendLine("  connect-timeout: 8000")
            appendLine("  read-write-timeout: 60000")
            appendLine("  tcp-read-write-timeout: 90000")
            appendLine("  udp-read-write-timeout: 30000")
            appendLine("  max-session-count: 512")
            appendLine("  log-level: info")
            appendLine("  log-file: $logPath")
            appendLine("socks5:")
            appendLine("  address: $SOCKS_HOST")
            appendLine("  port: $SOCKS_PORT")
            appendLine("  udp: udp")
            if (mapDnsRecords.isNotEmpty()) {
                /*
                 * DNS-режим для игр Supercell. hev перехватывает DNS-запросы,
                 * ушедшие на MAPDNS_ADDRESS: статические записи ниже (адреса
                 * прокси Null's Proxy) — для игровых хостов, остальным именам
                 * выдаётся fake-IP из 198.18.0.0/15, который при соединении
                 * превращается обратно в имя и разрешается через ciadpi.
                 */
                appendLine("mapdns:")
                appendLine("  address: ${VpnConfig.MAPDNS_ADDRESS}")
                appendLine("  port: 53")
                appendLine("  network: ${VpnConfig.MAPDNS_NETWORK}")
                appendLine("  netmask: ${VpnConfig.MAPDNS_NETMASK}")
                appendLine("  cache-size: 1024")
                appendLine("mapdns-records:")
                for ((host, ip) in mapDnsRecords) {
                    appendLine("  $host: $ip")
                }
            }
        }
    }
}
