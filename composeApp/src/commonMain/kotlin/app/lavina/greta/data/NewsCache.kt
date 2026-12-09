package app.lavina.greta.data

/**
 * КОРОТКИЙ КЭШ НОВОСТЕЙ НА УСТРОЙСТВЕ.
 *
 * Зачем: приложение загружает заголовки новостей САМОСТОЯТЕЛЬНО
 * с RSS (сервер может быть заблокирован по гео/DNS). Чтобы список
 * не «прыгал» каждые 30 секунд, показываем последний удачный
 * снимок, но ХРАНИМ ЕГО КОРОТКО.
 *
 * Правила (требование заказчика):
 *   • TTL — 15 минут. Дольше держать нет смысла: новости стареют,
 *     а память телефона не бесконечная.
 *   • Не больше 120 записей — защита от раздувания.
 *   • При добавлении проверяем дубли (по URL, затем по заголовку).
 *   • Если сервер подтвердил, что новость неактуальна (удалена
 *     из news_archive), мы её тоже выкидываем.
 *
 * Всё живёт только в памяти процесса — на диск ничего не пишем.
 */
class NewsCache(
    private val ttlSec: Long = 15 * 60,
    private val maxItems: Int = 120,
) {
    data class Entry(
        val title: String,
        val url: String,
        val source: String,
        val score: Double,
        val publishedAt: Long,
        val storedAtMs: Long,
    )

    private val items = LinkedHashMap<String, Entry>()

    private fun nowMs(): Long = currentTimeMillis()
    private fun keyOf(url: String, title: String): String =
        if (url.isNotBlank()) url.trim().lowercase()
        else title.trim().lowercase()

    /** Текущий список (без просроченных). */
    @Synchronized
    fun get(): List<Entry> {
        purgeExpired()
        return items.values.sortedByDescending { it.publishedAt }
    }

    /**
     * Добавляет новости, отбрасывая дубли и просроченные.
     * Возвращает количество реально новых записей.
     */
    @Synchronized
    fun putAll(incoming: List<Entry>): Int {
        purgeExpired()
        var added = 0
        for (e in incoming) {
            if (e.title.isBlank()) continue
            val k = keyOf(e.url, e.title)
            if (items.containsKey(k)) continue
            items[k] = e
            added++
            if (items.size > maxItems) {
                // удаляем самую старую по publishedAt
                val oldest = items.entries.minByOrNull { it.value.publishedAt }
                if (oldest != null) items.remove(oldest.key)
            }
        }
        return added
    }

    /**
     * Сервер сказал, что эти новости НЕ должны показываться
     * (не прошли модерацию / устарели / дубли) — убираем их.
     */
    @Synchronized
    fun removeRejected(rejectedUrls: Set<String>, rejectedTitles: Set<String>) {
        val toRemove = items.entries.filter { (_, e) ->
            e.url.lowercase() in rejectedUrls || e.title.lowercase() in rejectedTitles
        }.map { it.key }
        toRemove.forEach { items.remove(it) }
    }

    /** Очистить полностью (например, при смене актива). */
    @Synchronized
    fun clear() = items.clear()

    @Synchronized
    fun size(): Int = items.size

    /** Убирает записи старше TTL. */
    @Synchronized
    fun purgeExpired() {
        val cutoff = nowMs() - ttlSec * 1000
        val old = items.entries.filter { it.value.storedAtMs < cutoff }.map { it.key }
        old.forEach { items.remove(it) }
    }
}

/** Текущее время в миллисекундах (expect/actual не нужен — общий). */
expect fun currentTimeMillis(): Long
