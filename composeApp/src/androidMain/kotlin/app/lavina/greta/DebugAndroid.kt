package app.lavina.greta

actual fun isDebugBuild(): Boolean = BuildConfig.DEBUG


/** Номер сборки из BuildConfig (единый источник правды). */
actual fun currentBuildNumber(): Int = BuildConfig.VERSION_CODE

/** Версия приложения из BuildConfig. */
actual fun currentVersionName(): String = BuildConfig.VERSION_NAME
