package com.zapret.byedpi.core

/**
 * Сохранённые индексы вариантов нативного Автопилота по группам сервисов.
 *
 * Индексы сбрасываются при изменении состава вариантов (layout), чтобы
 * после обновления приложения не запускать «чужой» вариант.
 */
object AutoStateStore {
    private const val PREFIX = "native.auto.v2."
    private const val KEY_LAYOUT = "native.auto.v2.layout"
    private const val KEY_ENABLED = "autopilot.native.enabled"

    private fun layout(): String = NativeConfig.Group.entries.joinToString(",") { group ->
        "${group.key}:${NativeConfig.variantCount(group)}"
    }

    @Synchronized
    private fun ensureLayout() {
        val expected = layout()
        if (Prefs.getString(KEY_LAYOUT, "") != expected) {
            for (group in NativeConfig.Group.entries) {
                Prefs.putString(PREFIX + group.key, "0")
            }
            Prefs.putString(KEY_LAYOUT, expected)
        }
    }

    @Synchronized
    fun indices(): NativeConfig.VariantIndices {
        ensureLayout()
        fun get(group: NativeConfig.Group): Int {
            val count = NativeConfig.variantCount(group)
            val raw = Prefs.getString(PREFIX + group.key, "0").toIntOrNull() ?: 0
            return raw.mod(count)
        }
        return NativeConfig.VariantIndices(
            media = get(NativeConfig.Group.YOUTUBE_MEDIA),
            api = get(NativeConfig.Group.YOUTUBE_API),
            discord = get(NativeConfig.Group.DISCORD),
            x = get(NativeConfig.Group.X_API),
            xMedia = get(NativeConfig.Group.X_MEDIA),
            meta = get(NativeConfig.Group.META)
        )
    }

    @Synchronized
    fun save(indices: NativeConfig.VariantIndices) {
        ensureLayout()
        for (group in NativeConfig.Group.entries) {
            val value = indices.get(group).mod(NativeConfig.variantCount(group))
            Prefs.putString(PREFIX + group.key, value.toString())
        }
    }

    @Synchronized
    fun reset() {
        for (group in NativeConfig.Group.entries) {
            Prefs.putString(PREFIX + group.key, "0")
        }
    }

    fun enabled(): Boolean = Prefs.getBool(KEY_ENABLED, true)

    fun setEnabled(value: Boolean) {
        Prefs.putBool(KEY_ENABLED, value)
    }
}
