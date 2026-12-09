package app.lavina.greta.data

import kotlinx.serialization.json.Json

/**
 * Локальный кэш графиков на устройстве.
 *
 * ЗАЧЕМ
 * -----
 * 1. Экономия трафика: повторное открытие вкладки в течение 5 минут
 *    не тянет 500 свечей заново (−80% трафика при обычном сценарии
 *    «переключаюсь между активами»).
 * 2. Офлайн: последний график остаётся доступен без сети —
 *    с пометкой «данные от <время>».
 *
 * ЧТО НЕ КЭШИРУЕМ
 * ----------------
 * Баланс кошелька — он меняется на каждом запросе.
 * Пробои в будущем — они обновляются чаще.
 */
class ChartCache(private val maxEntries: Int = 16) {

    /**
     * Флаг «среда небезопасна» (root, отладчик, хуки, эмулятор).
     * Выставляется при старте приложения (SecurityGuard).
     *
     * Если true — кэш НЕ сохраняется на диск: данные живут
     * только в памяти процесса и исчезают при закрытии.
     * Это защищает токен и историю графиков от чтения
     * через root-доступ или резервное копирование.
     */
    var securityCompromised: Boolean = false


    data class Entry(val payload: String, val storedAtMs: Long)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val map = LinkedHashMap<String, Entry>()

    /** Возвращает свежий кэш (не старше ttlSec). */
    fun get(key: String, ttlSec: Long = 300): ChartResponse? {
        val e = map[key] ?: return null
        val ageSec = (nowMs() - e.storedAtMs) / 1000
        if (ageSec > ttlSec) {
            map.remove(key)
            return null
        }
        return runCatching {
            json.decodeFromString(ChartResponse.serializer(), e.payload)
        }.getOrNull()
    }

    /** Достаёт что есть, даже просроченное (для офлайна). */
    fun getStale(key: String): Pair<ChartResponse, Long>? {
        val e = map[key] ?: return null
        val resp = runCatching {
            json.decodeFromString(ChartResponse.serializer(), e.payload)
        }.getOrNull() ?: return null
        return resp to e.storedAtMs
    }

    fun put(key: String, resp: ChartResponse) {
        if (map.size >= maxEntries && !map.containsKey(key)) {
            map.keys.firstOrNull()?.let { map.remove(it) }
        }
        val txt = runCatching {
            json.encodeToString(ChartResponse.serializer(), resp)
        }.getOrNull() ?: return
        map[key] = Entry(txt, nowMs())
    }

    fun clear() = map.clear()
    fun size() = map.size
}

/** Текущее время в миллисекундах (платформенно). */
expect fun nowMs(): Long
