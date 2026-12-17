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
        // RuStore Billing SDK (17.12.2026: Maven переехал на nexus-external)
        // Аналог Google Play Billing для РФ-разработчиков.
        // Старый artifactory.rustore.ru не резолвится; рабочий —
        // nexus-external.rustore.ru/repository/maven-rustore-exposed.
        maven { url = uri("https://nexus-external.rustore.ru/repository/maven-rustore-exposed") }
    }
}

include(":composeApp")
