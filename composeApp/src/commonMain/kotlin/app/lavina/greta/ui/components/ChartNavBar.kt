package app.lavina.greta.ui.components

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
 * Кнопки:
 *   ←  →   прокрутка по времени (на 25% окна)
 *   ↑  ↓   сдвиг ценовой шкалы (на 15% высоты)
 *   −  +   отдалить / приблизить (на 25% свечей)
 *   ⤢      сброс вида
 */
/** Команда навигации графика (кнопочное управление). */
enum class NavCommand {
    None,
    PanLeft,    // прокрутка в прошлое
    PanRight,   // прокрутка в будущее
    PanUp,      // ценовая шкала вверх
    PanDown,    // ценовая шкала вниз
    ZoomIn,     // приблизить (меньше свечей)
    ZoomOut,    // отдалить (больше свечей)
}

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
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // ── Прокрутка по времени ──
        NavBtn("◀", "раньше", onPanLeft, Modifier.weight(1f))
        NavBtn("▶", "позже", onPanRight, Modifier.weight(1f))

        Spacer(Modifier.width(3.dp))

        // ── Сдвиг цены ──
        NavBtn("▲", "цена вверх", onPanUp, Modifier.weight(1f))
        NavBtn("▼", "цена вниз", onPanDown, Modifier.weight(1f))

        Spacer(Modifier.width(3.dp))

        // ── Масштаб ──
        NavBtn("−", "отдалить", onZoomOut, Modifier.weight(1f))
        NavBtn("+", "приблизить", onZoomIn, Modifier.weight(1f))

        Spacer(Modifier.width(3.dp))

        // ── Сброс ──
        NavBtn("⤢", "сброс", onReset, Modifier.weight(1f))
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
