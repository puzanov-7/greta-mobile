package app.lavina.greta

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.*
import app.lavina.greta.data.TokenGate
import app.lavina.greta.data.VersionGate
import app.lavina.greta.ui.components.TokenGateBanner
import app.lavina.greta.ui.components.LowTokensHint
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import app.lavina.greta.core.Legal
import app.lavina.greta.data.GretaApi
import app.lavina.greta.data.Telemetry
import app.lavina.greta.data.GretaLog
import app.lavina.greta.data.SyncClient
import app.lavina.greta.data.WalletInfo
import app.lavina.greta.data.UpdateChecker
import app.lavina.greta.data.VersionInfo
import app.lavina.greta.data.Updater
import app.lavina.greta.ui.screens.AssetScreen
import app.lavina.greta.ui.screens.TokensScreen
import app.lavina.greta.ui.screens.SingularityScreen
import app.lavina.greta.ui.screens.AccountScreen
import app.lavina.greta.ui.components.AppTab
import app.lavina.greta.ui.components.TabAccess
import app.lavina.greta.ui.components.BottomNav
import app.lavina.greta.ui.screens.HomeScreen
import app.lavina.greta.ui.theme.GretaColors
import app.lavina.greta.ui.theme.GretaTheme

/**
 * Корневой экран приложения.
 *
 * Две навигационные точки без сторонних библиотек:
 *   • Home  — список активов;
 *   • Asset — три вкладки выбранного актива.
 *
 * Навигация «актив → назад» возвращает к вкладкам Токены/Аккаунт,
 * потому что BottomNav всегда виден на главном уровне.
 */
@Composable
fun App(
    api: GretaApi,
    deviceHash: String,
    deviceModel: String,
) {
    val isDebugBuild = remember { isDebugBuild() }
    remember { GretaLog.debugEnabled = isDebugBuild; true }

    val telemetry = remember {
        // ── ВЕРСИЯ ИЗ СБОРКИ (09.12.2026) ─────────────────────
        // Раньше было захардкожено "3.14.0"/30 — админка видела
        // неверную версию. Теперь BuildConfig.VERSION_NAME/CODE.
        Telemetry(
            api,
            appVersion = currentVersionName(),
            build = currentBuildNumber(),
            isDebug = isDebugBuild,
        )
    }
    var wallet by remember { mutableStateOf<WalletInfo?>(null) }
    // ── ГЕЙТЫ (09.12.2026) ──────────────────────────────────
    val tokenBlocked by TokenGate.blocked.collectAsState()
    val tokenBalance by TokenGate.balance.collectAsState()
    val tokenReason by TokenGate.reason.collectAsState()
    var current by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf(AppTab.Home) }
    // Доступ к вкладкам актива (сохраняется между запусками).
    var accMarket by rememberSaveable { mutableStateOf(true) }
    var accSentiment by rememberSaveable { mutableStateOf(true) }
    var accDigest by rememberSaveable { mutableStateOf(true) }
    val tabAccess = TabAccess(
        market = accMarket, sentiment = accSentiment, digest = accDigest,
    )
    var guestName by remember { mutableStateOf("") }
    var guestNumber by remember { mutableStateOf(0L) }
    var ready by remember { mutableStateOf(false) }
    // ── Диалог покупки токенов (условия + невозврат) ────────
    var showBuyDialog by remember { mutableStateOf(false) }
    // ── АВТООБНОВЛЕНИЕ ──────────────────────────────────────
    // При старте спрашиваем /api/mobile/version. Если вышла
    // сборка новее текущей — показываем диалог с кнопкой
    // скачивания APK (браузер). Проверяем раз в 6 часов.
    var updateInfo by remember { mutableStateOf<VersionInfo?>(null) }
    val updater = remember { UpdateChecker(api) }
    // Состояние процесса обновления:
    //   0 — простаивает, 1 — качаем, 2 — проверяем, 3 — ставим, -1 — ошибка
    var updStage by remember { mutableIntStateOf(0) }
    var updError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        // Не блокируем запуск: проверка идёт параллельно с guest().
        runCatching {
            val v = updater.fetch()
            if (v != null && updater.isNewer(v, currentBuildNumber())) updateInfo = v
        }
    }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(6 * 3600 * 1000L)
            runCatching {
                val v = updater.fetch()
                if (v != null && updater.isNewer(v, currentBuildNumber())) updateInfo = v
            }
        }
    }

    LaunchedEffect(Unit) {
        val g = api.guest(deviceHash, deviceModel)
        if (g != null && g.ok && g.token.isNotEmpty()) {
            api.setToken(g.token)
            wallet = g.wallet
            g.wallet?.let { TokenGate.update(it.balance) }
            guestName = g.guestName
            guestNumber = g.guestNumber
            ready = true
            telemetry.startSession(
                platform = "android",
                deviceModel = deviceModel,
                osVersion = "Android",
            )
            // Первичная синхронизация — сразу после входа.
            // Дальше она повторяется в цикле ниже (каждые 5 минут).
        } else {
            ready = true
        }
    }

    // ── ПОСТОЯННАЯ СИНХРОНИЗАЦИЯ ─────────────────────────────
    // Требование: обмен данными приложение↔сервер должен идти
    // непрерывно, пока приложение открыто.
    //
    // Каждые 5 минут:
    //   1) спрашиваем /sync/status — что нужно серверу;
    //   2) если его источники молчат — отправляем свечи/новости;
    //   3) сервер всё равно проверит сам (guard) и отклонит
    //      лишнее, так что дубликатов не будет.
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        val sync = SyncClient(api, api.httpClient)
        while (true) {
            runCatching {
                val res = sync.fullSync()
                if (res.candles > 0 || res.news > 0) {
                    GretaLog.info("sync: candles=${res.candles} news=${res.news}")
                }
            }
            kotlinx.coroutines.delay(5 * 60 * 1000L)
        }
    }

    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000)
            api.wallet()?.let { wallet = it; TokenGate.update(it.balance) }
            telemetry.heartbeat()
        }
    }

    // ── ДИАЛОГ ПОКУПКИ ТОКЕНОВ ──────────────────────────────
    if (showBuyDialog) {
        AlertDialog(
            onDismissRequest = { showBuyDialog = false },
            title = {
                Text("Покупка токенов",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                // ── ПРОКРУТКА (10.12.2026) ───────────────────
                // Заказчик: «информацию нельзя прокрутить,
                // текст обрезается». Теперь Column скроллится,
                // высота ограничена 60% экрана.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        "Оплата токенов",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GretaColors.text,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Скоро вы сможете оплатить токены прямо в приложении " +
                            "через Ozon. Пока токены начисляются вручную по запросу.",
                        fontSize = 12.sp,
                        color = GretaColors.textDim,
                        lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Как пополнить сейчас",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GretaColors.accent,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "1. Напишите на lk-kvant@yandex.ru\n" +
                            "2. Укажите ID устройства из раздела «Профиль»\n" +
                            "3. Укажите желаемое количество токенов\n" +
                            "4. Мы начислим их в течение рабочего дня",
                        fontSize = 11.sp,
                        color = GretaColors.text,
                        lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        Legal.TOKENS_TERMS,
                        fontSize = 10.sp, color = GretaColors.textDim,
                        lineHeight = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showBuyDialog = false }) {
                    Text("Понятно", color = GretaColors.accent)
                }
            },
        )
    }

    // ── ДИАЛОГ ОБНОВЛЕНИЯ ───────────────────────────────────
    // Кнопка «Обновить» — не «Скачать». По нажатию приложение
    // САМО скачивает APK, проверяет SHA-256 и ПОДПИСЬ, затем
    // передаёт файл системному установщику. Браузер не
    // открывается — это исключает подмену ссылки и фишинг.
    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = {
                if (updStage == 0 || updStage < 0) {
                    updateInfo = null; updError = ""; updStage = 0
                }
            },
            confirmButton = {
                when (updStage) {
                    0 -> TextButton(onClick = {
                        // Android-специфика вынесена в expect-функцию
                        // (10.12.2026): commonMain не должен зависеть
                        // от android.app.Activity — иначе desktop
                        // таргет не собирается.
                        if (!platformCanInstallApk()) {
                            updError = "Установка недоступна"; updStage = -1
                            return@TextButton
                        }
                        // Разрешение на установку из этого источника
                        if (!Updater.canInstall()) {
                            Updater.openInstallSettings()
                            updError = "Разрешите установку приложений из ГРЭТА и нажмите «Обновить» снова"
                            updStage = -1
                            return@TextButton
                        }
                        updStage = 1
                        updError = ""
                        scope.launch {
                            // 1) скачивание (только HTTPS)
                            val bytes = updater.downloadApk(info)
                            if (bytes == null || bytes.isEmpty()) {
                                updError = "Не удалось скачать обновление"; updStage = -1
                                return@launch
                            }
                            updStage = 2
                            // 2) сохранение во внутренний кэш
                            val apkPath = Updater.saveApk(bytes)
                            if (apkPath == null) {
                                updError = "Не удалось сохранить файл"; updStage = -1
                                return@launch
                            }
                            // 3) проверка целостности
                            if (!Updater.verifySha256(apkPath, info.apkSha256)) {
                                Updater.deleteApk(apkPath)
                                updError = "Контрольная сумма не совпала — обновление отклонено"
                                updStage = -1
                                return@launch
                            }
                            // 4) проверка подписи (тот же сертификат)
                            if (!Updater.verifySignature(apkPath)) {
                                Updater.deleteApk(apkPath)
                                updError = "Подпись не совпадает — установка заблокирована"
                                updStage = -1
                                return@launch
                            }
                            // 5) запуск системного установщика
                            updStage = 3
                            val ok = Updater.launchInstaller(apkPath)
                            if (!ok) {
                                updError = "Не удалось запустить установку"; updStage = -1
                            } else {
                                updateInfo = null; updStage = 0
                            }
                        }
                    }) { Text("Обновить", color = GretaColors.accent) }

                    1 -> TextButton(onClick = {}) {
                        Text("Скачивание…", color = GretaColors.textDim)
                    }
                    2 -> TextButton(onClick = {}) {
                        Text("Проверка подписи…", color = GretaColors.textDim)
                    }
                    3 -> TextButton(onClick = {}) {
                        Text("Установка…", color = GretaColors.textDim)
                    }
                    else -> TextButton(onClick = {
                        updateInfo = null; updError = ""; updStage = 0
                    }) { Text("Закрыть", color = GretaColors.textDim) }
                }
            },
            dismissButton = {
                if (updStage == 0) {
                    TextButton(onClick = { updateInfo = null }) {
                        Text("Позже", color = GretaColors.textDim)
                    }
                }
            },
            title = { Text("Доступно обновление", color = GretaColors.text) },
            text = {
                Column {
                    Text(
                        "Версия ${info.latestVersion} (сборка ${info.latestBuild})",
                        color = GretaColors.text, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Размер: ${updater.prettySize(info.apkSize)}",
                        color = GretaColors.textDim, fontSize = 11.sp,
                    )
                    if (info.changelog.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            info.changelog.take(400),
                            color = GretaColors.textDim, fontSize = 11.sp,
                        )
                    }
                    if (updError.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(updError, color = GretaColors.err, fontSize = 11.sp)
                    }
                    if (updStage == 1 || updStage == 2 || updStage == 3) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = GretaColors.accent,
                        )
                    }
                }
            },
            containerColor = GretaColors.surface,
        )
    }

    GretaTheme {
        Surface(color = GretaColors.bg, modifier = Modifier.fillMaxSize()) {
            // ── ПОЛНОЭКРАННЫЙ РЕЖИМ: контент под статус-баром и
            // навигационными кнопками, но с отступами, чтобы они
            // не накладывались. systemBarsPadding + imePadding.
            Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                if (!ready) {
                    Box(Modifier.fillMaxSize(),
                        contentAlignment = androidx.compose.ui.Alignment.Center) {
                        CircularProgressIndicator(
                            color = GretaColors.accent, strokeWidth = 2.5.dp)
                    }
                } else if (current != null) {
                    // Открыт актив — весь экран отдаём графику.
                    // Кнопка «назад» в шапке AssetScreen вернёт
                    // к вкладкам (current = null).
                    AssetScreen(
                        api = api,
                        symbol = current!!,
                        onBack = { current = null },
                        telemetry = telemetry,
                    )
                } else {
                    // Главный уровень: вкладки + BottomNav
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) {
                            when (tab) {
                                AppTab.Home -> HomeScreen(
                                    api = api,
                                    wallet = wallet,
                                    onOpenAsset = { current = it },
                                )
                                AppTab.Singularity -> SingularityScreen(api = api)
                                AppTab.Tokens -> TokensScreen(
                                    api = api, wallet = wallet,
                                    tabAccess = tabAccess,
                                    onTabAccess = { ta ->
                                        accMarket = ta.market
                                        accSentiment = ta.sentiment
                                        accDigest = ta.digest
                                    },
                                    onBuyClick = { showBuyDialog = true },
                                )
                                AppTab.Account -> AccountScreen(
                                    wallet = wallet,
                                    guestName = guestName,
                                    guestNumber = guestNumber,
                                    deviceModel = deviceModel,
                                    appVersion = "3.14.0",
                                )
                            }
                        }
                        BottomNav(current = tab, onSelect = { tab = it })
                    }
                }
            }
        }
    }
}

/** true в debug-сборке, false в release. */
expect fun isDebugBuild(): Boolean

/**
 * Номер текущей сборки (BuildConfig.VERSION_CODE).
 *
 * БАГ (09.12.2026): в App.kt было захардкожено `isNewer(v, 30)`,
 * а versionCode = 31 → проверка ВСЕГДА говорила «есть обновление»
 * → бесконечный цикл установки. Теперь номер берётся из сборки.
 */
expect fun currentBuildNumber(): Int

/** Текущая версия приложения (BuildConfig.VERSION_NAME). */
expect fun currentVersionName(): String

/** Можно ли устанавливать APK (Android) или это desktop. */
expect fun platformCanInstallApk(): Boolean
