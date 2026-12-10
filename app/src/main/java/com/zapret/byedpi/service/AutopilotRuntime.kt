package com.zapret.byedpi.service

import java.util.concurrent.ConcurrentHashMap

/**
 * Глобальное состояние Автопилота, видимое службе VPN.
 *
 * Пока идёт диагностика/перебор:
 *  - авто-ротация не должна менять живую стратегию (иначе таблица меряется
 *    через одну стратегию, а проверка — через другую);
 *  - уборка «зависших» ciadpi не должна убивать временные процессы на
 *    свободных портах.
 *
 * Лог 0.9.6: пока проверялась собранная стратегия на порту 40657, ротация
 * вызвала `StaleProc.killAll` и убила этот временный ciadpi. Все пробы
 * получили ECONNREFUSED, итог 0/4, рекомендация не создалась.
 */
internal object AutopilotRuntime {
    /** Идёт диагностика Автопилота. */
    @Volatile
    var active: Boolean = false

    private val tempPorts = ConcurrentHashMap.newKeySet<Int>()

    /** Временный ciadpi на этом порту нельзя убивать как «зависший». */
    fun registerTempPort(port: Int) {
        tempPorts.add(port)
    }

    fun unregisterTempPort(port: Int) {
        tempPorts.remove(port)
    }

    fun protectedPorts(): Set<Int> = tempPorts.toSet()
}
