package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.core.Legal
import app.lavina.greta.data.WalletInfo
import app.lavina.greta.data.Instructions
import app.lavina.greta.ui.components.GretaMark
import app.lavina.greta.ui.components.LegalFooter
import app.lavina.greta.ui.components.WatermarkBadge
import app.lavina.greta.ui.theme.GretaColors
import app.lavina.greta.notify.breakoutNotifyEnabled
import app.lavina.greta.notify.setBreakoutNotifyEnabled
import app.lavina.greta.notify.ensureBreakoutNotifyWorker

/**
 * Экран «Аккаунт» — сведения об устройстве и правовая информация.
 *
 * Пользователь работает без регистрации: устройство получает
 * гостевой профиль по хешу. Здесь видно, что за устройство,
 * какой номер гостя, сколько токенов, и полный текст лицензии.
 */
@Composable
fun AccountScreen(
    wallet: WalletInfo?,
    guestName: String,
    guestNumber: Long,
    deviceModel: String,
    appVersion: String,
    modifier: Modifier = Modifier,
) {
    // ── ИНСТРУКЦИЯ ПОЛЬЗОВАТЕЛЯ ─────────────────────────────
    // Те же разделы, что и в дашборде сервера. Открывается
    // отдельным окном поверх экрана — как на сайте.
    var showHelp by remember { mutableStateOf(false) }
    if (showHelp) {
        InstructionsDialog(onClose = { showHelp = false })
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── Профиль ──
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surfaceAlt, RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GretaMark(size = 30)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            if (guestName.isNotBlank()) guestName else app.lavina.greta.i18n.L.t("Гостевой профиль"),
                            color = GretaColors.text, fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (guestNumber > 0) {
                            Text(
                                "№ %,d".format(guestNumber),
                                color = GretaColors.textDim, fontSize = 10.5.sp,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    WatermarkBadge()
                }
                Spacer(Modifier.height(12.dp))
                InfoRow(app.lavina.greta.i18n.L.t("Устройство"), deviceModel.ifBlank { "Android" })
                InfoRow(app.lavina.greta.i18n.L.t("Версия"), appVersion)
                InfoRow(app.lavina.greta.i18n.L.t("Баланс"), app.lavina.greta.i18n.L.t("%,d токенов").format(wallet?.balance ?: 0L))
            }
        }

        // ── О программе ──
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(app.lavina.greta.i18n.L.t("О ПРОГРАММЕ"),
                    color = GretaColors.textDim, fontSize = 10.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    app.lavina.greta.i18n.L.t("ГРЭТА Mobile — мобильный клиент аналитической платформы ГРЭТА. ") +
                        app.lavina.greta.i18n.L.t("Собственные графики рынка и сентимента, живой дайджест. ") +
                        app.lavina.greta.i18n.L.t("Прогнозные модели работают на сервере — в приложении их нет."),
                    color = GretaColors.text, fontSize = 12.sp, lineHeight = 17.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    Legal.COPYRIGHT_LINE,
                    color = GretaColors.textDim, fontSize = 10.sp,
                )
                // ── РАЗДЕЛ КОНТАКТОВ: почта + кнопки на сайты ──
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Legal.CONTACT,
                        color = GretaColors.accent, fontSize = 10.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        // Одна кнопка — платформа ГРЭТА.
                        // Ссылку на квантъ.рф убрали: пользователь
                        // приложения уже «на сайте» компании.
                        SiteLink(app.lavina.greta.i18n.L.t("ГРЭТА сайт"), "https://gsign.duckdns.org/")
                    }
                }
            }
        }

        // ── Инструкция пользователя ──
        // ── #E-270: ПЕРЕКЛЮЧАТЕЛЬ УВЕДОМЛЕНИЙ О ПРОБОЕ ────────────
        item {
            var notifyOn by remember { mutableStateOf(breakoutNotifyEnabled()) }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            app.lavina.greta.i18n.L.t("Уведомления о пробое"),
                            color = GretaColors.text, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            app.lavina.greta.i18n.L.t("Push, когда цена подходит к пробою уровня"),
                            color = GretaColors.textDim, fontSize = 11.sp,
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = notifyOn,
                        onCheckedChange = { v ->
                            notifyOn = v
                            setBreakoutNotifyEnabled(v)
                            ensureBreakoutNotifyWorker("", v)
                        },
                    )
                }
            }
        }

        item {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .clickable { showHelp = true }
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        app.lavina.greta.i18n.L.t("Инструкция пользователя"),
                        color = GretaColors.accent, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text("→", color = GretaColors.accent, fontSize = 15.sp)
                }
            }
        }

        // ── Оценить приложение (11.12.2026) ──────────────────
        // Google Play In-App Review API: нативное окно оценки
        // без выхода из приложения. Google сам решает, когда
        // показывать (квота ~1 раз в 1-3 месяца).
        item {
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .clickable {
                        // In-App Review работает ТОЛЬКО для приложений,
                        // установленных из Google Play. Наш direct-APK
                        // с GitHub → Play API молча падает.
                        // Поэтому: пробуем Play API, но всегда дублируем
                        // внешним переходом на страницу релиза.
                        app.lavina.greta.data.AppReview.requestReview(
                            app.lavina.greta.data.getCurrentActivity()
                        )
                        // Fallback: открываем страницу релиза в браузере.
                        // Если Play API сработал — пользователь всё равно
                        // увидит окно оценки поверх; если нет — откроется
                        // страница с APK и кнопкой «оценить».
                        runCatching {
                            uriHandler.openUri(
                                "https://github.com/puzanov-7/greta-mobile/releases/latest"
                            )
                        }
                    }
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        app.lavina.greta.i18n.L.t("Оценить приложение"),
                        color = GretaColors.warn, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text("★", color = GretaColors.warn, fontSize = 15.sp)
                }
            }
        }

        // ── Лицензия ──
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(app.lavina.greta.i18n.L.t("ПРОПРИЕТАРНАЯ ЛИЦЕНЗИЯ"),
                    color = GretaColors.warn, fontSize = 10.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    Legal.LICENSE_TEXT,
                    color = GretaColors.textDim, fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                )
            }
        }

        item { LegalFooter() }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = GretaColors.textDim, fontSize = 11.sp,
            modifier = Modifier.width(96.dp))
        Text(value, color = GretaColors.text, fontSize = 11.5.sp)
    }
}


/**
 * Кнопка-ссылка на внешний сайт: открывает URL в системном браузере.
 * Использует LocalUriHandler — кросс-платформенно, без Android-Intent.
 */
@Composable
private fun SiteLink(label: String, url: String) {
    val uriHandler = LocalUriHandler.current
    Box(
        Modifier
            .border(1.dp, GretaColors.accent.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
            .clickable { runCatching { uriHandler.openUri(url) } }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            label,
            color = GretaColors.accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}


/**
 * Диалог «Инструкция пользователя».
 *
 * Тот же набор разделов, что и в дашборде сервера: единые
 * объяснения на всех платформах. Прокручивается, закрывается
 * кнопкой «Понятно».
 */
@Composable
private fun InstructionsDialog(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(onClick = onClose) {
                Text(app.lavina.greta.i18n.L.t("Понятно"), color = GretaColors.accent)
            }
        },
        title = {
            Text(
                app.lavina.greta.i18n.L.t("Инструкция пользователя"),
                color = GretaColors.text, fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            LazyColumn(
                Modifier.heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(Instructions.BLOCKS) { b ->
                    Column {
                        Text(
                            b.title,
                            color = GretaColors.accent, fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            b.text,
                            color = GretaColors.textDim, fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        },
        containerColor = GretaColors.surface,
    )
}
