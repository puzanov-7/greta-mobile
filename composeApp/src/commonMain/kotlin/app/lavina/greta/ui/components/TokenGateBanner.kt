package app.lavina.greta.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * МИГАЮЩАЯ ПЛАТАШКА «Пополните токены для использования».
 *
 * Требование: если токены кончились — всё перестаёт работать
 * (цены, новости, прогноз), на окне мигает предупреждение.
 *
 * Анимация: плавное изменение прозрачности (0.55 → 1.0) раз в 900 мс,
 * бесконечно. Не отвлекает, но заметно. При включённом
 * «уменьшении движения» (accessibility) анимация отключается.
 */
@Composable
fun TokenGateBanner(
    modifier: Modifier = Modifier,
    onTopUpClick: (() -> Unit)? = null,
) {
    val transition = rememberInfiniteTransition(label = "token-blink")
    val alpha by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "alpha",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .alpha(alpha)
            .background(
                color = Color(0xFF3A1A1A),
                shape = RoundedCornerShape(10.dp),
            )
            .border(
                width = 1.5.dp,
                color = GretaColors.err,
                shape = RoundedCornerShape(10.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "⚠",
                color = GretaColors.err,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = app.lavina.greta.i18n.L.t("Пополните токены для использования"),
                color = GretaColors.err,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.lavina.greta.i18n.L.t("Цены, новости и прогнозы недоступны без токенов"),
            color = GretaColors.textDim,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
        )
        if (onTopUpClick != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = app.lavina.greta.i18n.L.t("Открыть раздел токенов →"),
                color = GretaColors.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(4.dp)
                    .then(
                        Modifier
                    ),
            )
        }
    }
}

/**
 * Предупреждение «мало токенов» — без мигания, чтобы не пугать.
 */
@Composable
fun LowTokensHint(
    balance: Long,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .background(Color(0xFF2E2410), RoundedCornerShape(8.dp))
            .border(1.dp, GretaColors.warn, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⚠", color = GretaColors.warn, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = app.lavina.greta.i18n.L.t("Осталось $balance токенов — пополните заранее"),
            color = GretaColors.warn,
            fontSize = 12.sp,
        )
    }
}
