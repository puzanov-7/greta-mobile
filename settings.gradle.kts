rootProject.name = "greta-kmp"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // RuStore Billing SDK (11.12.2026)
        // Аналог Google Play Billing для РФ-разработчиков.
        maven { url = uri("https://artifactory.rustore.ru/artifactory/public") }
    }
}

include(":composeApp")
