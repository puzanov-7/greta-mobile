package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.ArenaModel
import app.lavina.greta.data.GretaApi
import app.lavina.greta.data.GretaLog
import app.lavina.greta.ui.components.ArenaModelCard
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.delay

/**
 * «СИНГУЛЯРНОСТЬ» — Карта здоровья моделей ИИ.
 *
 * Зеркало вкладки дашборда: те же модели, те же оси паутинки
 * (Т·К·О·С·Н), те же цвета и значки (👑 / ⚔️).
 *
 * Данные — /api/mobile/arena. Обновление каждые 10 секунд:
 * если сервер пересчитал точность, карточки обновятся без
 * действий пользователя.
 */
@Composable
fun SingularityScreen(
    api: GretaApi,
    /**
     * Актив для фильтрации моделей (10.12.2026).
     * null = показать все (для старой вкладки Сингулярность).
     * "BTCUSDT" / "XAUUSDT" = только модели этого актива.
     */
    symbol: String? = null,
    modifier: Modifier = Modifier,
) {
    var allModels by remember { mutableStateOf<List<ArenaModel>>(emptyList()) }
    // ── ФИКС 15.12.2026: ТОЛЬКО ГЛОБАЛЬНО ВЫБРАННЫЙ АКТИВ ─────
    // ЗАКАЗЧИК: «вкладка модели - отображать модели токо для
    // выбранного актива (глобальный выбор при входе в приложение
    // (главная) убери кнопки выбора актива в разделе карта здоровья
    // (это не логично так как актив уже выбран гобально)»
    //
    // БЫЛО: внутренний переключатель BTC/XAU (AssetSelectorSidebar /
    // AssetSelectorChips) — дублирует глобальный выбор.
    // СТАЛО: activeSymbol = symbol (глобальный выбор из AssetScreen),
    // переключатель удалён.
    val activeSymbol = symbol?.takeIf { it.isNotBlank() } ?: "BTCUSDT"
    // Фильтр по выбранному активу
    val models = remember(allModels, activeSymbol) {
        allModels.filter { it.symbol.equals(activeSymbol, ignoreCase = true) }
    }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            runCatching { api.arena() }
                .onSuccess { r ->
                    if (r != null) {
                        allModels = r.items
                        error = ""
                    } else if (models.isEmpty()) {
                        error = app.lavina.greta.i18n.L.t("Нет данных")
                    }
                }
                .onFailure {
                    GretaLog.info("arena: ${it.message}")
                    if (models.isEmpty()) error = app.lavina.greta.i18n.L.t("Нет связи с сервером")
                }
            loading = false
            delay(10_000)
        }
    }

    Column(modifier.fillMaxSize()) {
        // Заголовок
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                app.lavina.greta.i18n.L.t("Карта здоровья"),
                color = GretaColors.accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                app.lavina.greta.i18n.L.t("Процессы внутри ИИ-ансамбля: точность, опыт, стабильность, ") +
                    app.lavina.greta.i18n.L.t("надёжность и активность каждой модели."),
                color = GretaColors.textDim,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
            )
        }

        // ── КОНТЕНТ: СТАТИЧНЫЙ БЛОК АКТИВОВ + КАРТОЧКИ ────────
        // ЗАКАЗЧИК: «карта здоровья должна отображать модели
        // в зависимости от выбранного актива В ЛЕВОМ СТАТИЧНОМ
        // БЛОКЕ (как меняется график цен при переключении)».
        //
        // Слева — вертикальный список активов (не прокручивается),
        // справа — карточки моделей выбранного актива.
        // В узком экране (портрет) список становится горизонтальным.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    when {
            loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(app.lavina.greta.i18n.L.t("Загрузка…"), color = GretaColors.textDim, fontSize = 12.sp)
            }
            models.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    error.ifBlank { app.lavina.greta.i18n.L.t("Нет данных") },
                    color = GretaColors.textDim, fontSize = 12.sp,
                )
            }
            else -> {
                // ── ГРУППИРОВКА ПО МОДЕЛИ (10.12.2026) ─────────
                // Заказчик: «по одной карточке на каждую модель,
                // как в дашборде — 6 карточек, не по активам».
                //
                // Было: BTC 6 + XAU 6 = 12 карточек.
                // Стало: 6 моделей, внутри — данные обоих активов.
                // ── КЛЮЧ = DISPLAY (сервер не отдаёт model) ──────
                // В дашборде 6 моделей с русскими названиями:
                //   Бустинг, Сезонность, Статистика, Нейросеть остатков,
                //   Ансамбль, Оркестратор
                // Группируем по display — это то, что приходит в API.
                fun norm(s: String): String = s.lowercase().replace(app.lavina.greta.i18n.L.t("ё"), app.lavina.greta.i18n.L.t("е")).trim()
                val byModel = models.groupBy { norm(it.display) }
                val order = listOf(
                    app.lavina.greta.i18n.L.t("бустинг"), app.lavina.greta.i18n.L.t("сезонность"), app.lavina.greta.i18n.L.t("статистика"),
                    app.lavina.greta.i18n.L.t("нейросеть остатков"), app.lavina.greta.i18n.L.t("ансамбль"), app.lavina.greta.i18n.L.t("оркестратор"),
                )
                val ordered = buildList {
                    for (m in order) {
                        val list = byModel[m] ?: continue
                        add(m to list)
                    }
                    for ((m, list) in byModel) {
                        if (m !in order) add(m to list)
                    }
                }
                // ── АДАПТИВНАЯ СЕТКА (10.12.2026) ─────────────
                // Число колонок зависит от ширины экрана.
                // Карточки с aspectRatio — вписываются в любую высоту.
                androidx.compose.foundation.layout.BoxWithConstraints(
                    Modifier.fillMaxSize()
                ) {
                    val cols = when {
                        maxWidth < 360.dp -> 1
                        maxWidth < 600.dp -> 2
                        maxWidth < 900.dp -> 3
                        else -> 4
                    }
                    // Адаптивные размеры шрифтов
                    val scale = (maxWidth.value / 400f).coerceIn(0.85f, 1.3f)

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(cols) }) {
                            Text(
                                "${models.size} " + app.lavina.greta.i18n.L.t("моделей") + " · " + activeSymbol.removeSuffix("USDT"),
                                color = GretaColors.textDim,
                                fontSize = (9 * scale).sp,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                        }
                        items(ordered.size) { idx ->
                            val (modelKey, list) = ordered[idx]
                            MultiAssetModelCard(
                                modelKey = modelKey,
                                items = list,
                                compact = cols >= 3,
                                fontScale = scale,
                            )
                        }
                    }
                }
            }
                    }  // when
                }  // Column (content)
            }  // Row
        }  // BoxWithConstraints
    }  // Column (root)
}

/**
 * КАРТОЧКА ОДНОЙ МОДЕЛИ С ДАННЫМИ ПО ОБОИМ АКТИВАМ (10.12.2026).
 *
 * Заказчик: «в дашборде 6 карточек моделей, общие без разделения
 * по активам — эти же данные публикуй в приложении + описание,
 * как должна выглядеть здоровая модель».
 *
 * Показываем:
 *   • название модели и её роль (прогнозная / мета);
 *   • паутинку по каждому активу (BTC | XAU) рядом;
 *   • ось-метрики Т·К·О·С·Н для быстрого чтения;
 *   • описание «как должна выглядеть здоровая модель».
 */
@Composable
private fun MultiAssetModelCard(
    modelKey: String,
    items: List<app.lavina.greta.data.ArenaModel>,
    /** Компактный режим (3-4 колонки) — меньше шрифты. */
    compact: Boolean = false,
    /** Масштаб шрифтов от ширины экрана. */
    fontScale: Float = 1f,
) {
    val display = items.firstOrNull()?.display ?: modelKey
    val isMeta = modelKey in listOf(app.lavina.greta.i18n.L.t("ансамбль"), app.lavina.greta.i18n.L.t("оркестратор"))
    val role = if (isMeta) app.lavina.greta.i18n.L.t("мета-модель (собирает сигналы)") else app.lavina.greta.i18n.L.t("прогнозная модель")
    val note = when (modelKey) {
        app.lavina.greta.i18n.L.t("бустинг") -> app.lavina.greta.i18n.L.t("Градиентный бустинг. Устойчивое доверие, высокая точность. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность > 55%, опыт > 5 000 наблюдений, стабильность > 0.6.")
        app.lavina.greta.i18n.L.t("сезонность") -> app.lavina.greta.i18n.L.t("Сезонность и тренд. Хороша на длинных горизонтах. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность > 52%, стабильность > 0.5.")
        app.lavina.greta.i18n.L.t("статистика") -> app.lavina.greta.i18n.L.t("Базовая статистическая модель — эталон для сравнения. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность > 50%, регулярные обновления.")
        app.lavina.greta.i18n.L.t("нейросеть остатков") -> app.lavina.greta.i18n.L.t("Нейросеть на остатках. Ловит отклонения. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность > 50%, активность > 0.5.")
        app.lavina.greta.i18n.L.t("ансамбль") -> app.lavina.greta.i18n.L.t("Коллективное мнение 4 прогнозных моделей. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность выше любой одиночной модели.")
        app.lavina.greta.i18n.L.t("оркестратор") -> app.lavina.greta.i18n.L.t("Комбинирует сигналы с учётом режима рынка. ") +
            app.lavina.greta.i18n.L.t("Здоровая: точность > 55%, стабильность > 0.6.")
        else -> ""
    }

    androidx.compose.material3.Card(
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = GretaColors.surface,
        ),
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(
                horizontal = if (compact) 3.dp else 5.dp,
                vertical = if (compact) 3.dp else 5.dp,
            )
        ) {
            // Заголовок
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        display,
                        color = GretaColors.accent,
                        fontSize = (if (compact) 9f else 10f).sp * fontScale,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Text(
                        role,
                        color = GretaColors.textDim,
                        fontSize = (if (compact) 6.5f else 7.5f).sp * fontScale,
                        maxLines = 2,
                    )
                }
                if (items.any { it.isKing }) {
                    Text("👑", fontSize = 14.sp)
                }
            }

            Spacer(Modifier.height(3.dp))

            // ── ОДНА ПАУТИНКА ДЛЯ ЭТОГО АКТИВА (10.12.2026) ──
            // Модели уже отфильтрованы по symbol, поэтому
            // в items РОВНО одна запись — данные выбранного актива.
            val _m = items.firstOrNull()
                ?: app.lavina.greta.data.ArenaModel(display = display)
            // Паутинка: адаптивный размер
            val spiderSize = if (compact) 70.dp else 90.dp
            Box(
                Modifier.fillMaxWidth().height(spiderSize),
                contentAlignment = Alignment.Center,
            ) {
                ArenaModelCard(
                    _m.copy(display = ""),
                    Modifier.size(spiderSize),
                )
            }

            // ── УРОВЕНЬ ДОВЕРИЯ (10.12.2026) ─────────────────
            // ЗАКАЗЧИК: «оставь просто надпись «уровень доверия»
            // и процент. Ниже 50% — красный, 50-55% — жёлтый,
            // далее до 100% — по палитре».
            //
            // Показываем РЕАЛЬНУЮ точность модели (axes.t) —
            // это и есть «уровень доверия» в процентах.
            if (_m.axes.t > 0.0) {
                val _pct = _m.axes.t * 100.0
                // Палитра по требованию заказчика:
                //   < 50%   → КРАСНЫЙ  (нельзя доверять)
                //   50-55%  → ЖЁЛТЫЙ   (на грани)
                //   55-65%  → ГОЛУБОЙ  (слабо)
                //   65-80%  → ЗЕЛЁНЫЙ  (хорошо)
                //   > 80%   → ЯРКО-ЗЕЛЁНЫЙ (отлично)
                val _col = when {
                    _pct < 50.0 -> GretaColors.err
                    _pct < 55.0 -> GretaColors.warn
                    _pct < 65.0 -> GretaColors.accent
                    _pct < 80.0 -> GretaColors.ok
                    else -> GretaColors.ok  // ярче — тот же, но жирнее
                }
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        app.lavina.greta.i18n.L.t("уровень доверия "),
                        color = GretaColors.textDim,
                        fontSize = (if (compact) 7f else 8f).sp * fontScale,
                        maxLines = 1,
                    )
                    Text(
                        "%.0f%%".format(_pct),
                        color = _col,
                        fontSize = (if (compact) 11f else 12f).sp * fontScale,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            // Описание здоровой модели
            if (note.isNotEmpty()) {
                Text(
                    note,
                    color = GretaColors.textDim,
                    fontSize = 8.5.sp,
                    lineHeight = 11.sp,
                )
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
//  СТАТИЧНЫЙ БЛОК ВЫБОРА АКТИВА (12.12.2026)
// ═══════════════════════════════════════════════════════════════
//
// ЗАКАЗЧИК: «как меняется график цен при переключении» —
// тот же паттерн: слева список активов, справа контент.
// Блок не прокручивается вместе с карточками.

/** Вертикальный список активов слева (широкий экран). */
@Composable
private fun AssetSelectorSidebar(
    items: List<Pair<String, String>>,
    active: String,
    countOf: (String) -> Int,
    loading: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .background(GretaColors.surface)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        Text(
            app.lavina.greta.i18n.L.t("АКТИВ"),
            color = GretaColors.textDim,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
        )
        items.forEach { (sym, label) ->
            val selected = active == sym
            val n = countOf(sym)
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp, horizontal = 3.dp)
                    .background(
                        if (selected) GretaColors.accent.copy(alpha = 0.16f)
                        else GretaColors.surfaceAlt,
                        RoundedCornerShape(8.dp),
                    )
                    .border(
                        if (selected) 1.5.dp else 1.dp,
                        if (selected) GretaColors.accent else GretaColors.border,
                        RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelect(sym) }
                    .padding(vertical = 9.dp, horizontal = 6.dp),
            ) {
                Text(
                    label,
                    color = if (selected) GretaColors.accent else GretaColors.text,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
                Text(
                    when {
                        loading && n == 0 -> "…"
                        n > 0 -> app.lavina.greta.i18n.L.t("$n моделей")
                        else -> app.lavina.greta.i18n.L.t("нет")
                    },
                    color = GretaColors.textDim,
                    fontSize = 8.5.sp,
                )
            }
        }
    }
}

/** Горизонтальные чипы (узкий экран / портрет). */
@Composable
private fun AssetSelectorChips(
    items: List<Pair<String, String>>,
    active: String,
    countOf: (String) -> Int,
    onSelect: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { (sym, label) ->
            val selected = active == sym
            val n = countOf(sym)
            Row(
                Modifier
                    .weight(1f)
                    .background(
                        if (selected) GretaColors.accent.copy(alpha = 0.16f)
                        else GretaColors.surfaceAlt,
                        RoundedCornerShape(8.dp),
                    )
                    .border(
                        if (selected) 1.5.dp else 1.dp,
                        if (selected) GretaColors.accent else GretaColors.border,
                        RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelect(sym) }
                    .padding(vertical = 7.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    label,
                    color = if (selected) GretaColors.accent else GretaColors.text,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
                Text(
                    if (n > 0) "$n" else "—",
                    color = GretaColors.textDim,
                    fontSize = 9.sp,
                )
            }
        }
    }
}
