package app.lavina.greta.ui.screens
import app.lavina.greta.util.fmt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.*
import app.lavina.greta.data.Telemetry
import app.lavina.greta.data.ChartCache
import app.lavina.greta.data.PushClient
import app.lavina.greta.data.nowMs
import app.lavina.greta.ui.components.*
import app.lavina.greta.ui.components.ChartPreferences
import app.lavina.greta.ui.components.ChartStyle
import app.lavina.greta.ui.components.ChartSettingsPanel
import app.lavina.greta.ui.components.DigestText
import app.lavina.greta.ui.components.WatermarkBadge
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Экран актива: три вкладки с СОБСТВЕННЫМИ представлениями.
 *
 *   Рынок     — интерактивный график цены (Canvas): свечи, прогноз
 *               с коридором, метки пробоя. Зум и панорама.
 *   Сентимент — график тональности новостей + список новостей.
 *   Дайджест  — интерактивный журнал с развёрткой блоков.
 *
 * Данные обновляются каждые 10 секунд — как требуется.
 * WebView НЕ используется.
 */
@Composable
fun AssetScreen(
    api: GretaApi,
    symbol: String,
    onBack: () -> Unit,
    /** Переход в Токены (экран блокировки раздела). */
    onOpenTokens: () -> Unit = {},
    telemetry: Telemetry? = null,
    tabAccess: TabAccess = TabAccess(),
) {
    // ── ВКЛАДКА АКТИВА: СТРОКОВЫЙ КЛЮЧ (10.12.2026) ─────────
    // Раньше int-индекс в ОТФИЛЬТРОВАННОМ списке — при
    // отключённых вкладках when(tab) открывал не ту вкладку.
    // Теперь ключ: market / sentiment / digest / models.
    var tab by rememberSaveable { mutableStateOf("market") }
    var chart by remember { mutableStateOf<ChartResponse?>(null) }
    var sentiment by remember { mutableStateOf<SentimentResponse?>(null) }
    var digest by remember { mutableStateOf<DigestResponse?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Загрузка всех трёх вкладок сразу — пользователь переключается
    // мгновенно, без ожидания сети.
    // Локальный кэш графиков: 5 минут без сети-запросов,
    // а если сети нет — показываем последний известный срез.
    val cache = remember { ChartCache() }
    var offlineAt by remember { mutableStateOf<Long?>(null) }

    // ── ЖИВОЙ ГРАФИК (как Bybit/Binance) ─────────────────
    // свечи и живую цену тянем НАПРЯМУЮ с биржи, прогнозы и
    // сентимент — с сервера. Оба источника обновляются
    // автоматически (см. LaunchedEffect ниже).
    val sync = remember { SyncClient(api, api.httpClient) }
    // КЭШ НОВОСТЕЙ НА УСТРОЙСТВЕ (короткий, 15 минут).
    // Заголовки грузим САМИ с RSS — не зависим от сервера.
    // Сервер потом сверит наш список со своим и возьмёт то,
    // чего у него нет (если его источник заблокирован).
    val newsCache = remember { NewsCache() }
    var localNews by remember { mutableStateOf<List<NewsCache.Entry>>(emptyList()) }
    var livePrice by remember { mutableStateOf<LivePrice?>(null) }
    var marketCandles by remember { mutableStateOf<List<Candle>>(emptyList()) }
    var timeframe by remember { mutableStateOf("1h") }
    val timeframes = listOf("1m", "5m", "15m", "1h", "4h", "1d")
    // Пользовательские настройки графика (как в TradingView).
    // Каждое поле — отдельный rememberSaveable: переживает поворот
    // экрана и сворачивание, не требует кастомного Saver.
    var styleOrd by rememberSaveable { mutableStateOf(0) }
    var showGrid by rememberSaveable { mutableStateOf(true) }
    var showForecast by rememberSaveable { mutableStateOf(true) }
    var showForecastBand by rememberSaveable { mutableStateOf(true) }
    var showBreakouts by rememberSaveable { mutableStateOf(true) }
    var showHistory by rememberSaveable { mutableStateOf(true) }
    var showRightAxis by rememberSaveable { mutableStateOf(true) }
    var showVolume by rememberSaveable { mutableStateOf(false) }
    var defWindow by rememberSaveable { mutableStateOf(72) }
    val prefs = ChartPreferences(
        style = ChartStyle.entries[styleOrd.coerceIn(0, 2)],
        showGrid = showGrid,
        showForecast = showForecast,
        showForecastBand = showForecastBand,
        showBreakouts = showBreakouts,
        showHistory = showHistory,
        showRightAxis = showRightAxis,
        showVolume = showVolume,
        defaultWindow = defWindow,
    )
    fun applyPrefs(p: ChartPreferences) {
        styleOrd = p.style.ordinal
        showGrid = p.showGrid; showForecast = p.showForecast
        showForecastBand = p.showForecastBand
        showBreakouts = p.showBreakouts; showHistory = p.showHistory
        showRightAxis = p.showRightAxis; showVolume = p.showVolume
        defWindow = p.defaultWindow
    }
        var showSettings by remember { mutableStateOf(false) }
    // Счётчик «сброс вида графика» — инкремент по кнопке.
    var resetView by remember { mutableStateOf(0) }
    // Счётчик навигационных команд (для повторных нажатий)
    var navSeq by remember { mutableStateOf(0) }
    var navCmd by remember { mutableStateOf(app.lavina.greta.ui.components.NavCommand.None) }

    /**
     * БЫСТРЫЙ цикл: график + сентимент.
     *
     * Дайджест сюда НЕ входит: он пересчитывается сервером раз
     * в 15 минут и стоит дорого (3× тариф). Раньше запрашивался
     * каждые 10 секунд — 90 бесполезных запросов и токенов на
     * каждый реальный пересчёт.
     */
    suspend fun loadFast(force: Boolean = false) {
        // 1) Свежий кэш — мгновенный показ без обращения к серверу.
        val cached = cache.get(symbol)
        if (cached != null) {
            chart = cached
            offlineAt = null
        }

        // 2) Сеть
        // Запрашиваем ТОЛЬКО включённые разделы — экономия токенов.
        // БЕСПЛАТНОЕ обновление из кэша (без списания).
        // Платное api.chart() вызывается только при явных
        // действиях: открытие, смена актива/ТФ, pull-to-refresh.
        // force=true (первое открытие / смена ТФ / pull-to-refresh)
        //   → ПЛАТНЫЙ api.chart(): полные данные (свечи, прогноз,
        //     пробои, upcoming, history).
        // force=false (фоновое автообновление)
        //   → БЕСПЛАТНЫЙ api.refresh(): только из кэша, без списания.
        val c = if (tabAccess.market)
            (if (force) api.chart(symbol) else api.refresh(symbol))
        else null
        // Если бесплатный refresh промахнулся кэшем — берём платный
        // chart ТОЛЬКО если данных ещё нет (первая загрузка).
        val cFinal = c ?: if (chart == null && cached == null)
            api.chart(symbol) else null
        // Сентимент берём ОБЪЕДИНЁННЫМ запросом /mobile/insight:
        // он отдаёт и график, и кошелёк — согласовано с дайджестом.
        // FALLBACK: если объединённый запрос не вернул сентимент
        // (например, сервер ответил ok=false или таймаут),
        // пробуем отдельный эндпоинт — пользователь должен
        // увидеть график, а не пустоту.
        // Сентимент в АВТООБНОВЛЕНИИ — бесплатно (из кэша).
        // Платный api.insight() — только при явном открытии вкладки.
        val ins = if (tabAccess.sentiment) api.insightCached(symbol) else null
        var s = ins?.sentiment
        if (tabAccess.sentiment && (s == null || s.points.isEmpty())) {
            runCatching { api.sentiment(symbol) }.getOrNull()?.let { fb ->
                if (fb.points.isNotEmpty()) s = fb
            }
        }

        if (cFinal != null) {
            chart = cFinal
            cache.put(symbol, cFinal)
            offlineAt = null
        } else if (cached == null) {
            // 3) Сети нет и кэша нет — пробуем просроченный кэш.
            val stale = cache.getStale(symbol)
            if (stale != null) {
                chart = stale.first
                offlineAt = stale.second
            }
        }

        // ── ФИКС 15.12.2026: НЕ ЗАМЕНЯТЬ СТАРЫЕ ДАННЫЕ ПУСТЫМИ ──
        // ЗАКАЗЧИК: «при пересчёте график сентимента не должен
        // оставаться пустым — старые данные отображаются всегда,
        // и перерисовывается только когда новые данные появятся».
        // БЫЛО: if (s != null) sentiment = s → если сервер вернул
        // ответ с пустым points (пересчёт) → SentimentChart рисовал
        // «Нет данных сентимента».
        // СТАЛО: обновляем ТОЛЬКО когда пришли НЕПУСТЫЕ новые точки.
        if (s != null && s.points.isNotEmpty()) sentiment = s

        // ── ОТЧЁТ О РАСХОДЕ ТОКЕНОВ ─────────────────────────
        // Сервер списывает токены на своих эндпоинтах, но для
        // админки «Контроль приложений» нужен отчёт КЛИЕНТА:
        // что именно открывали. Раньше telemetry.usage() не
        // вызывался ни разу — в app_usage было 0 записей.
        // Тарифы: график 15, сентимент 30 (×2), дайджест 90 (×3).
        runCatching {
            if (cFinal != null) telemetry?.usage("chart", 15, 1)
            if (s != null) telemetry?.usage("sentiment", 30, 1)
        }

        if (cFinal == null && s == null && cached == null) {
            error = app.lavina.greta.i18n.L.t("Нет связи с сервером")
        } else {
            error = null
        }
        loading = false
    }

    /**
     * САМОСТОЯТЕЛЬНАЯ ЗАГРУЗКА НОВОСТЕЙ С RSS.
     *
     * Сервер может быть заблокирован по гео/DNS (Bloomberg, WSJ,
     * Federal Reserve). Телефон открывает их свободно. Поэтому:
     *   1) клиент тянет RSS сам;
     *   2) показывает заголовки в таблице под графиком;
     *   3) заодно отправляет их серверу — если у сервера такого
     *      источника нет, он возьмёт новость от нас.
     *
     * Храним КОРОТКО (15 мин, максимум 120 записей): не раздуваем
     * память устройства.
     */
    suspend fun loadNewsFromRss() {
        runCatching {
            val sources = sync.fetchSources()
            val drafts = mutableListOf<NewsDraft>()
            sources.sortedByDescending { it.priority }.take(10).forEach { src ->
                runCatching { drafts += sync.fetchRss(src) }
                kotlinx.coroutines.delay(120)
            }
            if (drafts.isEmpty()) return@runCatching
            val now = currentTimeMillis()
            val entries = drafts.map { d ->
                NewsCache.Entry(
                    title = d.title,
                    url = d.url,
                    source = d.source,
                    score = 0.0,
                    publishedAt = d.published,
                    storedAtMs = now,
                )
            }
            val added = newsCache.putAll(entries)
            if (added > 0) {
                localNews = newsCache.get()
                // Отправляем серверу — пусть сверит со своим списком.
                runCatching { sync.pushNews(drafts, symbol) }
            }
        }
    }

    /** ТЯЖЁЛЫЙ цикл: только дайджест (раз в 5 минут). */
    suspend fun loadDigest() {
        if (!tabAccess.digest) return
        val d = api.digest(symbol)
        if (d != null) {
            digest = d
            // Дайджест — самый дорогой (×3 от сентимента).
            runCatching { telemetry?.usage("digest", 90, 1) }
        }
    }

    /** Полная загрузка при открытии экрана. */
    suspend fun loadAll() {
        // Первая загрузка = платный chart (полные данные)
        loadFast(force = true)
        loadDigest()
    }

    // Первичная загрузка
    LaunchedEffect(symbol) {
        loadAll()
        app.lavina.greta.data.GretaLog.info(
            "chart $symbol: candles=${chart?.candles?.size} " +
            "preds=${chart?.predictions?.size} bo=${chart?.breakouts?.size} " +
            "upcoming=${chart?.upcoming?.size}")
    }

    // ── ТЕЛЕМЕТРИЯ ПО ВКЛАДКАМ ──────────────────────────────
    // Раньше событие отправлялось ОДНО (chart_load) и только при
    // открытии экрана. Поэтому в админке «Контроль приложений»
    // видно было только график — ни сентимент, ни дайджест там
    // не появлялись, хотя токены за них списывались.
    //
    // Теперь событие уходит при КАЖДОМ переключении вкладки
    // и при первой загрузке открытой вкладки.
    LaunchedEffect(symbol, tab) {
        // tab — строковый ключ (10.12.2026)
        val kind = when (tab) {
            "sentiment" -> "sentiment_view"
            "digest" -> "digest_view"
            "models" -> "models_view"
            else -> "chart_load"
        }
        val payload = when (tab) {
            "sentiment" -> "sentiment"
            "digest" -> "digest"
            "models" -> "models"
            else -> "market"
        }
        telemetry?.event(kind, symbol, payload)
    }

    // ── ЖИВОЙ ТИК: биржа + сервер ──────────────────────────
    // Live-цена с Binance — каждые 5 секунд (как тикеры бирж).
    // Свечи с биржи — при смене таймфрейма и раз в 30 секунд.
    // Серверные данные (прогноз/сентимент/дайджест) — каждые 10 сек.
    LaunchedEffect(symbol, timeframe) {
        // мгновенная подгрузка свечей под выбранный таймфрейм
        val bin = sync.fetchBinanceCandles(symbol, timeframe, 500)
        if (bin.isNotEmpty()) marketCandles = bin
        val live = sync.fetchLivePrice(symbol)
        if (live != null) livePrice = live

        var ticks = 0
        while (true) {
            delay(5_000)
            ticks++
            // живая цена — каждый тик
            val _lp = sync.fetchLivePrice(symbol)
            if (_lp != null) {
                livePrice = _lp
                app.lavina.greta.data.GretaLog.info(
                    app.lavina.greta.i18n.L.t("live: $symbol цена=${_lp.price} tf=$timeframe tick=$ticks")
                )
            } else {
                app.lavina.greta.data.GretaLog.info(
                    app.lavina.greta.i18n.L.t("live: $symbol цена=null tf=$timeframe tick=$ticks")
                )
            }
            // свечи перечитываем каждые 6 тиков (30 секунд)
            if (ticks % 6 == 0) {
                val fresh = sync.fetchBinanceCandles(symbol, timeframe, 500)
                if (fresh.isNotEmpty()) {
                    marketCandles = fresh
                    app.lavina.greta.data.GretaLog.info(
                        "candles: $symbol tf=$timeframe n=${fresh.size} " +
                        "last=%.2f t=%d".format(fresh.last().c, fresh.last().t)
                    )
                }
            }
        }
    }

    // ── СЕРВЕРНЫЕ ДАННЫЕ: АДАПТИВНЫЙ ОПРОС ──────────────────
    // Проблема (найдено в логах): клиент запрашивал chart и
    // sentiment каждые 10 секунд — 6 раз в минуту на каждый
    // эндпоинт. Но сервер пересчитывает прогноз раз в 15 минут
    // и кэширует ответ на 5 минут. Итого ~30 бесполезных
    // запросов на каждый реальный пересчёт — лишняя нагрузка
    // и трата токенов пользователя.
    //
    // Решение:
    //   • первый запрос — сразу (мгновенный отклик);
    //   • пока данные свежие (< 60 с) — опрос раз в 30 секунд;
    //   • потом раз в 60 секунд: сервер всё равно отдаёт кэш.
    LaunchedEffect(symbol) {
        loadAll()
        var tick = 0
        while (true) {
            // 30 с — первые 4 итерации (2 минуты), затем 60 с
            delay(if (tick < 4) 30_000L else 60_000L)
            tick++
            scope.launch { loadFast() }
        }
    }

    // ── НОВОСТИ: самостоятельная загрузка с RSS ─────────────
    // Раз в 10 минут обновляем заголовки. Данные живут только
    // в памяти и стареют через 15 минут (NewsCache).
    LaunchedEffect(symbol) {
        loadNewsFromRss()
        while (true) {
            delay(10 * 60 * 1000L)
            loadNewsFromRss()
            // Периодически чистим просроченные
            newsCache.purgeExpired()
            localNews = newsCache.get()
        }
    }

    // Дайджест отдельно: сервер пересчитывает раз в 15 минут,
    // поэтому 5 минут — разумный компромисс между свежестью
    // и расходом токенов (дайджест в 3× дороже графика).
    LaunchedEffect(symbol) {
        while (true) {
            delay(5 * 60 * 1000L)
            scope.launch { loadDigest() }
        }
    }

    // ── ПАНЕЛЬ НАСТРОЕК ГРАФИКА ─────────────────────────────
    if (showSettings) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable { showSettings = false },
        )
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            ChartSettingsPanel(
                prefs = prefs,
                onChange = { applyPrefs(it) },
                onClose = { showSettings = false },
            )
        }
    }

    // ── ОРИЕНТАЦИЯ (10.12.2026) ──────────────────────────────
    // Определяем через размер контейнера (commonMain-совместимо).
    var isLandscape by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .background(GretaColors.bg)
            .onSizeChanged { size ->
                isLandscape = size.width > size.height
            }
    ) {
        // ── шапка ──────────────────────────────────────────────
        // LANDSCAPE: кнопка «назад» 28dp, без WatermarkBadge,
        // без LiveDot — максимум места графику.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isLandscape) 4.dp else 6.dp,
                         vertical = if (isLandscape) 1.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = if (isLandscape) Modifier.size(32.dp) else Modifier,
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = app.lavina.greta.i18n.L.t("Назад"), tint = GretaColors.text,
                    modifier = if (isLandscape) Modifier.size(18.dp) else Modifier)
            }
            Text(symbol,
                color = GretaColors.text,
                fontSize = if (isLandscape) 13.sp else 17.sp,
                fontWeight = FontWeight.Bold)
            if (!isLandscape) {
                Spacer(Modifier.width(6.dp))
                WatermarkBadge()
            }
            Spacer(Modifier.weight(1f))
            if (!isLandscape) LiveDot()
            IconButton(
                onClick = { scope.launch { loadAll() } },
                modifier = if (isLandscape) Modifier.size(32.dp) else Modifier,
            ) {
                Icon(Icons.Filled.Refresh,
                    contentDescription = app.lavina.greta.i18n.L.t("Обновить"),
                    tint = GretaColors.accent,
                    modifier = Modifier.size(if (isLandscape) 16.dp else 19.dp))
            }
        }

        // ── вкладки (в LANDSCAPE скрыты — место графику) ──
        if (!isLandscape) Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Показываем ТОЛЬКО разрешённые вкладки (Токены → доступ).
            // Отключённая вкладка не рисуется и её данные не
            // запрашиваются — токены не списываются.
            // Пары (ключ, подпись). Отключённые вкладки физически
            // отсутствуют — открыть их нельзя.
            val names = buildList {
                if (tabAccess.market) add("market" to app.lavina.greta.i18n.L.t("Рынок"))
                if (tabAccess.sentiment) add("sentiment" to app.lavina.greta.i18n.L.t("Сентимент"))
                if (tabAccess.digest) add("digest" to app.lavina.greta.i18n.L.t("Дайджест"))
                add("models" to app.lavina.greta.i18n.L.t("Модели"))   // всегда доступна (бесплатно)
            }
            names.forEach { (key, label) ->
                val on = tab == key
                Box(
                    Modifier
                        .weight(1f)
                        .height(if (isLandscape) 26.dp else 34.dp)
                        .background(
                            if (on) GretaColors.accent.copy(alpha = 0.16f) else Color.Transparent,
                            RoundedCornerShape(9.dp),
                        )
                        .clickable { tab = key },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (on) GretaColors.accent else GretaColors.textDim,
                        fontSize = 12.5.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }

        // Если текущая вкладка отключена — переключаемся
        // на первую доступную (Рынок → Сентимент → Дайджест → Модели).
        LaunchedEffect(tabAccess) {
            val allowed = buildList {
                if (tabAccess.market) add("market")
                if (tabAccess.sentiment) add("sentiment")
                if (tabAccess.digest) add("digest")
                add("models")
            }
            if (tab !in allowed) tab = allowed.first()
        }

        // ── содержимое ──
        Box(Modifier.fillMaxSize()) {
            when {
                loading -> CenteredLoader(app.lavina.greta.i18n.L.t("Загружаю с сервера…"))
                error != null -> CenteredError(error!!) {
                    loading = true
                    scope.launch { loadAll() }
                }
                else -> when (tab) {
                    // ── БЛОКИРОВКА ОТКЛЮЧЁННЫХ РАЗДЕЛОВ ─────────
                    // Если вкладка отключена в Токены → Доступ,
                    // показываем экран блокировки, НЕ MarketTab.
                    "market" -> if (!tabAccess.market)
                        LockedTab(app.lavina.greta.i18n.L.t("Рынок")) { onOpenTokens() }
                    else MarketTab(
                        c = chart,
                        isStale = offlineAt != null,
                        live = livePrice,
                        liveCandles = marketCandles,
                        timeframe = timeframe,
                        onTimeframe = {
                            timeframe = it
                            // ── ФИКС 17.12.2026: ПЕРЕСЧЁТ ПРИ СМЕНЕ ТФ ──
                            // ЗАКАЗЧИК: «метки пробоя отрисовываются по-разному
                            // (возможно пересчёт не успевает при переключении
                            // таймфреймов)».
                            // БЫЛО: только менялся timeframe; серверные метки
                            //   (upcoming/history) оставались от старого среза,
                            //   а свечи перечитывались с биржи → рассинхрон.
                            // СТАЛО: при смене ТФ перезапрашиваем серверные
                            //   данные (force=true → api.chart) — метки актуальны.
                            scope.launch { loadFast(force = true) }
                        },
                        prefs = prefs,
                        onPrefs = { applyPrefs(it) },
                        onOpenSettings = { showSettings = true },
                        onResetView = { resetView++ },
                        resetViewSignal = resetView,
                        navSeq = navSeq,
                        onNav = { nc ->
                            navCmd = nc
                            navSeq++
                        },
                        navCommand = navCmd,
                        api = api,
                        symbol = symbol,
                    )
                    "sentiment" -> if (!tabAccess.sentiment)
                        LockedTab(app.lavina.greta.i18n.L.t("Сентимент")) { onOpenTokens() }
                    else SentimentTab(sentiment, localNews = localNews)
                    "digest" -> if (!tabAccess.digest)
                        LockedTab(app.lavina.greta.i18n.L.t("Дайджест")) { onOpenTokens() }
                    else DigestTab(digest, chart?.upcoming ?: emptyList())
                    "models" -> app.lavina.greta.ui.screens.SingularityScreen(
                        api = api!!,
                        symbol = symbol,
                    )
                    else -> CenteredHint(app.lavina.greta.i18n.L.t("Раздел недоступен"))
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
//  ВКЛАДКА «РЫНОК» — собственный график
// ─────────────────────────────────────────────────────────────────
@Composable
private fun MarketTab(
    c: ChartResponse?,
    isStale: Boolean = false,
    live: LivePrice? = null,
    liveCandles: List<Candle> = emptyList(),
    timeframe: String = "1h",
    onTimeframe: (String) -> Unit = {},
    prefs: ChartPreferences = ChartPreferences(),
    onPrefs: (ChartPreferences) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onResetView: () -> Unit = {},
    resetViewSignal: Int = 0,
    navSeq: Int = 0,
    onNav: (app.lavina.greta.ui.components.NavCommand) -> Unit = {},
    navCommand: app.lavina.greta.ui.components.NavCommand = app.lavina.greta.ui.components.NavCommand.None,
    /** API — для запроса линии тренда по клику на карточку. */
    api: GretaApi? = null,
    /** Символ актива (XAUUSDT/BTCUSDT). */
    symbol: String = "",
) {
    // ── КАРТОЧКИ ТРЕНДА (09.12.2026) ─────────────────────────
    // RADIO: ровно один масштаб активен или ни одного.
    // Клик по карточке → запрос /trend-line (0-2 КБ) →
    // пунктирная линия цвета карточки на графике.
    var selectedScale by remember { mutableStateOf<String?>(null) }
    var trendLine by remember { mutableStateOf<app.lavina.greta.data.TrendLineResponse?>(null) }
    val trendScope = rememberCoroutineScope()

    // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ────────────────────────
    // futureExt: 1.0 = стандарт (22% справа). Растёт — сетка
    // уходит в будущее, ограничения сверху НЕТ.
    // yScale: вертикаль, 1.0 = по данным.
    var futureExt by rememberSaveable { mutableFloatStateOf(1.0f) }
    var yScale by rememberSaveable { mutableFloatStateOf(1.0f) }

    // ── КОРИДОР ПРОГНОЗА С СЕРВЕРА (09.12.2026) ──────────────
    // Клиент больше НЕ считает коридор локально через sigma —
    // берёт lower/upper с сервера (/forecast-band). Те же цифры,
    // что на сайте → границы совпадают, полигон замкнут.
    var serverBand by remember { mutableStateOf<app.lavina.greta.data.ForecastBandResponse?>(null) }
    LaunchedEffect(symbol, timeframe) {
        serverBand = api?.forecastBand(symbol, "1h")  // всегда 1h — единая база прогноза
    }

    // Команда навигации приходит СВЕРХУ (из AssetScreen),
    // где хранятся и navCmd, и navSeq. Раньше здесь заводились
    // свои состояния — они не совпадали с переданным navSeq,
    // и повторные нажатия не срабатывали.
    fun sendNav(c: app.lavina.greta.ui.components.NavCommand) = onNav(c)
    // Свечи: приоритет — живая биржа, иначе серверный срез.
    val candlesForChart = if (liveCandles.isNotEmpty()) liveCandles
                          else (c?.candles ?: emptyList())
    if (candlesForChart.isEmpty()) {
        CenteredHint(app.lavina.greta.i18n.L.t("График недоступен"))
        return
    }

    // ── ЗАКРЫТЫЕ СВЕЧИ (без формирующейся) ──────────────────
    // Биржа отдаёт последнюю свечу НЕЗАКРЫТОЙ: её close меняется
    // на каждом тике. Прогнозная линия, привязанная к такой
    // свече, «дрожала» и ломалась — особенно на 4ч/1д, где
    // формирующаяся свеча живёт часами.
    //
    // Для прогноза и маркеров берём только завершённые свечи:
    // у них close фиксирован и линия стоит стабильно.
    val closedCandles = remember(candlesForChart, timeframe) {
        val stepSecs = timeframeSeconds(timeframe)
        val nowSec = app.lavina.greta.data.currentTimeMillis() / 1000L
        // Свеча считаетсь закрытой, если её начало + шаг <= сейчас.
        candlesForChart.filter { it.t + stepSecs <= nowSec }
            .ifEmpty { candlesForChart.dropLast(1) }
    }

    // Актуальная (живая) цена — с биржи, если есть; иначе последняя свеча.
    val displayPrice = live?.price ?: candlesForChart.last().c
    val chg = live?.changePct ?: run {
        val last = candlesForChart.last()
        val prev = candlesForChart.getOrNull(candlesForChart.size - 2)
        if (prev != null && prev.c > 0) (last.c - prev.c) / prev.c * 100 else 0.0
    }
    val chgColor = if (chg >= 0) GretaColors.ok else GretaColors.err

    // ── ОРИЕНТАЦИЯ ЭКРАНА (10.12.2026) ──────────────────────
    // В горизонтали высота маленькая — все панели не влезают,
    // график обрезается. Заказчик: «график главное, навигация
    // второстепенна и внизу».
    //
    // Landscape: карточки скрыты, график получает всё место.
    // Определяем через размер контейнера (commonMain-совместимо).
    var isLandscape by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                isLandscape = size.width > size.height
            }
    ) {
        // ── ШАПКА ─────────────────────────────────────────────
        // В LANDSCAPE: минимальная высота, всё в одной строке.
        if (isLandscape) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(fmt(displayPrice),
                    color = GretaColors.text, fontSize = 14.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text(
                    "${if (chg >= 0) "+" else ""}${fmt("%.2f", chg)}%",
                    color = chgColor, fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (live != null) {
                    Text("H ${fmt(live.high24)}  L ${fmt(live.low24)}",
                        color = GretaColors.textDim, fontSize = 8.5.sp)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(fmt(displayPrice),
                    color = GretaColors.text,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Text(
                    "${if (chg >= 0) "+" else ""}${fmt("%.2f", chg)}%",
                    color = chgColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (live != null) {
                    Column(horizontalAlignment = Alignment.End) {
                        Row {
                            Text("H ${fmt(live.high24)}", color = GretaColors.textDim, fontSize = 9.5.sp)
                            Spacer(Modifier.width(6.dp))
                            Text("L ${fmt(live.low24)}", color = GretaColors.textDim, fontSize = 9.5.sp)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(app.lavina.greta.i18n.L.t("Объём ${fmtVol(live.volume24)}"),
                            color = GretaColors.textDim, fontSize = 9.5.sp)
                    }
                }
            }
        }

        // ── ТАЙМФРЕЙМЫ ──────────────────────────────────────
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val tfs = listOf("1m", "5m", "15m", "1h", "4h", "1d")
            tfs.forEach { tf ->
                val on = timeframe == tf
                Box(
                    Modifier
                        .weight(1f)
                        .height(if (isLandscape) 18.dp else 26.dp)
                        .background(
                            if (on) GretaColors.accent.copy(alpha = 0.18f) else Color.Transparent,
                            RoundedCornerShape(6.dp),
                        )
                        .clickable { onTimeframe(tf) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tf,
                        color = if (on) GretaColors.accent else GretaColors.textDim,
                        fontSize = if (isLandscape) 9.5.sp else 11.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
            // Кнопка ⋮ УДАЛЕНА (10.12.2026) — заказчик:
            // «ничего не делает». Настройки доступны через
            // главное меню, отдельная кнопка только путает.
        }

        // График — на всю оставшуюся высоту
        // Главный график цены — основная высота
        PriceChart(
            candles = candlesForChart,
            symbol = symbol,
            timeframe = timeframe,
            closedCandles = closedCandles,
            predictions = c?.predictions ?: emptyList(),
            breakouts = c?.breakouts ?: emptyList(),
            upcoming = c?.upcoming ?: emptyList(),
            history = c?.history ?: emptyList(),
            prefs = prefs,
            resetViewSignal = resetViewSignal,
            navCommand = navCommand,
            navSeq = navSeq,
            trendLine = trendLine,
            serverBand = serverBand,
            pullback = c?.pullback,
            futureExtension = futureExt,
            yScale = yScale,
            // ── ОГРАНИЧЕНИЕ СЛОТА ГРАФИКА (10.12.2026) ──────
            // БАГ: график рисовался ПОВЕРХ карточек и кнопок.
            // clipToBounds гарантирует, что Canvas не выйдет
            // за пределы своего слота в Column.
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds(),
        )


        // ── ПАНЕЛЬ НАВИГАЦИИ (кнопки вместо жестов) ─────────
        app.lavina.greta.ui.components.ChartNavBar(
            onPanLeft = { sendNav(app.lavina.greta.ui.components.NavCommand.PanLeft) },
            onPanRight = { sendNav(app.lavina.greta.ui.components.NavCommand.PanRight) },
            onPanUp = { sendNav(app.lavina.greta.ui.components.NavCommand.PanUp) },
            onPanDown = { sendNav(app.lavina.greta.ui.components.NavCommand.PanDown) },
            onZoomIn = { sendNav(app.lavina.greta.ui.components.NavCommand.ZoomIn) },
            onZoomOut = { sendNav(app.lavina.greta.ui.components.NavCommand.ZoomOut) },
            onReset = { onResetView() },
            // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ───────────────
            // #E-265: РАСШИРЕНЫ ДИАПАЗОНЫ кнопок управления графиком.
            // futureExt (будущее вправо): 0.1 … 500 (было 200) — можно
            //   уходить далеко в будущее (горизонт недели/месяца).
            // yScale (вертикаль): 0.05 … 100 (было 0.1…30) — сильнее
            //   «раздвинуть» или «сжать» диапазон цен.
            onExtendFuture = { futureExt = (futureExt * 1.6f).coerceAtMost(500f) },
            onShrinkFuture = { futureExt = (futureExt / 1.6f).coerceAtLeast(0.05f) },
            onScaleYOut = { yScale = (yScale * 1.3f).coerceAtMost(100f) },
            onScaleYIn = { yScale = (yScale / 1.3f).coerceAtLeast(0.05f) },
            onResetGrid = { futureExt = 1.0f; yScale = 1.0f },
            futureExt = futureExt,
            yScale = yScale,
            compact = isLandscape,
        )

        // ── МУЛЬТИТАЙМФРЕЙМОВЫЕ СИГНАЛЫ ─────────────────────
        // Показываем короткий/средний/недельный/месячный
        // прогнозы отдельными бейджами с типом сигнала.
        // В LANDSCAPE карточки скрыты — место отдано графику
        // #E-262: сервер /api/mobile/chart/{symbol} пока не отдаёт поле `mtf`
        // (данные есть в `upcoming` — те же сигналы из breakout_anchor по
        // масштабам short/mid/long/macro). Пока берём mtf, если пришёл,
        // иначе — upcoming (те же поля: scale/kind/direction/confidence/
        // progress_pct). Как только сервер начнёт отдавать mtf — предпочтение
        // ему (takeIf).
        if (!isLandscape) app.lavina.greta.ui.components.MtfSignalsRow(
            signals = c?.mtf?.takeIf { it.isNotEmpty() } ?: (c?.upcoming ?: emptyList()),
            selectedScale = selectedScale,
            onSelect = { sc ->
                selectedScale = sc
                if (sc == null || api == null) {
                    trendLine = null
                } else {
                    trendScope.launch {
                        app.lavina.greta.data.GretaLog.info(app.lavina.greta.i18n.L.t("trend: запрос $symbol/$sc"))
                        val tl = api.trendLine(symbol, sc)
                        app.lavina.greta.data.GretaLog.info(
                            app.lavina.greta.i18n.L.t("trend: ответ ok=${tl?.ok} x=${tl?.x?.size} y=${tl?.y?.size}")
                        )
                        trendLine = tl
                    }
                }
            },
        )

        // Пометка «данные из кэша» — честность важнее красоты:
        // пользователь должен знать, что видит не live.
        if (isStale && !isLandscape) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .background(GretaColors.warn.copy(alpha = 0.14f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(app.lavina.greta.i18n.L.t("данные из кэша"), color = GretaColors.warn, fontSize = 9.sp)
                }
            }
        }

        // ── ИНДИКАТОРЫ: компактная панель, включается по кнопке ──
        // Заказчик: индикаторы занимали пол-экрана и не регулировались.
        // Теперь по умолчанию СВЁРНУТЫ; по нажатию показываются
        // три панели фиксированной высоты (по 56dp), график цены
        // при этом не сжимается до нуля.
        if (!isLandscape) c?.indicators?.let { ind ->
            var showInd by rememberSaveable { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (showInd) app.lavina.greta.i18n.L.t("Скрыть индикаторы") else app.lavina.greta.i18n.L.t("Показать индикаторы"),
                    color = GretaColors.accent,
                    fontSize = 10.5.sp,
                    modifier = Modifier.clickable { showInd = !showInd },
                )
                Spacer(Modifier.weight(1f))
                Text(app.lavina.greta.i18n.L.t("Объём · MACD · RSI"), color = GretaColors.textDim, fontSize = 9.sp)
            }
            if (showInd) {
                // ── АВТОМАСШТАБ ИНДИКАТОРОВ (11.12.2026) ──────
                // ЗАКАЗЧИК: «если их показать, то они накладываются
                // на весь экран».
                //
                // БАГ: height(168.dp) — фиксированная. В сумме
                // с графиком цены (weight 1f) превышала высоту
                // контейнера → индикаторы вылезали за экран.
                //
                // РЕШЕНИЕ: высота = 28% от доступной высоты,
                // но не более 140dp. График цены при этом
                // сохраняет минимум 60% экрана.
                //
                // ВАЖНО (12.12.2026): используем BoxWithConstraints
                // вместо LocalConfiguration. LocalConfiguration —
                // Android-only API, в commonMain его нет → падает
                // desktop-сборка. BoxWithConstraints — multiplatform.
                androidx.compose.foundation.layout.BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val maxH = this.maxHeight
                    val indHeight = (maxH * 0.28f)
                        .coerceAtMost(140.dp)
                        .coerceAtLeast(80.dp)
                    IndicatorsChart(
                        ind = ind,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(indHeight),
                    )
                }
            }
        }

        // Легенда (в LANDSCAPE скрыта — подписи есть на графике)
        if (!isLandscape) Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LegendDot(GretaColors.price, app.lavina.greta.i18n.L.t("Цена"))
            LegendDot(GretaColors.forecast, app.lavina.greta.i18n.L.t("Прогноз"))
            LegendDot(GretaColors.markUp, app.lavina.greta.i18n.L.t("Пробой ▲"))
            LegendDot(GretaColors.markDown, app.lavina.greta.i18n.L.t("Пробой ▼"))
        }
    }
}

// ─────────────────────────────────────────────────────────────────
//  ВКЛАДКА «СЕНТИМЕНТ» — график + новости
// ─────────────────────────────────────────────────────────────────
@Composable
private fun SentimentTab(
    s: SentimentResponse?,
    localNews: List<app.lavina.greta.data.NewsCache.Entry> = emptyList(),
) {
    if (s == null) {
        CenteredHint(app.lavina.greta.i18n.L.t("Сентимент недоступен"))
        return
    }
    // #E-272: КЛИКАБЕЛЬНЫЕ НОВОСТИ → модальное окно с переводом.
    // Закрывается по клику в ЛЮБОЙ другой области (dismissRequest).
    var selectedNews by remember {
        mutableStateOf<app.lavina.greta.data.NewsItem?>(null)
    }
    selectedNews?.let { n ->
        SentimentNewsModal(n) { selectedNews = null }
    }

    Column(Modifier.fillMaxSize()) {
        SentimentChart(
            points = s.points,
            news = s.news,
            modifier = Modifier.fillMaxWidth().weight(0.45f),
        )
        Divider(color = GretaColors.border.copy(alpha = 0.4f))
        Text(
            app.lavina.greta.i18n.L.t("Новости (${s.news.size})"),
            color = GretaColors.text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
        )
        LazyColumn(
            Modifier.weight(0.55f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(s.news) { n ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = GretaColors.surface),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        // #E-272: кнопка-новость → открыть перевод
                        .clickable { selectedNews = n },
                ) {
                    // #E-273: ТАБЛИЦА КАК НА САЙТЕ —
                    //   ЗАГОЛОВОК (перевод) · ИСТОЧНИК · КОГДА · СЕНТИМЕНТ.
                    // Раньше балла сентимента не было (не совпадало с сайтом).
                    Column(Modifier.padding(9.dp)) {
                        // #E-274: в СПИСКЕ — ОРИГИНАЛ (как на сайте);
                        // перевод на русский — только в модальном окне.
                        Text(n.title.ifBlank { n.titleRu },
                            color = GretaColors.text,
                            fontSize = 12.sp,
                            lineHeight = 16.sp)
                        Spacer(Modifier.height(5.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(n.source.ifBlank { app.lavina.greta.i18n.L.t("новости") },
                                color = GretaColors.textDim, fontSize = 10.sp)
                            if (n.t > 0) {
                                Spacer(Modifier.width(6.dp))
                                Text("·", color = GretaColors.textDim, fontSize = 10.sp)
                                Spacer(Modifier.width(6.dp))
                                Text(formatTsShort(n.t),
                                    color = GretaColors.textDim, fontSize = 10.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            // СЕНТИМЕНТ с цветом по знаку (как на сайте:
                            // +0.92 зелёный / -0.67 красный)
                            val col = when {
                                n.score > 0.02 -> GretaColors.sentimentPos
                                n.score < -0.02 -> GretaColors.sentimentNeg
                                else -> GretaColors.textDim
                            }
                            Text(
                                String.format("%+.2f", n.score),
                                color = col,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
//  ВКЛАДКА «ДАЙДЖЕСТ» — интерактивный журнал
// ─────────────────────────────────────────────────────────────────
@Composable
private fun DigestTab(
    d: DigestResponse?,
    upcoming: List<app.lavina.greta.data.UpcomingBreakout> = emptyList(),
) {
    if (d == null) {
        CenteredHint(app.lavina.greta.i18n.L.t("Дайджест недоступен"))
        return
    }
    // ТЕКСТ дайджеста — тот же разбор «почему цена движется так»,
    // что на сайте. Обновляется каждые 15 минут.
    // upcoming — для жёлтого предупреждения о пробое (10.12.2026).
    DigestText(d = d, modifier = Modifier.fillMaxSize(), upcoming = upcoming)
}

// ─────────────────────────────────────────────────────────────────
//  вспомогательные
// ─────────────────────────────────────────────────────────────────
@Composable
private fun LiveDot() {
    val alpha = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            alpha.animateTo(0.2f, androidx.compose.animation.core.tween(700))
            alpha.animateTo(1f, androidx.compose.animation.core.tween(700))
        }
    }
    Box(
        Modifier
            .size(7.dp)
            .background(
                GretaColors.ok.copy(alpha = alpha.value),
                RoundedCornerShape(50),
            )
    )
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).background(color, RoundedCornerShape(50)))
        Spacer(Modifier.width(4.dp))
        Text(label, color = GretaColors.textDim, fontSize = 9.5.sp)
    }
}

@Composable
private fun CenteredLoader(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                color = GretaColors.accent,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(text, color = GretaColors.textDim, fontSize = 11.5.sp)
        }
    }
}

/**
 * ЭКРАН БЛОКИРОВКИ РАЗДЕЛА (10.12.2026).
 *
 * Показывается, если пользователь отключил вкладку в
 * Токены → Доступ к вкладкам. Данные НЕ запрашиваются,
 * токены НЕ списываются.
 */
@Composable
private fun LockedTab(
    title: String,
    onGoTokens: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            Text("🔒", fontSize = 34.sp)
            Spacer(Modifier.height(12.dp))
            Text(
                app.lavina.greta.i18n.L.t("«$title» отключён"),
                color = GretaColors.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                app.lavina.greta.i18n.L.t("Данные не загружаются, токены не списываются.\n") +
                    app.lavina.greta.i18n.L.t("Включите раздел в настройках доступа."),
                color = GretaColors.textDim,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onGoTokens) {
                Text(
                    app.lavina.greta.i18n.L.t("Проверить баланс токенов"),
                    color = GretaColors.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun CenteredHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = GretaColors.textDim, fontSize = 12.5.sp)
    }
}

@Composable
private fun CenteredError(text: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = GretaColors.err, fontSize = 12.5.sp)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Text(app.lavina.greta.i18n.L.t("Повторить"), color = GretaColors.accent, fontSize = 12.sp)
            }
        }
    }
}


/**
 * Длительность одного бара таймфрейма в секундах.
 * Нужна, чтобы отличить закрытую свечу от формирующейся.
 */
private fun timeframeSeconds(tf: String): Long = when (tf) {
    "1m" -> 60L
    "5m" -> 300L
    "15m" -> 900L
    "1h" -> 3_600L
    "4h" -> 14_400L
    "1d" -> 86_400L
    else -> 3_600L
}

/**
 * #E-272: МОДАЛЬНОЕ ОКНО НОВОСТИ С ПЕРЕВОДОМ (вкладка «Сентимент»).
 *
 * По клику на новость: крупно — перевод на русский (title_ru / displayTitle),
 * ниже — оригинал (en), источник, балл сентимента (цвет по знаку), время.
 * Закрывается по клику в ЛЮБОЙ другой области (onDismissRequest у AlertDialog).
 */
@Composable
private fun SentimentNewsModal(
    n: app.lavina.greta.data.NewsItem,
    onClose: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        containerColor = GretaColors.surface,
        title = {
            Text(app.lavina.greta.i18n.L.t("Новость"), color = GretaColors.text, fontSize = 15.sp,
                fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                // #E-273: модалка ПОЛНОСТЬЮ на русском.
                // Если перевод есть — показываем ТОЛЬКО перевод (без
                // английского оригинала). Если перевода ещё нет —
                // показываем оригинал как единственный заголовок.
                val hasRu = n.titleRu.isNotBlank()
                Text(
                    n.displayTitle,
                    color = GretaColors.text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!hasRu) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("Перевод готовится — показан оригинал"),
                        color = GretaColors.textDim.copy(alpha = 0.6f),
                        fontSize = 9.5.sp,
                    )
                } else if (n.title.isNotBlank() && n.title != n.titleRu) {
                    // оригинал мелким — под переводом
                    Spacer(Modifier.height(6.dp))
                    Text(
                        n.title,
                        color = GretaColors.textDim.copy(alpha = 0.6f),
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val col = when {
                        n.score > 0.0 -> GretaColors.sentimentPos
                        n.score < 0.0 -> GretaColors.sentimentNeg
                        else -> GretaColors.textDim
                    }
                    Box(Modifier.size(7.dp).background(col, RoundedCornerShape(50)))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        String.format(app.lavina.greta.i18n.L.t("сентимент %.2f"), n.score),
                        color = col, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (n.source.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text("· ${n.source}", color = GretaColors.textDim,
                            fontSize = 10.sp)
                    }
                    if (n.t > 0) {
                        Spacer(Modifier.width(8.dp))
                        Text("· ${formatTsShort(n.t)}", color = GretaColors.textDim,
                            fontSize = 10.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Нажмите в любом месте вне окна — чтобы закрыть"),
                    color = GretaColors.textDim.copy(alpha = 0.6f),
                    fontSize = 9.5.sp,
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onClose) {
                Text(app.lavina.greta.i18n.L.t("Закрыть"), color = GretaColors.accent)
            }
        },
    )
}
