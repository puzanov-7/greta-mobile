package app.lavina.greta.data
import app.lavina.greta.util.fmt

import io.ktor.client.call.body
import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Информация о последней версии приложения с сервера.
 *
 * Сервер отдаёт /api/mobile/version — ту же запись, что видит
 * админка в разделе «Обновления». Поля:
 *   latest_version / latest_build — что вышло;
 *   apk_url       — прямая ссылка на APK (GitHub Releases);
 *   apk_size      — байт (показываем пользователю);
 *   apk_sha256    — контрольная сумма (проверяем после скачивания);
 *   changelog     — что нового.
 */
@Serializable
data class VersionInfo(
    @SerialName("latest_version") val latestVersion: String = "",
    @SerialName("latest_build") val latestBuild: Int = 0,
    @SerialName("apk_url") val apkUrl: String = "",
    @SerialName("apk_size") val apkSize: Long = 0,
    @SerialName("apk_sha256") val apkSha256: String = "",
    @SerialName("changelog") val changelog: String = "",
)

/**
 * Проверка обновлений. Вызывается при старте приложения и далее
 * раз в 6 часов, пока приложение открыто.
 *
 * ВАЖНО: сверяем И build (номер сборки), И version. По одной строке
 * версии нельзя: "3.6.10" лексикографически меньше "3.6.9".
 */
class UpdateChecker(private val api: GretaApi) {

    /** Запрашивает версию с сервера. null — если сети нет (не ошибка). */
    suspend fun fetch(): VersionInfo? = runCatching {
        // #E-325: КАНАЛ ОБНОВЛЕНИЯ. EN-сборка (флейвор directEn,
        // BuildFlags.forceEn) запрашивает свои данные (GRETA-EN.apk и
        // EN-контрольную сумму), RU — свои (GRETA.apk). Иначе EN-версия
        // качала RU-APK и падала с «Контрольная сумма не совпала».
        val _channel = if (app.lavina.greta.BuildFlags.forceEn) "en" else "ru"
        val text = api.httpClient
            .get("${api.baseUrl}/api/mobile/version?channel=$_channel") {
                if (api.token.isNotEmpty()) header("Authorization", "Bearer ${api.token}")
            }
            .bodyAsText()
        val v = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(VersionInfo.serializer(), text)
        if (v.latestBuild == 0 && v.latestVersion.isBlank()) null else v
    }.getOrNull()

    /** Есть ли обновление относительно текущей сборки. */
    fun isNewer(info: VersionInfo, currentBuild: Int): Boolean =
        info.latestBuild > currentBuild

    /**
     * Скачивает APK по ссылке из ответа сервера.
     *
     * БЕЗОПАСНОСТЬ:
     *   • качаем ТОЛЬКО https (иначе отказ);
     *   • сохраняем во временный файл, вызывающий сам проверяет
     *     SHA-256 и подпись (см. UpdateInstaller);
     *   • ограничение размера — защита от «бомбы» (сервер,
     *     отдающий гигабайты, чтобы забить память телефона).
     */
    suspend fun downloadApk(
        info: VersionInfo,
        maxBytes: Long = 64L * 1024 * 1024,
    ): ByteArray? = runCatching {
        if (!info.apkUrl.startsWith("https://", ignoreCase = true)) return null
        val bytes = api.httpClient
            .get(info.apkUrl) { }
            .body<ByteArray>()
        if (bytes.isEmpty() || bytes.size > maxBytes) null else bytes
    }.getOrNull()

    /** Человекочитаемый размер APK. */
    fun prettySize(bytes: Long): String = when {
        bytes >= 1_048_576 -> fmt(app.lavina.greta.i18n.L.t("%.1f МБ"), bytes / 1_048_576.0)
        bytes >= 1024 -> fmt(app.lavina.greta.i18n.L.t("%d КБ"), bytes / 1024)
        else -> app.lavina.greta.i18n.L.t("$bytes Б")
    }
}
