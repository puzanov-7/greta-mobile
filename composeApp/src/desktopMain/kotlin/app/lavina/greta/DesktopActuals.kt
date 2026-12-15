package app.lavina.greta

// ── actual для desktop: пакет app.lavina.greta ─────────────
// Версия берётся из Gradle-генерации (12.12.2026), а не захардкожена.

actual fun isDebugBuild(): Boolean = true
actual fun currentBuildNumber(): Int = AppVersion.CODE
actual fun currentVersionName(): String = AppVersion.NAME
actual fun platformCanInstallApk(): Boolean = false
