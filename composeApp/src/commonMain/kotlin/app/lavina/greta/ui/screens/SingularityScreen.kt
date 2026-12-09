package app.lavina.greta.ui.screens

import androidx.compose.foundation.layout.*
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
                // Группировка по символу — как на сервере
                val bySymbol = models.groupBy { it.symbol }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // ПЛОСКИЙ СПИСОК: заголовок + 6 карточек.
                    // БАГ (найдено): вложенный forEach с item()/items()
                    // внутри LazyVerticalGrid создавал динамические
                    // группы, которые Compose не пересобирал —
                    // показывались не все модели.
                    //
                    // Теперь строим плоский список элементов: сначала
                    // заголовок актива, затем ровно его 6 моделей.
                    val flat: List<Any> = bySymbol.flatMap { (sym, list) ->
                        listOf(sym as Any) + list.take(6)
                    }
                    items(flat.size) { idx ->
                        when (val el = flat[idx]) {
                            is String -> Text(
                                el,
                                color = GretaColors.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                            )
                            is app.lavina.greta.data.ArenaModel ->
                                ArenaModelCard(el, Modifier.fillMaxWidth())
                        }
                    }
                    // Легенда
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) {
                        Column(Modifier.padding(8.dp)) {
                            Text(
                                "Как читать",
                                color = GretaColors.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Т — точность · К — качество · О — опыт · " +
                                    "С — стабильность · Н — активность.\n" +
                                    "Крупнее и ровнее фигура — модель лучше. " +
                                    "50% = угадывание как монетка.\n" +
                                    "👑 — самая точная, ровно одна на карте. " +
                                    "⚔️ — работает в ансамбле.",
                                color = GretaColors.textDim,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
