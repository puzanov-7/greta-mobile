package app.lavina.greta

// Версия из Gradle-генерации (12.12.2026).
actual fun isDebugBuild(): Boolean = true
actual fun currentBuildNumber(): Int = AppVersion.CODE
actual fun currentVersionName(): String = AppVersion.NAME
actual fun platformCanInstallApk(): Boolean = false
