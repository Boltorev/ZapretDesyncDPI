package com.zapret.byedpi.core

/**
 * Константы VPN-туннеля этапа 2.
 *
 * Теперь приложение перехватывает ВЕСЬ IPv4/IPv6-трафик и передаёт его
 * в hev-socks5-tunnel → SOCKS5 → ByeDPI.
 *
 * Само приложение исключается из VPN через addDisallowedApplication(),
 * поэтому его сокеты (ciadpi, hev, protect-сервер) не попадают в TUN
 * и не возникает петля. Дополнительно для ciadpi включён --protect-path.
 */
object VpnConfig {
    /** Имя сессии, которое видно в системных настройках VPN. */
    const val SESSION_NAME = "ZapretDesyncDPI"

    /**
     * MTU туннеля. Должен совпадать с tunnel.mtu в конфиге hev.
     *
     * 1280 — безопасный минимум для сотовых сетей: на 1400 крупные
     * ответы CDN (видео YouTube, медиа Discord, картинки X) у части
     * операторов уходят в чёрную дыру, хотя API и рукопожатия работают.
     */
    const val MTU = 1280

    // Адрес нашего конца туннеля. /32 — типичная схема для VpnService.
    const val ADDRESS_V4 = "10.10.10.10"
    const val PREFIX_V4 = 32

    const val ADDRESS_V6 = "fd00::1"
    const val PREFIX_V6 = 128

    // IPv6: hev поддерживает dual-stack, но на части мобильных сетей
    // IPv6-маршрут в VPN приводит к чёрной дыре: приложения пытаются
    // подключиться по IPv6 и виснут. Для этапа 2 оставляем только IPv4,
    // чтобы гарантировать рабочий туннель. Вернуть true можно после
    // проверки IPv6 на конкретном операторе.
    const val ENABLE_IPV6 = false

    // DNS. На части сетей 1.1.1.1 и 8.8.8.8 перехватываются и отвечают
    // NXDOMAIN на домены YouTube. Яндекс DNS отвечает быстрее всего и не
    // режется провайдером, Quad9 оставляем резервным. Раньше первыми шли
    // Quad9-серверы, часть запросов к googlevideo/ytimg у них зависала —
    // из-за этого YouTube грузился заметно дольше.
    const val DNS_PRIMARY = "77.88.8.8"
    const val DNS_SECONDARY = "77.88.8.1"
    const val DNS_TERTIARY = "9.9.9.9"
    const val DNS_QUATERNARY = "149.112.112.112"

    /**
     * Адрес «внутреннего» DNS для режима mapdns.
     *
     * Это НЕ адрес TUN (10.10.10.10), иначе пакеты доставлялись бы локально
     * и не доходили до hev. 10.10.10.1 уходит в туннель, где hev-socks5-tunnel
     * перехватывает DNS и отвечает сам: для игр Supercell — реальными
     * адресами прокси Null's Proxy, для остальных — fake-IP.
     */
    const val MAPDNS_ADDRESS = "10.10.10.1"

    /** Диапазон fake-IP для mapdns (benchmarking, ни с чем не пересекается). */
    const val MAPDNS_NETWORK = "198.18.0.0"
    const val MAPDNS_NETMASK = "255.254.0.0"

    /** Имя TUN-интерфейса для отображения в UI. */
    const val TUN_NAME = "tun0"
}
