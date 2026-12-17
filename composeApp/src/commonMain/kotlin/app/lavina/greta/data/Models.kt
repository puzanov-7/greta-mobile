package app.lavina.greta.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Свеча для графика цены. */
@Serializable
data class Candle(
    val t: Long = 0,
    val o: Double = 0.0,
    val h: Double = 0.0,
    val l: Double = 0.0,
    val c: Double = 0.0,
    val v: Double = 0.0,
)

/**
 * Точка прогноза от сервера.
 *
 * Реальные поля /mobile/chart → predictions[]:
 *   {"anchor_price":50624.86, "created_at":..., "horizon":6,
 *    "model":"ensemble", "predicted_return":-0.0084,
 *    "target_at":..., "timeframe":"1h"}
 *
 * Сервер НЕ отдаёт готовые median/lower/upper — он отдаёт
 * прогнозную ДОХОДНОСТЬ. Цену считаем на клиенте:
 *   price = anchor_price × exp(predicted_return)
 * Коридор — ±2σ на горизонт.
 */
@Serializable
data class ForecastPoint(
    @SerialName("anchor_price") val anchorPrice: Double = 0.0,
    @SerialName("predicted_return") val predictedReturn: Double = 0.0,
    @SerialName("target_at") val targetAt: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    val horizon: Int = 1,
    val model: String = "",
    val timeframe: String = "",
)

/** Метка пробоя на графике. */
@Serializable
data class BreakoutMark(
    val t: Long = 0,
    @SerialName("target_at") val targetAt: Long = 0,
    val anchor: Double = 0.0,
    val high: Double = 0.0,
    val low: Double = 0.0,
    val direction: String = "range",
    val price: Double = 0.0,
    val criticality: Double = 0.0,
    val happened: Int? = null,
    // ── ПРИБЫЛЬНОСТЬ ПРОБОЯ (09.12.2026) ─────────────────────
    /** Уверенность модели (0..1). Яркая метка при >= 0.45. */
    val confidence: Double = 0.0,
    /** Уровень-триггер, где ждём пробой. */
    val trigger: Double = 0.0,
    /** Тип сигнала: breakout | rebound | trend. */
    val kind: String = "",
    /** Масштаб MTF: short | mid | long | macro. */
    val scale: String = "",
    /** Прогресс до пробоя (%). */
    @SerialName("progress_pct") val progressPct: Double = 0.0,
)

/** Ожидаемый пробой (для уведомлений и метки «скоро»). */
@Serializable
data class UpcomingBreakout(
    @SerialName("target_at") val targetAt: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    val anchor: Double = 0.0,
    val high: Double = 0.0,
    val low: Double = 0.0,
    val direction: String = "range",
    val criticality: Double = 0.0,
    // ── ДЛЯ СЛОВЕСНОГО ПРЕДУПРЕЖДЕНИЯ (как на дашборде) ──
    // confidence = T% (уверенность времени), prob_up = ▲% (вероятность)
    val confidence: Double = 0.0,
    @SerialName("prob_up") val probUp: Double = 0.0,
    @SerialName("candles_to") val candlesTo: Long = 0,
    // ── МУЛЬТИТАЙМФРЕЙМ (MTF) ────────────────────────────────
    // scale: short (12ч) / mid (48ч) / long (168ч) / macro (720ч)
    // kind:  breakout | rebound | trend
    val scale: String = "",
    val kind: String = "",
    @SerialName("horizon_secs") val horizonSecs: Long = 0,
    @SerialName("trigger_level") val triggerLevel: Double = 0.0,
    @SerialName("progress_pct") val progressPct: Double = 0.0,
)

/** Историческая точка пробоя (отработанный якорь).
 *  Рисуется треугольником БЕЗ процента и подписи. */
@Serializable
data class AnchorHistory(
    val at: Long = 0,
    val price: Double = 0.0,
    val direction: String = "range",
    val outcome: String = "",
    @SerialName("end_at") val endAt: Long = 0,
    @SerialName("end_price") val endPrice: Double = 0.0,
    /** Куда РЕАЛЬНО пошла цена: up | down | flat (10.12.2026). */
    @SerialName("direction_real") val directionReal: String = "",
)

/** Объединённый ответ: сентимент-график + кошелёк. */
@Serializable
data class InsightResponse(
    val ok: Boolean = false,
    val symbol: String = "",
    val sentiment: SentimentResponse? = null,
)

/** Оси паутинки модели: Т·К·О·С·Н (0..1). */
@Serializable
data class ArenaAxes(
    val t: Double = 0.0,
    val k: Double = 0.0,
    val o: Double = 0.0,
    val s: Double = 0.0,
    val n: Double = 0.0,
) {
    fun toList(): List<Float> = listOf(
        t.toFloat(), k.toFloat(), o.toFloat(), s.toFloat(), n.toFloat(),
    )
}

/** Модель в «Карте здоровья» (арена). */
@Serializable
data class ArenaModel(
    val symbol: String = "",
    val display: String = "",
    val accuracy: Double = 0.0,
    @SerialName("is_king") val isKing: Boolean = false,
    val penalized: Boolean = false,
    val axes: ArenaAxes = ArenaAxes(),
)

/** Ответ /api/mobile/arena. */
@Serializable
data class ArenaResponse(
    val ok: Boolean = false,
    val items: List<ArenaModel> = emptyList(),
)

/** Индикаторы для зеркального графика (RSI/MACD/объём). */
@Serializable
data class IndicatorsData(
    val t: List<Long> = emptyList(),
    val rsi: List<Double> = emptyList(),
    val macd: List<Double> = emptyList(),
    val signal: List<Double> = emptyList(),
    val hist: List<Double> = emptyList(),
    val volume: List<Double> = emptyList(),
    val close: List<Double> = emptyList(),
)

/** Полный ответ /mobile/chart/{symbol}. */
@Serializable
data class ChartResponse(
    val ok: Boolean = false,
    val symbol: String = "",
    val candles: List<Candle> = emptyList(),
    val predictions: List<ForecastPoint> = emptyList(),
    val breakouts: List<BreakoutMark> = emptyList(),
    val upcoming: List<UpcomingBreakout> = emptyList(),
    val history: List<AnchorHistory> = emptyList(),
    val indicators: IndicatorsData? = null,
    /** Откат (pullback) — данные жёлтой метки с сервера. */
    val pullback: PullbackInfo? = null,
    /** MTF-сигналы для карточек мульти-тренда (short/mid/long/macro).
     *  На график не идут — там только breakout_predictor (upcoming). */
    val mtf: List<UpcomingBreakout> = emptyList(),
)

/** Откат (pullback/retracement) — жёлтый треугольник на графике.
 *  Правило отображения:
 *    visible=false → не рисуем (отката нет / reversal / не подтверждён);
 *    blink=true   → мигающий треугольник (откат идёт);
 *    blink=false && confirmed=true → статичный (откат подтверждён,
 *    перешёл в историю без разворота). */
@Serializable
data class PullbackInfo(
    @SerialName("ok") val ok: Boolean = false,
    val state: String = "none",
    @SerialName("p_retrace") val pRetrace: Double = 0.0,
    @SerialName("depth_pct") val depthPct: Double = 0.0,
    @SerialName("dir_trend") val dirTrend: String = "",
    @SerialName("dir_now") val dirNow: String = "",
    @SerialName("eta_bars") val etaBars: Int? = null,
    val warn: String = "",
    val price: Double? = null,
    val visible: Boolean = false,
    val blink: Boolean = false,
    val confirmed: Boolean? = null,
    @SerialName("x_ts") val xTs: Long = 0,
    @SerialName("y_price") val yPrice: Double = 0.0,
    val direction: String = "",
    val reasons: List<String> = emptyList(),
)

/** Точка сентимента. Реальные поля: {t, score, price, news}. */
@Serializable
data class SentimentPoint(
    val t: Long = 0,
    val score: Double = 0.0,
    val price: Double = 0.0,
    /** Сколько новостей попало в окно. */
    val news: Int = 0,
)

/** Новость. Реальные поля: {score, source, t, title, title_ru}. */
@Serializable
data class NewsItem(
    val title: String = "",
    @SerialName("title_ru") val titleRu: String = "",
    val source: String = "",
    val score: Double = 0.0,
    /** Время публикации (unix). */
    val t: Long = 0,
) {
    /** Заголовок на русском, если есть; иначе оригинал. */
    val displayTitle: String get() = titleRu.ifBlank { title }
}

/** Горизонт: насколько точно сентимент предсказывал движение. */
@Serializable
data class SentimentHorizon(
    @SerialName("horizon_secs") val horizonSecs: Long = 0,
    @SerialName("hit_rate") val hitRate: Double = 0.0,
    val checks: Int = 0,
    @SerialName("avg_move_pct") val avgMovePct: Double = 0.0,
)

/** Ответ /mobile/sentiment/{symbol}. */
@Serializable
data class SentimentResponse(
    val ok: Boolean = false,
    val symbol: String = "",
    val points: List<SentimentPoint> = emptyList(),
    val news: List<NewsItem> = emptyList(),
    val horizons: List<SentimentHorizon> = emptyList(),
)

/**
 * Дайджест — ТЕКСТ, а не журнал метрик.
 *
 * Сервер отдаёт /embed/digest.json:
 *   headline   «Почему цена движется именно так — XAUUSDT»
 *   created_at когда сформирован (обновляется каждые 15 мин)
 *   p_up       вероятность роста 0..1
 *   sentiment  тональность новостей -1..1
 *   sections[] {title, kind, text} — разделы разбора
 *   news[]     {title, original, score, source, t}
 */
@Serializable
data class DigestResponse(
    val ok: Boolean = false,
    val symbol: String = "",
    val headline: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("p_up") val pUp: Double? = null,
    val sentiment: Double? = null,
    val sections: List<DigestSection> = emptyList(),
    val news: List<DigestNews> = emptyList(),
    val note: String = "",
    /** Текст предупреждения о пробое с сервера (metrics.breakout_text). */
    @SerialName("breakout_text") val breakoutText: String = "",
    /** Ожидаемая волатильность (%). */
    @SerialName("expected_volatility") val expectedVolatility: Double? = null,
)

/** Раздел разбора: заголовок + текст. */
@Serializable
data class DigestSection(
    val title: String = "",
    /** structure | news | factors | text */
    val kind: String = "",
    val text: String = "",
)

/** Новость в дайджесте. */
@Serializable
data class DigestNews(
    val title: String = "",
    val original: String = "",
    val score: Double? = null,
    val source: String = "",
    val t: Long = 0,
)

/** Расход ЭТОГО устройства (/mobile/usage). */
@Serializable
data class UsageInfo(
    val ok: Boolean = false,
    val wallet: WalletInfo? = null,
    val device: UsageDevice = UsageDevice(),
)

@Serializable
data class UsageDevice(
    @SerialName("tokens_24h") val tokens24h: Long = 0,
    @SerialName("calls_24h") val calls24h: Long = 0,
    @SerialName("by_endpoint") val byEndpoint: List<UsageEndpoint> = emptyList(),
)

@Serializable
data class UsageEndpoint(
    val endpoint: String = "",
    val tokens: Long = 0,
    val calls: Long = 0,
)

/** Кошелёк. */
@Serializable
data class WalletInfo(
    val balance: Long = 0,
    @SerialName("total_spent") val totalSpent: Long = 0,
    @SerialName("total_bought") val totalBought: Long = 0,
    @SerialName("daily_spent") val dailySpent: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

/**
 * Сводка по активам (/mobile/overview).
 * avg_accuracy приходит ДОЛЕЙ 0..1, не процентом.
 */
@Serializable
data class OverviewResponse(
    val ok: Boolean = false,
    val assets: List<AssetOverview> = emptyList(),
    val wallet: WalletInfo? = null,
    @SerialName("server_time") val serverTime: Long = 0,
)

@Serializable
data class AssetOverview(
    val symbol: String = "",
    val models: Int = 0,
    @SerialName("avg_accuracy") val avgAccuracy: Double = 0.0,
    @SerialName("best_accuracy") val bestAccuracy: Double = 0.0,
    @SerialName("best_model") val bestModel: String = "",
)

/** Гостевой вход (/mobile/guest). */
@Serializable
data class GuestResponse(
    val ok: Boolean = false,
    val token: String = "",
    val pin: String = "",
    @SerialName("guest_name") val guestName: String = "",
    @SerialName("guest_number") val guestNumber: Long = 0,
    val wallet: WalletInfo? = null,
)

/**
 * Линия тренда MTF, полученная с сервера (/trend-line).
 *
 * Зачем отдельный лёгкий эндпоинт: полный график — 600 КБ и
 * 20+ трейсов, а линия тренда — 1-2 КБ. Клиент запрашивает её
 * только при клике по карточке, поэтому отклик мгновенный.
 *
 * x — ISO-даты (строки), y — цены. Цвет приходит с сервера и
 * совпадает с цветом карточки.
 */
@Serializable
data class TrendLineResponse(
    val ok: Boolean = false,
    val scale: String = "",
    val color: String = "#34d399",
    val name: String = "",
    val x: List<String> = emptyList(),
    val y: List<Double> = emptyList(),
)

/**
 * КОРИДОР ПРОГНОЗА С СЕРВЕРА (/forecast-band).
 *
 * ЗАЧЕМ: клиент раньше считал коридор локально через sigma
 * (волатильность 49 свечей). Это НЕ серверная модель — границы
 * расходились, полигон коридора «ломался» (разъезжался на две
 * части, не совпадал с линией медианы).
 *
 * Теперь lower/upper приходят с сервера — те же цифры, что
 * рисует сайт. Границы совпадают и остаются замкнутым полигоном.
 */
@Serializable
data class ForecastBandResponse(
    val ok: Boolean = false,
    val symbol: String = "",
    val timeframe: String = "",
    val x: List<String> = emptyList(),
    val median: List<Double> = emptyList(),
    val lower: List<Double> = emptyList(),
    val upper: List<Double> = emptyList(),
    @SerialName("last_price") val lastPrice: Double = 0.0,
    @SerialName("last_ts") val lastTs: String = "",
)


/** Пакет токенов для покупки (10.12.2026). */
@Serializable
data class TokenPackage(
    val id: Long = 0,
    val name: String = "",
    val tokens: Long = 0,
    @SerialName("price_rub") val priceRub: Long = 0,
    @SerialName("bonus_pct") val bonusPct: Long = 0,
)

@Serializable
data class PackagesResponse(
    val ok: Boolean = false,
    @SerialName("billing_enabled") val billingEnabled: Boolean = false,
    val items: List<TokenPackage> = emptyList(),
)

/** Заказ токенов. */
@Serializable
data class TokenOrder(
    val id: Long = 0,
    val `package`: String = "",
    val tokens: Long = 0,
    @SerialName("amount_rub") val amountRub: Long = 0,
    val status: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("paid_at") val paidAt: Long = 0,
    @SerialName("receipt_no") val receiptNo: String = "",
)

@Serializable
data class CreateOrderResponse(
    val ok: Boolean = false,
    val order: TokenOrder? = null,
)

@Serializable
data class ConfirmOrderResponse(
    val ok: Boolean = false,
    @SerialName("order_id") val orderId: Long = 0,
    val status: String = "",
    val tokens: Long = 0,
    val balance: Long = 0,
)

@Serializable
data class OrdersResponse(
    val ok: Boolean = false,
    val items: List<TokenOrder> = emptyList(),
)


@Serializable
data class OrderRequest(
    @SerialName("package_id") val packageId: Long,
    @SerialName("device_hash") val deviceHash: String,
    @SerialName("device_info") val deviceInfo: String,
)

@Serializable
data class ConfirmRequest(
    @SerialName("order_id") val orderId: Long,
    @SerialName("payment_id") val paymentId: String,
    @SerialName("receipt_no") val receiptNo: String,
    @SerialName("fiscal_data") val fiscalData: String = "",
)

/** Запрос подтверждения покупки RuStore (11.12.2026). */
@Serializable
data class RuStorePurchaseRequest(
    @SerialName("purchase_id") val purchaseId: String,
    @SerialName("product_id") val productId: String,
    @SerialName("order_id") val orderId: String = "",
)

/** Ответ подтверждения покупки RuStore. */
@Serializable
data class RuStorePurchaseResponse(
    val ok: Boolean = false,
    val balance: Long = 0,
    val tokens: Long = 0,
    val error: String = "",
)

// ── ПРОМОКОДЫ (12.12.2026) ─────────────────────────────────
// Универсальный мост между каналами продаж (ВК, ОК, сайт) и
// приложением. Пользователь платит где угодно → получает код →
// вводит в приложении → токены начисляются.

/** Запрос на погашение промокода. */
@Serializable
data class PromoRedeemRequest(
    val code: String,
)

/** Результат погашения промокода. */
@Serializable
data class PromoRedeemResponse(
    val ok: Boolean = false,
    val tokens: Long = 0,
    val balance: Long = 0,
    val error: String = "",
    @SerialName("already_used") val alreadyUsed: Boolean = false,
)

/** Проверка промокода без погашения. */
@Serializable
data class PromoCheckResponse(
    val ok: Boolean = false,
    val tokens: Long = 0,
    @SerialName("package_id") val packageId: String = "",
    val error: String = "",
)
