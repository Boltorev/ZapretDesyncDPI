package com.zapret.byedpi.service

import android.os.Process
import com.zapret.byedpi.core.AppLog
import java.io.File

/**
 * Поиск и завершение «зависших» процессов ciadpi.
 *
 * Откуда они берутся:
 *  - предыдущая копия службы упала и не успела вызвать destroyForcibly();
 *  - пользователь убил приложение из недавних, а дочерний процесс остался;
 *  - два экземпляра приложения (например, после обновления) делили порт 1080.
 *
 * Такой процесс держит SOCKS-порт, из-за чего новый ciadpi падает
 * с `code=255`, а hev не может подключиться. Поэтому перед стартом VPN
 * мы ищем процессы по имени исполняемого файла и убиваем их.
 *
 * Безопасность: ciadpi запускается от нашего UID, поэтому sendSignal
 * разрешён. Чужие UID мы не трогаем — если /proc отдаёт пустой cmdline,
 * процесс просто пропускается.
 */
internal object StaleProcesses {
    private const val TAG = "StaleProc"

    /** Сколько ждём, пока убитый процесс исчезнет из /proc. */
    private const val KILL_WAIT_MS = 600L

    /**
     * Ищет процессы, в командной строке которых есть [binaryName].
     *
     * Читаем /proc напрямую, без `ps`: на Android `ps -A` в некоторых
     * прошивках фильтрует вывод по UID, а чтение /proc своего UID работает
     * всегда и не требует shell.
     */
    fun findPids(binaryName: String, protectedPorts: Set<Int> = emptySet()): List<Int> {
        val self = Process.myPid()
        val entries = try {
            File("/proc").listFiles()
        } catch (_: Throwable) {
            null
        } ?: return emptyList()

        val result = ArrayList<Int>(2)
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid == self) continue
            val cmdline = try {
                File(entry, "cmdline").readText()
            } catch (_: Throwable) {
                continue
            }
            if (!cmdline.contains(binaryName)) continue
            // Временный ciadpi Автопилота живёт на своём порту и не является
            // «зависшим». Без этой проверки ротация убивала его прямо во
            // время проверки собранной стратегии (лог 0.9.6).
            if (protectedPorts.any { port -> runsOnPort(cmdline, port) }) continue
            result.add(pid)
        }
        return result
    }

    /** Есть ли в командной строке `-p <port>`. */
    private fun runsOnPort(cmdline: String, port: Int): Boolean {
        val parts = cmdline.split('\u0000')
        val index = parts.indexOf("-p")
        return index >= 0 && parts.getOrNull(index + 1)?.trim() == port.toString()
    }

    /**
     * Убивает все найденные процессы (SIGKILL) и ждёт их исчезновения.
     *
     * По умолчанию не трогает временные процессы Автопилота: они
     * зарегистрированы в [AutopilotRuntime].
     *
     * @return сколько процессов было найдено (не обязательно убито).
     */
    fun killAll(
        binaryName: String,
        protectedPorts: Set<Int> = AutopilotRuntime.protectedPorts()
    ): Int {
        val pids = findPids(binaryName, protectedPorts)
        if (pids.isEmpty()) return 0

        AppLog.w(TAG, "Найдены зависшие ciadpi: ${pids.joinToString()}, завершаем")
        var killed = 0
        for (pid in pids) {
            try {
                Process.sendSignal(pid, Process.SIGNAL_KILL)
                killed++
            } catch (t: Throwable) {
                AppLog.w(TAG, "Не удалось завершить pid=$pid: ${t.message}")
            }
        }

        // Ждём, чтобы ядро успело закрыть сокеты и освободить порт.
        val deadline = System.currentTimeMillis() + KILL_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (pids.none { isAlive(it) }) break
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }

        val survivors = pids.filter { isAlive(it) }
        if (survivors.isNotEmpty()) {
            AppLog.w(TAG, "Не завершились: ${survivors.joinToString()}")
        } else {
            AppLog.i(TAG, "Зависшие ciadpi завершены ($killed)")
        }
        return pids.size
    }

    /** Процесс с таким pid ещё существует? */
    private fun isAlive(pid: Int): Boolean {
        return try {
            File("/proc/$pid").exists()
        } catch (_: Throwable) {
            false
        }
    }
}
