package app.lavina.greta.data

/**
 * Desktop-заглушка Updater.
 * Установка APK на JVM невозможна — все методы безопасны.
 */
actual object Updater {
    actual fun canInstall(): Boolean = false
    actual fun openInstallSettings() {}
    actual fun saveApk(bytes: ByteArray): String? = null
    actual fun verifySha256(path: String, expected: String): Boolean = false
    actual fun verifySignature(path: String): Boolean = false
    actual fun launchInstaller(path: String): Boolean = false
    actual fun deleteApk(path: String) {}
}
