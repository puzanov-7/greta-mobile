package app.lavina.greta.ui.components

import androidx.compose.foundation.background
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
import app.lavina.greta.core.Legal
import app.lavina.greta.ui.theme.GretaColors

/**
 * Футер с водяным знаком правообладателя.
 *
 * Показывается на каждом экране, где есть прокрутка: главная
 * и вкладки актива. Это не «украшение» — по ст. 1252 и 1300 ГК РФ
 * удаление знака охраны авторского права запрещено, а наличие
 * знака упрощает доказывание происхождения при утечке сборки.
 */
@Composable
fun LegalFooter(modifier: Modifier = Modifier, compact: Boolean = false) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (compact) 8.dp else 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            Legal.COPYRIGHT_LINE,
            color = GretaColors.textDim.copy(alpha = 0.7f),
            fontSize = if (compact) 8.5.sp else 9.5.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            Legal.PROPRIETARY_SHORT,
            color = GretaColors.textDim.copy(alpha = 0.5f),
            fontSize = 8.5.sp,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Бейдж-водяной знак в шапке экрана актива.
 *
 * Невидимо-ненавязчивый, но при скриншоте остаётся в кадре —
 * по нему можно определить, из какой сборки сделан снимок.
 */
@Composable
fun WatermarkBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(Color(0x0FFFFFFF), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            Legal.buildFingerprint(),
            color = GretaColors.textDim.copy(alpha = 0.45f),
            fontSize = 7.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
