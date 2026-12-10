package app.lavina.greta.ui.screens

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
    // Фильтр по активу
    val models = remember(allModels, symbol) {
        if (symbol.isNullOrBlank()) allModels
        else allModels.filter { it.symbol.equals(symbol, ignoreCase = true) }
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
                        error = "Нет данных"
                    }
                }
                .onFailure {
                    GretaLog.info("arena: ${it.message}")
                    if (models.isEmpty()) error = "Нет связи с сервером"
                }
            loading = false
            delay(10_000)
        }
    }

    Column(modifier.fillMaxSize()) {
        // Заголовок
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                "Карта здоровья",
                color = GretaColors.accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Процессы внутри ИИ-ансамбля: точность, опыт, стабильность, " +
                    "надёжность и активность каждой модели.",
                color = GretaColors.textDim,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
            )
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("Загрузка…", color = GretaColors.textDim, fontSize = 12.sp)
            }
            models.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    error.ifBlank { "Нет данных" },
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
                fun norm(s: String): String = s.lowercase().replace("ё", "е").trim()
                val byModel = models.groupBy { norm(it.display) }
                val order = listOf(
                    "бустинг", "сезонность", "статистика",
                    "нейросеть остатков", "ансамбль", "оркестратор",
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
                                "6 моделей · параметры выбранного актива",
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
        }
    }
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
    val isMeta = modelKey in listOf("ансамбль", "оркестратор")
    val role = if (isMeta) "мета-модель (собирает сигналы)" else "прогнозная модель"
    val note = when (modelKey) {
        "бустинг" -> "Градиентный бустинг. Стабильный эдж, лучшая точность. " +
            "Здоровая: точность > 55%, опыт > 5 000 наблюдений, стабильность > 0.6."
        "сезонность" -> "Сезонность и тренд. Хороша на длинных горизонтах. " +
            "Здоровая: точность > 52%, стабильность > 0.5."
        "статистика" -> "Базовая статистическая модель — эталон для сравнения. " +
            "Здоровая: точность > 50%, регулярные обновления."
        "нейросеть остатков" -> "Нейросеть на остатках. Ловит отклонения. " +
            "Здоровая: точность > 50%, активность > 0.5."
        "ансамбль" -> "Коллективное мнение 4 прогнозных моделей. " +
            "Здоровая: точность выше любой одиночной модели."
        "оркестратор" -> "Комбинирует сигналы с учётом режима рынка. " +
            "Здоровая: точность > 55%, стабильность > 0.6."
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

            // ── ПРОЦЕНТ ДОВЕРИЯ (10.12.2026) ─────────────────
            // Вместо пяти цифр Т·К·О·С·Н — ОДИН осмысленный
            // показатель: насколько модели можно доверять.
            //
            // base   = (accuracy - 0.50) / 0.50  (0 при монетке)
            // weight = 0.7×T + 0.2×S + 0.1×O     (надёжность)
            // trust  = base × weight × 100%
            //
            // Ниже 5% — доверять нельзя (не лучше монетки).
            if (_m.axes.t > 0.0) {
                // ── ДОВЕРИЕ = ТОЧНОСТЬ × НАДЁЖНОСТЬ ──────────
                // Показываем РЕАЛЬНУЮ точность, скорректированную
                // на стабильность и опыт. Не «магическое число»,
                // а честная оценка: «эта модель угадывает 46%
                // при стабильности 73% → доверие 34%».
                val _reliability = 0.75 * _m.axes.s + 0.25 * _m.axes.o
                val _trustPct = _m.axes.t * _reliability * 100.0
                val _trustCol = when {
                    _trustPct >= 40.0 -> GretaColors.ok
                    _trustPct >= 30.0 -> GretaColors.accent
                    else -> GretaColors.warn
                }
                val _verdict = when {
                    _trustPct >= 40.0 -> "доверять"
                    _trustPct >= 30.0 -> "слабо"
                    else -> "не доверять"
                }
                Text(
                    "доверие %.1f%% · %s".format(_trustPct, _verdict),
                    color = _trustCol,
                    fontSize = (if (compact) 7f else 8f).sp * fontScale,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                // Вторая строка: точность + стабильность (для проверки)
                Text(
                    "точность %.0f%% · стабильность %.0f%%".format(
                        _m.axes.t * 100, _m.axes.s * 100),
                    color = GretaColors.textDim,
                    fontSize = (if (compact) 6f else 7f).sp * fontScale,
                    maxLines = 1,
                )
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
