package app.lavina.greta.data

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/**
 * Телеметрия приложения — обратная связь серверу.
 *
 * Приложение не только читает данные, но и сообщает:
 *   • старт/остановку (версия, устройство, debug-сборка);
 *   • открытия вкладок и загрузки графиков;
 *   • сколько токенов потратило само;
 *   • отладочные сообщения (только в debug-сборке).
 *
 * Всё уходит на /api/mobile/app/... В админке это блок
 * «Контроль приложений».
 */
class Telemetry(
    private val api: GretaApi,
    private val appVersion: String = "3.0.0",
    private val build: Int = 1,
    private val isDebug: Boolean = true,
) {
    private var sessionId: Long = 0

    /** Отправить старт сессии. */
    suspend fun startSession(platform: String, deviceModel: String, osVersion: String) {
        val r = api.appSession(
            event = "start",
            version = appVersion,
            build = build,
            platform = platform,
            deviceModel = deviceModel,
            osVersion = osVersion,
            isDebug = isDebug,
        )
        sessionId = r
        log("info", "App", app.lavina.greta.i18n.L.t("сессия $sessionId запущена ($appVersion/$build)"))
    }

    /** Сердцебиение — раз в минуту, чтобы админка видела «онлайн». */
    suspend fun heartbeat() {
        if (sessionId == 0L) return
        api.appSession(
            event = "heartbeat",
            version = appVersion,
            build = build,
            platform = "android",
            deviceModel = "",
            osVersion = "",
            isDebug = isDebug,
        )
    }

    /** Событие: открыл вкладку, загрузил график и т. п. */
    suspend fun event(kind: String, symbol: String = "", payload: String = "") {
        api.appEvent(sessionId, kind, symbol, payload)
    }

    /** Расход токенов приложением. */
    suspend fun usage(action: String, tokens: Int, calls: Int = 1) {
        api.appUsage(action, tokens, calls)
    }

    /** Отладочное сообщение (только debug). */
    suspend fun log(level: String, tag: String, message: String) {
        log(level, tag, message, debug = isDebug)
    }

    suspend fun log(level: String, tag: String, message: String, debug: Boolean) {
        api.appDebug(sessionId, level, tag, message)
    }
}
