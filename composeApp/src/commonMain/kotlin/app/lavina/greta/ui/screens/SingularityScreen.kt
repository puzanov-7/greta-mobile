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
    modifier: Modifier = Modifier,
) {
    var models by remember { mutableStateOf<List<ArenaModel>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            runCatching { api.arena() }
                .onSuccess { r ->
                    if (r != null) {
                        models = r.items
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
                LazyVerticalGrid(
                    columns = GridCells.Fixed(1),
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(1) }) {
                        Text(
                            "6 моделей ансамбля: по одной карточке на модель. " +
                                "Внутри — данные по биткоину и золоту.",
                            color = GretaColors.textDim,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    items(ordered.size) { idx ->
                        val (modelKey, list) = ordered[idx]
                        MultiAssetModelCard(modelKey, list)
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
) {
    val btc = items.firstOrNull { it.symbol.uppercase().contains("BTC") }
    val xau = items.firstOrNull { it.symbol.uppercase().contains("XAU") }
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
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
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
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        role,
                        color = GretaColors.textDim,
                        fontSize = 9.sp,
                    )
                }
                if (btc?.isKing == true || xau?.isKing == true) {
                    Text("👑", fontSize = 14.sp)
                }
            }

            Spacer(Modifier.height(6.dp))

            // Две паутинки бок о бок — БЕЗ повторного заголовка.
            // Заголовок («Бустинг») уже нарисован выше. Внутри
            // ArenaModelCard тоже есть заголовок — отсюда визуальный
            // дубль. Передаём пустой display, чтобы его не рисовать.
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("BTC", color = GretaColors.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        ArenaModelCard(
                            btc ?: app.lavina.greta.data.ArenaModel(symbol = "BTCUSDT", display = ""),
                            Modifier.fillMaxWidth(),
                        )
                    }
                }
                Box(Modifier.weight(1f)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("XAU", color = GretaColors.warn, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        ArenaModelCard(
                            xau ?: app.lavina.greta.data.ArenaModel(symbol = "XAUUSDT", display = ""),
                            Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Описание здоровой модели
            if (note.isNotEmpty()) {
                Text(
                    note,
                    color = GretaColors.textDim,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                )
            }
        }
    }
}
