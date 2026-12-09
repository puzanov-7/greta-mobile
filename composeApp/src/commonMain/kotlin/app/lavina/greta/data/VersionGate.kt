package app.lavina.greta.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * СТРОГАЯ ПРОВЕРКА ВЕРСИИ — защита от обхода через офлайн-старт.
 *
 * ПРОБЛЕМА:
 *   Пользователь запускал старую версию БЕЗ СЕТИ, затем включал сеть
 *   и продолжал пользоваться устаревшим приложением. Проверка
 *   обновления выполнялась только на старте → обход.
 *
 * РЕШЕНИЕ — три уровня:
 *   1. При КАЖДОМ сетевом запросе к серверу проверяем ответ
 *      сервера на поле `min_supported` (сервер отдаёт его в
 *      /api/mobile/version и в заголовке X-Min-Version).
 *   2. Сохраняем последнюю известную «минимально допустимую версию»
 *      и время успешной проверки локально.
 *   3. Если сеть появилась, но проверка не удалась дольше
 *      MAX_OFFLINE_DAYS дней — приложение блокируется до
 *      успешной проверки (нельзя «пересидеть» офлайн).
 *
 * Состояния гейта:
 *   OK            — можно работать;
 *   UPDATE_NEEDED — есть новая версия (мягкое уведомление);
 *   FORCED        — текущая версия ниже min_supported — блокировка;
 *   STALE         — нет проверки слишком давно — блокировка до сети.
 */
object VersionGate {

    /** Максимум дней без успешной проверки версии. */
    const val MAX_OFFLINE_DAYS = 7

    /** Состояние гейта. */
    enum class State { OK, UPDATE_NEEDED, FORCED, STALE }

    /** Результат проверки. */
    @Serializable
    data class Info(
        @SerialName("latest_version") val latestVersion: String = "",
        @SerialName("latest_build") val latestBuild: Int = 0,
        @SerialName("min_supported") val minSupported: String = "",
        @SerialName("apk_url") val apkUrl: String = "",
        @SerialName("apk_size") val apkSize: Long = 0,
        @SerialName("apk_sha256") val apkSha256: String = "",
        @SerialName("changelog") val changelog: String = "",
    )

    // ── Локальное хранилище (передаётся из App при старте) ──────
    private var storeGet: ((String) -> String?)? = null
    private var storePut: ((String, String) -> Unit)? = null

    /** Подключить платформенное key-value хранилище (DataStore/SharedPreferences). */
    fun attach(
        get: (String) -> String?,
        put: (String, String) -> Unit,
    ) {
        storeGet = get
        storePut = put
    }

    private const val K_MIN = "vgate_min_supported"
    private const val K_LAST_OK = "vgate_last_check"
    private const val K_LATEST = "vgate_latest_build"

    /** Минимально допустимая версия, известная локально. */
    fun knownMinSupported(): String = storeGet?.invoke(K_MIN) ?: ""

    /** Время последней успешной проверки (unix ms), 0 — никогда. */
    fun lastCheckMs(): Long = (storeGet?.invoke(K_LAST_OK) ?: "0").toLongOrNull() ?: 0L

    /** Последняя известная серверная сборка. */
    fun knownLatestBuild(): Int = (storeGet?.invoke(K_LATEST) ?: "0").toIntOrNull() ?: 0

    /** Сохранить успешный ответ сервера. */
    fun remember(info: Info) {
        if (info.minSupported.isNotBlank()) storePut?.invoke(K_MIN, info.minSupported)
        if (info.latestBuild > 0) storePut?.invoke(K_LATEST, info.latestBuild.toString())
        storePut?.invoke(K_LAST_OK, nowMs().toString())
    }

    /** Сравнение версий вида "3.15.1" > "3.9.2". */
    fun compareVersions(a: String, b: String): Int {
        fun parts(x: String) = x.trim().split('.', '-', '+')
            .mapNotNull { it.toIntOrNull() }
            .let { p -> IntArray(3) { i -> p.getOrElse(i) { 0 } } }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until 3) {
            if (pa[i] != pb[i]) return if (pa[i] > pb[i]) 1 else -1
        }
        return 0
    }

    /**
     * Текущее состояние гейта (без сети, по локальным данным).
     * Вызывается при каждом показе экрана.
     */
    fun evaluate(currentVersion: String, currentBuild: Int): State {
        val minV = knownMinSupported()
        // 1) Принудительное обновление по минимальной версии
        if (minV.isNotBlank() && compareVersions(currentVersion, minV) < 0) {
            return State.FORCED
        }
        // 2) Слишком давно не проверяли (обход через офлайн)
        val last = lastCheckMs()
        if (last > 0) {
            val days = (nowMs() - last) / 86_400_000L
            if (days > MAX_OFFLINE_DAYS) return State.STALE
        }
        // 3) Есть более новая сборка — мягкое уведомление
        val latest = knownLatestBuild()
        if (latest > currentBuild) return State.UPDATE_NEEDED
        return State.OK
    }

    /** Обновить состояние после сетевого ответа. */
    fun onServerInfo(info: Info, currentVersion: String, currentBuild: Int): State {
        remember(info)
        if (info.minSupported.isNotBlank() &&
            compareVersions(currentVersion, info.minSupported) < 0
        ) return State.FORCED
        if (info.latestBuild > currentBuild) return State.UPDATE_NEEDED
        return State.OK
    }
}

// nowMs() объявлен в ChartCache.kt (commonMain) и реализован
// в TimeAndroid.kt — не дублируем.
