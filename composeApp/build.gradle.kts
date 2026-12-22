import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("com.android.application")
    id("org.jetbrains.compose")
}

// ДИНАМИЧЕСКАЯ ВЕРСИЯ (15.12.2026)
val appVersionName = "3.19.20"
val appVersionCode = 59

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
                // #E-270: WorkManager — фоновые push-уведомления о пробое
                implementation("androidx.work:work-runtime-ktx:2.9.1")
                // In-App Review API (Google Play) — 11.12.2026
                implementation("com.google.android.play:review:2.0.2")
                implementation("com.google.android.play:review-ktx:2.0.1")
                // RuStore Billing SDK подключается ТОЛЬКО в flavour "rustore"
                // (см. dependencies за пределами kotlin { } — блок
                // "rustoreImplementation"). В base-сборке (direct/play) и
                // на GitHub SDK нет — лёгкий APK для прямой установки.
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
        versionCode = appVersionCode
        versionName = appVersionName
        // BuildConfig-константы для различия сборок (11.12.2026)
        buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")
        buildConfigField("boolean", "TOKEN_PURCHASE_ENABLED", "true")
        // #E-323: английская сборка (флейвор directEn) — флаг перевода UI
        buildConfigField("boolean", "FORCE_EN", "false")
    }

    // ═══ ДВЕ СБОРКИ (11.12.2026) ═══════════════════════════
    //   direct — APK с GitHub/сайта: автообновление + покупки
    //   play   — для магазинов: БЕЗ REQUEST_INSTALL_PACKAGES
    //            (Google Play запрещает этот permission),
    //            БЕЗ покупок вне Play Billing
    flavorDimensions += "distribution"
    productFlavors {
        create("direct") {
            dimension = "distribution"
            // applicationId остаётся app.lavina.greta
            versionNameSuffix = ""
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")
            buildConfigField("boolean", "TOKEN_PURCHASE_ENABLED", "true")
            // Провайдер платежей: rustore | external | none
            // GitHub/прямая установка: RuStore SDK НЕ в сборке.
            // Платежи — через внешнего провайдера (ExternalPaymentGateway).
            buildConfigField("String", "PAYMENT_PROVIDER", "\"external\"")
            // RuStore Pay (17.12.2026): console app id + deeplink-схема
            // (deeplinkScheme обязателен для возврата из СБП/SberPay).
            // Console ID — строка из консоли RuStore (НЕ applicationId).
            buildConfigField("String", "RUSTORE_CONSOLE_APP_ID", "\"app.lavina.greta\"")
            buildConfigField("String", "RUSTORE_PAY_SCHEME", "\"greta\"")
        }
        // #E-323: АНГЛИЙСКАЯ ВЕРСИЯ для GitHub (отдельное приложение `.en`).
        create("directEn") {
            dimension = "distribution"
            applicationIdSuffix = ".en"
            versionNameSuffix = "-en"
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")
            buildConfigField("boolean", "TOKEN_PURCHASE_ENABLED", "true")
            buildConfigField("boolean", "FORCE_EN", "true")
            buildConfigField("String", "PAYMENT_PROVIDER", "\"external\"")
            buildConfigField("String", "RUSTORE_CONSOLE_APP_ID", "\"app.lavina.greta\"")
            buildConfigField("String", "RUSTORE_PAY_SCHEME", "\"greta\"")
        }
        create("rustore") {
            dimension = "distribution"
            versionNameSuffix = ""
            // RuStore: БЕЗ self-update (магазин сам обновляет),
            // платежи — RuStore Billing.
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "false")
            buildConfigField("boolean", "TOKEN_PURCHASE_ENABLED", "true")
            buildConfigField("String", "PAYMENT_PROVIDER", "\"rustore\"")
            buildConfigField("String", "RUSTORE_CONSOLE_APP_ID", "\"app.lavina.greta\"")
            buildConfigField("String", "RUSTORE_PAY_SCHEME", "\"greta\"")
        }
        create("play") {
            dimension = "distribution"
            // ВАЖНО: НЕ меняем applicationId — иначе это будет
            // другое приложение в магазине.
            versionNameSuffix = ""
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "false")
            buildConfigField("boolean", "TOKEN_PURCHASE_ENABLED", "false")
            buildConfigField("String", "PAYMENT_PROVIDER", "\"none\"")
        }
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



// ── ГЕНЕРАЦИЯ ВЕРСИИ ДЛЯ ВСЕХ ТАРГЕТОВ (12.12.2026) ───────────
// Desktop и WASM не имеют BuildConfig — версия была захардкожена
// как "3.17.0". Теперь Gradle генерирует Version.kt при сборке.
val genVersionDir = layout.buildDirectory.dir("generated/version/commonMain")
val generateVersionTask = tasks.register("generateVersionFile") {
    val dir = genVersionDir.get().asFile
    // ФИКС 15.12.2026: версия бралась из ЗАХАРДКОЖЕННЫХ "3.19.6"/45 —
    // desktop/wasm показывали старую версию (3.19.6, build 45) и
    // неверно определяли обновление. Теперь единый источник —
    // android.defaultConfig (versionName/versionCode), тот же, что в APK.
    val vName = appVersionName
    val vCode = appVersionCode
    outputs.dir(dir)
    doLast {
        dir.mkdirs()
        dir.resolve("Version.kt").writeText(
            """
            |// AUTO-GENERATED by Gradle. Do not edit.
            |package app.lavina.greta
            |
            |internal object AppVersion {
            |    const val NAME: String = "$vName"
            |    const val CODE: Int = $vCode
            |}
            """.trimMargin()
        )
    }
}

kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(genVersionDir)
tasks.named("compileKotlinDesktop") { dependsOn(generateVersionTask) }
tasks.matching { it.name.startsWith("compileKotlin") && it.name.contains("Wasm") }
    .configureEach { dependsOn(generateVersionTask) }


// ── DESKTOP APPLICATION (локальный просмотр UI) ────────────
compose.desktop {
    application {
        mainClass = "app.lavina.greta.MainKt"
        // ── ЛОКАЛЬНЫЙ ЗАПУСК (12.12.2026) ────────────────────
        // В WSL2 /home/lavina не доступен для записи (AppArmor),
        // Skiko не может распаковать нативную библиотеку.
        // Указываем временную директорию внутри проекта.
        jvmArgs += listOf(
            "-Djava.io.tmpdir=" + project.projectDir.resolve(".tmp-skiko").absolutePath,
            "-Duser.home=" + project.projectDir.resolve(".tmp-skiko").absolutePath,
        )
    }
}

// ── RuStore Billing SDK — ТОЛЬКО для flavour rustore ─────────
// GitHub-сборка (direct): SDK нет → лёгкий APK для QR/прямой установки.
// RuStore-сборка (rustore): SDK есть, оплата RuStore Billing.
dependencies {
    "rustoreImplementation"("ru.rustore.sdk:billingclient:8.0.0")
}
