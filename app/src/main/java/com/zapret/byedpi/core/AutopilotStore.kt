package com.zapret.byedpi.core

/**
 * Состояние Автопилота.
 *
 * Хранит последний диагноз, рекомендацию, выбранную «принудительную»
 * стратегию и синтезированный набор аргументов. Принудительная стратегия
 * ставится первой в переборе при следующем запуске VPN — так рекомендация
 * реально применяется.
 */
object AutopilotStore {
    /**
     * Версия формата синтезированной стратегии.
     *
     * 4 — media tlsrec заменён на split (tlsrec на этой сети не получает
     *     ответа), а UDP запрещается через -U. Старые стратегии с tlsrec
     *     и без -U пересобираются.
     */
    const val CUSTOM_VERSION = 6

    private const val KEY_FORCED = "autopilot.forced"
    private const val KEY_DIAGNOSIS = "autopilot.diagnosis"
    private const val KEY_RECOMMENDED = "autopilot.recommended"
    private const val KEY_CHECKS = "autopilot.checks"
    private const val KEY_NETWORK = "autopilot.network"
    private const val KEY_CHECKED_AT = "autopilot.checkedAt"
    private const val KEY_CUSTOM_OPTIONS = "autopilot.customOptions"
    private const val KEY_CUSTOM_LABEL = "autopilot.customLabel"
    private const val KEY_CUSTOM_VERSION = "autopilot.customVersion"
    /** Индексы групп, из которых собрана кастомная стратегия. */
    private const val KEY_CUSTOM_INDICES = "autopilot.customIndices"
    private const val KEY_ATTEMPT = "autopilot.attempt"
    private const val KEY_MODE = "autopilot.mode"
    private const val KEY_MANUAL_PRESET = "autopilot.manualPreset"

    /** Построчный отчёт по доменам (см. ReportCodec). */
    private const val KEY_ROWS = "autopilot.rows"

    private const val MODE_AUTO = "auto"
    private const val MODE_MANUAL = "manual"

    private const val SEP = "\u001F"

    fun forcedStrategy(): String? {
        val raw = Prefs.getString(KEY_FORCED, "").trim().ifBlank { null } ?: return null
        /*
         * Самолечение: кнопка «Применить» после перезахода экрана когда-то
         * записывала в forced подпись кандидата ("Autopilot #5") вместо
         * AUTOPILOT_CUSTOM. Служба такой пресет не находила и запускала
         * PER_HOST_YT. Если подпись совпадает с сохранённой кастомной и
         * аргументы актуальны — восстанавливаем правильное имя.
         */
        if (raw != "AUTOPILOT_CUSTOM" && hasValidCustom() && raw == customLabel()) {
            setForcedStrategy("AUTOPILOT_CUSTOM")
            return "AUTOPILOT_CUSTOM"
        }
        return raw
    }

    fun setForcedStrategy(name: String?) {
        Prefs.putString(KEY_FORCED, name.orEmpty())
    }

    fun clearForcedStrategy() {
        Prefs.putString(KEY_FORCED, "")
    }

    fun save(
        diagnosis: String,
        recommended: String?,
        checks: String,
        network: String,
        rows: String = ""
    ) {
        Prefs.putString(KEY_DIAGNOSIS, diagnosis)
        Prefs.putString(KEY_RECOMMENDED, recommended.orEmpty())
        Prefs.putString(KEY_CHECKS, checks)
        Prefs.putString(KEY_NETWORK, network)
        Prefs.putString(KEY_CHECKED_AT, System.currentTimeMillis().toString())
        Prefs.putString(KEY_ROWS, rows)
    }

    fun lastDiagnosis(): String = Prefs.getString(KEY_DIAGNOSIS, "")

    fun lastRecommended(): String? =
        Prefs.getString(KEY_RECOMMENDED, "").trim().ifBlank { null }

    fun lastChecks(): String = Prefs.getString(KEY_CHECKS, "")

    fun lastNetwork(): String = Prefs.getString(KEY_NETWORK, "")

    /** Последний отчёт по доменам (см. ReportCodec.decode). */
    fun lastRows(): String = Prefs.getString(KEY_ROWS, "")

    /** Обновить только таблицу доменов, не трогая диагноз/рекомендацию. */
    fun saveRows(rows: String) {
        Prefs.putString(KEY_ROWS, rows)
    }

    fun lastCheckedAt(): Long =
        Prefs.getString(KEY_CHECKED_AT, "0").toLongOrNull() ?: 0L

    /** Синтезированные аргументы, ещё не применённые. */
    fun customOptions(): List<String> =
        Prefs.getString(KEY_CUSTOM_OPTIONS, "")
            .split(SEP)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun customLabel(): String? =
        Prefs.getString(KEY_CUSTOM_LABEL, "").trim().ifBlank { null }

    /** Сохранить синтезированный кандидат (для показа и применения). */
    fun setCustomCandidate(label: String, options: List<String>) {
        Prefs.putString(KEY_CUSTOM_LABEL, label)
        Prefs.putString(KEY_CUSTOM_OPTIONS, options.joinToString(SEP))
    }

    fun customVersion(): Int =
        Prefs.getString(KEY_CUSTOM_VERSION, "0").toIntOrNull() ?: 0

    /** Сохранённые индексы групп вида `ym=0 yt=0 dc=2 x=0 xm=0 meta=3`. */
    fun customIndices(): String? =
        Prefs.getString(KEY_CUSTOM_INDICES, "").trim().ifBlank { null }

    /**
     * Пригодна ли сохранённая кастомная стратегия: есть аргументы и формат
     * не устарел. Старые (до 0.9.3) используем только для показа, но не для
     * запуска — иначе Meta и видео останутся сломанными.
     */
    fun hasValidCustom(): Boolean =
        customOptions().isNotEmpty() && customVersion() >= CUSTOM_VERSION

    /** Применить синтезированный кандидат: он станет первым в переборе. */
    fun applyCustom(label: String, options: List<String>, indices: String? = null) {
        setCustomCandidate(label, options)
        Prefs.putString(KEY_CUSTOM_VERSION, CUSTOM_VERSION.toString())
        // Индексы нужны Автопилоту, чтобы следующий перебор начинался с
        // реально работающей стратегии, а не с AutoState от базового пресета.
        Prefs.putString(KEY_CUSTOM_INDICES, indices ?: customIndices().orEmpty())
        setForcedStrategy("AUTOPILOT_CUSTOM")
        // Применённый Автопилот — это автоматический режим, а не ручной.
        setManualPreset(null)
    }

    fun clearCustom() {
        Prefs.putString(KEY_CUSTOM_LABEL, "")
        Prefs.putString(KEY_CUSTOM_OPTIONS, "")
        Prefs.putString(KEY_CUSTOM_VERSION, "0")
        Prefs.putString(KEY_CUSTOM_INDICES, "")
    }

    fun clearAll() {
        clearForcedStrategy()
        clearCustom()
        setManualPreset(null)
    }

    // --- Ручной выбор пресета (0.9.3) -------------------------------------

    /**
     * Ручной режим: пользователь сам выбрал пресет. AutoRotator и
     * автоприменение Автопилота при этом отключены (диагностика работает).
     */
    fun isManual(): Boolean = Prefs.getString(KEY_MODE, MODE_AUTO) == MODE_MANUAL

    fun mode(): String = Prefs.getString(KEY_MODE, MODE_AUTO)

    /** null / blank — возврат в автоматический режим. */
    fun setManualPreset(name: String?) {
        Prefs.putString(KEY_MANUAL_PRESET, name.orEmpty())
        Prefs.putString(KEY_MODE, if (name.isNullOrBlank()) MODE_AUTO else MODE_MANUAL)
    }

    fun manualPreset(): String? =
        Prefs.getString(KEY_MANUAL_PRESET, "").trim().ifBlank { null }

    /**
     * Ручной выбор: пресет станет первым в переборе, авто-ротация выключена.
     * Пустой AUTOPILOT_CUSTOM (нет сохранённых аргументов) просто игнорируем.
     */
    fun selectManualPreset(name: String) {
        if (name == "AUTOPILOT_CUSTOM" && !hasValidCustom()) {
            setManualPreset(null)
            clearForcedStrategy()
            return
        }
        setManualPreset(name)
        setForcedStrategy(name)
    }

    /**
     * «Сбросить»: выход из manual и возврат к автоматике. Если Автопилот уже
     * применялся (и формат актуален), возвращаем AUTOPILOT_CUSTOM, иначе —
     * обычный автовыбор.
     */
    fun resetToAuto() {
        setManualPreset(null)
        if (hasValidCustom()) {
            setForcedStrategy("AUTOPILOT_CUSTOM")
        } else {
            clearForcedStrategy()
        }
    }

    /** Номер следующей попытки синтеза (для перебора вариантов). */
    fun attempt(): Int = Prefs.getString(KEY_ATTEMPT, "0").toIntOrNull() ?: 0

    fun setAttempt(value: Int) {
        Prefs.putString(KEY_ATTEMPT, value.toString())
    }
}
