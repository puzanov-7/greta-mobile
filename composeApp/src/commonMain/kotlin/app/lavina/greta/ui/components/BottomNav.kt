package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/** Разделы нижнего меню. */
enum class AppTab(val label: String, val icon: String) {
    Home(app.lavina.greta.i18n.L.t("Главная"), "◉"),
    Tokens(app.lavina.greta.i18n.L.t("Токены"), "⚡"),
    Account(app.lavina.greta.i18n.L.t("Аккаунт"), "◍"),
}

/**
 * Нижнее меню — постоянная навигация между разделами.
 *
 * Три раздела, как просил пользователь:
 *   Главная — активы и графики
 *   Токены  — баланс и расход по типам запросов
 *   Аккаунт — устройство, настройки уведомлений, о программе
 */
@Composable
fun BottomNav(
    current: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(GretaColors.surface)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppTab.entries.forEach { tab ->
            val on = tab == current
            Column(
                Modifier
                    .weight(1f)
                    .clickable { onSelect(tab) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    tab.icon,
                    color = if (on) GretaColors.accent else GretaColors.textDim,
                    fontSize = 17.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    tab.label,
                    color = if (on) GretaColors.accent else GretaColors.textDim,
                    fontSize = 10.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(2.dp))
                Box(
                    Modifier
                        .width(18.dp)
                        .height(2.dp)
                        .background(
                            if (on) GretaColors.accent else Color.Transparent,
                            RoundedCornerShape(1.dp),
                        )
                )
            }
        }
    }
}
