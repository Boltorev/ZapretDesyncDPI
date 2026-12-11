package com.zapret.byedpi.core

enum class ProbeFailure {
    NONE,
    DNS,
    ROUTE,
    TIMEOUT,
    RESET,
    TLS,
    IO,

    /** TLS-рукопожатие прошло, но данных в ответе нет — типичный признак DPI. */
    NO_DATA,
    HTTP,

    /** Локальный SOCKS-порт не принял соединение: это сбой движка/порта, не стратегии. */
    LOCAL_PROXY_REFUSED,

    /** Движок штатно перезапускается; ожидание не является отказом сервиса. */
    ENGINE_RESTARTING,

    /** Native config/planner is invalid; this is not a service failure. */
    STRATEGY_INVALID,

    /** Planner could not produce a first-flight plan; does not rotate. */
    PLANNER_ERROR
}

data class ProbeResult(
    val ok: Boolean,
    val failure: ProbeFailure = ProbeFailure.NONE,
    val detail: String? = null,
    val httpCode: Int? = null
) {
    val isNetworkProblem: Boolean
        get() = failure == ProbeFailure.DNS || failure == ProbeFailure.ROUTE

    /**
     * Не увеличивает счётчик отказов сервиса и не запускает ротацию:
     * локальный отказ порта или штатный restart движка — оркестрация, не DPI.
     */
    val isServiceNeutral: Boolean
        get() = failure == ProbeFailure.LOCAL_PROXY_REFUSED ||
            failure == ProbeFailure.ENGINE_RESTARTING ||
            failure == ProbeFailure.STRATEGY_INVALID ||
            failure == ProbeFailure.PLANNER_ERROR

    /**
     * NO_DATA тоже считается провалом стратегии, а не сети: рукопожатие
     * прошло, значит маршрут и TLS живы, а полезные данные не доходят.
     */
    val isDpiProblem: Boolean
        get() = failure == ProbeFailure.TIMEOUT ||
            failure == ProbeFailure.RESET ||
            failure == ProbeFailure.TLS ||
            failure == ProbeFailure.IO ||
            failure == ProbeFailure.NO_DATA

    companion object {
        fun ok(code: Int? = null): ProbeResult =
            ProbeResult(true, ProbeFailure.NONE, null, code)

        fun fail(failure: ProbeFailure, detail: String?): ProbeResult =
            ProbeResult(false, failure, detail)
    }
}
