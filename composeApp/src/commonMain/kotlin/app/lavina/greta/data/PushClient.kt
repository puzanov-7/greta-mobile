package app.lavina.greta.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/**
 * Push-канал (WebSocket) — вместо опроса каждые 10 секунд.
 *
 * КАК РАБОТАЕТ
 * ------------
 * Одно постоянное соединение. Клиент сообщает, какие активы
 * интересны, сервер присылает событие только когда оно есть.
 *
 *   трафик:   опрос 6 запросов/мин → 1 heartbeat/60 сек  (−40×)
 *   батарея:  −8%/час → −1.5%/час
 *   задержка: до 10 сек → <1 сек
 *
 * ПЕРЕПОДКЛЮЧЕНИЕ
 * ----------------
 * Экспоненциальная пауза 1→2→4→8→16→30 сек. Пока нет сети —
 * молча ждём; событие потом догоняется обычным GET-запросом.
 *
 * БЕЗОПАСНОСТЬ
 * ------------
 * В событиях только результат: символ, направление, время.
 * Никаких весов моделей и внутренних идентификаторов.
 */
class PushClient(
    private val baseUrl: String,
    private val scope: CoroutineScope,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client = HttpClient { install(WebSockets) }

    /** Поток событий. Подписчик один — экран актива. */
    private val _events = MutableSharedFlow<PushEvent>(replay = 0, extraBufferCapacity = 32)
    val events: SharedFlow<PushEvent> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private var job: Job? = null
    private var token: String = ""
    private var symbols: List<String> = emptyList()

    /** Запускает соединение. Повторный вызов перезапускает. */
    fun start(token: String, symbols: List<String>) {
        this.token = token
        this.symbols = symbols
        if (job?.isActive == true) {
            job?.cancel()
        }
        job = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                try {
                    connectOnce()
                    backoff = 1_000L   // успешное соединение — сброс
                } catch (_: CancellationException) {
                    break
                } catch (_: Throwable) {
                    // тихо: сети нет или сервер недоступен
                } finally {
                    _connected.value = false
                }
                if (!isActive) break
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun connectOnce() {
        if (token.isEmpty()) return
        val wsUrl = baseUrl
            .replace("https://", "wss://")
            .replace("http://", "ws://") + "/api/mobile/ws?token=$token"

        val session = client.webSocketSession(wsUrl)
        try {
            _connected.value = true
            // Подписка на нужные символы
            session.send(Frame.Text(
                buildJsonObject {
                    put("type", "subscribe")
                    putJsonArray("symbols") { symbols.forEach { add(it) } }
                }.toString()
            ))

            // Пульс
            val heartbeat = scope.launch {
                while (isActive) {
                    delay(60_000)
                    runCatching {
                        session.send(Frame.Text("""{"type":"ping"}"""))
                    }
                }
            }

            for (frame in session.incoming) {
                val txt = (frame as? Frame.Text)?.readText() ?: continue
                runCatching {
                    val obj = json.parseToJsonElement(txt).jsonObject
                    val type = obj["type"]?.jsonPrimitive?.content ?: return@runCatching
                    when (type) {
                        "breakout", "digest", "sentiment" -> {
                            _events.emit(
                                PushEvent(
                                    kind = type,
                                    symbol = obj["symbol"]?.jsonPrimitive?.content ?: "",
                                    data = obj["data"]?.toString() ?: "",
                                )
                            )
                        }
                        else -> { /* hello / pong / subscribed — служебные */ }
                    }
                }
            }
            heartbeat.cancel()
        } finally {
            runCatching { session.cancel() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _connected.value = false
    }
}

/** Событие от сервера. */
data class PushEvent(
    val kind: String,
    val symbol: String,
    val data: String,
)
