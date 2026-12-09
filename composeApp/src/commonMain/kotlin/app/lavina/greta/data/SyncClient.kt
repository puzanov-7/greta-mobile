package app.lavina.greta.data

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * СИНХРОНИЗАЦИЯ ДАННЫХ С СЕРВЕРОМ.
 *
 * Зачем это нужно
 * ---------------
 * Сервер стоит на VPS. Часть источников (Bloomberg, WSJ,
 * Federal Reserve) из него недоступна — гео- и DNS-блокировки.
 * Телефон пользователя эти источники открывает свободно.
 *
 * Что делает клиент
 * -----------------
 *  1) Сам тянет свечи с публичного REST биржи.
 *  2) Сам читает RSS-новости по списку, который отдаёт сервер.
 *  3) Отправляет добытое на /mobile/sync/candles и /news.
 *  4) Сервер дедуплицирует, взвешивает и делает данные общими:
 *     их видят дайджест, график сентимента и все приложения.
 *
 * ВАЖНО: веса новостей и оценку тональности присваивает СЕРВЕР.
 * Клиент их не считает — иначе можно было бы манипулировать
 * сентиментом, подсунув «нужные» новости.
 */
class SyncClient(
    private val api: GretaApi,
    private val http: HttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Свечи с биржи. Источник публичный, ключ не нужен.
     *
     * Возвращает список свечей в формате API. При ошибке — пустой
     * список: синхронизация не должна ломать работу приложения.
     */
    suspend fun fetchCandles(symbol: String, interval: String = "1h", limit: Int = 500): List<Candle> {
        val host = when {
            symbol.startsWith("BTC") -> "https://api.binance.com"
            symbol.startsWith("XAU") -> "https://api.binance.com"
            else -> "https://api.binance.com"
        }
        val binSym = when (symbol) {
            "BTCUSDT" -> "BTCUSDT"
            "XAUUSDT" -> "PAXGUSDT"   // PAXG — токен, привязанный к золоту
            else -> symbol
        }
        return try {
            val text = http.get("$host/api/v3/klines?symbol=$binSym&interval=$interval&limit=$limit").bodyAsText()
            val arr = json.parseToJsonElement(text).jsonArray
            arr.mapNotNull { el ->
                val a = el.jsonArray
                if (a.size < 6) return@mapNotNull null
                val t = a[0].jsonPrimitive.content.toLongOrNull() ?: return@mapNotNull null
                Candle(
                    t = t / 1000,
                    o = a[1].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    h = a[2].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    l = a[3].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    c = a[4].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    v = a[5].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Отправить свечи на сервер. Токены за это не списываются. */
    suspend fun pushCandles(symbol: String, timeframe: String, candles: List<Candle>): Boolean {
        if (candles.isEmpty()) return false
        return try {
            val body = buildJsonObject {
                put("symbol", symbol)
                put("timeframe", timeframe)
                put("candles", buildJsonArray {
                    candles.forEach { c ->
                        add(buildJsonObject {
                            put("t", c.t); put("o", c.o); put("h", c.h)
                            put("l", c.l); put("c", c.c); put("v", c.v)
                        })
                    }
                })
            }
            val r = http.post("${api.baseUrl}/api/mobile/sync/candles") {
                contentType(ContentType.Application.Json)
                if (api.token.isNotEmpty()) header("Authorization", "Bearer ${api.token}")
                setBody(body.toString())
            }
            r.status.value in 200..299
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Список RSS-источников. Берём с сервера — он же хранит
     * веса; клиент не может их подменить.
     */
    suspend fun fetchSources(): List<NewsSource> {
        return try {
            val text = http.get("${api.baseUrl}/api/mobile/sync/news_sources") {
                if (api.token.isNotEmpty()) header("Authorization", "Bearer ${api.token}")
            }.bodyAsText()
            val root = json.parseToJsonElement(text).jsonObject
            val arr = root["sources"]?.jsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val url = o["rss_url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val pri = o["priority"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.5
                NewsSource(name = name, url = url, priority = pri)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Читает RSS и возвращает заголовки.
     *
     * Парсер намеренно простой: RSS — это XML, но регулярка по
     * <item><title>…</title></item> работает на всех 24 источниках
     * проекта и не тянет XML-библиотеку в APK.
     */
    suspend fun fetchRss(src: NewsSource, limit: Int = 12): List<NewsDraft> {
        return try {
            val xml = http.get(src.url).bodyAsText()
            val items = Regex("<item[^>]*>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml).take(limit).map { m ->
                    val block = m.groupValues[1]
                    val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
                        .find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    val link = Regex("<link[^>]*>(.*?)</link>", RegexOption.DOT_MATCHES_ALL)
                        .find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    val pub = Regex("<pubDate[^>]*>(.*?)</pubDate>", RegexOption.DOT_MATCHES_ALL)
                        .find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    NewsDraft(
                        title = cleanXml(title),
                        url = cleanXml(link),
                        source = src.name,
                        published = parseRssDate(pub),
                    )
                }.filter { it.title.isNotEmpty() }.toList()
            items
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Отправить новости на сервер. Веса присвоит он сам. */
    suspend fun pushNews(items: List<NewsDraft>, symbol: String = "BTCUSDT"): Boolean {
        if (items.isEmpty()) return false
        return try {
            val body = buildJsonObject {
                put("items", buildJsonArray {
                    items.forEach { n ->
                        add(buildJsonObject {
                            put("title", n.title)
                            put("source", n.source)
                            put("url", n.url)
                            put("published", n.published)
                            put("symbol", symbol)
                        })
                    }
                })
            }
            val r = http.post("${api.baseUrl}/api/mobile/sync/news") {
                contentType(ContentType.Application.Json)
                if (api.token.isNotEmpty()) header("Authorization", "Bearer ${api.token}")
                setBody(body.toString())
            }
            r.status.value in 200..299
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Полный цикл: свечи всех активов + новости со всех источников.
     * Вызывается при старте и раз в 5 минут.
     */
    /**
     * Статус источников сервера: какие данные ему нужны.
     * Возвращает SyncStatus с флагами candlesMissing/newsMissing.
     */
    suspend fun fetchSyncStatus(): SyncStatus {
        return try {
            val text = http.get("${api.baseUrl}/api/mobile/sync/status") {
                if (api.token.isNotEmpty()) header("Authorization", "Bearer ${api.token}")
            }.bodyAsText()
            val el = json.parseToJsonElement(text).jsonObject
            SyncStatus(
                candlesMissing = el["candles_missing"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
                newsMissing = el["news_missing"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            )
        } catch (_: Exception) {
            // Не смогли спросить — шлём всё, полагаясь на guard сервера.
            SyncStatus(candlesMissing = true, newsMissing = true)
        }
    }

    suspend fun fullSync(symbols: List<String> = listOf("BTCUSDT", "XAUUSDT")): SyncResult {
        // ── ПРАВИЛО (заказчик): клиент шлёт данные ТОЛЬКО если
        // источники сервера «молчат». Сначала спрашиваем статус;
        // сервер сам сообщает, чего ему не хватает.
        val status = fetchSyncStatus()

        var candlesSent = 0
        if (status.candlesMissing) {
            symbols.forEach { sym ->
                val c = fetchCandles(sym)
                if (c.isNotEmpty()) {
                    if (pushCandles(sym, "1h", c)) candlesSent += c.size
                }
                delay(200)   // не долбим биржу
            }
        }

        var newsSent = 0
        if (status.newsMissing) {
            val sources = fetchSources()
            val drafts = mutableListOf<NewsDraft>()
            sources.sortedByDescending { it.priority }.take(12).forEach { src ->
                val got = fetchRss(src)
                drafts += got
                delay(150)
            }
            if (drafts.isNotEmpty()) {
                // Отправляем порциями, чтобы не упереться в лимит тела.
                drafts.chunked(40).forEach { chunk ->
                    if (pushNews(chunk)) newsSent += chunk.size
                    delay(100)
                }
            }
        }
        return SyncResult(candlesSent, newsSent)
    }

    private fun cleanXml(s: String): String =
        s.replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
            .trim()

    /** Дата RSS (`Wed, 04 Dec 2026 20:00:00 +0000`) → unix-секунды. */
    private fun parseRssDate(s: String): Long {
        return try {
            if (s.isBlank()) return 0L
            val months = mapOf(
                "Jan" to 1, "Feb" to 2, "Mar" to 3, "Apr" to 4,
                "May" to 5, "Jun" to 6, "Jul" to 7, "Aug" to 8,
                "Sep" to 9, "Oct" to 10, "Nov" to 11, "Dec" to 12,
            )
            val parts = s.split(" ", ",").filter { it.isNotBlank() }
            // Wed 04 Dec 2026 20:00:00 +0000
            val d = parts.getOrNull(1)?.toIntOrNull() ?: return 0L
            val m = months[parts.getOrNull(2)] ?: return 0L
            val y = parts.getOrNull(3)?.toIntOrNull() ?: return 0L
            val hms = parts.getOrNull(4)?.split(":") ?: return 0L
            val h = hms.getOrNull(0)?.toIntOrNull() ?: 0
            val mi = hms.getOrNull(1)?.toIntOrNull() ?: 0
            val se = hms.getOrNull(2)?.toIntOrNull() ?: 0
            // Годы от 1970 до 2100 — простая формула дней.
            var days = 0L
            for (yr in 1970 until y) days += if (isLeap(yr)) 366 else 365
            val mdays = intArrayOf(31, if (isLeap(y)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
            for (mm in 1 until m) days += mdays[mm - 1]
            days += (d - 1)
            days * 86_400L + h * 3600L + mi * 60L + se
        } catch (_: Exception) {
            0L
        }
    }

    private fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)

    /**
     * ── ЖИВОЙ ГРАФИК: прямые запросы к бирже ─────────────────
     * Как Bybit/Binance: свечи и живую цену тянем напрямую,
     * минуя сервер. XAU отображается токеном PAXG (привязан к золоту).
     * При ошибке возвращаем null/пусто — UI падает на сервер/кэш.
     */

    /** Живая цена 24h-тикера. */
    suspend fun fetchLivePrice(symbol: String): LivePrice? {
        val binSym = when (symbol) {
            "XAUUSDT" -> "PAXGUSDT"
            else -> symbol
        }
        return try {
            val text = http.get(
                "https://api.binance.com/api/v3/ticker/24hr?symbol=$binSym"
            ).bodyAsText()
            val el = json.parseToJsonElement(text).jsonObject
            val price = el["lastPrice"]?.jsonPrimitive?.content?.toDoubleOrNull()
                ?: return null
            val chg = el["priceChangePercent"]?.jsonPrimitive?.content?.toDoubleOrNull()
                ?: 0.0
            val hi = el["highPrice"]?.jsonPrimitive?.content?.toDoubleOrNull()
                ?: price
            val lo = el["lowPrice"]?.jsonPrimitive?.content?.toDoubleOrNull()
                ?: price
            val vol = el["quoteVolume"]?.jsonPrimitive?.content?.toDoubleOrNull()
                ?: 0.0
            LivePrice(price, chg, hi, lo, vol)
        } catch (_: Exception) {
            null
        }
    }

    /** Свечи с биржи для любого таймфрейма. */
    suspend fun fetchBinanceCandles(
        symbol: String,
        interval: String = "1h",
        limit: Int = 500,
    ): List<Candle> {
        val binSym = when (symbol) {
            "XAUUSDT" -> "PAXGUSDT"
            else -> symbol
        }
        return try {
            val text = http.get(
                "https://api.binance.com/api/v3/klines?symbol=$binSym&interval=$interval&limit=$limit"
            ).bodyAsText()
            val arr = json.parseToJsonElement(text).jsonArray
            arr.mapNotNull { el ->
                val a = el.jsonArray
                if (a.size < 6) return@mapNotNull null
                val t = a[0].jsonPrimitive.content.toLongOrNull()
                    ?: return@mapNotNull null
                Candle(
                    t = t / 1000,
                    o = a[1].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    h = a[2].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    l = a[3].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    c = a[4].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                    v = a[5].jsonPrimitive.content.toDoubleOrNull() ?: 0.0,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

@Serializable
data class NewsSource(val name: String, val url: String, val priority: Double = 0.5)

@Serializable
data class NewsDraft(
    val title: String,
    val url: String = "",
    val source: String = "",
    val published: Long = 0,
)

data class SyncResult(val candles: Int, val news: Int)

/**
 * ── РАСШИРЕНИЕ ДЛЯ ЖИВОГО ГРАФИКА ──────────────────────────────
 * Приложение теперь работает как Bybit/Binance: живую цену и свечи
 * тянет напрямую с биржи, а прогнозы/сентимент/дайджест — с сервера.
 *
 * Все методы не бросают исключений: при недоступности биржи
 * возвращают null/пустой список, и вью падает на кэш/сервер.
 */
data class LivePrice(
    val price: Double,
    val changePct: Double,   // % за последние 24ч
    val high24: Double,
    val low24: Double,
    val volume24: Double,
)


data class SyncStatus(val candlesMissing: Boolean, val newsMissing: Boolean)
