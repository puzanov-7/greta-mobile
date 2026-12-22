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
    // ── ЭКРАН ПРОМОКОДА (12.12.2026) ────────────────────────
    var showPromoScreen by remember { mutableStateOf(false) }
    var showOferta by remember { mutableStateOf(false) }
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

    // ── WEBSOCKET PUSH (10.12.2026) ────────────────────────
    // БАГ: PushClient импортирован, но НЕ запускался.
    //   → админка: «Push: онлайн 0, подписок 0»
    //   → уведомления о пробоях не приходили.
    //
    // Запускаем после успешного guest(), когда есть токен.
    val pushClient = remember {
        app.lavina.greta.data.PushClient(
            baseUrl = "https://gsign.duckdns.org",
            scope = scope,
        )
    }
    DisposableEffect(Unit) {
        onDispose { pushClient.stop() }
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
            // Подписываемся на оба актива — push живёт всё время.
            runCatching {
                pushClient.start(
                    token = g.token,
                    symbols = listOf("BTCUSDT", "XAUUSDT"),
                )
                app.lavina.greta.data.GretaLog.info(app.lavina.greta.i18n.L.t("push: запущен (WS)"))
            }
            // #E-270: ФОНОВЫЕ УВЕДОМЛЕНИЯ О ПРОБОЕ (WorkManager).
            // Запускаем, если включены в Аккаунте (по умолчанию — да).
            runCatching {
                app.lavina.greta.notify.ensureBreakoutNotifyWorker(
                    token = g.token,
                    enabled = app.lavina.greta.notify.breakoutNotifyEnabled(),
                )
                app.lavina.greta.data.GretaLog.info("notify worker: ok")
            }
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

    // ── ЭКРАН ПРОМОКОДА (12.12.2026) ────────────────────────
    // Пользователь купил токены в ВК/ОК/на сайте → получил
    // промокод → вводит здесь → токены начисляются.
    if (showPromoScreen) {
        app.lavina.greta.ui.screens.PromoCodeScreen(
            api = api,
            balance = wallet?.balance ?: 0L,
            onBalance = { newBal ->
                wallet = wallet?.copy(balance = newBal)
                scope.launch { api.wallet()?.let { wallet = it; TokenGate.update(it.balance) } }
            },
            onBack = { showPromoScreen = false },
            onSuccess = {
                showPromoScreen = false
            },
        )
        return
    }

    // ── ДИАЛОГ ПОКУПКИ ТОКЕНОВ ──────────────────────────────
    // ── ЭКРАН ПОКУПКИ ТОКЕНОВ (10.12.2026) ──────────────────
    // ── ЭКРАН ПОКУПКИ ТОКЕНОВ ─────────────────────────────
    // Play-версия: покупки цифровых товаров запрещены вне
    // Google Play Billing → показываем справку, а не покупку.
    if (showBuyDialog && app.lavina.greta.BuildFlags.tokenPurchaseEnabled) {
        if (showOferta) {
            app.lavina.greta.ui.screens.OfertaScreen(
                onBack = { showOferta = false },
            )
            return
        }
        app.lavina.greta.ui.screens.BuyTokensScreen(
            api = api,
            deviceHash = deviceHash,
            deviceInfo = deviceModel,
            balance = wallet?.balance ?: 0L,
            onBalance = { newBal ->
                wallet = wallet?.copy(balance = newBal)
                scope.launch { api.wallet()?.let { wallet = it; TokenGate.update(it.balance) } }
            },
            onBack = { showBuyDialog = false },
            onOpenOferta = { showOferta = true },
        )
        return
    }

    // Play-версия: покупка токенов отключена (требование Google Play)
    if (showBuyDialog && !app.lavina.greta.BuildFlags.tokenPurchaseEnabled) {
        app.lavina.greta.ui.screens.PurchaseUnavailableScreen(
            onBack = { showBuyDialog = false },
        )
        return
    }

    // ── ДИАЛОГ ОБНОВЛЕНИЯ ───────────────────────────────────
    // Кнопка «Обновить» — не «Скачать». По нажатию приложение
    // САМО скачивает APK, проверяет SHA-256 и ПОДПИСЬ, затем
    // передаёт файл системному установщику. Браузер не
    // открывается — это исключает подмену ссылки и фишинг.
    // ── ДИАЛОГ ОБНОВЛЕНИЯ ───────────────────────────────────
    // Play-версия: обновление через магазин, не через APK.
    if (app.lavina.greta.BuildFlags.selfUpdateEnabled) updateInfo?.let { info ->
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
                            updError = app.lavina.greta.i18n.L.t("Установка недоступна"); updStage = -1
                            return@TextButton
                        }
                        // Разрешение на установку из этого источника
                        if (!Updater.canInstall()) {
                            Updater.openInstallSettings()
                            updError = app.lavina.greta.i18n.L.t("Разрешите установку приложений из ГРЭТА и нажмите «Обновить» снова")
                            updStage = -1
                            return@TextButton
                        }
                        updStage = 1
                        updError = ""
                        scope.launch {
                            // 1) скачивание (только HTTPS)
                            val bytes = updater.downloadApk(info)
                            if (bytes == null || bytes.isEmpty()) {
                                updError = app.lavina.greta.i18n.L.t("Не удалось скачать обновление"); updStage = -1
                                return@launch
                            }
                            updStage = 2
                            // 2) сохранение во внутренний кэш
                            val apkPath = Updater.saveApk(bytes)
                            if (apkPath == null) {
                                updError = app.lavina.greta.i18n.L.t("Не удалось сохранить файл"); updStage = -1
                                return@launch
                            }
                            // 3) проверка целостности
                            if (!Updater.verifySha256(apkPath, info.apkSha256)) {
                                Updater.deleteApk(apkPath)
                                updError = app.lavina.greta.i18n.L.t("Контрольная сумма не совпала — обновление отклонено")
                                updStage = -1
                                return@launch
                            }
                            // 4) проверка подписи (тот же сертификат)
                            if (!Updater.verifySignature(apkPath)) {
                                Updater.deleteApk(apkPath)
                                updError = app.lavina.greta.i18n.L.t("Подпись не совпадает — установка заблокирована")
                                updStage = -1
                                return@launch
                            }
                            // 5) запуск системного установщика
                            updStage = 3
                            val ok = Updater.launchInstaller(apkPath)
                            if (!ok) {
                                updError = app.lavina.greta.i18n.L.t("Не удалось запустить установку"); updStage = -1
                            } else {
                                updateInfo = null; updStage = 0
                            }
                        }
                    }) { Text(app.lavina.greta.i18n.L.t("Обновить"), color = GretaColors.accent) }

                    1 -> TextButton(onClick = {}) {
                        Text(app.lavina.greta.i18n.L.t("Скачивание…"), color = GretaColors.textDim)
                    }
                    2 -> TextButton(onClick = {}) {
                        Text(app.lavina.greta.i18n.L.t("Проверка подписи…"), color = GretaColors.textDim)
                    }
                    3 -> TextButton(onClick = {}) {
                        Text(app.lavina.greta.i18n.L.t("Установка…"), color = GretaColors.textDim)
                    }
                    else -> TextButton(onClick = {
                        updateInfo = null; updError = ""; updStage = 0
                    }) { Text(app.lavina.greta.i18n.L.t("Закрыть"), color = GretaColors.textDim) }
                }
            },
            dismissButton = {
                if (updStage == 0) {
                    TextButton(onClick = { updateInfo = null }) {
                        Text(app.lavina.greta.i18n.L.t("Позже"), color = GretaColors.textDim)
                    }
                }
            },
            title = { Text(app.lavina.greta.i18n.L.t("Доступно обновление"), color = GretaColors.text) },
            text = {
                Column {
                    Text(
                        app.lavina.greta.i18n.L.t("Версия ${info.latestVersion} (сборка ${info.latestBuild})"),
                        color = GretaColors.text, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("Размер: ${updater.prettySize(info.apkSize)}"),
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
                        tabAccess = tabAccess,
                        // Экран блокировки → переход в Токены
                        onOpenTokens = { current = null; tab = AppTab.Tokens },
                    )
                } else {
                    // Главный уровень: вкладки + BottomNav
                    Column(Modifier.fillMaxSize()) {
                        // #E-270: МИГАЮЩЕЕ ПРЕДУПРЕЖДЕНИЕ О ТОКЕНАХ — было
                        // «мертво» (TokenGateBanner импортирован, но не
                        // отрисован → пользователь не понимал, почему
                        // вкладки пустые). Теперь сверху, на всех экранах.
                        if (tokenBlocked) {
                            TokenGateBanner(
                                onTopUpClick = { tab = AppTab.Tokens },
                            )
                        } else if (tokenBalance != null && (tokenBalance ?: 0L) < TokenGate.LOW_THRESHOLD) {
                            LowTokensHint(balance = tokenBalance ?: 0L)
                        }
                        Box(Modifier.weight(1f)) {
                            when (tab) {
                                AppTab.Home -> HomeScreen(
                                    api = api,
                                    wallet = wallet,
                                    onOpenAsset = { current = it },
                                )
                                AppTab.Tokens -> TokensScreen(
                                    api = api, wallet = wallet,
                                    tabAccess = tabAccess,
                                    onTabAccess = { ta ->
                                        accMarket = ta.market
                                        accSentiment = ta.sentiment
                                        accDigest = ta.digest
                                    },
                                    onBuyClick = {
                                        // Play-версия → справка, direct → покупка
                                        showBuyDialog = true
                                    },
                                    onPromoClick = { showPromoScreen = true },
                                )
                                AppTab.Account -> AccountScreen(
                                    wallet = wallet,
                                    guestName = guestName,
                                    guestNumber = guestNumber,
                                    deviceModel = deviceModel,
                                    appVersion = currentVersionName(),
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
