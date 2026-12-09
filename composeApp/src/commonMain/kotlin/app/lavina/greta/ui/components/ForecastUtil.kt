package app.lavina.greta.ui.components

import app.lavina.greta.data.Candle
import app.lavina.greta.data.ForecastPoint
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Развёрнутая точка прогноза для отрисовки.
 *
 * Сервер отдаёт прогнозную ДОХОДНОСТЬ (predicted_return), а не цену.
 * Здесь переводим её в цены и считаем коридор.
 */
data class ForecastSeries(
    val points: List<Pt>,
    val median: List<Pt>,
) {
    data class Pt(val t: Long, val v: Double)
}

/**
 * Преобразует прогнозы сервера в серию цен для графика.
 *
 * @param preds прогнозы от API
 * @param candles свечи (нужны, чтобы взять последнюю цену как опору,
 *                если anchor_price пустой)
 */
fun buildForecast(
    preds: List<ForecastPoint>,
    candles: List<Candle>,
): ForecastSeries {
    if (preds.isEmpty() || candles.isEmpty()) {
        return ForecastSeries(emptyList(), emptyList())
    }

    // Волатильность по последним 48 свечам — для коридора
    val closes = candles.takeLast(49).map { it.c }
    val rets = closes.zipWithNext { a, b -> if (a > 0) (b / a) - 1.0 else 0.0 }
    val sigma = if (rets.size >= 2) {
        val m = rets.average()
        sqrt(rets.sumOf { (it - m) * (it - m) } / (rets.size - 1))
    } else 0.002

    val lastClose = candles.last().c
    val result = mutableListOf<ForecastSeries.Pt>()
    val median = mutableListOf<ForecastSeries.Pt>()

    // Сортируем по времени горизонта
    val sorted = preds.sortedBy { it.horizon }

    sorted.forEach { p ->
        // Опора: anchor_price, иначе последняя цена
        val anchor = if (p.anchorPrice > 0.0) p.anchorPrice else lastClose
        // Цена на горизонте = anchor × exp(r)
        val price = anchor * exp(p.predictedReturn)
        // Коридор: ±2σ√h
        val h = p.horizon.coerceAtLeast(1)
        val band = price * 2.0 * sigma * sqrt(h.toDouble())

        val t = if (p.targetAt > 0) p.targetAt else candles.last().t + h * 3_600L
        median.add(ForecastSeries.Pt(t, price))
        result.add(ForecastSeries.Pt(t, price))
        // кладём коридор отдельными точками через lower/upper
        result.add(ForecastSeries.Pt(t, price - band))
        result.add(ForecastSeries.Pt(t, price + band))
    }

    return ForecastSeries(result, median)
}
