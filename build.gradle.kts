plugins {
    // Версии выбраны под кеш окружения (AGP 8.7.0 и Kotlin 2.1.10
    // уже скачаны Flutter-сборкой) — меньше сетевых загрузок.
    kotlin("multiplatform") version "2.1.10" apply false
    kotlin("plugin.compose") version "2.1.10" apply false
    kotlin("plugin.serialization") version "2.1.10" apply false
    id("com.android.application") version "8.7.0" apply false
    id("org.jetbrains.compose") version "1.8.2" apply false
}
