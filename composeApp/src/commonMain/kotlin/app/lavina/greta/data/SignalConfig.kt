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
        // ── РЕПЛЕЙ 83 ДНЯ (09.12.2026) ────────────────────────
        // micro_motion ОТКЛЮЧЁН: собственный сигнал не даёт эджа
        //   (BTC h=4: 47.7% напр., NET −8.6%, окон 6/17;
        //    XAU h=4: 48.5% напр., NET −60.9%, окон 2/17).
        // sentiment — только контекст в дайджесте, НЕ торговля
        //   (корреляция +0.13 BTC, +0.04 XAU; как сигнал NET −41%).
        //
        // Лучшее найденное: statistical h=4 порог 0.001 на BTC
        //   (255 сделок, 49.8% напр., gross +27.9%, NET −2.7%).
        // Полноценного прибыльного сигнала на 83 днях НЕ НАЙДЕНО.
        "BTCUSDT" to Config(
            symbol = "BTCUSDT",
            primaryModel = "statistical", primaryHorizon = 4, primaryMinSignal = 0.0010,
            confirmModel = "lightgbm", confirmHorizon = 1, confirmMinSignal = 0.0020,
            expectedNetPct = -2.7,
        ),
        // XAUUSDT: прибыльных конфигураций нет
        "XAUUSDT" to Config(
            symbol = "XAUUSDT",
            primaryModel = "statistical", primaryHorizon = 4, primaryMinSignal = 0.0010,
            confirmModel = "ensemble", confirmHorizon = 1, confirmMinSignal = 0.0010,
            expectedNetPct = -18.6,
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
        Decision.STRONG -> app.lavina.greta.i18n.L.t("Сильный сигнал: основная модель + подтверждение")
        Decision.NORMAL -> app.lavina.greta.i18n.L.t("Сигнал основной модели (без подтверждения)")
        Decision.CONFLICT -> app.lavina.greta.i18n.L.t("Конфликт: модели смотрят в разные стороны")
        Decision.WATCH -> app.lavina.greta.i18n.L.t("Наблюдение: сигнал слабый, не торгуем")
        Decision.NONE -> app.lavina.greta.i18n.L.t("Нет конфигурации для актива")
    }

    // ── ПОРОГИ ДЛЯ ПРОБОЕВ (09.12.2026) ──────────────────────
    // Бэктест показал: пробой с уверенностью < 0.45 — шум.
    // Метка яркая только при confidence >= этого порога.
    const val BREAKOUT_MIN_CONFIDENCE = 0.45

    /** Пробой пригоден для торговли (яркая метка)? */
    fun isBreakoutTradeable(confidence: Double): Boolean =
        confidence >= BREAKOUT_MIN_CONFIDENCE

    /**
     * Модель — только КОНТЕКСТ (не для торговли)?
     * sentiment/ensemble/orchestrator/prophet: бэктест показал
     * NET < 0 после издержек. Рисуем приглушённо.
     */
    fun isContextOnly(model: String): Boolean {
        val m = model.lowercase()
        return m == "sentiment" || m == "ensemble" ||
            m == "orchestrator" || m == "prophet" ||
            m == "residual_net" || m == "micro_motion"
    }

    /** Цвет линии прогноза с учётом прибыльности. */
    fun lineColor(symbol: String, model: String, tradeable: Boolean): Long {
        return if (tradeable && !isContextOnly(model)) {
            0xFFFFAA44   // яркий янтарный — ТОРГУЕМ
        } else {
            0x66A78BFA   // приглушённый фиолетовый — контекст
        }
    }

}
