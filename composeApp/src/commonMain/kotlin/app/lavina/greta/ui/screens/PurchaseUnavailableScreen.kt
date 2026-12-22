package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * ЭКРАН «ПОКУПКА НЕДОСТУПНА» (11.12.2026).
 *
 * Показывается в Play-версии приложения вместо экрана покупки:
 * Google Play требует использовать Play Billing для цифровых
 * товаров. Мы не подключаем Billing (комиссия 30%) — поэтому
 * в магазинной версии покупка отключена.
 *
 * Пользователь видит справку и кнопку «Назад».
 */
@Composable
fun PurchaseUnavailableScreen(
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(GretaColors.bg)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            app.lavina.greta.i18n.L.t("ПОКУПКА ТОКЕНОВ"),
            color = GretaColors.textDim,
            fontSize = 10.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(16.dp))

        Box(
            Modifier
                .fillMaxWidth()
                .background(
                    GretaColors.warn.copy(alpha = 0.10f),
                    RoundedCornerShape(12.dp),
                )
                .border(
                    1.5.dp,
                    GretaColors.warn.copy(alpha = 0.70f),
                    RoundedCornerShape(12.dp),
                )
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    app.lavina.greta.i18n.L.t("Покупка токенов в этой версии недоступна"),
                    color = GretaColors.warn,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Версия из магазина приложений не поддерживает ") +
                        app.lavina.greta.i18n.L.t("покупку токенов. Скачайте версию с сайта ") +
                        app.lavina.greta.i18n.L.t("для полного функционала."),
                    color = GretaColors.textDim,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    app.lavina.greta.i18n.L.t("www.квантъ.рф"),
                    color = GretaColors.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        TextButton(onClick = onBack) {
            Text(app.lavina.greta.i18n.L.t("‹ Назад"), color = GretaColors.accent, fontSize = 14.sp)
        }
    }
}
