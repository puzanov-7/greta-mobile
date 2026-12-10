package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * ПАНЕЛЬ НАВИГАЦИИ ГРАФИКА — КНОПКИ ВМЕСТО ЖЕСТОВ.
 *
 * Требование заказчика: убрать управление тачпадом (свайпы,
 * щипки), заменить простыми кнопками — нажал и график сдвинулся.
 *
 * Почему так лучше для этого приложения:
 *   • жесты конфликтовали с прокруткой экрана;
 *   • на телефоне свайп по свечам часто «съедался» системой;
 *   • кнопки предсказуемы и работают с первого раза.
 *
 * Кнопки УПРАВЛЯЮТ ТОЛЬКО СЕТКОЙ (10.12.2026) —
 * НЕ линиями и НЕ метками прогноза:
 *   ◀  ▶    прокрутка по времени
 *   ⇕−  ⇕+  вертикальная сетка (сжать/расширить)
 *   −  +    зум свечей
 *   ⌂       сброс
 *   ↔−  ↔+  горизонтальная сетка (сузить/расширить будущее)
 */
/** Команда навигации графика (кнопочное управление). */
enum class NavCommand {
    None,
    PanLeft,      // прокрутка в прошлое
    PanRight,     // прокрутка в будущее
    PanUp,        // ценовая шкала вверх
    PanDown,      // ценовая шкала вниз
    ZoomIn,       // приблизить (меньше свечей)
    ZoomOut,      // отдалить (больше свечей)
    // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ───────────────────────
    ExtendFuture, // расширить поле в будущее (правее)
    ShrinkFuture, // сузить поле будущего
    ScaleYOut,    // вертикаль шире (видно больше)
    ScaleYIn,     // вертикаль уже (детализация)
    ResetGrid,    // вернуть стандартную сетку
}

/**
 * ПАНЕЛЬ НАВИГАЦИИ ГРАФИКА.
 *
 * Два ряда:
 *   1) навигация: раньше/позже, цена вверх/вниз, зум, сброс;
 *   2) РАСШИРЕНИЕ СЕТКИ (09.12.2026):
 *        ↔  — расширить/сузить поле в будущее (правее);
 *        ↕  — вертикаль шире/уже (видно больше или детальнее);
 *        ⌂  — вернуть стандартную сетку.
 *
 * Смещение в будущее НЕ ограничено: можно листать вперёд
 * бесконечно — сетка не «упирается» в конец данных.
 */
@Composable
fun ChartNavBar(
    onPanLeft: () -> Unit,
    onPanRight: () -> Unit,
    onPanUp: () -> Unit,
    onPanDown: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ───────────────────────
    onExtendFuture: () -> Unit = {},
    onShrinkFuture: () -> Unit = {},
    onScaleYOut: () -> Unit = {},
    onScaleYIn: () -> Unit = {},
    onResetGrid: () -> Unit = {},
    /** Текущее расширение в будущее (×0.22 = доля ширины). */
    futureExt: Float = 1.0f,
    /** Текущий вертикальный масштаб. */
    yScale: Float = 1.0f,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        // ── РЯД 1: НАВИГАЦИЯ ────────────────────────────────
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavBtn("◀", "раньше", onPanLeft, Modifier.weight(1f))
            NavBtn("▶", "позже", onPanRight, Modifier.weight(1f))
            Spacer(Modifier.width(3.dp))
            // ── ВЕРТИКАЛЬНЫЙ СДВИГ СЕТКИ (10.12.2026) ──────
            // ИНВЕРТИРОВАНО: «вверх» теперь визуально поднимает
            // сетку (цена смещается вниз), а раньше было наоборот.
            // Символы ⇕− / ⇕+ — как у кнопок растяжения: понятно,
            // что управляем МАСШТАБОМ СЕТКИ, а не ценой.
            NavBtn("⇕−", "сетка вверх (сжать)", onPanUp, Modifier.weight(1f))
            NavBtn("⇕+", "сетка вниз (расширить)", onPanDown, Modifier.weight(1f))
            Spacer(Modifier.width(3.dp))
            NavBtn("−", "отдалить", onZoomOut, Modifier.weight(1f))
            NavBtn("+", "приблизить", onZoomIn, Modifier.weight(1f))
            Spacer(Modifier.width(3.dp))
            // ── ЕДИНАЯ КНОПКА СБРОСА (10.12.2026) ───────────
            // Было ДВЕ кнопки ⌂ (в ряду 1 и ряду 2) с разными
            // действиями — путаница. Теперь одна: полный сброс
            // масштаба + сдвига + сетки + будущего.
            NavBtn("⌂", "полный сброс", {
                onReset()
                onResetGrid()
            }, Modifier.weight(1f))
        }

        Spacer(Modifier.height(4.dp))

        // ── РЯД 2: РАСШИРЕНИЕ СЕТКИ ─────────────────────────
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Подпись «сетка»
            Text(
                "сетка",
                color = GretaColors.textDim,
                fontSize = 9.sp,
                letterSpacing = 0.6.sp,
            )
            // ── ГОРИЗОНТАЛЬНОЕ РАСТЯЖЕНИЕ (10.12.2026) ─────
            // Заказчик: «добавь символы на кнопки горизонтального
            // растяжения, как на кнопках вертикального».
            // Теперь ↔− / ↔+ — симметрично с ⇕− / ⇕+.
            NavBtn("↔−", "сузить сетку по горизонтали", onShrinkFuture, Modifier.weight(1f))
            NavBtn("↔+", "расширить сетку по горизонтали",
                   onExtendFuture, Modifier.weight(1f))
            Spacer(Modifier.width(3.dp))
            // Вертикаль: шире
            NavBtn("⇕−", "вертикаль шире", onScaleYOut, Modifier.weight(1f))
            // Вертикаль: уже
            NavBtn("⇕+", "вертикаль уже", onScaleYIn, Modifier.weight(1f))
            Spacer(Modifier.width(3.dp))
            // Кнопка сброса УБРАНА из ряда 2 (10.12.2026) —
            // теперь одна кнопка ⌂ в ряду 1 делает полный сброс.

            // Индикатор текущего расширения
            Text(
                fmt("×%.1f / %.1f", futureExt, yScale),
                color = GretaColors.accent.copy(alpha = 0.8f),
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun NavBtn(
    glyph: String,
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .height(36.dp)
            .background(GretaColors.surfaceAlt, RoundedCornerShape(7.dp))
            .border(1.dp, GretaColors.border, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            color = GretaColors.accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
