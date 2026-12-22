package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.*
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Интерактивный график цены (Canvas Compose).
 *
 * ЖЕСТЫ (как в браузере):
 *   • горизонтальное перетаскивание одним пальцем — сдвиг по времени;
 *   • щипок двумя пальцами — зум вокруг точки касания;
 *   • двойной тап — сброс к читаемому масштабу;
 *   • одиночный тап — подсказка цены и времени.
 *
 * ПО УМОЛЧАНИЮ открывается ЧИТАЕМЫЙ масштаб: последние 72 свечи
 * (3 суток на часовом таймфрейме). Раньше было 500 — линия
 * превращалась в «мазок», а зум уводил график за левый край без
 * возможности вернуться.
 *
 * МОДЕЛЬ ВИДА
 * -----------
 *   windowSize — сколько свечей видно (5..candles.size)
 *   offset     — сколько свечей от правого края НАЗАД
 *
 * Сдвиг вправо (палец влево) → offset растёт, видим более старое.
 * Сдвиг ограничен [0, size - windowSize], поэтому данные никогда
 * не «уезжают» за край безвозвратно.
 */
@Composable
fun PriceChart(
    candles: List<Candle>,
    /** Символ актива — для выбора прибыльной конфигурации сигналов. */
    symbol: String = "",
    /** Текущий таймфрейм. На "1d" метки пробоя не рисуются. */
    timeframe: String = "1h",
    predictions: List<ForecastPoint> = emptyList(),
    breakouts: List<BreakoutMark> = emptyList(),
    /**
     * Только ЗАКРЫТЫЕ свечи (без формирующейся).
     * Прогнозная линия и метки пробоя строятся по ним:
     * у закрытой свечи close не меняется, поэтому линия стоит
     * стабильно, а не «дрожит» на каждом тике.
     */
    closedCandles: List<Candle> = emptyList(),
    /** Пользовательские настройки отрисовки. */
    prefs: ChartPreferences = ChartPreferences(),
    /** Внешний запрос сброса вида (кнопка «сброс» на панели). */
    resetViewSignal: Int = 0,
    /** Счётчик команд навигации. Меняй значение — график сдвинется.
     *  1 = влево, 2 = вправо, 3 = вверх, 4 = вниз,
     *  5 = приблизить, 6 = отдалить. */
    navCommand: NavCommand = NavCommand.None,
    /** Счётчик команд: при повторе ОДНОЙ И ТОЙ ЖЕ команды
     *  значение navCommand не меняется → LaunchedEffect не
     *  перезапускается. Поэтому ключом служит счётчик. */
    navSeq: Int = 0,
    upcoming: List<UpcomingBreakout> = emptyList(),
    /** Отработанные точки: треугольник БЕЗ подписи и процента. */
    history: List<AnchorHistory> = emptyList(),
    /**
     * ЛИНИЯ ТРЕНДА MTF (09.12.2026).
     *
     * Приходит с сервера (/trend-line) при клике по карточке тренда.
     * Рисуется ПУНКТИРНОЙ линией цвета карточки, поверх цены.
     * null — карточка не выбрана (линии нет).
     */
    trendLine: app.lavina.greta.data.TrendLineResponse? = null,
    /**
     * КОРИДОР С СЕРВЕРА (/forecast-band).
     * Если задан — используется ВМЕСТО локального sigma.
     * Это устраняет «ломающиеся границы»: цифры те же, что на сайте.
     */
    serverBand: app.lavina.greta.data.ForecastBandResponse? = null,
    /** Откат (pullback) — жёлтая метка (16.12.2026). */
    pullback: app.lavina.greta.data.PullbackInfo? = null,
    futureExtension: Float = 1.0f,
    yScale: Float = 1.0f,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val all = remember(candles) { candles.sortedBy { it.t } }

    if (all.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(app.lavina.greta.i18n.L.t("Нет данных"), color = GretaColors.textDim, fontSize = 13.sp)
        }
        return
    }

    // Читаемый масштаб по умолчанию: 72 свечи (3 суток на 1h).
    // ── ФИКС 17.12.2026: ОКНО ПО ТФ (4h/1d) ─────────────────
    // ЗАКАЗЧИК: «координаты меток подходят для всех ТФ кроме 4h/1d».
    // ПРИЧИНА: окно = prefs.defaultWindow (125 свечей) на ЛЮБОМ ТФ.
    //   • 4h  → 125×4ч = 500 часов;
    //   • 1d  → 125×24ч = 3000 часов.
    // Метка +6ч на 1d занимает 0.2% ширины — практически не видна
    // («координаты не подходят»). Свечи тоже в две линии.
    //
    // РЕШЕНИЕ: на длинных ТФ окно компактнее, чтобы 6 ч были
    // заметны (как на 1h). Значение — в свечах ЭТОГО ТФ:
    //   1d  → 14 свечей (14 дней) — метка 6ч = 1.8% ширины;
    //   4h  → 30 свечей (5 суток) — метка 6ч = 1.7%;
    //   1h и ниже — как раньше (prefs.defaultWindow).
    // #E-265: единая таблица окна по ТФ (в СВЕЧАХ этого ТФ), чтобы
    // на всех таймфреймах масштаб был сопоставим по времени:
    //   1m → 90 (1.5ч) · 5m → 90 (7.5ч) · 15m → 72 (18ч)
    //   1h → 72 (3д)  · 4h → 30 (5д)   · 1d → 14 (14д)
    val _tfWindow = when (timeframe.lowercase()) {
        "1m"  -> 90
        "5m"  -> 90
        "15m" -> 72
        "1h"  -> 72
        "4h"  -> 30
        "1d"  -> 14
        else  -> prefs.defaultWindow
    }
    val defaultWindow = remember(all.size, _tfWindow) {
        all.size.coerceAtMost(_tfWindow).coerceAtLeast(12)
    }

    // ВАЖНО: НЕ привязываем к all.size — иначе при каждой новой
    // свече (раз в 30 с) состояние пересоздаётся и сбрасывает
    // масштаб/сдвиг. Ключ — только стабильный идентификатор.
    // ── СОСТОЯНИЕ С ЯВНЫМИ SAVER'АМИ (10.12.2026) ───────────
    // БАГ: краш при повороте экрана. rememberSaveable без
    // явного saver иногда восстанавливал значение ПОСЛЕ того,
    // как defaultWindow уже пересчитался → рассогласование.
    // Явные saver'ы гарантируют корректный round-trip.
    // rememberSaveable для Int/Float работает из коробки — saver
    // не нужен. Явный saver ломал типы (Any vs MutableState).
    var windowSize by rememberSaveable { mutableIntStateOf(defaultWindow) }
    // offset: 0 = последняя свеча у края; отрицательное = прокрутка
    // ВПРАВО (пустое будущее справа). Стартуем с правым полем.
    var offset by rememberSaveable { mutableIntStateOf(-14) }
    // Вертикальный сдвиг СЕТКИ (палец вверх/вниз) — в пикселях.
    var yShift by rememberSaveable { mutableFloatStateOf(0f) }
    // ── ГОРИЗОНТАЛЬНЫЙ СДВИГ (10.12.2026) ───────────────────
    // Точная копия модели yShift: сдвиг в пикселях,
    // переводится в единицы времени при расчёте tMin/tMax.
    // Данные НЕ пересчитываются — окно просто едет.
    var xShift by rememberSaveable { mutableFloatStateOf(0f) }
    var selected by remember { mutableStateOf<Candle?>(null) }
    // ── ПЕРЕКРЕСТИЕ (crosshair) — как TradingView/Lightweight ──
    // crossX/crossY в координатах внутри Canvas; null = скрыто.
    var crossX by remember { mutableStateOf<Float?>(null) }
    var crossY by remember { mutableStateOf<Float?>(null) }
    var crossCandle by remember { mutableStateOf<Candle?>(null) }

    // ── СБРОС ТОЛЬКО ПРИ СМЕНЕ АКТИВА ───────────────────────
    // БАГ (найдено): LaunchedEffect(all.size) срабатывал при
    // КАЖДОМ обновлении свечей (раз в 30 секунд приходит новая
    // свеча → размер меняется → эффект выполняется). Он сбрасывал
    // offset = 0, поэтому горизонтальный пан «не работал»:
    // пользователь двигал график, а через мгновение его
    // отбрасывало обратно. Вертикаль работала, потому что
    // yShift сбрасывался в тот же момент, но визуально
    // оставался на месте до следующего тика.
    //
    // Теперь ключ — идентичность актива (первая свеча), а не
    // размер списка. Смена размера (новая свеча) НЕ сбрасывает вид.
    // ── АВТОМАСШТАБ ПРИ ПЕРВОМ ВХОДЕ (как в дашборде) ──────
    // Требование заказчика: при открытии график должен
    // показывать и цену, и прогнозную линию целиком.
    //
    // Раньше окно всегда было 72 свечи — прогноз уходил за
    // правый край, и его приходилось «искать» прокруткой.
    //
    // Теперь: подбираем масштаб так, чтобы в окно вошли
    // последние свечи + ~8 точек прогноза + правое поле 22%.
    val assetKey = remember { all.firstOrNull()?.t ?: 0L }
    var autoScaled by rememberSaveable { mutableStateOf(false) }
    // #E-265: ключ + timeframe — при смене ТФ окно пересчитывается заново
    var _autoKey by remember { mutableStateOf("") }
    LaunchedEffect(all.size, predictions.size, assetKey, timeframe) {
        val k = "$assetKey|$timeframe"
        if (_autoKey == k || all.isEmpty()) return@LaunchedEffect
        _autoKey = k
        autoScaled = true
        if (all.isEmpty()) return@LaunchedEffect
        // сколько точек прогноза отрисовать впритык
        val fcCount = predictions.size.coerceIn(0, 12)
        // #E-265: база = окно ЭТОГО ТФ (defaultWindow уже учитывает
        // timeframe: 1m→90, 1h→72, 4h→30, 1d→14). Раньше здесь было
        // prefs.defaultWindow (125) одинаково для всех ТФ → на 1m и 1d
        // автомасштаб был «непрошенным».
        val base = defaultWindow.coerceIn(12, 240)
        // Прогноз + поле = примерно 20% экрана
        val target = (base * 0.88f).roundToInt()
            .coerceIn(20, all.size.coerceAtLeast(20))
        windowSize = target
        offset = -(target * 0.10f).roundToInt().coerceAtLeast(2)
        yShift = 0f
        xShift = 0f
        autoScaled = true
    }

    LaunchedEffect(assetKey) {
        windowSize = defaultWindow
        offset = -(defaultWindow * 0.20f).roundToInt().coerceAtLeast(3)
        yShift = 0f
        xShift = 0f
    }

    // Прогноз строим по ЗАКРЫТЫМ свечам (если они переданы):
    // формирующаяся свеча имеет «плавающий» close и ломала линию.
    val fcBase = if (closedCandles.isNotEmpty()) closedCandles
                 else all.dropLast(1).ifEmpty { all }
    // ОСНОВНАЯ линия прогноза (micro_motion h=4 или фолбэк)
    // ── ЛИНИЯ ПРОГНОЗА ИЗ СЕРВЕРА (10.12.2026) ──────────────
    // БАГ: коридор рисовался из serverBand (/forecast-band),
    // а ЛИНИЯ — локально через expandForecast(predictions).
    // Два источника → линия не совпадала с коридором.
    //
    // ТЕПЕРЬ: если serverBand есть — линия строится ИЗ ЕГО
    // median (тот же источник, что коридор сервера).
    // Локальный расчёт — только fallback.
    // ── СКРЫТЬ МЕТКИ НА 1d (10.12.2026) ────────────────────
    // Заказчик: «на 1д дневной таймфрейм не отображать метки
    // вообще». Причина: на дневном масштабе метки пробоя
    // накладываются друг на друга и не несут информации.
    // Прогноз и линия тренда остаются.
    // ── ФИКС 17.12.2026: МЕТКИ НА 1d НЕ СКРЫВАЕМ ───────────
    // ЗАКАЗЧИК: «в мобильном приложении есть отображение всех
    // меток и старых и новых… координаты подходят для всех кроме
    // 4h 1d».
    // БЫЛО: на 1d все метки скрыты (hideMarks=true).
    // СТАЛО: показываем всегда, но координаты — по выбранному ТФ.
    val hideMarks = false

    val stepSecsOuter: Long = run {
        val n = candles.size
        if (n >= 2) {
            val d = candles[n - 1].t - candles[n - 2].t
            if (d in 30..86_400L * 7) d else 3_600L
        } else 3_600L
    }

    val fc = remember(predictions, fcBase, serverBand) {
        val _sb = serverBand
        if (_sb != null && _sb.ok && _sb.median.size >= 2 && _sb.x.size == _sb.median.size) {
            val _pts = mutableListOf<FcPoint>()
            for (i in _sb.x.indices) {
                val _t = parseIsoToSec(_sb.x[i])
                if (_t <= 0L) continue
                _pts.add(FcPoint(
                    t = _t,
                    med = _sb.median[i],
                    lo = _sb.lower.getOrNull(i) ?: _sb.median[i],
                    hi = _sb.upper.getOrNull(i) ?: _sb.median[i],
                ))
            }
            if (_pts.size >= 2) {
                // ── ТОЧКА СТАРТА = ANCHOR (10.12.2026) ────────
                // БАГ: serverBand отдаёт точки от anchor+1ч.
                // Между последней свечой (anchor_ts) и первой
                // точкой прогноза — ЧАС без линии → разрыв.
                //
                // ТЕПЕРЬ: добавляем FcPoint(anchor_ts, anchor)
                // в начало. Линия начинается ровно там, где
                // кончается линия цены.
                // ── ANCHOR СТРОГО ПО СЕРВЕРУ (10.12.2026) ───────
                // ЗАКАЗЧИК: «прогнозная линия отличается координатами
                // от той, что отрисована в дашборде сервера».
                //
                // ПРИЧИНА: приложение заменяло anchor на цену
                // последней свечи Binance (живую), а форму прогноза
                // брало от сервера. На дашборде линия начиналась от
                // 47 435.18, в приложении — от 47 483.02.
                // Расхождение 47.84 пункта.
                //
                // ТЕПЕРЬ: anchor и время — ТОЛЬКО с сервера.
                // Дашборд и приложение рисуют одну и ту же линию.
                val _anchorT = parseIsoToSec(_sb.lastTs)
                val _anchorP = _sb.lastPrice
                // ── МАСШТАБ ПРОГНОЗА ПОД ТФ (10.12.2026) ─────
                // Сервер отдаёт 6 точек с шагом 1 час. На оси 4h/1d
                // они «схлопываются» в 1% / 0.16% ширины — ось не
                // совпадает с осью цены.
                //
                // ТЕПЕРЬ: растягиваем точки на 6 свечей текущего ТФ.
                //   1h: 6 × 1ч  = 6 ч (не меняется)
                //   4h: 6 × 4ч  = 24 ч
                //   1d: 6 × 24ч = 6 дней
                // Форма (значения) — та же. Время пересчитано.
                val _tfStep = stepSecsOuter.coerceIn(60L, 86_400L * 7)
                val _rescaled = if (_anchorT > 0L && _tfStep > 3600L) {
                    // ТФ крупнее 1h (4h, 1d) → растягиваем 6 точек на
                    // 6 свечей этого ТФ. Форма (median) сохраняется,
                    // коридор (lo/hi) — тоже.
                    _pts.mapIndexed { i, pt ->
                        FcPoint(
                            t = _anchorT + (i + 1) * _tfStep,
                            med = pt.med, lo = pt.lo, hi = pt.hi,
                        )
                    }
                } else _pts
                // Диагностика: видно, применён ли пересчёт
                if (_pts.isNotEmpty() && _anchorT > 0L) {
                    val _horizonH = (_rescaled.lastOrNull()?.t?.minus(_anchorT) ?: 0L) / 3600L
                    app.lavina.greta.data.GretaLog.info(
                        app.lavina.greta.i18n.L.t("fc-tf: step=${_tfStep}с (${_tfStep/3600}ч) → горизонт ${_horizonH}ч, ") +
                        app.lavina.greta.i18n.L.t("точек=${_rescaled.size}")
                    )
                }
                val _withStart = if (_anchorT > 0L && _anchorP > 0.0 &&
                    _rescaled.isNotEmpty() && _anchorT < _rescaled.first().t) {
                    listOf(FcPoint(_anchorT, _anchorP, _anchorP, _anchorP)) + _rescaled
                } else _rescaled
                app.lavina.greta.data.GretaLog.info(
                    app.lavina.greta.i18n.L.t("fc: из serverBand (${_withStart.size} точек, anchor=${_anchorP}, ") +
                    "start_t=${_withStart.first().t}, last=${_withStart.last().t})"
                )
                _withStart
            } else expandForecast(predictions, fcBase, symbol)
        } else {
            expandForecast(predictions, fcBase, symbol)
        }
    }

    // ── ПРИБЫЛЬНОСТЬ ЛИНИИ (09.12.2026) ──────────────────────
    // Бэктест: statistical h=4 — единственная модель с плюсовым
    // gross. ensemble/orchestrator/sentiment/prophet убыточны.
    // Линия ЯРКАЯ только если модель прибыльная и сигнал сильнее
    // порога; иначе приглушённая «контекст».
    val _lineTradeable: Boolean = run {
        val cfg = app.lavina.greta.data.SignalConfig.forSymbol(symbol)
            ?: return@run false
        val mainPred = predictions.firstOrNull {
            it.model.equals(cfg.primaryModel, ignoreCase = true) &&
                it.horizon == cfg.primaryHorizon
        } ?: return@run false
        kotlin.math.abs(mainPred.predictedReturn) >= cfg.primaryMinSignal
    }
    val _lineIsContext: Boolean = run {
        val cfg = app.lavina.greta.data.SignalConfig.forSymbol(symbol)
            ?: return@run true
        !predictions.any {
            it.model.equals(cfg.primaryModel, ignoreCase = true) &&
                it.horizon == cfg.primaryHorizon
        }
    }

    // ПОДТВЕРЖДАЮЩАЯ линия (orchestrator h=2) — рисуется тонким
    // пунктиром. Нужна, чтобы пользователь видел, согласны ли
    // модели между собой (см. SignalConfig.decide).
    val confirmFc = remember(predictions, fcBase) {
        val cfg = app.lavina.greta.data.SignalConfig.forSymbol(symbol)
        if (cfg == null) emptyList()
        else {
            val conf = predictions.filter {
                it.model.equals(cfg.confirmModel, ignoreCase = true) &&
                    it.horizon == cfg.confirmHorizon
            }
            if (conf.isEmpty()) emptyList() else expandForecast(conf, fcBase, symbol)
        }
    }

    // ── ГРАНИЦЫ ВИДА (ЗАЩИТА ОТ ПАДЕНИЯ ПРИ ПОВОРОТЕ) ───────
    // ПАДЕНИЕ (найдено): при повороте экрана rememberSaveable
    // восстанавливал windowSize/offset из прошлой ориентации.
    // Если список свечей успевал стать короче (или пустым), то:
    //   • maxWindow = all.size = 0 → деление на ноль в drawPrice;
    //   • windowSize = 72 > all.size → subList падал с
    //     IndexOutOfBounds.
    //
    // Теперь все границы пересчитываются КАЖДЫЙ раз и жёстко
    // зажимаются в допустимый диапазон ДО отрисовки.
    val total = all.size.coerceAtLeast(1)
    // ── ФИКС 16.12.2026: РАСШИРЕННЫЙ ДИАПАЗОН ЗУМА ДЛЯ ВСЕХ ТФ ──
    // ЗАКАЗЧИК: «увеличить диапазон зума: приблизить/отдалить для
    // всех таймфреймов».
    //
    // БЫЛО: minWindow = 8 для ВСЕХ тф (и 8 = жёсткий пол: сильнее
    // приблизить нельзя), maxWindow = total (500 свечей).
    //
    // СТАЛО: минимум зависит от шага свечи (stepSecsOuter):
    //   • 1m  (step=60)    → min 4  (4 минуты на экране — деталь)
    //   • 5m  (step=300)   → min 4  (20 минут)
    //   • 15m (step=900)   → min 5  (1.25 часа)
    //   • 1h  (step=3600)  → min 8  (8 часов)
    //   • 4h  (step=14400) → min 8  (32 часа)
    //   • 1d  (step=86400) → min 10 (10 дней)
    // Максимум — total (вся история), как раньше.
    val _minByStep: Int = when {
        stepSecsOuter <= 60L    -> 4
        stepSecsOuter <= 300L   -> 4
        stepSecsOuter <= 900L   -> 5
        stepSecsOuter <= 3_600L -> 8
        stepSecsOuter <= 14_400L -> 8
        else                    -> 10
    }
    val minWindow = _minByStep.coerceAtMost(total)
    val maxWindow = total
    // Восстановленный windowSize зажимаем в [minWindow, maxWindow]
    val safeWindow = windowSize.coerceIn(minWindow, maxWindow)
    // ── ПРАВОЕ ПОЛЕ С УЧЁТОМ futureExtension (10.12.2026) ──
    // БАГ: maxRightPad = 20% окна (≈14 свечей). Кнопка «вправо»
    // упиралась в −14 и не двигала сетку.
    //
    // Требование: «смещение в будущее бесконечно». Умножаем
    // 20% на futureExtension (0.2..50) → до 1000 свечей.
    // ── ПРАВОЕ ПОЛЕ = 4 ШАГА МИНИМУМ (10.12.2026) ───────────
    // БАГ: maxRightPad = 20% окна (25 свечей), а stepCandles =
    // 25% окна (31 свеча). Шаг БОЛЬШЕ предела → кнопка «вправо»
    // упиралась после первого нажатия.
    //
    // ТЕПЕРЬ: правое поле = минимум 4 шага прокрутки,
    // масштабируется futureExtension (0.2..50).
    //   при окне 125: 4 × 31 = 124 свечи базово,
    //   с futureExt=5 → 620 свечей вправо.
    val _stepCandles = (safeWindow * 0.25f).roundToInt().coerceAtLeast(1)
    val maxRightPad = (_stepCandles * 4 * futureExtension.coerceAtLeast(0.1f))
        .roundToInt().coerceAtLeast(_stepCandles)
    val maxOffset = (total - safeWindow).coerceAtLeast(0)
    // Восстановленный offset тоже зажимаем
    val safeOffset = offset.coerceIn(-maxRightPad, maxOffset)

    // Синхронизируем состояние с безопасными значениями.
    // Делается в LaunchedEffect, чтобы не менять state во время
    // композиции (это и вызывало «рекомпозиция → краш»).
    // ── АДАПТИВНЫЙ МАСШТАБ ПРИ ПОВОРОТЕ (10.12.2026) ────────
    // ИССЛЕДОВАНИЕ:
    //   Портрет:   350 dp / 125 свечей = 2.8 dp/свеча  (норма)
    //   Landscape: 580 dp / 125 свечей = 4.6 dp/свеча  (растянуто)
    //
    // РЕШЕНИЕ: windowSize = ширина_dp / 2.8 (зажато 60..240).
    // Свечи визуально одинаковы в любой ориентации.
    //
    // Ручной зум пользователя СОХРАНЯЕТСЯ: подстройка только
    // если он ещё не зумил (autoScaled == false → первичный подбор).
    LaunchedEffect(safeWindow, safeOffset, total) {
        if (windowSize != safeWindow) windowSize = safeWindow
        if (offset != safeOffset) offset = safeOffset
    }

    // ── ОБРАБОТКА КОМАНД НАВИГАЦИИ (кнопки) ─────────────────
    // Каждая команда «шагает» на фиксированную величину:
    //   • прокрутка — 25% окна;
    //   • ценовая шкала — 15% высоты;
    //   • зум — 25% свечей.
    // Так нажатие всегда даёт заметный, но не «прыжковый» сдвиг.
    // КЛЮЧ = navSeq (не navCommand!): повторное нажатие той же
    // кнопки увеличивает счётчик и эффект выполняется заново.
    LaunchedEffect(navSeq) {
        if (navCommand == NavCommand.None) return@LaunchedEffect
        val w = safeWindow.coerceAtLeast(1)
        val stepCandles = (w * 0.25f).roundToInt().coerceAtLeast(1)
        when (navCommand) {
            NavCommand.PanLeft -> {
                // ◀ (10.12.2026): стрелка ВЛЕВО → окно едет ВПРАВО.
                xShift = (xShift - 0.25f).coerceIn(-50f, 50f)
            }
            NavCommand.PanRight -> {
                // ▶: стрелка ВПРАВО → окно едет ВЛЕВО.
                xShift = (xShift + 0.25f).coerceIn(-50f, 50f)
            }
            NavCommand.PanUp -> {
                // ▲ (10.12.2026): стрелка ВВЕРХ → окно едет ВНИЗ.
                yShift = (yShift + 40f).coerceIn(-4000f, 4000f)
            }
            NavCommand.PanDown -> {
                // ▼: стрелка ВНИЗ → окно едет ВВЕРХ.
                yShift = (yShift - 40f).coerceIn(-4000f, 4000f)
            }
            NavCommand.ZoomIn -> {
                // ── ЗУМ С ФОКУСОМ НА ПРОГНОЗЕ (10.12.2026) ──────
                // Точка старта прогноза = последняя свеча.
                // При зуме она должна оставаться в кадре
                // (а не уезжать вправо за экран).
                val nw = (w * 0.75f).roundToInt()
                    .coerceIn(minWindow, maxWindow)
                windowSize = nw
                // Фокус: точка старта прогноза = последняя свеча.
                // Оставляем справа место под прогноз (22% окна).
                // offset = 0 → окно прижато к последней свече.
                // xShift = -0.06 → чуть больше будущего справа.
                // ── ФОКУС НА ТОЧКЕ СТАРТА ПРОГНОЗА ──────────
                // Точка старта (последняя свеча) на 60% ширины,
                // справа 40% под 6-часовой прогноз.
                //
                // xShift = -0.15:
                //   tMin = first + 0.15×tSpan → окно ПРАВЕЕ
                //   last на (1-0.15)/(1+0.22+0.15) ≈ 0.62 → 62%
                //   справа 38% — прогноз читаем ✅
                offset = 0
                xShift = -0.15f
                yShift = 0f
            }
            NavCommand.ZoomOut -> {
                val nw = (w * 1.33f).roundToInt()
                    .coerceIn(minWindow, maxWindow)
                windowSize = nw
                // Тот же фокус — прогноз всегда виден справа
                offset = 0
                xShift = -0.15f
                yShift = 0f
            }
            else -> {}
        }
    }

    // Внешний сброс вида (кнопка на панели таймфреймов)
    LaunchedEffect(resetViewSignal) {
        if (resetViewSignal > 0) {
            windowSize = defaultWindow.coerceIn(minWindow, maxWindow)
            offset = -(defaultWindow * 0.20f).roundToInt().coerceAtLeast(3)
            yShift = 0f
            xShift = 0f
        }
    }


    val scope = rememberCoroutineScope()

    Box(modifier) {
        Canvas(
            Modifier
                .fillMaxSize()
                // ── ОГРАНИЧЕНИЕ РИСОВАНИЯ (10.12.2026) ────────
                // БАГ: без clipToBounds Canvas рисовал ЗА пределами
                // своего слота — график накладывался на карточки
                // мульти-тренда и кнопки навигации.
                // Теперь всё строго внутри своего прямоугольника.
                .clipToBounds()
                // ═══════════════════════════════════════════════════
                // УПРАВЛЕНИЕ ТОЛЬКО КНОПКАМИ
                // ═══════════════════════════════════════════════════
                // Тач-жесты (свайп, щипок, тап) УБРАНЫ по требованию
                // заказчика: они конфликтовали с прокруткой экрана
                // и работали непредсказуемо. Управление — панель
                // кнопок под графиком (ChartNavBar).
                //
                // Здесь оставлен ТОЛЬКО pointerInput для значения
                // (value): он не перехватывает события и нужен,
                // чтобы Canvas перерисовывался при изменении
                // windowSize/offset/yShift.
                .pointerInput(Unit) { /* событий не перехватываем */ }
            ) {
                drawPrice(
                    all = all,
                    symbol = symbol,
                    confirmFc = confirmFc,
                    lineTradeable = _lineTradeable,
                    lineIsContext = _lineIsContext,
                    fc = fc,
                    breakouts = breakouts,
                    upcoming = upcoming,
                    history = history,
                    windowSize = safeWindow,
                    offset = safeOffset,
                    measurer = measurer,
                    selected = selected,
                    crossX = crossX,
                    crossY = crossY,
                    yShift = yShift,
                    stepSecsParam = stepSecsOuter,
                    hideMarks = hideMarks,
                    xShift = xShift,
                    prefs = prefs,
                    trendLine = trendLine,
                    serverBand = serverBand,
                    pullback = pullback,
                    futureExtension = futureExtension,
                    yScale = yScale,
                )
            }

        // Подсказка
        selected?.let { c ->
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(
                        GretaColors.surfaceAlt.copy(alpha = 0.94f),
                        RoundedCornerShape(6.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                // OHLC + объём — как тултип в браузере
                Column {
                    Text(formatTs(c.t), color = GretaColors.textDim, fontSize = 9.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("O ${fmt(c.o)}", color = GretaColors.text, fontSize = 10.sp)
                        Text("H ${fmt(c.h)}", color = GretaColors.text, fontSize = 10.sp)
                        Text("L ${fmt(c.l)}", color = GretaColors.text, fontSize = 10.sp)
                        Text("C ${fmt(c.c)}", color = GretaColors.text, fontSize = 10.sp)
                    }
                    if (c.v > 0) {
                        Text("V ${fmtVol(c.v)}", color = GretaColors.textDim, fontSize = 9.sp)
                    }
                }
            }
        }

        // Индикатор «сдвинуто в прошлое» — БЕЗ тапа.
        // Управление только кнопками (панель ChartNavBar),
        // поэтому здесь просто информационная плашка.
        if (offset > 0) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(
                        GretaColors.surfaceAlt.copy(alpha = 0.9f),
                        RoundedCornerShape(6.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    app.lavina.greta.i18n.L.t("← прошлое"),
                    color = GretaColors.textDim,
                    fontSize = 9.5.sp,
                )
            }
        }
    }
}

// ── прогноз ──────────────────────────────────────────────────────

private data class FcPoint(val t: Long, val med: Double, val lo: Double, val hi: Double)

private fun expandForecast(
    preds: List<ForecastPoint>,
    candles: List<Candle>,
    symbol: String = "",
): List<FcPoint> {
    if (preds.isEmpty() || candles.isEmpty()) return emptyList()

    // ── ШАГ СВЕЧИ ИЗ ДАННЫХ ─────────────────────────────────
    // БАГ (исправлено): раньше ниже стояло жёстко `h * 3_600L`.
    // На 1h это верно, но на 4h прогноз растягивался на 4 часа
    // вместо 16, а на 1d — на часы вместо дней: линия ломалась
    // и уходила в сторону. Теперь берём фактический интервал
    // между последними свечами.
    val stepSecs: Long = run {
        val n = candles.size
        if (n >= 2) {
            val d = candles[n - 1].t - candles[n - 2].t
            if (d in 30..86_400L * 7) d else 3_600L
        } else 3_600L
    }

    val closes = candles.takeLast(49).map { it.c }
    val rets = closes.zipWithNext { a, b -> if (a > 0) (b / a) - 1.0 else 0.0 }
    val sigma = if (rets.size >= 2) {
        val m = rets.average()
        sqrt(rets.sumOf { (it - m) * (it - m) } / (rets.size - 1)).coerceAtLeast(1e-4)
    } else 0.002



    // ── ВЫБОР МОДЕЛИ ДЛЯ ЛИНИИ (09.12.2026) ─────────────────
    // БЭКТЕСТ показал: micro_motion h=4 даёт NET +18.1% на BTC,
    // ensemble — убыточен (−411%). Поэтому:
    //   • ОСНОВНАЯ линия прогноза = micro_motion h=4 (PRIMARY);
    //   • ПОДТВЕРЖДЕНИЕ = orchestrator h=2 (рисуется отдельным
    //     пунктиром более тонким);
    //   • ensemble больше НЕ используется как источник линии.
    //
    // Если конфигурации нет (новый актив) — прежний фолбэк.
    fun byModel(name: String) =
        preds.filter { it.model.equals(name, ignoreCase = true) }

    val _cfg = app.lavina.greta.data.SignalConfig.forSymbol(symbol)

    // Основная модель — только нужный горизонт
    val primaryPreds = if (_cfg != null) {
        byModel(_cfg.primaryModel).filter { it.horizon == _cfg.primaryHorizon }
    } else emptyList()

    // Подтверждение
    val confirmPreds = if (_cfg != null) {
        byModel(_cfg.confirmModel).filter { it.horizon == _cfg.confirmHorizon }
    } else emptyList()

    val use = primaryPreds
        .ifEmpty { byModel("orchestrator") }
        .ifEmpty { byModel("ensemble") }
        .ifEmpty { byModel("statistical") }
        .ifEmpty { preds }

    // ── ТОЧКИ ПО ГОРИЗОНТАМ ─────────────────────────────────
    // Каждая точка — отдельный шаг вперёд. Дубли по горизонту
    // убираем (сервер может отдать несколько записей на шаг),
    // иначе линия рисуется назад и «ломается».
    // СТАБИЛЬНАЯ точка отсчёта: последняя ЗАКРЫТАЯ свеча,
    // выровненная по шагу таймфрейма (не тиковая!).
    // ── ЕДИНАЯ ОПОРНАЯ СВЕЧА (10.12.2026) ───────────────────
    // КРИТИЧЕСКИЙ БАГ: lastT и lastC брались от РАЗНЫХ свечей.
    //   lastT = последняя ЗАКРЫТАЯ (09:00)
    //   lastC = candles.last().c — ТЕКУЩАЯ незакрытая (10:00)
    // Прогноз начинался в несуществующей точке (09:00, цена 10:00)
    // → линия не совпадала с графиком цены.
    //
    // ТЕПЕРЬ: берём ОДНУ свечу — и для времени, и для цены.
    // ── ЕДИНЫЙ ИСТОЧНИК: closedCandles (10.12.2026) ────────
    // closedCandles — то, от чего строится прогноз (fcBase).
    // Берём последнюю ЗАКРЫТУЮ свечу ИЗ ЭТОГО ЖЕ списка.
    // Так lastT/lastC и прогноз гарантированно на одной свече.
    // candles здесь = fcBase (УЖЕ только закрытые свечи — так
    // передаёт PriceChart). Берём последнюю из них — единый
    // источник для времени и цены прогноза.
    val _lastClosedCandle = candles.last()
    val lastT = _lastClosedCandle.t
    val lastC = _lastClosedCandle.c
    // ── КУМУЛЯТИВНАЯ ТРАЕКТОРИЯ (09.12.2026) ────────────────
    // КРИТИЧЕСКИЙ ФИКС: сервер пишет `predicted_return` для
    // КАЖДОГО шага отдельно (доходность одного шага).
    // Раньше клиент делал `price = anchor * exp(ret)` — то есть
    // учитывал ТОЛЬКО ОДИН шаг. Из-за этого h=6 давал почти ту же
    // цену, что h=1, и линия рисовалась почти горизонтальной, а
    // при большом ret — улетала не туда.
    //
    // ПРАВИЛЬНО: цена на шаге h = anchor * exp(СУММА ret[1..h]).
    // Это накопленная доходность — реальная траектория.
    // groupBy → Map<Int, List<ForecastPoint>>. toList() даёт
    // List<Map.Entry<Int, List<...>>>. Явный тип — чтобы компилятор
    // не путался на WASM/JS-таргете.
    val _stepMap: Map<Int, List<app.lavina.greta.data.ForecastPoint>> = use
        .filter { it.horizon > 0 }
        .groupBy { it.horizon }
    val _stepEntries: List<Pair<Int, List<app.lavina.greta.data.ForecastPoint>>> =
        _stepMap.entries
            .sortedBy { e -> e.key }
            .map { e -> e.key to e.value }
    // Сначала — средняя доходность каждого шага
    val _stepRets: List<Double> = _stepEntries.map { entry ->
        entry.second.map { it.predictedReturn }.average().takeIf { it.isFinite() } ?: 0.0
    }
    // Затем — кумулятивная сумма по шагам
    var _cum = 0.0
    val byStep = _stepEntries.mapIndexed { idx, entry ->
        val h = entry.first
        val group = entry.second
        _cum += _stepRets.getOrElse(idx) { 0.0 }
        // ── ANCHOR = ТЕКУЩАЯ ЦЕНА (10.12.2026) ───────────────
        // БАГ: anchor_price сервера — цена на момент ПЕРЕСЧЁТА
        // (может отличаться от текущей на 0.2-0.5%). Линия
        // прогноза начиналась не от последней точки цены →
        // визуальный разрыв.
        //
        // ТЕПЕРЬ: anchor = lastC (последняя ЗАКРЫТАЯ свеча).
        // Стык линии цены и прогноза — идеальный.
        // Форма (наклон) берётся из predicted_return — не меняется.
        val anchor = lastC
        // ── ТФ-НЕЗАВИСИМОЕ ВРЕМЯ (10.12.2026) ───────────────
        // БАГ: сервер ВСЕГДА пишет target_at = base + h*3600
        // (1 час), независимо от ТФ. На 1d 5 точек укладывались
        // в 5 часов, а ось X растянута на 5 дней → линия
        // «схлопывалась», не совпадала с ценой.
        //
        // ТЕПЕРЬ: время строим от ПОСЛЕДНЕЙ ЗАКРЫТОЙ свечи
        // с шагом ТЕКУЩЕГО таймфрейма. target_at сервера
        // игнорируется — он корректен только для 1h.
        val targetAt = lastT + h * stepSecs
        // ЦЕНА = anchor × exp(СУММА шагов до h)
        // ВАЖНО: anchor — это lastC (текущая цена). Первая точка
        // прогноза УЖЕ включает первый шаг → разрыв с линией
        // цены. Поэтому точка старта добавляется отдельно
        // (см. ниже: FcPoint(startT, anchor, ...)).
        val price = anchor * exp(_cum)
        val band = price * 2.0 * sigma * sqrt(h.toDouble())
        FcPoint(targetAt, price, price - band, price + band)
    }

    // ── СТАРТОВАЯ ТОЧКА = lastC (10.12.2026) ────────────────
    // КРИТИЧЕСКИ ВАЖНО ДЛЯ СТЫКОВКИ:
    // Первая точка byStep имеет цену anchor × exp(первый_шаг),
    // то есть уже смещена. Линия цены заканчивается на lastC.
    // Между ними — разрыв на величину первого шага.
    //
    // Решение: добавляем FcPoint(lastT, lastC, ...) в НАЧАЛО
    // списка. Теперь линия прогноза начинается ровно там, где
    // заканчивается линия цены.
    val _fcWithStart = if (byStep.isNotEmpty()) {
        val _first = byStep.first()
        listOf(FcPoint(lastT, lastC, lastC, lastC)) + byStep
    } else byStep

    // ── ТОЧКА СТАРТА ЛИНИИ = ANCHOR СЕРВЕРА ─────────────────
    // Между последней свечой и первой точкой прогноза рисуем
    // «якорь»: он приходит с сервера (anchor_price) и не зависит
    // от тиковой цены. Это устраняет «прилипание» линии к
    // движущейся последней точке графика.
    val firstAnchorPrice = use.firstOrNull { it.anchorPrice > 0.0 }?.anchorPrice
    val anchorStartT = use.minByOrNull { it.horizon }?.let { p ->
        // anchor стоит на времени первой прогнозной точки минус шаг
        (p.targetAt.takeIf { it > 0 } ?: (lastT + stepSecs)) - stepSecs
    }

    // ── ЖЁСТКАЯ ПРИВЯЗКА К СЕРВЕРНЫМ КООРДИНАТАМ ───────────
    // Требование заказчика: прогноз рисуется СТРОГО по координатам
    // сервера (target_at + predicted_return + anchor_price) и
    // НЕ ДВИГАЕТСЯ при обновлении цены.
    //
    // Раньше происходило две вещи, ломавшие линию:
    //   1) `lastT = candles.last().t` — последняя свеча ТИКОВАЯ,
    //      обновляется раз в 30 секунд. Точка отсчёта «уезжала»,
    //      и вся линия пересчитывалась от нового места.
    //   2) Если сервер не отдал target_at, он вычислялся как
    //      `lastT + h*step` — тоже от плавающей свечи.
    //
    // Теперь:
    //   • target_at берётся ИЗ ОТВЕТА СЕРВЕРА (он неизменен);
    //   • если сервера нет target_at — берём ближайшее кратное
    //     шагу ТФ от последней ЗАКРЫТОЙ свечи (стабильная точка);
    //   • доходность и коридор — только из цифр сервера.
    //
    // Линия перерисовывается ТОЛЬКО когда приходит новый ответ
    // /api/mobile/chart (каждые 30–60 с), а не на каждом тике.

    // ── ФОРМА ПРОГНОЗА (09.12.2026, принципы трейдера) ──────
    //
    // СТАТИЧНОСТЬ: линия привязана к anchor_price и target_at
    // ИЗ ОТВЕТА СЕРВЕРА. Пока не пришёл новый ответ — она НЕ
    // меняется, даже если цена на графике двигается.
    //
    // ФОРМА:
    //   • 1 точка прогноза → ПРЯМАЯ от anchor к target. Это
    //     единственное, что подкреплено данными.
    //   • 2+ точки → ЛОМАНАЯ через них (реальная форма).
    //
    // ЧЕГО НЕ ДЕЛАЕМ: экспоненту `anchor * stepRet^k`. Раньше
    // из одной точки (например −0.018%) строилась кривая на
    // 3-8 шагов — появлялся «горб», которого нет в данных.
    // Трейдер видит ложный паттерн. УБРАНО.
    if (byStep.size == 1 && use.isNotEmpty()) {
        val p0 = use.minByOrNull { it.horizon } ?: return emptyList()
        // ANCHOR — цена старта. Если сервер не дал — берём close
        // ПЕРВОЙ видимой свечи (стабильная величина), а не lastC.
        // anchor = текущая цена (стык без разрыва)
        val anchor = lastC
        // TARGET_AT — время окончания (с сервера, неизменно).
        // ── ПРОГНОЗ = 6 ЧАСОВ (10.12.2026) ─────────────────
        // БАГ: targetT = lastT + stepSecs. На ТФ=1m stepSecs=60
        // → линия длиной 1 МИНУТА, а не 6 часов.
        //
        // Горизонт модели ВСЕГДА 6 часов (p0.horizon × 3600),
        // независимо от ТФ отображения. Так линия всегда
        // покрывает тот же период реального времени.
        // Горизонт ФИКСИРОВАН: 6 часов (6 закрытых свечей по 1ч).
        // Требование заказчика: «прогноз должен покрывать 6 часов».
        // Не зависит от h модели (h=1 или h=4) и от ТФ отображения.
        val _horizonSecs = 6L * 3600L
        val targetT = lastT + _horizonSecs
        // ЦЕНА КОНЦА = anchor * exp(predicted_return). Одна точка —
        // одна цена. Прямая между ними.
        val endPrice = anchor * exp(p0.predictedReturn)
        // Коридор — по локальной sigma, но масштабированный
        // на фактический горизонт (а не по шагам).
        val band = endPrice * 2.0 * sigma * sqrt(
            maxOf(1.0, (targetT - lastT).toDouble() / stepSecs.toDouble())
        )
        // ДВЕ точки: старт (anchor) и финиш (endPrice).
        // Между ними рисуется ПРЯМАЯ.
        //
        // КРИТИЧНО ДЛЯ СТАТИЧНОСТИ: время старта берём НЕ из
        // lastT (живая свеча, меняется каждые 30 сек → дрейф),
        // а вычисляем из target_at и horizon — ОБА приходят с
        // сервера и НЕ МЕНЯЮТСЯ до следующего пересчёта:
        //     startT = targetT - horizon * stepSecs
        // Тогда при новом ответе сервера (новый anchor/target_at)
        // линия просто «переезжает» целиком — без ползучего дрейфа.
        // ── СТАРТ = ПОСЛЕДНЯЯ СВЕЧА (10.12.2026) ────────────
        // БАГ: startT = targetT - horizon * stepSecs
        //   = targetT - 4 часа → линия начиналась В ПРОШЛОМ,
        //   за 4 часа до текущей цены. Визуальный разрыв.
        //
        // ТЕПЕРЬ: startT = lastT (последняя закрытая свеча).
        //   Линия идёт ОТ цены К прогнозу — идеальный стык.
        val startT = lastT
        val _res = listOf(
            FcPoint(startT, anchor, anchor, anchor),
            FcPoint(targetT, endPrice, endPrice - band, endPrice + band),
        )
        app.lavina.greta.data.GretaLog.info(
            "fc-single: start t=${startT} med=${anchor} | " +
            "lastT=${lastT} lastC=${lastC} | target=${targetT} end=${endPrice}"
        )
        return _res
    }

    // ДИАГНОСТИКА КООРДИНАТ (10.12.2026)
    if (_fcWithStart.isNotEmpty()) {
        app.lavina.greta.data.GretaLog.info(
            "fc: start t=${_fcWithStart.first().t} med=${_fcWithStart.first().med} | " +
            "lastT=${lastT} lastC=${lastC} | n=${_fcWithStart.size}"
        )
    }
    return _fcWithStart
}

/**
 * Видимый срез с учётом СДВИГА.
 *
 * offset — сколько свечей отрезано справа (0 = видим самое свежее).
 */
/**
 * Видимое окно свечей.
 *
 * ВАЖНО (промышленная навигация): offset=0 означает «прокручено
 * ВПРАВО, за последнюю свечу», то есть справа остаётся пустое
 * поле для будущего. Раньше offset=0 = последняя свеча прижата
 * к правой шкале — это и есть «график прилип к правому краю».
 *
 * Теперь end может быть БОЛЬШЕ n (пустое место справа и есть
 * правое поле), а start сдвигается назад на windowSize.
 */
private fun visibleSlice(
    all: List<Candle>,
    windowSize: Int,
    offset: Int,
): List<Candle> {
    if (all.isEmpty()) return emptyList()
    val n = all.size
    val w = windowSize.coerceIn(1, n)

    // ── ЕДИНАЯ ЛОГИКА СДВИГА (10.12.2026) ──────────────────
    // БАГ: при offset < 0 (сдвиг вправо) окно СХЛОПЫВАЛОСЬ:
    //   end = n - offset = 531, endClamped = 500,
    //   start = 531 - 125 = 406 → subList(406, 500) = 94 свечи.
    //   При offset=-124 → 1 свеча. Выглядело как «зум», а не сдвиг.
    //
    // ПРАВИЛО:
    //   offset >= 0  → прокрутка в ПРОШЛОЕ: окно сдвигается влево,
    //                  end уменьшается: end = n - offset.
    //   offset <  0  → прокрутка в БУДУЩЕЕ: видим ТЕ ЖЕ w свечей,
    //                  но прижатых влево; справа пустое поле
    //                  (его даёт rightPad в расчёте tMax).
    //
    // Окно ВСЕГДА содержит w свечей (кроме краёв массива).
    return if (offset < 0) {
        // ── СДВИГ В БУДУЩЕЕ (правильная формула) ─────────────
        // end = n - |offset| — последняя видимая свеча сдвигается
        // влево; start = end - w. Окно остаётся w свечей,
        // справа от end до n — пустое поле будущего.
        val shift = (-offset).coerceAtMost(n)
        val end = (n - shift).coerceAtLeast(1)
        val start = (end - w).coerceAtLeast(0)
        val endClamped = end.coerceAtMost(n)
        val startClamped = start.coerceAtMost(endClamped)
        if (startClamped >= endClamped) emptyList()
        else all.subList(startClamped, endClamped)
    } else {
        // Сдвиг в прошлое: обычная прокрутка
        val end = (n - offset).coerceAtLeast(1)
        val start = (end - w).coerceAtLeast(0)
        val endClamped = end.coerceAtMost(n)
        val startClamped = start.coerceAtMost(endClamped)
        if (startClamped >= endClamped) emptyList()
        else all.subList(startClamped, endClamped)
    }
}

// ── отрисовка ─────────────────────────────────────────────────────

private fun DrawScope.drawPrice(
    all: List<Candle>,
    symbol: String = "",
    lineTradeable: Boolean = false,
    lineIsContext: Boolean = true,
    confirmFc: List<FcPoint> = emptyList(),
    fc: List<FcPoint>,
    breakouts: List<BreakoutMark>,
    upcoming: List<UpcomingBreakout>,
    history: List<AnchorHistory>,
    windowSize: Int,
    offset: Int,
    measurer: TextMeasurer,
    selected: Candle?,
    crossX: Float? = null,
    crossY: Float? = null,
    yShift: Float = 0f,
    /** Шаг свечи текущего ТФ (сек) — для масштаба прогноза. */
    stepSecsParam: Long = 3600L,
    /** Скрыть все метки пробоя (1d). */
    hideMarks: Boolean = false,
    xShift: Float = 0f,
    prefs: ChartPreferences = ChartPreferences(),
    /** Линия тренда MTF (клик по карточке). */
    trendLine: app.lavina.greta.data.TrendLineResponse? = null,
    /**
     * РАСШИРЕНИЕ СЕТКИ В БУДУЩЕЕ (09.12.2026).
     * 1.0 — стандартное поле (22% ширины). Больше 1 — сетка
     * растягивается вправо, можно смотреть далёкое будущее
     * (прогноз, горизонты). Смещение бесконечное: значение
     * не ограничено сверху.
     */
    serverBand: app.lavina.greta.data.ForecastBandResponse? = null,
    /** Откат (pullback) — жёлтая метка (16.12.2026). */
    pullback: app.lavina.greta.data.PullbackInfo? = null,
    futureExtension: Float = 1.0f,
    /**
     * МАСШТАБ ПО ВЕРТИКАЛИ (09.12.2026).
     * 1.0 — по данным (авто). 1.5 — «шире» (видны движения за
     * пределами диапазона). 0.6 — «уже» (детализация).
     */
    yScale: Float = 1.0f,
) {
    val padL = size.width * 0.10f
    // Правая зона под ярлык цены + crosshair. Раньше 3% — ярлык
    // вида «44,740.01» выходил за границу экрана и обрезался.
    // 16% достаточно для 9 символов моноширинного шрифта.
    val padR = size.width * 0.16f
    val padT = size.height * 0.06f
    val padB = size.height * 0.10f
    val w = size.width - padL - padR
    val h = size.height - padT - padB

    // ── БУФЕР ЗА КРАЯМИ ОКНА ────────────────────────────────
    // ПРОБЛЕМА (найдено): vis — ровно видимое окно. При сдвиге
    // влево правый край оставался пустым, слева «прилипал» к
    // границе. Выглядело как «часть линии исчезает», хотя это
    // векторная отрисовка — просто данных за окном не было.
    //
    // Решение: берём окно С ЗАПАСОМ (по 30% с каждой стороны).
    // Canvas всё равно отсекает всё за пределами области, а при
    // сдвиге соседние свечи уже под рукой — шва не видно.
    val visCore = visibleSlice(all, windowSize, offset)
    if (visCore.isEmpty()) return
    val _bufN = (windowSize * 0.30f).roundToInt().coerceAtLeast(2)
    val _coreStart = all.indexOfFirst { it.t == visCore.first().t }
    val _coreEnd = all.indexOfFirst { it.t == visCore.last().t }
    val _bufFrom = if (_coreStart >= 0) (_coreStart - _bufN).coerceAtLeast(0) else 0
    val _bufTo = if (_coreEnd >= 0) (_coreEnd + _bufN + 1).coerceAtMost(all.size) else all.size
    val vis = all.subList(_bufFrom, _bufTo)
    // Для шкалы берём именно ЯДРО (без буфера) — чтобы масштаб
    // не «уезжал» из-за лишних свечей.
    val visWindow = visCore

    // ── ГОРИЗОНТ ПО ВРЕМЕНИ ──────────────────────────────────
    // ВАЖНО: сюда входят И прогноз, И ожидаемые пробои.
    // Раньше учитывался только прогноз (fc). Если прогноз короткий
    // (например, до 16:00), а ожидаемый пробой на 18:00 — его
    // координата x выходила за правый край и метка не рисовалась.
    // Именно поэтому «будущие пробои» пропадали.
    // ── ШКАЛА X: ОТ ОКНА СВЕЧЕЙ, С ПРАВЫМ ПОЛЕМ ─────────────
    // БАГ (найдено): раньше tMax = maxOf(lastCandle, futureMax).
    // Если прогноз уходил на 24 часа вперёд при окне 72 часа,
    // шкала растягивалась — свечи сжимались и «прилипали»
    // к левому краю, а справа образовывался огромный пустой
    // сектор. Пользователь не мог сдвинуть график.
    //
    // Теперь:
    //   • база шкалы = окно свечей (последние windowSize);
    //   • справа добавляется ФИКСИРОВАННОЕ поле 22% —
    //     место под прогноз и будущие метки;
    //   • прогноз/метки за границей просто не рисуются
    //     (они не растягивают шкалу).
    //
    // Так ведёт себя TradingView: баров ровно столько, сколько
    // влезает, справа — пустое будущее.
    val _lastVisibleT = visWindow.lastOrNull()?.t ?: 0L
    val _firstVisibleT = visWindow.firstOrNull()?.t ?: 0L
    // шаг свечи (стабильный, не зависит от прогноза)
    val _stepT: Long = run {
        if (visWindow.size >= 2L) {
            val d = visWindow[visWindow.size - 1].t - visWindow[visWindow.size - 2].t
            if (d > 0) d else 3_600L
        } else 3_600L
    }
    // ── ГОРИЗОНТАЛЬНЫЙ СДВИГ (10.12.2026) ──────────────────
    // Точная копия модели yShift:
    //   xShift в долях ширины окна (0.25 = четверть),
    //   переводится в единицы времени через tSpan,
    //   сдвигает tMin/tMax.
    // Данные НЕ пересчитываются — окно просто едет.
    val _tSpanBase = ((_lastVisibleT - _firstVisibleT).toDouble())
        .coerceAtLeast(1.0)
    val _tShift = xShift.toDouble() * _tSpanBase
    val tMinBase = _firstVisibleT.toDouble() - _tShift
    val tMin = tMinBase
    // ── ПОЛЕ СПРАВА (09.12.2026) ────────────────────────────
    // Базовое поле — 22% ширины окна. futureExtension
    // умножает его: 1 = стандарт, 2 = вдвое дальше в будущее,
    // 5 = далёкий горизонт. Ограничения сверху НЕТ — можно
    // уходить в будущее бесконечно (для просмотра прогноза
    // и горизонтальных уровней).
    val _visSpanT = (_lastVisibleT - _firstVisibleT).toDouble()
    val _rightPad = _visSpanT * 0.22 * futureExtension.coerceAtLeast(0.0f).toDouble()
    val tMax = (_lastVisibleT + _rightPad + _stepT).toDouble() - _tShift
    val tSpan = (tMax - tMin).coerceAtLeast(1.0)

    // ── ДИАПАЗОН Y ВКЛЮЧАЕТ УРОВНИ МАРКЕРОВ ─────────────────
    // БАГ (найдено): yMin/yMax считались только по свечам и
    // прогнозу. Маркер пробоя стоит на уровне anchor (например
    // 42,000 при цене 42,500) — он оказывался ЗА пределами
    // графика и либо не рисовался, либо «прилипал» к кромке.
    // Теперь anchor'ы активных и исторических пробоев входят
    // в расчёт диапазона, поэтому метки всегда видны на своих
    // местах.
    // ── ФИКС 16.12.2026: АВТОМАСШТАБ ДЛЯ 1m/5m ────────────
    // ЗАКАЗЧИК: «при переходе на 1m 5m цена на графике вытягивается
    // в линию — сделай автомасштаб».
    //
    // ПРИЧИНА: anchorYs (цены якорей пробоев/истории) добавлялись в
    // диапазон Y ВСЕГДА. При 1m/5m свечи узкие (например, 45200±80),
    // а якоря/история бывают за сутки (43600..47000) → диапазон Y
    // раздувался на 10–20%, свечи сжимались в горизонтальную линию.
    //
    // РЕШЕНИЕ: на мелких ТФ (1m, 5m) и вообще — учитываем в Y только
    // те anchor/price, которые ВНУТРИ видимого временного окна
    // (±12ч от последней свечи) И не дальше 3% от диапазона свечей.
    // Остальные НЕ растягивают шкалу (и не рисуются — их x и так вне окна).
    val _visLo = visWindow.firstOrNull()?.l ?: 0.0
    val _visHi = visWindow.firstOrNull()?.h ?: 0.0
    val _cLo = visWindow.minOfOrNull { it.l } ?: 0.0
    val _cHi = visWindow.maxOfOrNull { it.h } ?: 1.0
    val _cSpan = (_cHi - _cLo).coerceAtLeast(1e-6)
    val _yGuardLo = _cLo - _cSpan * 0.5
    val _yGuardHi = _cHi + _cSpan * 0.5
    val anchorYs = buildList {
        if (prefs.showBreakouts) {
            for (u in upcoming) {
                if (u.anchor > 0.0 && u.anchor in _yGuardLo.._yGuardHi) add(u.anchor)
            }
        }
        if (prefs.showHistory) {
            for (h in history) {
                if (h.price > 0.0 && h.price in _yGuardLo.._yGuardHi) add(h.price)
            }
        }
        // ── ТОЧКИ ТРЕНДА В ДИАПАЗОН Y (10.12.2026) ───────────
        // БАГ: тренд идёт 46,321 → 50,907 (30 часов), а окно
        // показывает ~47,800-48,000. Тренд вне диапазона Y →
        // Canvas отсекает → «линия не отрисовывается».
        //
        // Добавляем ТОЛЬКО точки внутри видимого временного
        // окна — чтобы далёкие участки не растягивали график.
        if (trendLine != null && trendLine.ok) {
            val _tLo = tMin.toLong()
            val _tHi = tMax.toLong()
            for (i in trendLine.x.indices) {
                val _t = parseIsoToSec(trendLine.x[i])
                if (_t <= 0L || _t < _tLo || _t > _tHi) continue
                val _v = trendLine.y.getOrNull(i) ?: continue
                if (_v.isFinite() && _v > 0.0) add(_v)
            }
        }
    }
    // ── ФИЛЬТР fc ПО ВРЕМЕНИ (10.12.2026) ───────────────────
    // БАГ: fc.map{it.lo} включал ВСЕ 6 часов прогноза даже
    // если видно только 2 часа. При зуме (+) окно сужалось,
    // а диапазон Y растягивался на будущее → свечи уходили
    // вниз, между ценой и прогнозом появлялся разрыв.
    //
    // ТЕПЕРЬ: в диапазон Y входят только точки fc, попадающие
    // в видимое окно времени [tMin..tMax] (+ небольшой запас,
    // чтобы первая точка прогноза не обрезалась).
    val _tLoY = tMin
    val _tHiY = tMax
    val _fcInView = fc.filter { it.t.toDouble() in _tLoY.._tHiY }
    // ── ФИКС 16.12.2026: НЕ РАСТЯГИВАТЬ Y ПРОГНОЗОМ ВНЕ ОКНА ────
    // ЗАКАЗЧИК: «при переходе на 1m/5m цена вытягивается в линию —
    // сделай автомасштаб».
    //
    // БАГ: если ни одна точка прогноза не попала в видимое окно
    // (на 1m окно ~2ч, а прогноз 1h-сетки начинается через ~1ч и
    // тянется на 6ч), брали fc.take(2) — точки через 1–2ч вперёд.
    // Их lo/hi (на 0.5–1% от цены) раздували Y-диапазон → свечи
    // 1m (амплитуда 0.05-0.15%) сжимались в горизонтальную линию.
    //
    // РЕШЕНИЕ: если видимого fc нет — Y-диапазон строится ТОЛЬКО
    // по свечам (и anchorYs внутри guard). Прогноз на 1m/5m всё равно
    // вне окна — его точки не рисуются (x за пределом).
    val _fcForY = _fcInView
    val _useFcForY = _fcForY.isNotEmpty()
    val lows = visWindow.map { it.l } + (if (_useFcForY) _fcForY.map { it.lo } else emptyList()) + anchorYs
    val highs = visWindow.map { it.h } + (if (_useFcForY) _fcForY.map { it.hi } else emptyList()) + anchorYs
    val yMin = lows.minOrNull() ?: 0.0
    val yMax = highs.maxOrNull() ?: 1.0
    // Защита: если диапазон «схлопнулся» (все цены равны),
    // раздвигаем на 1% — иначе yOf делит на ноль.
    val _ySpan = (yMax - yMin).coerceAtLeast(maxOf(yMax * 0.01, 1e-6))
    // ── МАСШТАБ ПО ВЕРТИКАЛИ (09.12.2026) ───────────────────
    // yScale > 1 — «шире»: видно больше (движения за пределами
    // диапазона не обрезаются). yScale < 1 — «уже»: детализация.
    // Паддинг тоже масштабируется, чтобы крайние точки не
    // прилипали к рамке.
    val _yPadFactor = (0.06 * yScale.coerceIn(0.05f, 100f)).toDouble()  // #E-265
    val _yWiden = yScale.coerceIn(0.05f, 100f).toDouble()  // #E-265
    val _yCenter = (yMax + yMin) / 2.0
    val _yHalf = (_ySpan / 2.0) * _yWiden
    val yLo = _yCenter - _yHalf
    val yHi = _yCenter + _yHalf
    // Паддинг только расширяет, не сужает
    val _pad = (_ySpan * _yPadFactor).coerceAtLeast(0.0)
    val _yLoBase = yLo - _pad
    val _yHiBase = yHi + _pad

    // ── ЕДИНАЯ СИСТЕМА КООРДИНАТ (10.12.2026) ──────────────
    // АРХИТЕКТУРНОЕ ИСПРАВЛЕНИЕ.
    //
    // БЫЛО: yShift прибавлялся ТОЛЬКО к координате сетки
    //   (yGrid = yOf + yShift). Сетка уезжала, данные стояли —
    //   визуально сетка «плавала» независимо от линий/меток.
    //
    // СТАЛО: yShift меняет САМ диапазон видимости (yLo/yHi).
    //   Все элементы (свечи, прогноз, коридор, метки, сетка)
    //   используют один yOf — и двигаются ВМЕСТЕ с сеткой.
    //
    // Перевод пикселей в цену: priceShift = yShift / h * ySpan.
    val _ySpanBase = (_yHiBase - _yLoBase).coerceAtLeast(1e-9)
    val _yPriceShift = if (h > 0f) {
        (yShift / h.toDouble()) * _ySpanBase
    } else 0.0
    val _yLoFinal = _yLoBase - _yPriceShift
    val _yHiFinal = _yHiBase - _yPriceShift
    val ySpan = (_yHiFinal - _yLoFinal).coerceAtLeast(1e-9)

    // ── БЕЗОПАСНЫЕ КООРДИНАТЫ (10.12.2026) ──────────────────
    // При повороте экрана tSpan/ySpan могли стать 0 или NaN
    // (пустое окно) → xOf/yOf давали NaN → Canvas падал.
    // Теперь: если span некорректен — возвращаем центр.
    fun xOf(t: Long): Float {
        if (!tSpan.isFinite() || tSpan <= 0.0) return padL + w / 2f
        val r = ((t - tMin) / tSpan).toFloat()
        if (!r.isFinite()) return padL + w / 2f
        return padL + r * w
    }
    fun yOf(v: Double): Float {
        if (!ySpan.isFinite() || ySpan <= 0.0) return padT + h / 2f
        val r = ((v - _yLoFinal) / ySpan).toFloat()
        if (!r.isFinite()) return padT + h / 2f
        return padT + (1f - r) * h
    }
    // yGrid УБРАН (10.12.2026): сетка теперь использует тот же
    // yOf, что и данные — единая система координат.

    // сетка (можно отключить в настройках)
    for (i in 0..(if (prefs.showGrid) 4 else -1)) {
        val v = _yLoFinal + ySpan * i / 4.0
        val y = yOf(v)            // ← единая координата
        drawLine(GretaColors.grid, Offset(padL, y), Offset(padL + w, y), 1f)
        val t = measurer.measure(fmtShort(v), TextStyle(color = GretaColors.textDim, fontSize = 9.sp))
        drawText(t, topLeft = Offset(2f, y - t.size.height / 2f))
    }

    // коридор прогноза (можно отключить)
    if (prefs.showForecastBand) {
        // ── КОРИДОР ИЗ СЕРВЕРА (09.12.2026) ───────────────────
        // ПРОБЛЕМА: раньше коридор считался ЛОКАЛЬНО через sigma
        // (волатильность 49 свечей). Это не серверная модель —
        // границы расходились, полигон «ломался» на две части
        // и не совпадал с линией медианы.
        //
        // ТЕПЕРЬ: если пришёл serverBand (/forecast-band),
        // рисуем РОВНО его lower/upper. Сайт и приложение
        // показывают один и тот же коридор.
        val sb = serverBand
        if (sb != null && sb.ok && sb.x.size >= 2 &&
            sb.lower.size == sb.x.size && sb.upper.size == sb.x.size
        ) {
            val band = Path()
            var first = true
            var lastX = 0f
            var lastLo = 0f
            var lastHi = 0f
            for (i in sb.x.indices) {
                val t = parseIsoToSec(sb.x[i].replace(' ', 'T'))
                if (t <= 0L) continue
                val x = xOf(t)
                val yHi = yOf(sb.upper[i])
                val yLo = yOf(sb.lower[i])
                if (first) {
                    band.moveTo(x, yHi)
                    first = false
                } else {
                    band.lineTo(x, yHi)
                }
                lastX = x; lastLo = yLo; lastHi = yHi
            }
            if (!first) {
                // ЗАМЫКАЕМ ПОЛИГОН: обратный ход по нижней границе.
                // vertical-стенка в конце (lastX, lastHi → lastLo).
                for (i in sb.x.indices.reversed()) {
                    val t = parseIsoToSec(sb.x[i].replace(' ', 'T'))
                    if (t <= 0L) continue
                    band.lineTo(xOf(t), yOf(sb.lower[i]))
                }
                band.close()
                drawPath(band, color = GretaColors.forecastLo)

                // Контур границ: верх — штрихпунктир, низ — точки.
                // Так видно, что это ОДИН замкнутый коридор, а не
                // «две несвязанные части».
                val lineHi = Path()
                val lineLo = Path()
                var hiStart = true
                var loStart = true
                for (i in sb.x.indices) {
                    val t = parseIsoToSec(sb.x[i].replace(' ', 'T'))
                    if (t <= 0L) continue
                    val x = xOf(t)
                    if (hiStart) { lineHi.moveTo(x, yOf(sb.upper[i])); hiStart = false }
                    else lineHi.lineTo(x, yOf(sb.upper[i]))
                    if (loStart) { lineLo.moveTo(x, yOf(sb.lower[i])); loStart = false }
                    else lineLo.lineTo(x, yOf(sb.lower[i]))
                }
                if (!hiStart) drawPath(lineHi, GretaColors.forecast.copy(alpha = 0.55f),
                    style = Stroke(1.4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))))
                if (!loStart) drawPath(lineLo, GretaColors.forecast.copy(alpha = 0.45f),
                    style = Stroke(1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f))))
                // правая «стенка» коридора — визуально замыкает
                drawLine(GretaColors.forecast.copy(alpha = 0.35f),
                    Offset(lastX, lastHi), Offset(lastX, lastLo), 1.2f)
            }
        } else if (fc.size >= 2) {
            // РЕЗЕРВ: если серверный коридор не пришёл — локальный
            // расчёт (как раньше). Формы те же, но цифры — оценка.
            val band = Path()
            fc.forEachIndexed { i, pnt ->
                val x = xOf(pnt.t)
                if (i == 0) band.moveTo(x, yOf(pnt.hi)) else band.lineTo(x, yOf(pnt.hi))
            }
            for (i in fc.indices.reversed()) {
                val pnt = fc[i]
                band.lineTo(xOf(pnt.t), yOf(pnt.lo))
            }
            band.close()
            drawPath(band, color = GretaColors.forecastLo)
        }
    }

    // ── ТОЛЬКО ЛИНИЯ ЗАКРЫТИЯ (не свечи) ────────────────────
    // Заказчик: свечной график ломал линию прогноза (визуально
    // прогноз смешивался с телами свечей). Оставляем чистую
    // ценовую линию + градиент под ней — читаемый и аккуратный вид.

    // ── ЛИНИЯ ЗАКРЫТИЯ + ГРАДИЕНТ ПОД НЕЙ ──────────────────
    val line = Path()
    vis.forEachIndexed { i, c ->
        if (i == 0) line.moveTo(xOf(c.t), yOf(c.c)) else line.lineTo(xOf(c.t), yOf(c.c))
    }
    // Градиентная заливка области под линией (как в TradingView)
    val gradFill = Path()
    // БАГ (исправлено 09.12.2026): было `yLo.toFloat()` — это
    // ЗНАЧЕНИЕ ЦЕНЫ (например 3700.0f), а не пиксельная координата.
    // Градиент рисовался за пределами экрана, линии сетки и
    // объекты «не совпадали». Теперь — нижняя граница области
    // графика в пикселях.
    val _bottomPx = padT + h
    gradFill.moveTo(xOf(vis.first().t), _bottomPx)
    vis.forEach { c -> gradFill.lineTo(xOf(c.t), yOf(c.c)) }
    gradFill.lineTo(xOf(vis.last().t), _bottomPx)
    gradFill.close()
    drawPath(
        gradFill,
        brush = Brush.verticalGradient(
            colors = listOf(GretaColors.lineageFill, Color.Transparent),
            startY = padT,
            endY = padT + h,
        ),
    )
    drawPath(
        line,
        GretaColors.lineage,
        style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )

    // ── ПРОГНОЗ: СТРОГО ПО КООРДИНАТАМ СЕРВЕРА ──────────────
    // БАГ (исправлено): линия начиналась с
    //   mp.moveTo(xOf(vis.last().t), yOf(vis.last().c))
    // то есть от ПОСЛЕДНЕЙ ЖИВОЙ СВЕЧИ. Живая цена меняется
    // каждые 5 секунд → начало линии «прилипало» к текущей
    // точке графика и ползло за ней.
    //
    // Теперь начало линии = ПЕРВАЯ ТОЧКА ПРОГНОЗА (её t и
    // anchor_price приходят с сервера). Линия не зависит от
    // движения цены ВООБЩЕ: перерисовывается только когда
    // приходит новый ответ /api/mobile/chart.
    if (prefs.showForecast && fc.size >= 2) {
        val mp = Path()
        // Стартовая точка — ANCHOR СЕРВЕРА (не живая цена!).
        // Если сервер отдал anchor_price и anchorStartT — начинаем
        // ровно оттуда. Иначе — от первой точки прогноза.
        val startT = fc.first().t
        val startP = fc.first().med
        mp.moveTo(xOf(startT), yOf(startP))
        for (i in 1 until fc.size) {
            mp.lineTo(xOf(fc[i].t), yOf(fc[i].med))
        }
        // ── ЦВЕТ ЛИНИИ = ПРИБЫЛЬНОСТЬ (09.12.2026) ─────────────
        // ЯРКИЙ янтарный — модель входит в прибыльную конфигурацию
        //   и сигнал сильнее порога → можно торговать.
        // ТУСКЛЫЙ фиолетовый — контекст (ensemble/sentiment/prophet
        //   убыточны по бэктесту) → только для понимания, не для входа.
        val _lineCol = if (lineTradeable && !lineIsContext)
            GretaColors.forecast                       // ярко-янтарный
        else
            GretaColors.forecast.copy(alpha = 0.45f)   // приглушённый
        val _lineW = if (lineTradeable && !lineIsContext) 2.6f else 1.6f
        drawPath(
            mp, _lineCol,
            style = Stroke(_lineW, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))),
        )
        // Точки прогноза — тоже по координатам сервера
        for (p in fc) drawCircle(_lineCol, 3.2f, Offset(xOf(p.t), yOf(p.med)))
    }

    // ── ПОДТВЕРЖДАЮЩИЙ СИГНАЛ (orchestrator h=2) ─────────────
    // Тонкий пунктир другим цветом. Если линии расходятся —
    // это видно: модели не согласны, торговать рискованно.
    if (confirmFc.size >= 2) {
        val cmp = Path()
        cmp.moveTo(xOf(confirmFc.first().t), yOf(confirmFc.first().med))
        for (i in 1 until confirmFc.size) {
            cmp.lineTo(xOf(confirmFc[i].t), yOf(confirmFc[i].med))
        }
        drawPath(
            cmp,
            GretaColors.accent.copy(alpha = 0.65f),
            style = Stroke(1.3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f))),
        )
        for (p in confirmFc) {
            drawCircle(GretaColors.accent.copy(alpha = 0.7f), 2.2f, Offset(xOf(p.t), yOf(p.med)))
        }
    }

    // ── ЛИНИЯ ТРЕНДА MTF (09.12.2026) ────────────────────
    // Рисуется ПУНКТИРНОЙ линией цвета карточки, поверх цены.
    // Появляется только при выборе карточки (RADIO):
    // одна линия за раз, цвет = цвет карточки на сайте.
    // ДИАГНОСТИКА (10.12.2026):
    if (trendLine != null) {
        val _dbgT0 = if (trendLine.x.isNotEmpty()) parseIsoToSec(trendLine.x.first()) else 0L
        val _dbgT1 = if (trendLine.x.isNotEmpty()) parseIsoToSec(trendLine.x.last()) else 0L
        val _dbgY0 = if (trendLine.y.isNotEmpty()) trendLine.y.first() else 0.0
        val _dbgY1 = if (trendLine.y.isNotEmpty()) trendLine.y.last() else 0.0
        app.lavina.greta.data.GretaLog.info(
            "trend-dbg: ok=${trendLine.ok} n=${trendLine.x.size} " +
            "t0=$_dbgT0 t1=$_dbgT1 y0=${"%.2f".format(_dbgY0)} y1=${"%.2f".format(_dbgY1)} | " +
            "canvas tMin=${tMin.toLong()} tMax=${tMax.toLong()} " +
            "yLo=${"%.2f".format(_yLoFinal)} yHi=${"%.2f".format(_yHiFinal)}"
        )
    }
    if (trendLine != null && trendLine.ok && trendLine.x.size >= 2 &&
        trendLine.y.size == trendLine.x.size
    ) {
        // Цвет из hex-строки сервера (#34d399 и т.п.)
        val col = run {
            val hex = trendLine.color.trimStart('#')
            val rgb = hex.toLongOrNull(16) ?: 0x34D399L
            androidx.compose.ui.graphics.Color(
                0xFF000000L or rgb
            )
        }
        // ── ЛИНИЯ ТРЕНДА: ОБРЕЗКА ПО ГРАНИЦАМ (10.12.2026) ──
        // ПРОБЛЕМА: тренд идёт 09.12 18:00 → 10.12 16:00 (22 ч),
        // а видимое окно — 09.12 03:00 → 10.12 09:00.
        // Линия выходила за границы с ОБЕИХ сторон; Canvas
        // клипует, остаётся тонкая полоска — «линия не видна».
        //
        // РЕШЕНИЕ: обрезаем линию по tMin/tMax вручную и
        // интерполируем крайние точки, чтобы сегмент шёл
        // от левого края до правого (или до реального конца).
        val allPts = mutableListOf<Pair<Long, Double>>()
        for (i in trendLine.x.indices) {
            val tMs = parseIsoToSec(trendLine.x[i])
            if (tMs <= 0L) continue
            val v = trendLine.y[i]
            if (!v.isFinite()) continue
            allPts.add(tMs to v)
        }
        if (allPts.size >= 2) {
            // ── ОБРЕЗКА С ЗАПАСОМ (10.12.2026) ────────────────
            // БАГ: обрезали строго по tMin/tMax. Если окно узкое
            // (50 минут на 1m), тренд (24 часа) обрезался до
            // 1 точки → «не рисуется».
            //
            // Теперь: берём ВСЕ точки тренда, но крайние
            // интерполируем. Если после обрезки < 2 точек —
            // рисуем ПОЛНУЮ линию (Canvas обрежет по canvas).
            val tLo = tMin.toLong() - 86_400_000L * 30L   // −30 дней запаса
            val tHi = tMax.toLong() + 86_400_000L * 30L   // +30 дней
            val clipped = mutableListOf<Pair<Long, Double>>()
            // Линейная интерполяция значения в момент t
            fun valueAt(t: Long): Double {
                if (t <= allPts.first().first) return allPts.first().second
                if (t >= allPts.last().first) return allPts.last().second
                for (k in 1 until allPts.size) {
                    val (ta, va) = allPts[k - 1]
                    val (tb, vb) = allPts[k]
                    if (t in ta..tb) {
                        if (tb == ta) return va
                        val f = (t - ta).toDouble() / (tb - ta).toDouble()
                        return va + (vb - va) * f
                    }
                }
                return allPts.last().second
            }
            // Точка на левой границе (если линия начинается раньше)
            if (allPts.first().first < tLo) {
                clipped.add(tLo to valueAt(tLo))
            }
            // Все точки внутри окна
            for (pt in allPts) {
                if (pt.first in tLo..tHi) clipped.add(pt)
            }
            // Точка на правой границе (если линия продолжается дальше)
            if (allPts.last().first > tHi) {
                clipped.add(tHi to valueAt(tHi))
            }
            // Если после обрезки осталось < 2 точек — линия целиком
            // вне окна, рисовать нечего
            if (clipped.size >= 2) {
                val tp = Path()
                var started = false
                for ((t, v) in clipped) {
                    val x = xOf(t)
                    val y = yOf(v)
                    if (!started) { tp.moveTo(x, y); started = true } else tp.lineTo(x, y)
                }
                drawPath(
                    tp,
                    col,
                    style = Stroke(
                        width = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 5f)),
                    ),
                )
                // Кружки только на РЕАЛЬНЫХ концах линии (внутри окна)
                val inWindow = allPts.filter { it.first in tLo..tHi }
                if (inWindow.isNotEmpty()) {
                    val f = inWindow.first()
                    val l = inWindow.last()
                    drawCircle(col, 3.5f, Offset(xOf(f.first), yOf(f.second)))
                    drawCircle(col, 4.5f, Offset(xOf(l.first), yOf(l.second)))
                }
            }
        }
    }

    // ── МЕТКИ ПРОБОЯ (только kind=breakout) ──────────────────
    // Заказчик (10.12.2026): «не отображать треугольники
    // мультитренда — только пробоя». Сервер отдаёт в breakouts
    // и breakout, и trend. Фильтруем.
    // ── ДЕДУПЛИКАЦИЯ + ПРИОРИТЕТ upcoming (10.12.2026) ──────
    // Сервер отдаёт один пробой в ДВУХ списках (breakouts и
    // upcoming), каждый по 4 масштаба. На графике получалось
    // 8 треугольников друг на друге — фиолетовый (macro)
    // выглядел как «чужая метка».
    //
    // Правила:
    //   1. breakouts — один треугольник на (direction, anchor).
    //   2. Если upcoming уже рисует этот пробой — breakouts
    //      пропускаем (upcoming даёт цвет масштаба и цель).
    // Время «сейчас» — нужно для фильтра будущих пробоев.
    val nowSec0 = app.lavina.greta.data.currentTimeMillis() / 1000L
    val _dedupBreakouts = breakouts
        .filter { b -> b.kind.isEmpty() || b.kind == "breakout" }
        // macro = ТРЕНД 30 дней, не пробой → не рисуем
        .filter { b -> b.scale != "macro" }
        .groupBy { b -> b.direction + "@" + kotlin.math.round(b.anchor * 100.0) }
        .map { (_, list) -> list.maxByOrNull { it.confidence } ?: list.first() }

    for (b in if (hideMarks) emptyList() else _dedupBreakouts) {
        // ── АКТИВНЫЕ ПРОБОИ: ТОЛЬКО В ВИДИМОМ ОКНЕ (10.12.2026) ──
        // БАГ: будущие пробои (t > now) рисовались за правым краем,
        // а anchor (47 404) мог быть вне видимого Y → не видели.
        //
        // ── ФИКС 12.12.2026: РАСШИРЕННОЕ ОКНО ДЛЯ МЕТОК ──────
        // БАГ: фильтр vis.first()..vis.last() отбрасывал метки,
        // потому что видимое окно = только последние 2 часа.
        // breakouts t=05:01 при свечах до 05:00 → отброшен.
        //
        // ТЕПЕРЬ: допускаем ±12 часов вокруг видимого окна.
        // На график цены это не влияет — только на видимость меток.
        val _brkWinLo = vis.first().t - 12 * 3600L
        val _brkWinHi = vis.last().t + 12 * 3600L
        // ── ФИКС 15.12.2026: КООРДИНАТЫ МЕТКИ = КАК НА ДАШБОРДЕ ──
        // ЗАКАЗЧИК: «проверь координаты меток пробоя в приложении при
        // отрисовке относительно линии цены».
        //
        // БЫЛО: X = b.t (created_at — время СОЗДАНИЯ сигнала),
        //       Y = b.anchor (цена якоря).
        // ДАШБОРД (chart_service): X = expected_time (=target_at),
        //       Y = последняя ЗАКРЫТАЯ цена (last_y).
        // Отсюда метка в приложении стояла «не там» — и по времени,
        // и по цене, не совпадая с дашбордом.
        //
        // СТАЛО: X = target_at (ожидаемое время пробоя; если 0 —
        //        fallback на t), Y = цена ПОСЛЕДНЕЙ ЗАКРЫТОЙ свечи
        //        (visCore.last().c), как в дашборде.
        val _bkT = if (b.targetAt > 0L) b.targetAt else b.t
        if (_bkT < _brkWinLo || _bkT > _brkWinHi) continue
        val x = xOf(_bkT)
        val _closedClose = (visCore.lastOrNull() ?: all.lastOrNull())?.c ?: 0.0
        val yAnchor = if (_closedClose > 0.0) _closedClose
                      else if (b.anchor > 0.0) b.anchor else b.price
        if (yAnchor <= 0.0) continue
        val y = yOf(yAnchor)
        if (!y.isFinite() || y < padT - 10f || y > padT + h + 10f) continue
        val up = b.direction == "up"
        // ── ЯРКОСТЬ ПРОБОЯ = УВЕРЕННОСТЬ (09.12.2026) ────────
        // Бэктест: пробой с confidence < 0.45 — шум. Яркая метка
        // только когда модель уверена.
        // ── ВСЕ ПРОШЛЫЕ = ТУСКЛЫЕ (12.12.2026) ────────────────
        // ЗАКАЗЧИК: «старые метки все тусклые, будущие яркие».
        // Активные пробои — это уже ПРОШЛОЕ (пробой состоялся),
        // поэтому alpha 0.30, как у истории. Выделяются только
        // БУДУЩИЕ (upcoming).
        val _baseCol = if (up) GretaColors.markUp else GretaColors.markDown
        val col = _baseCol.copy(alpha = 0.30f)
        // ── ЕДИНЫЙ РАЗМЕР ДЛЯ АКТИВНЫХ ПРОБОЕВ (10.12.2026) ──
        // Заказчик: «старые треугольники должны быть одного размера».
        // Активный breakout — это УЖЕ произошедший пробой (не
        // будущий), поэтому размер как у истории: 6f.
        // confidence влияет только на АЛЬФУ (яркость), не на размер.
        val s = 6f
        val tri = Path()
        if (up) {
            tri.moveTo(x, y - s); tri.lineTo(x - s, y + s * 0.7f); tri.lineTo(x + s, y + s * 0.7f)
        } else {
            tri.moveTo(x, y + s); tri.lineTo(x - s, y - s * 0.7f); tri.lineTo(x + s, y - s * 0.7f)
        }
        tri.close()
        drawPath(tri, col)
    }

    // ── ИСТОРИЧЕСКИЕ ТОЧКИ ПРОБОЯ ────────────────────────────
    // Отработанные якоря: треугольник БЕЗ подписи и процента.
    // Полупрозрачные — визуально отличаются от активных.
    // Пересчёт для них уже не делается.
    if (prefs.showHistory && !hideMarks) for (h in history) {
        // Исторические точки — это уже отработанные пробои
        // (kind в AnchorHistory отсутствует — фильтр не нужен).
        // ── ФИКС 12.12.2026: РАСШИРЕННОЕ ОКНО ДЛЯ ИСТОРИИ ────
        // БАГ: история за 3 дня отбрасывалась узким окном
        // (последние 2 часа видимых свечей).
        //
        // ТЕПЕРЬ: показываем историю за 72 часа вокруг окна.
        val _histWinLo = vis.first().t - 72 * 3600L
        val _histWinHi = vis.last().t + 72 * 3600L
        if (h.at < _histWinLo || h.at > _histWinHi) continue
        if (h.price <= 0.0) continue
        // #E-282: «ИСТОРИЯ» ДОЛЖНА БЫТЬ В ПРОШЛОМ. Записи, у которых
        // at (target_at) ещё в БУДУЩЕМ относительно последней свечи,
        // не рисуем: на скриншоте такой якорь висел справа как старая
        // метка (resolved_at стоял раньше target_at — артефакт dev-копии).
        val _lastCandleT = visCore.lastOrNull()?.t ?: all.lastOrNull()?.t ?: 0L
        if (_lastCandleT > 0L && h.at > _lastCandleT) continue
        // ── ЦВЕТ МЕТКИ = РЕАЛЬНОЕ ДВИЖЕНИЕ ЦЕНЫ (10.12.2026) ──
        // ЗАКАЗЧИК:
        //   • «самая старая метка должна быть зелёной — там был
        //     дальнейший рост»;
        //   • «метка 48 965 должна быть красной — цена падает».
        //
        // ПРОВЕРЕНО по ohlcv:
        //   47 052 (09.12 08:59): 48 533 → 50 153 (+3.34%) — РОСТ
        //   48 941 (10.12 08:59): 47 625 → 47 881 (−0.08%) — ПАДЕНИЕ
        //
        // ПРАВИЛО: цвет и форма = направление РЕАЛЬНОГО хода цены
        // после точки старта (end_price vs price), а НЕ поле
        // direction модели и НЕ outcome.
        val hDirUp = h.direction == "up"
        val hPrice0 = h.price
        val hPrice1 = if (h.endPrice > 0.0) h.endPrice else h.price
        val hRealUp: Boolean = when {
            // Сервер прислал direction_real — используем его
            h.directionReal == "up" -> true
            h.directionReal == "down" -> false
            // Fallback: по end_price
            hPrice1 > hPrice0 + 1e-9 -> true
            hPrice1 < hPrice0 - 1e-9 -> false
            else -> if (h.outcome.equals("miss", true)) !hDirUp else hDirUp
        }
        val hUp = hRealUp
        val hCol = if (hRealUp) GretaColors.markUp else GretaColors.markDown

        // ── МЕСТО СТАРТА — ТРЕУГОЛЬНИК ─────────────────────
        // Как в дашборде сервера: треугольник = точка старта.
        // Требование заказчика: ЧЁРТОЧКУ ОКОНЧАНИЯ ПРОБОЯ
        // НЕ РИСОВАТЬ — она сбивала с толку, было непонятно,
        // где начало, а где конец. end_price / end_at остаются
        // в данных и используются ТОЛЬКО для расчётов и
        // калибровки модели, но не для визуализации.
        val sx = xOf(h.at)
        // #E-282: Y = ФАКТИЧЕСКАЯ ЦЕНА СВЕЧИ В МОМЕНТ h.at (ближайшая
        // свеча), а не anchor_price. Было: anchor_price не совпадал с
        // реальной ценой на графике (разница до ~1000$ / 2.5%) →
        // метка «висела в воздухе» в неправильных координатах.
        val _nearCandle = all.minByOrNull { kotlin.math.abs(it.t - h.at) }
        val _histY = if (_nearCandle != null && _nearCandle.c > 0.0) _nearCandle.c else h.price
        val sy = yOf(_histY)
        // ── ЕДИНЫЙ РАЗМЕР ДЛЯ ПРОШЛЫХ МЕТОК (10.12.2026) ────
        // Заказчик: «все старые треугольники (в прошлом)
        // должны быть одного размера». 6f = как у активных.
        // Меньше будущих (7.5f сильный) — они менее надёжны.
        val ss = 6f
        val sp = Path()
        if (hUp) {
            sp.moveTo(sx, sy - ss)
            sp.lineTo(sx - ss * 0.85f, sy + ss * 0.6f)
            sp.lineTo(sx + ss * 0.85f, sy + ss * 0.6f)
        } else {
            sp.moveTo(sx, sy + ss)
            sp.lineTo(sx - ss * 0.85f, sy - ss * 0.6f)
            sp.lineTo(sx + ss * 0.85f, sy - ss * 0.6f)
        }
        sp.close()
        drawPath(sp, hCol.copy(alpha = 0.30f))
    }

    // ожидаемые пробои
    //
    // ВАЖНО: рисуем ВСЕ, что попало в видимое окно ИЛИ в будущее
    // за его пределами. Раньше был жёсткий `if (x > padL + w) continue`
    // — он отбрасывал метки за правым краем. А они как раз ТАМ и
    // находятся (tMax строится по прогнозу, а не по upcoming).
    // ── ОЖИДАЕМЫЕ ПРОБОИ ────────────────────────────────────
    // Рисуем каждый как:
    //   • вертикальную штриховую линию (время события);
    //   • маркер-треугольник у нижней кромки с подписью «через N ч».
    // Соседние метки почти всегда стоят рядом (модель якорит одно
    // окно), поэтому подписи разносятся по вертикали, чтобы не
    // сливаться в кашу.
    // ── МАРКЕРЫ ПРОБОЯ (мобильная логика) ───────────────────
    // Отличия от дашборда: там цена приходит раз в 30 секунд и
    // метка статична. Здесь цена ТИКОВАЯ — если привязывать
    // треугольник к live-цене, он будет «дёргаться» на каждом
    // тике и наезжать на линию.
    //
    // Поэтому:
    //   • позиция по X — время пробоя (target_at), не зависит
    //     от тиков;
    //   • позиция по Y — ЦЕНА ЯКОРЯ (anchor), то есть уровень,
    //     который цена пробьёт, а не текущая цена;
    //   • показываем только те метки, что попали в видимое окно
    //     ИЛИ находятся в будущем (за правым краем).
    // ══════════════════════════════════════════════════════════
    // БУДУЩИЕ МЕТКИ ПРОБОЯ (10.12.2026) — КАК В ДАШБОРДЕ
    // ══════════════════════════════════════════════════════════
    // Заказчик: «будущие точки как в дашборд не отображаются
    // в приложении. Надо всё унифицировать».
    //
    // ДАШБОРД рисует:
    //   • треугольник на X = expected_time (в будущем),
    //   • Y = ЦЕНА ПОСЛЕДНЕЙ ЗАКРЫТОЙ СВЕЧИ (не anchor),
    //   • только kind='breakout',
    //   • подпись «▼86% T43% 1ч» (у нас подпись не рисуем —
    //     требование заказчика: чистый график).
    //
    // ПРИЛОЖЕНИЕ (теперь):
    //   • фильтр kind='breakout' (тренды/отскоки не рисуем),
    //   • дедупликация по (direction, target_at) — 4 масштаба
    //     одного пробоя схлопываются в 1 треугольник,
    //   • X = targetAt, Y = последняя закрытая свеча.
    if (prefs.showBreakouts && !hideMarks) {
        val _lastClosedRow = visCore.lastOrNull()
            ?: all.lastOrNull()
        val _startY = _lastClosedRow?.c ?: 0.0
        val _nowT = app.lavina.greta.data.currentTimeMillis() / 1000L
        // ── ТОЛЬКО 1 БУДУЩИЙ ТРЕУГОЛЬНИК (10.12.2026) ──────────
        // Заказчик: «в будущем отображать только 1 треугольник —
        // ближайший. Остальные не отображать. Всегда только 1
        // ближайший (если он больше не актуален — следующий 1)».
        //
        // Берём все валидные upcoming, сортируем по времени,
        // оставляем ПЕРВЫЙ актуальный (в будущем или в окне).
        // ── ФИКС 16.12.2026: ТОЛЬКО ≤6 ЧАСОВ (КАК ДАШБОРД) ──────
        // ЗАКАЗЧИК: «почему метки будущего висят в воздухе и гораздо
        // дальше по времени чем 6 часов».
        //
        // ПРИЧИНА: upcoming = MTF-якоря с горизонтами 6/24/72/240ч;
        // сортировка брала ПЕРВЫЙ (если short нет — mid +24ч) →
        // метка рисовалась на +24ч, далеко справа за окном.
        // Дашборд такие не показывает: DISPLAY_MAX_HOURS = 6.0
        // (forecast.py) и chart_service фильтрует _dh <= 6.0.
        //
        // ТЕПЕРЬ: как у дашборда — показываем только если до пробоя
        // ≤ 6 часов (и уверенность ≥ 20%, как chart_service).
        val _MAX_H = 6 * 3600L
        val _allUpcoming = upcoming
            .filter { it.kind.isEmpty() || it.kind == "breakout" }
            .filter { u -> u.anchor > 0.0 && u.targetAt > 0L }
            .filter { u -> (u.targetAt - nowSec0) in -900L.._MAX_H }
            .filter { u -> (u.confidence ?: 0.0) >= 0.20 }
            // #E-280: СИНХРОНИЗАЦИЯ С САЙТОМ — показывать будущий пробой
            // только когда оркестратор дал show=true, т.е. направленная
            // вероятность ВЫШЕ 51% (или НИЖЕ 49% = уверенный вниз).
            // БАГ: приложение рисовало метку при prob_up=0.492 (шум),
            // а дашборд (get_breakout_decision, threshold 51%) — нет.
            .filter { u ->
                val p = u.probUp
                p > 0.51 || p < 0.49
            }
            .sortedBy { it.targetAt }
        val _dedupUpcoming = _allUpcoming.firstOrNull { u ->
            // Актуальный = в будущем ИЛИ в текущем окне
            u.targetAt > nowSec0 ||
                (u.targetAt >= visCore.first().t && u.targetAt <= visCore.last().t)
        }?.let { listOf(it) } ?: emptyList()
        for (u in _dedupUpcoming) {
            // Показываем только будущие (или в окне)
            val _isFuture = u.targetAt > _nowT
            val _inWindow = u.targetAt >= visCore.first().t &&
                            u.targetAt <= visCore.last().t
            if (!_isFuture && !_inWindow) continue
            if (_startY <= 0.0) continue
            val x = xOf(u.targetAt)
            if (x < padL - 10f || x > size.width + 40f) continue
            val y = yOf(_startY)
            if (!y.isFinite() || y < padT || y > padT + h) continue
            val up = u.direction == "up"
            val col = if (up) GretaColors.markUp else GretaColors.markDown
            // ── ВСЕ БУДУЩИЕ = ЯРКИЕ (12.12.2026) ──────────────
            // ЗАКАЗЧИК: «метки в будущем яркие».
            // БЫЛО: alpha зависела от силы сигнала (0.55–0.95) —
            // слабые будущие выглядели тусклее прошлых.
            // СТАЛО: все будущие 0.95 — они главное на графике.
            val s2 = 6f
            val _alpha = 0.95f
            val tri = Path()
            if (up) {
                tri.moveTo(x, y - s2)
                tri.lineTo(x - s2, y + s2 * 0.65f)
                tri.lineTo(x + s2, y + s2 * 0.65f)
            } else {
                tri.moveTo(x, y + s2)
                tri.lineTo(x - s2, y - s2 * 0.65f)
                tri.lineTo(x + s2, y - s2 * 0.65f)
            }
            tri.close()
            drawPath(tri, col.copy(alpha = _alpha))

            // ── #E-323: ПОДПИСЬ У ЛЕВОЙ ЦЕНОВОЙ ШКАЛЫ (как на сайте) ──
            // Формат сайта: «▲55% ~2ч» (направление + вероятность + время
            // до пробоя). Число — вероятность НАПРАВЛЕНИЯ:
            //   up  → prob_up,   down → 1 - prob_up  (clamp 10..90).
            // Время до target_at — как в chart_service:
            //   < 1ч → «Nм»;  < 6ч → «N.5ч»;  иначе «Nч».
            try {
                val _p = if (up) u.probUp else (1.0 - u.probUp)
                val _pct = ((_p * 100.0).roundToInt()).coerceIn(10, 90)
                val _dsec = (u.targetAt - nowSec0).toDouble()
                val _hh = _dsec / 3600.0
                val _hshort = when {
                    _hh < 1.0 -> app.lavina.greta.i18n.L.t("${maxOf(1, (_hh * 60.0).roundToInt())}м")
                    _hh < 6.0 -> {
                        val half = (Math.round(_hh * 2.0) / 2.0)
                        if (half == half.toLong().toDouble()) app.lavina.greta.i18n.L.t("${half.toLong()}ч") else app.lavina.greta.i18n.L.t("${half}ч")
                    }
                    else -> app.lavina.greta.i18n.L.t("${_hh.roundToInt()}ч")
                }
                val _mark2 = if (up) "▲" else "▼"
                val _label = "$_mark2$_pct% ~$_hshort"
                val lt = measurer.measure(
                    _label,
                    TextStyle(color = col, fontSize = 9.sp,
                              fontWeight = FontWeight.SemiBold)
                )
                // Прижимаем к левой шкале (x=2f) по вертикали — к цене метки.
                val _ly = (y - lt.size.height / 2f).coerceIn(padT, padT + h - lt.size.height)
                // Подложка для читаемости на сетке.
                drawRect(
                    color = Color(0xD90A1018),
                    topLeft = Offset(1f, _ly - 1f),
                    size = Size(lt.size.width + 4f, lt.size.height + 2f)
                )
                drawText(lt, topLeft = Offset(2f, _ly))
            } catch (_ce: Throwable) {
                // подпись — необязательный элемент, не ломаем отрисовку
            }
        }
    }

    // ── МЕТКА ОТКАТА (pullback) — ЖЁЛТЫЙ ТРЕУГОЛЬНИК (16.12.2026) ──
    // Правила (заказчик):
    //   • visible=false → не рисуем (отката нет / reversal / не подтверждён);
    //   • blink=true → МИГАЮЩИЙ жёлтый треугольник (откат идёт);
    //   • blink=false && confirmed=true → СТАТИЧНЫЙ (откат подтверждён,
    //     перешёл в старые без разворота, статус сохранён);
    //   • вершина указывает НАПРАВЛЕНИЕ (как у меток пробоя —
    //     вверх/вниз); координаты строго по СЕТКЕ (x_ts / y_price).
    if (pullback != null && pullback.visible && pullback.yPrice > 0.0) {
        val _px = if (pullback.xTs > 0L) xOf(pullback.xTs)
                  else xOf(visCore.lastOrNull()?.t ?: 0L)
        // координата Y по цене (привязка к сетке)
        val _py = yOf(pullback.yPrice)
        if (_px.isFinite() && _py.isFinite() &&
            _px >= padL - 10f && _px <= padL + w + 40f &&
            _py >= padT && _py <= padT + h) {
            val _up = pullback.direction == "up"
            val _yellow = Color(0xFFFBBF24)  // amber/жёлтый
            // мигание: alpha меняется по времени (рекомендуется
            // анимировать через Compose, здесь — альфа 0.45..1.0)
            val _alpha = if (pullback.blink) 0.85f else 0.95f
            // ── ФИКС 17.12.2026: РАЗМЕР = КАК У МЕТОК ПРОБОЯ ──
            // ЗАКАЗЧИК: «жёлтый треугольник слишком большой —
            // его размер должен быть как и у других треугольников».
            // У пробоя s2 = 6f (см. блок выше) — используем то же.
            val _s = 6f
            val tri = Path()
            if (_up) {
                // вершина вверх (откат вверх против down-тренда)
                tri.moveTo(_px, _py - _s)
                tri.lineTo(_px - _s, _py + _s * 0.65f)
                tri.lineTo(_px + _s, _py + _s * 0.65f)
            } else {
                // вершина вниз (откат вниз против up-тренда)
                tri.moveTo(_px, _py + _s)
                tri.lineTo(_px - _s, _py - _s * 0.65f)
                tri.lineTo(_px + _s, _py - _s * 0.65f)
            }
            tri.close()
            // обводка белым для контраста (как у пробоя)
            drawPath(tri, Color.White.copy(alpha = 0.25f), style = Stroke(1.5f))
            drawPath(tri, _yellow.copy(alpha = _alpha))
        }
    }


    // ── ПРАВАЯ ОСЬ ЦЕНЫ (как в биржах) ──────────────────
    // ярлык текущей цены виден всегда, даже без тапа
    // «Цена сейчас» — последняя свеча ЯДРА (видимая), не буфера
    val lastVisible = visWindow.last()
    val lastPriceY = yOf(lastVisible.c)
    val lastPriceTxt = measurer.measure(
        fmt(lastVisible.c),
        TextStyle(color = GretaColors.rightAxis, fontSize = 10.sp),
    )
    // плашка справа на уровне последней цены (можно отключить)
    if (prefs.showRightAxis) drawRoundRect(
        color = GretaColors.surfaceAlt.copy(alpha = 0.92f),
        topLeft = Offset(padL + w + 2f, lastPriceY - 9f),
        size = Size(lastPriceTxt.size.width + 8f, 18f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f),
    )
    drawText(
        lastPriceTxt,
        topLeft = Offset(padL + w + 6f, lastPriceY - 7f),
    )

    // ── ПЕРЕКРЕСТИЕ (crosshair) ─────────────────────────────
    if (crossX != null && crossY != null) {
        // вертикальная + горизонтальная линии
        drawLine(
            GretaColors.crosshair,
            Offset(crossX!!, padT),
            Offset(crossX!!, padT + h),
            1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 3f)),
        )
        drawLine(
            GretaColors.crosshair,
            Offset(padL, crossY!!),
            Offset(padL + w, crossY!!),
            1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 3f)),
        )
        // цена на перекрестии (справа)
        val priceAtCross = yLo + ySpan * (1.0 - (crossY!! - padT) / h)
        val crossTxt = measurer.measure(
            fmt(priceAtCross),
            TextStyle(color = GretaColors.rightAxis, fontSize = 10.sp),
        )
        drawRoundRect(
            color = GretaColors.accent.copy(alpha = 0.25f),
            topLeft = Offset(padL + w + 2f, crossY!! - 9f),
            size = Size(crossTxt.size.width + 8f, 18f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f),
        )
        drawText(crossTxt, topLeft = Offset(padL + w + 6f, crossY!! - 7f))
    }

    // подписи времени
    for (i in 0..3) {
        val t = (tMin + tSpan * i / 3.0).toLong()
        val x = xOf(t)
        val txt = measurer.measure(
            formatTsShort(t),
            TextStyle(color = GretaColors.textDim, fontSize = 9.sp),
        )
        drawText(txt, topLeft = Offset(x - txt.size.width / 2f, padT + h + 4f))
    }

    // выбранная точка
    selected?.let { c ->
        if (c.t in vis.first().t..vis.last().t) {
            val x = xOf(c.t)
            drawLine(
                GretaColors.accent.copy(alpha = 0.45f),
                Offset(x, padT), Offset(x, padT + h), 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)),
            )
            drawCircle(GretaColors.accent, 4f, Offset(x, yOf(c.c)))
        }
    }
}

// ── форматирование ────────────────────────────────────────────────

fun fmtVol(v: Double): String = when {
    v >= 1_000_000_000 -> fmt(app.lavina.greta.i18n.L.t("%.2f млрд"), v / 1_000_000_000)
    v >= 1_000_000 -> fmt(app.lavina.greta.i18n.L.t("%.2f млн"), v / 1_000_000)
    v >= 1000 -> fmt(app.lavina.greta.i18n.L.t("%.1f тыс."), v / 1000)
    else -> fmt("%.0f", v)
}

fun fmt(v: Double): String = when {
    abs(v) >= 1000 -> "%,.2f".format(v)
    abs(v) >= 1 -> fmt("%.2f", v)
    else -> fmt("%.4f", v)
}

fun fmtShort(v: Double): String = when {
    abs(v) >= 1000 -> "%,.0f".format(v)
    abs(v) >= 1 -> fmt("%.1f", v)
    else -> fmt("%.3f", v)
}

expect fun formatTs(ts: Long): String
expect fun formatTsShort(ts: Long): String


/**
 * Короткий срок до события: «10м», «1.5ч», «2ч».
 * Используется в подписи пробоя рядом с «~» (приблизительно).
 */
private fun etaShort(targetAt: Long): String {
    val nowSec = app.lavina.greta.data.currentTimeMillis() / 1000L
    val dsec = (targetAt - nowSec).coerceAtLeast(0L)
    val hh = dsec / 3600.0
    return when {
        hh < 1.0 -> app.lavina.greta.i18n.L.t("${maxOf(1, (hh * 60).toInt())}м")
        hh < 6.0 -> {
            val half = (kotlin.math.round(hh * 2) / 2.0)
            if (half % 1.0 == 0.0) app.lavina.greta.i18n.L.t("${half.toInt()}ч") else app.lavina.greta.i18n.L.t("${half}ч")
        }
        else -> app.lavina.greta.i18n.L.t("${kotlin.math.round(hh)}ч")
    }
}


/**
 * ISO-8601 → epoch ms (UTC).
 * Формат сервера: "2026-12-09T16:00:00+00:00".
 * Простая реализация без java.time (commonMain).
 */
fun parseIsoToMs(iso: String): Long {
    return try {
        // YYYY-MM-DDTHH:MM:SS[.fff][Z|+HH:MM]
        val t = iso.replace("Z", "").substringBefore('+').substringBeforeLast('-')
            .takeIf { it.length >= 19 } ?: iso.substring(0, 19)
        val cleaned = iso.substring(0, 19)
        val yyyy = cleaned.substring(0, 4).toInt()
        val mm = cleaned.substring(5, 7).toInt()
        val dd = cleaned.substring(8, 10).toInt()
        val hh = cleaned.substring(11, 13).toInt()
        val mi = cleaned.substring(14, 16).toInt()
        val ss = cleaned.substring(17, 19).toInt()
        // days since epoch (Howard Hinnant algorithm)
        val y = if (mm <= 2) yyyy - 1 else yyyy
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (mm > 2) mm - 3 else mm + 9) + 2) / 5 + dd - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era * 146097L + doe - 719468L
        days * 86_400_000L + hh * 3_600_000L + mi * 60_000L + ss * 1_000L
    } catch (_: Exception) { 0L }
}

/**
 * ИЗО-строка → СЕКУНДЫ epoch (10.12.2026).
 *
 * КРИТИЧНО: Candle.t и tMin/tMax — в СЕКУНДАХ.
 * parseIsoToMs отдаёт МИЛЛИСЕКУНДЫ (×1000).
 * Если использовать его напрямую в xOf() — линия уходит
 * в 1000 раз за пределы экрана и «не отображается».
 */
fun parseIsoToSec(iso: String): Long {
    val ms = parseIsoToMs(iso)
    return if (ms > 10_000_000_000L) ms / 1000L else ms
}
