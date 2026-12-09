package app.lavina.greta.data

/**
 * Установка обновления — платформенная часть.
 *
 * В commonMain объявляем только контракт: скачать, проверить
 * целостность и подпись, отдать файл системному установщику.
 * Реализация — в androidMain (UpdateInstallerAndroid.kt).
 *
 * Такой разрыв нужен, потому что APK и проверка сертификатов —
 * понятия только Android.
 */
expect object Updater {

    /** Может ли приложение ставить APK (разрешение «неизвестные источники»). */
    fun canInstall(): Boolean

    /** Открыть настройки, где пользователь даёт разрешение на установку. */
    fun openInstallSettings()

    /**
     * Сохранить скачанный APK во внутренний кэш.
     * Возвращает путь к файлу либо null при ошибке записи.
     */
    fun saveApk(bytes: ByteArray): String?

    /** Проверка SHA-256 файла. */
    fun verifySha256(path: String, expected: String): Boolean

    /**
     * Проверка, что APK подписан тем же сертификатом,
     * что и установленное приложение.
     */
    fun verifySignature(path: String): Boolean

    /** Проверить пакет/версию в APK и запустить системный установщик. */
    fun launchInstaller(path: String): Boolean

    /** Удалить скачанный файл. */
    fun deleteApk(path: String)
}
