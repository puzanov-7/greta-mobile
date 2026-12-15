package app.lavina.greta.data

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * HTTP-клиент к серверу ГРЭТА.
 *
 * Все данные приходят с gsign.duckdns.org. Графики рисуются
 * САМОСТОЯТЕЛЬНО на клиенте (Canvas Compose) — сервер отдаёт только
 * числа: свечи, прогноз, пробои, сентимент, дайджест.
 *
 * Так приложение не зависит от того, как выглядит сайт: масштаб,
 * жесты и анимации свои, нативные для Android.
 */
class GretaApi(
    // Адрес НЕ в открытом виде: собирается в Secrets по кодам символов,
    // чтобы в DEX не лежала готовая строка для сканеров.
    // Публичные: SyncClient обращается к ним напрямую.
    val baseUrl: String = app.lavina.greta.core.Secrets.SERVER,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    // Публичный: SyncClient использует тот же пул соединений.
    val httpClient: HttpClient = HttpClient {
        install(ContentNegotiation) {
            json(json)
        }
    }

    var token: String = ""
        private set

    fun setToken(t: String) {
        token = t
    }


    /** Гостевой вход по хешу устройства. */

    // ── ГЕЙТ ТОКЕНОВ (09.12.2026) ─────────────────────────────
    // При нулевом балансе НИ ОДИН запрос данных не выполняется:
    // ни график (цены с биржи), ни новости, ни прогноз.
    // UI показывает мигающую табличку «Пополните токены».
    private fun guard(): Boolean = TokenGate.canFetch()

    suspend fun guest(deviceHash: String, device: String): GuestResponse? = runCatching {
        val r = httpClient.post("$baseUrl/api/mobile/guest") {
            contentType(ContentType.Application.Json)
            setBody(mapOf("device_hash" to deviceHash, "device" to device))
        }.body<GuestResponse>()
        // Токен НЕ логируем: в релизе logcat читается другими
        // приложениями, утечка сессии недопустима.
        log("guest ok=${r.ok}")
        r
    }.onFailure { log("guest FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /** Сводка по активам. */
    suspend fun overview(): OverviewResponse? = runCatching {
        if (!guard()) return null   // нет токенов — запрос блокирован
        val r = httpClient.get("$baseUrl/api/mobile/overview") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<OverviewResponse>()
        log("overview ok=${r.ok} assets=${r.assets.size}")
        r
    }.onFailure { log("overview FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /** График цены + прогноз + пробои. */
    suspend fun chart(symbol: String): ChartResponse? = runCatching {
        if (!guard()) return null   // нет токенов — запрос блокирован
        val r = httpClient.get("$baseUrl/api/mobile/chart/$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<ChartResponse>()
        log("chart ok=${r.ok} candles=${r.candles.size} preds=${r.predictions.size} bo=${r.breakouts.size} up=${r.upcoming.size}")
        r
    }.onFailure { log("chart FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /**
     * БЕСПЛАТНОЕ АВТООБНОВЛЕНИЕ (10.12.2026).
     *
     * Отдаёт ТОЛЬКО из серверного кэша, БЕЗ списания токенов.
     * Используется для фонового опроса графика раз в 30-60 сек:
     * пользователь видит свежие данные, но не платит за обновление.
     *
     * Списание остаётся только за явные действия (открытие,
     * смена актива/ТФ, ручное обновление).
     *
     * Возвращает null при промахе кэша — клиент сохраняет
     * последние данные, ничего не теряет.
     */
    /**
     * Сентимент БЕЗ списания (10.12.2026).
     * Используется в фоновом автообновлении.
     */
    suspend fun insightCached(symbol: String): InsightResponse? = runCatching {
        val r = httpClient.get("$baseUrl/api/mobile/insight-cached/$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<InsightResponse>()
        if (!r.ok) null else r
    }.getOrNull()

    suspend fun refresh(symbol: String): ChartResponse? = runCatching {
        val r = httpClient.get("$baseUrl/api/mobile/refresh/$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<ChartResponse>()
        if (!r.ok || r.candles.isEmpty()) null else r
    }.getOrNull()

    /** Пакеты токенов (10.12.2026). */
    suspend fun packages(): PackagesResponse? = runCatching {
        httpClient.get("$baseUrl/api/mobile/packages").body<PackagesResponse>()
    }.getOrNull()

    /** Создать заказ (pending). */
    suspend fun createOrder(
        packageId: Long,
        deviceHash: String,
        deviceInfo: String,
    ): CreateOrderResponse? = runCatching {
        httpClient.post("$baseUrl/api/mobile/order/create") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(OrderRequest(packageId, deviceHash, deviceInfo))
        }.body<CreateOrderResponse>()
    }.getOrNull()

    /** Подтвердить оплату + начислить токены. */
    suspend fun confirmOrder(
        orderId: Long,
        paymentId: String,
        receiptNo: String,
        fiscalData: String = "",
    ): ConfirmOrderResponse? = runCatching {
        httpClient.post("$baseUrl/api/mobile/order/confirm") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(ConfirmRequest(orderId, paymentId, receiptNo, fiscalData))
        }.body<ConfirmOrderResponse>()
    }.getOrNull()

    // ── RUSTORE BILLING (11.12.2026) ────────────────────────
    /**
     * Подтвердить покупку RuStore.
     * Сервер проверяет purchaseId через RuStore OpenAPI,
     * сверяет с прайс-листом, начисляет токены через ledger.
     */
    suspend fun confirmRuStorePurchase(
        purchaseId: String,
        productId: String,
        orderId: String = "",
    ): RuStorePurchaseResponse? = runCatching {
        httpClient.post("$baseUrl/api/mobile/purchase/rustore") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(RuStorePurchaseRequest(purchaseId, productId, orderId))
        }.body<RuStorePurchaseResponse>()
    }.onFailure { log("rustore purchase FAIL: ${it.message}") }
        .getOrNull()

    // ── ПРОМОКОДЫ (12.12.2026) ───────────────────────────────
    /**
     * Погасить промокод.
     * Код покупается в ВК/ОК/на сайте, вводится в приложении.
     */
    suspend fun redeemPromo(code: String): PromoRedeemResponse? = runCatching {
        httpClient.post("$baseUrl/api/mobile/promo/redeem") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(PromoRedeemRequest(code = code.trim().uppercase()))
        }.body<PromoRedeemResponse>()
    }.onFailure { log("promo redeem FAIL: ${it.message}") }
        .getOrNull()

    /** Проверить промокод (без погашения). */
    suspend fun checkPromo(code: String): PromoCheckResponse? = runCatching {
        httpClient.post("$baseUrl/api/mobile/promo/check") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(PromoRedeemRequest(code = code.trim().uppercase()))
        }.body<PromoCheckResponse>()
    }.onFailure { log("promo check FAIL: ${it.message}") }
        .getOrNull()

    /** Мои заказы. */
    suspend fun myOrders(): OrdersResponse? = runCatching {
        httpClient.get("$baseUrl/api/mobile/orders") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<OrdersResponse>()
    }.getOrNull()

    /** Сентимент: точки графика + новости. */
    suspend fun sentiment(symbol: String): SentimentResponse? = runCatching {
        if (!guard()) return null   // нет токенов — запрос блокирован
        val r = httpClient.get("$baseUrl/api/mobile/sentiment/$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<SentimentResponse>()
        log("sentiment ok=${r.ok} points=${r.points.size} news=${r.news.size}")
        r
    }.onFailure { log("sentiment FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /** Дайджест: текст + структурированные блоки. */
    suspend fun digest(symbol: String): DigestResponse? = runCatching {
        if (!guard()) return null   // нет токенов — запрос блокирован
        // ТЕКСТ дайджеста берём из GRETA (порт 8050) — там же, где
        // его формирует сайт каждые 15 минут. Это разбор «почему
        // цена движется так», а не сводка точности.
        val r = httpClient.get("$baseUrl/embed/digest.json?symbol=$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<DigestResponse>()
        log("digest ok=${r.ok} sections=${r.sections.size} news=${r.news.size}")
        r
    }.onFailure { log("digest FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /** Кошелёк. Сервер отдаёт {"ok":true,"wallet":{...}}. */
    @Serializable
    private data class WalletEnvelope(
        val ok: Boolean = false,
        val wallet: WalletInfo? = null,
    )

    /**
     * Линия тренда для выбранного масштаба MTF.
     *
     * Лёгкий запрос (0-2 КБ): клиент делает его ТОЛЬКО при клике
     * по карточке тренда, поэтому линия появляется мгновенно.
     * Не блокируется гейтом токенов — это часть прогнозной
     * информации, поэтому гейт проверяем.
     */
    suspend fun trendLine(symbol: String, scale: String): TrendLineResponse? = runCatching {
        if (!guard()) return null   // нет токенов — прогноз недоступен
        httpClient.get("$baseUrl/trend-line?symbol=$symbol&scale=$scale") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<TrendLineResponse>()
    }.onFailure { log("trendLine FAIL: ${it.message}") }.getOrNull()

    /**
     * Коридор прогноза с сервера.
     *
     * Лёгкий запрос (~1 КБ). Возвращает медиану и границы
     * 95% интервала — ТЕ ЖЕ, что рисует сайт. Без этого
     * коридор считался локально и границы «ломались».
     */
    suspend fun forecastBand(symbol: String, timeframe: String = "1h"): ForecastBandResponse? = runCatching {
        if (!guard()) return null   // нет токенов — прогноз недоступен
        httpClient.get("$baseUrl/forecast-band?symbol=$symbol&tf=$timeframe") {
            if (token.isNotEmpty()) header("Authorization", "Bearer ${token}")
        }.body<ForecastBandResponse>()
    }.onFailure { log("forecastBand FAIL: ${it.message}") }.getOrNull()

    suspend fun wallet(): WalletInfo? = runCatching {
        httpClient.get("$baseUrl/api/mobile/wallet") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<WalletEnvelope>().wallet
    }.getOrNull()

    // ── Телеметрия приложения ──────────────────────────────────────

    /** Старт/сердцебиение сессии. Возвращает session_id. */
    suspend fun appSession(
        event: String,
        version: String,
        build: Int,
        platform: String,
        deviceModel: String,
        osVersion: String,
        isDebug: Boolean,
    ): Long = runCatching {
        @kotlinx.serialization.Serializable
        data class Resp(val ok: Boolean = false, val session_id: Long = 0)

        // ВАЖНО: нельзя setBody(mapOf(...)) с Int/Boolean —
        // kotlinx.serialization не знает тип Map<String, Any>, и
        // запрос молча падал → app_sessions в админке всегда пуст.
        val payload = buildJsonObject {
            put("event", event)
            put("app_version", version)
            put("build", build)
            put("platform", platform)
            put("device_model", deviceModel)
            put("os_version", osVersion)
            put("is_debug", isDebug)
        }
        val r = httpClient.post("$baseUrl/api/mobile/app/session") {
            contentType(ContentType.Application.Json)
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            setBody(payload.toString())
        }.body<Resp>()
        log("session $event ok=${r.ok} id=${r.session_id}")
        r.session_id
    }.onFailure { log("session FAIL: ${it.message}") }.getOrDefault(0)

    /** Событие в приложении. */
    suspend fun appEvent(sessionId: Long, kind: String, symbol: String, payload: String) {
        runCatching {
            httpClient.post("$baseUrl/api/mobile/app/event") {
                contentType(ContentType.Application.Json)
                if (token.isNotEmpty()) header("Authorization", "Bearer $token")
                setBody(
                    buildJsonObject {
                        put("session_id", sessionId)
                        put("kind", kind)
                        put("symbol", symbol)
                        put("payload", payload)
                    }.toString()
                )
            }
        }
    }

    /** Расход токенов приложением. */
    suspend fun appUsage(action: String, tokens: Int, calls: Int) {
        runCatching {
            httpClient.post("$baseUrl/api/mobile/app/usage") {
                contentType(ContentType.Application.Json)
                if (token.isNotEmpty()) header("Authorization", "Bearer $token")
                setBody(
                    buildJsonObject {
                        put("action", action)
                        put("tokens", tokens)
                        put("calls", calls)
                    }.toString()
                )
            }
        }
    }

    /** Отладочное сообщение. */
    suspend fun appDebug(sessionId: Long, level: String, tag: String, message: String) {
        runCatching {
            httpClient.post("$baseUrl/api/mobile/app/debug") {
                contentType(ContentType.Application.Json)
                if (token.isNotEmpty()) header("Authorization", "Bearer $token")
                setBody(
                    buildJsonObject {
                        put("session_id", sessionId)
                        put("level", level)
                        put("tag", tag)
                        put("message", message)
                    }.toString()
                )
            }
        }
    }

    /**
     * ОБЪЕДИНЁННЫЙ запрос: сентимент-график + кошелёк.
     * Требование заказчика: график сентимента берётся строго
     * с сервера и согласован с дайджестом. Один HTTP-вызов
     * вместо двух — меньше расход батареи и токенов.
     */
    suspend fun insight(symbol: String): InsightResponse? = runCatching {
        val r = httpClient.get("$baseUrl/api/mobile/insight/$symbol") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<InsightResponse>()
        log("insight ok=${r.ok} points=${r.sentiment?.points?.size ?: -1}")
        if (r.ok) r else null
    }.onFailure { log("insight FAIL: ${it::class.simpleName}: ${it.message}") }
        .getOrNull()

    /** «Карта здоровья»: модели с осями паутинки. */
    suspend fun arena(): ArenaResponse? = runCatching {
        val r = httpClient.get("$baseUrl/api/mobile/arena") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<ArenaResponse>()
        if (r.ok) r else null
    }.getOrNull()

    /** Расход этого устройства за 24 часа + разбивка по эндпоинтам. */
    suspend fun usage(): UsageInfo? = runCatching {
        val r = httpClient.get("$baseUrl/api/mobile/usage") {
            if (token.isNotEmpty()) header("Authorization", "Bearer $token")
        }.body<UsageInfo>()
        log("usage ok=${r.ok} tokens=${r.device.tokens24h}")
        r
    }.onFailure { log("usage FAIL: ${it.message}") }.getOrNull()

    fun close() = httpClient.close()
}

