package com.zapret.byedpi.service

import android.content.Context
import com.zapret.byedpi.core.AutopilotStore
import com.zapret.byedpi.core.DomainStore
import com.zapret.byedpi.core.EngineConfig

/**
 * Синтез стратегии под текущий диагноз.
 *
 * Пока это не генетический поиск, а осмысленный перебор готовых
 * «кирпичей»: разные media/API/Discord/X-варианты собираются в один
 * per-host профиль. Каждая следующая попытка берёт следующую комбинацию,
 * поэтому после «Применить» и повторной диагностики Автопилот не
 * рекомендует то же самое, а двигается дальше.
 */
object AutopilotSynthesizer {

    data class Synthesis(
        val label: String,
        val options: List<String>
    )

    private data class Variant(
        val media: Int,
        val api: Int,
        val discord: Int,
        val x: Int,
        val xMedia: Int,
        val meta: Int = 0
    )

    /*
     * media: 0 split, 1 tlsrec, 2 disorder, 3 fake, 4 combo, 5 disoob
     * api:   0 oob, 1 split, 2 tlsrec, 3 disorder
     * dc:    0 disoob, 1 combo, 2 oob, 3 split, 4 tlsrec, 5 disorder
     * x:     0 oob, 1 tlsrec, 2 disorder, 3 split, 4 split+disorder, 5 fake
     * xm:    0 fake, 1 disoob, 2 combo, 3 oob, 4 split, 5 tlsrec, 6 disorder
     * meta:  0 disoob (-q 1), 1 split, 2 oob, 3 disorder, 4 combo
     *
     * media=5 (disoob) в кандидатах не используем: он ломает видео на
     * длинном ClientHello googlevideo; автопилот перебирает media отдельно.
     */
    private val variants = listOf(
        Variant(media = 0, api = 0, discord = 0, x = 5, xMedia = 1, meta = 0),
        Variant(media = 1, api = 0, discord = 1, x = 0, xMedia = 2, meta = 1),
        Variant(media = 2, api = 0, discord = 0, x = 5, xMedia = 0, meta = 2),
        Variant(media = 3, api = 0, discord = 2, x = 3, xMedia = 3, meta = 3),
        Variant(media = 0, api = 0, discord = 3, x = 5, xMedia = 1, meta = 0),
        Variant(media = 4, api = 1, discord = 1, x = 0, xMedia = 1, meta = 4)
    )

    fun candidates(
        context: Context,
        diagnosis: AutopilotDiagnosis
    ): List<Synthesis>? {
        val needed = when (diagnosis) {
            AutopilotDiagnosis.PARTIAL,
            AutopilotDiagnosis.SNI,
            AutopilotDiagnosis.STRATEGY,
            AutopilotDiagnosis.MEDIA -> true
            else -> false
        }
        if (!needed) return null

        val userHosts = DomainStore.load(context)
        return variants.mapIndexed { index, variant ->
            val strategy = EngineConfig.hostRoutedStrategy(
                mediaIndex = variant.media,
                apiIndex = variant.api,
                discordIndex = variant.discord,
                xIndex = variant.x,
                xMediaIndex = variant.xMedia,
                metaIndex = variant.meta,
                userHosts = userHosts
            )
            Synthesis("Autopilot #${index + 1}", strategy.options)
        }
    }

    fun synthesize(
        context: Context,
        diagnosis: AutopilotDiagnosis,
        activePreset: String
    ): Synthesis? {
        val list = candidates(context, diagnosis) ?: return null
        val attempt = AutopilotStore.attempt()
        val chosen = list[attempt % list.size]
        AutopilotStore.setAttempt(attempt + 1)
        return chosen
    }
}
