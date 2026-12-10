import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("com.android.application")
    id("org.jetbrains.compose")
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    // ── WASM JS (10.12.2026) ────────────────────────────────
    // Запуск того же Compose UI в браузере — для отладки без
    // эмулятора/десктопа. Тот же commonMain-код.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        moduleName = "composeApp"
        browser {
            commonWebpackConfig {
                outputFileName = "composeApp.js"
            }
        }
        binaries.executable()
    }

    // ── JVM DESKTOP (10.12.2026) ─────────────────────────────
    // Для локального просмотра UI без эмулятора: у сервера нет
    // KVM, Android-эмулятор не запускается. Desktop-таргет
    // запускается на обычной JVM и показывает тот же Compose UI.
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.materialIconsExtended)
                implementation(compose.ui)
                implementation(compose.components.resources)

                // HTTP + JSON: без сторонних SDK, только официальные
                // библиотеки Kotlin (Ktor + kotlinx.serialization).
                implementation("io.ktor:ktor-client-core:3.0.3")
                implementation("io.ktor:ktor-client-content-negotiation:3.0.3")
                implementation("io.ktor:ktor-client-websockets:3.0.3")
                implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.3")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
            }
        }
        val androidMain by getting {
            dependencies {
                implementation("io.ktor:ktor-client-okhttp:3.0.3")
                implementation("androidx.activity:activity-compose:1.9.3")
                implementation("androidx.core:core-ktx:1.13.1")
            }
        }
        val wasmJsMain by getting {
            dependencies {
                implementation("io.ktor:ktor-client-js:3.0.3")
            }
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("io.ktor:ktor-client-cio:3.0.3")
            }
        }
    }
}

android {
    namespace = "app.lavina.greta"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "app.lavina.greta"
        minSdk = 24
        targetSdk = 35
        versionCode = 41
        versionName = "3.19.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    // Подпись release: собственный keystore KVANTT LLC.
    //
    // ПАРОЛИ НЕ ХРАНЯТСЯ В ИСХОДНИКАХ. Берём из переменных окружения
    // или из ~/.gradle/gradle.properties (вне репозитория):
    //   GRETA_KEYSTORE      — путь к .jks
    //   GRETA_STORE_PASSWORD
    //   GRETA_KEY_ALIAS     — по умолчанию "greta"
    //   GRETA_KEY_PASSWORD
    //
    // Если переменные не заданы — release собирается, но без подписи
    // (только для локальной проверки; в публикацию такой APK не идёт).
    val ksPath = System.getenv("GRETA_KEYSTORE")
        ?: (project.findProperty("greta.keystore") as String?)
        ?: "../keystore/greta.jks"
    val ksPass = System.getenv("GRETA_STORE_PASSWORD")
        ?: (project.findProperty("greta.storePassword") as String?)
        ?: ""
    val ksAlias = System.getenv("GRETA_KEY_ALIAS")
        ?: (project.findProperty("greta.keyAlias") as String?)
        ?: "greta"
    val ksKeyPass = System.getenv("GRETA_KEY_PASSWORD")
        ?: (project.findProperty("greta.keyPassword") as String?)
        ?: ksPass

    signingConfigs {
        if (ksPass.isNotEmpty()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // R8: выкидываем неиспользуемый код Compose/Ktor.
            // Без этого classes.dex = 32 МБ и APK 13 МБ;
            // с минификацией — примерно вдвое меньше.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}


// ── DESKTOP APPLICATION (локальный просмотр UI) ────────────
compose.desktop {
    application {
        mainClass = "app.lavina.greta.MainKt"
    }
}
