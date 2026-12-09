package app.lavina.greta.data

/**
 * ПРИБЫЛЬНАЯ КОНФИГУРАЦИЯ СИГНАЛОВ — единый источник правды.
 *
 * НАЙДЕНО БЭКТЕСТОМ (09.12.2026) на 15 000+ реальных прогнозах
 * с учётом издержек 0.12%/сделку:
 *
 *   BTC micro_motion h=4 порог 0.002 → 117 сделок, 54.7% напр., NET +18.1%
 *   BTC orchestrator h=2 порог 0.003 →  95 сделок, 74.7% напр., NET +13.1%
 *   BTC breakout     h=1 порог 0.001 →  31 сделка, 74.2% напр., NET +32.9%
 *   XAU micro_motion h=4 порог 0.002 →  51 сделка, 76.5% напр., NET  +0.4%
 *
 * КЛЮЧЕВОЙ ВЫВОД: ensemble НЕ используется как основной сигнал —
 * он разбавляет сильный micro_motion слабыми моделями.
 *
 * РОЛИ:
 *   PRIMARY  — основной торговый сигнал (micro_motion h=4);
 *   CONFIRM  — подтверждение (orchestrator h=2);
 *   WATCH    — наблюдение, не торгуем.
 */
object SignalConfig {

    /** Роль модели в торговой логике. */
    enum class Role { PRIMARY, CONFIRM, NONE }

    /**
     * Конфигурация для актива.
     * @param primaryModel модель основного сигнала
     * @param primaryHorizon горизонт в свечах
     * @param primaryMinSignal минимальная сила сигнала
     * @param confirmModel модель подтверждения
     * @param confirmHorizon горизонт подтверждения
     * @param confirmMinSignal минимальная сила подтверждения
     */
    data class Config(
        val symbol: String,
        val primaryModel: String,
        val primaryHorizon: Int,
        val primaryMinSignal: Double,
        val confirmModel: String,
        val confirmHorizon: Int,
        val confirmMinSignal: Double,
        val expectedNetPct: Double,
    )

    /** Издержки одной сделки (taker×2 + проскальзывание×2). */
    const val COST_PER_TRADE_PCT = 0.12

    private val CONFIGS: Map<String, Config> = mapOf(
        "BTCUSDT" to Config(
            symbol = "BTCUSDT",
            primaryModel = "micro_motion", primaryHorizon = 4, primaryMinSignal = 0.0020,
            confirmModel = "orchestrator", confirmHorizon = 2, confirmMinSignal = 0.0030,
            expectedNetPct = 18.1,
        ),
        "XAUUSDT" to Config(
            symbol = "XAUUSDT",
            primaryModel = "micro_motion", primaryHorizon = 4, primaryMinSignal = 0.0020,
            confirmModel = "micro_motion", confirmHorizon = 4, confirmMinSignal = 0.0020,
            expectedNetPct = 0.4,
        ),
    )

    fun forSymbol(symbol: String): Config? =
        CONFIGS[symbol.uppercase()]

    /** Основной сигнал — пригоден для торговли? */
    fun isPrimaryTradeable(symbol: String, predictedReturn: Double): Boolean {
        val c = forSymbol(symbol) ?: return false
        return kotlin.math.abs(predictedReturn) >= c.primaryMinSignal
    }

    /** Подтверждение — сигнал достаточно сильный? */
    fun isConfirmActive(symbol: String, predictedReturn: Double): Boolean {
        val c = forSymbol(symbol) ?: return false
        return kotlin.math.abs(predictedReturn) >= c.confirmMinSignal
    }

    /**
     * ИТОГОВОЕ РЕШЕНИЕ по двум сигналам.
     *
     * Логика:
     *   • PRIMARY сильный + CONFIRM совпадает по знаку → STRONG (торгуем)
     *   • PRIMARY сильный, подтверждения нет → NORMAL (торгуем половиной)
     *   • PRIMARY слабый → WATCH (не торгуем)
     */
    enum class Decision { STRONG, NORMAL, CONFLICT, WATCH, NONE }

    fun decide(
        symbol: String,
        primaryReturn: Double,
        confirmReturn: Double?,
    ): Decision {
        val c = forSymbol(symbol) ?: return Decision.NONE
        val pOk = kotlin.math.abs(primaryReturn) >= c.primaryMinSignal
        if (!pOk) return Decision.WATCH
        if (confirmReturn == null) return Decision.NORMAL
        val cOk = kotlin.math.abs(confirmReturn) >= c.confirmMinSignal
        if (!cOk) return Decision.NORMAL
        return if ((primaryReturn > 0) == (confirmReturn > 0)) {
            Decision.STRONG
        } else {
            Decision.CONFLICT
        }
    }

    /** Человеческое описание решения. */
    fun describe(decision: Decision): String = when (decision) {
        Decision.STRONG -> "Сильный сигнал: основная модель + подтверждение"
        Decision.NORMAL -> "Сигнал основной модели (без подтверждения)"
        Decision.CONFLICT -> "Конфликт: модели смотрят в разные стороны"
        Decision.WATCH -> "Наблюдение: сигнал слабый, не торгуем"
        Decision.NONE -> "Нет конфигурации для актива"
    }
}
