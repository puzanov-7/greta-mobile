package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.*
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.launch

/**
 * ЭКРАН ПОКУПКИ ТОКЕНОВ (10.12.2026).
 *
 * Заказчик: «подключить покупку токенов, реализовать
 * инфраструктуру в приложении».
 *
 * Логика:
 *  1. Загружаем пакеты с сервера (/mobile/packages).
 *  2. Пользователь выбирает пакет.
 *  3. Оформляем заказ (/order/create) — статус pending.
 *  4. Оплата (заглушка: подтверждаем сразу) → /order/confirm.
 *  5. Сервер начисляет токены через ACID-ledger.
 *
 * ПРИМЕЧАНИЕ: настоящая платёжка подключается позже —
 * структура готова, достаточно заменить шаг 4.
 */
@Composable
fun BuyTokensScreen(
    api: GretaApi?,
    deviceHash: String,
    deviceInfo: String,
    balance: Long,
    onBalance: (Long) -> Unit,
    onBack: () -> Unit,
    onOpenOferta: () -> Unit = {},
) {
    var packages by remember { mutableStateOf<List<TokenPackage>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<TokenPackage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // ── ПЛАТЕЖИ (11.12.2026) ──────────────────────────────
    // RuStore Billing (direct-flavor) — аналог Play Billing для РФ.
    // Play-flavor → Noop (покупки отключены).
    val payments = remember { app.lavina.greta.payments.PaymentGatewayFactory.create() }
    var payUnavailable by remember { mutableStateOf(false) }
    var payError by remember { mutableStateOf<String?>(null) }
    var paySuccess by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val r = api?.packages()
        packages = r?.items ?: emptyList()
        loading = false
    }

    Column(
        Modifier.fillMaxSize().background(GretaColors.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // Заголовок
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) {
                Text("←", fontSize = 20.sp, color = GretaColors.accent)
            }
            Text(
                app.lavina.greta.i18n.L.t("Покупка токенов"),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = GretaColors.text,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            app.lavina.greta.i18n.L.t("Баланс: ${formatThousands(balance)} токенов"),
            fontSize = 13.sp,
            color = GretaColors.textDim,
        )
        Spacer(Modifier.height(20.dp))

        if (loading) {
            Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GretaColors.accent, strokeWidth = 2.dp)
            }
            return@Column
        }

        if (packages.isEmpty()) {
            Text(
                app.lavina.greta.i18n.L.t("Пакеты временно недоступны"),
                color = GretaColors.textDim, fontSize = 13.sp,
            )
            return@Column
        }

        // Пакеты
        packages.forEach { pkg ->
            val isSel = selected?.id == pkg.id
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .background(
                        if (isSel) GretaColors.accent.copy(alpha = 0.14f)
                        else GretaColors.surfaceAlt,
                        RoundedCornerShape(10.dp),
                    )
                    .border(
                        if (isSel) 1.5.dp else 1.dp,
                        if (isSel) GretaColors.accent else GretaColors.border,
                        RoundedCornerShape(10.dp),
                    )
                    .clickable { selected = pkg }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            pkg.name,
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            color = if (isSel) GretaColors.accent else GretaColors.text,
                        )
                        Text(
                            app.lavina.greta.i18n.L.t("${pkg.tokens} токенов"),
                            fontSize = 12.sp, color = GretaColors.textDim,
                        )
                    }
                    Text(
                        "${pkg.priceRub} ₽",
                        fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        color = GretaColors.text,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // Кнопка
        val canBuy = selected != null && !busy
        Button(
            onClick = {
                val pkg = selected ?: return@Button
                payUnavailable = false
                payError = null
                paySuccess = null
                busy = true
                scope.launch {
                    // ── RUSTORE BILLING (11.12.2026) ──────────
                    // 1. Открываем окно оплаты RuStore
                    // 2. Получаем purchase_id
                    // 3. Отправляем на сервер для проверки
                    // 4. Сервер проверяет через RuStore OpenAPI
                    // 5. Начисляет токены
                    // 6. Подтверждаем покупку (acknowledge)
                    val result = payments.purchase(
                        productId = "tokens_${pkg.tokens}",
                        activity = app.lavina.greta.data.getCurrentActivity(),
                    )
                    busy = false
                    when (result) {
                        is app.lavina.greta.payments.PurchaseResult.Success -> {
                            val ok = api?.confirmRuStorePurchase(
                                purchaseId = result.purchaseId,
                                productId = result.productId,
                                orderId = result.serverToken,
                            )
                            if (ok != null && ok.ok) {
                                paySuccess = app.lavina.greta.i18n.L.t("Оплачено: +${result.tokens} токенов")
                                onBalance(ok.balance)
                                payments.acknowledge(result.purchaseId,
                                    app.lavina.greta.data.getCurrentActivity())
                            } else {
                                payError = ok?.error ?: app.lavina.greta.i18n.L.t("Сервер не подтвердил покупку")
                            }
                        }
                        is app.lavina.greta.payments.PurchaseResult.Cancelled -> {
                            // Молча — пользователь передумал
                        }
                        is app.lavina.greta.payments.PurchaseResult.Error -> {
                            payError = result.message
                        }
                        app.lavina.greta.payments.PurchaseResult.Unavailable -> {
                            payUnavailable = true
                        }
                    }
                }
            },
            enabled = canBuy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = GretaColors.accent,
                disabledContainerColor = GretaColors.surfaceAlt,
            ),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    color = GretaColors.bg, strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    app.lavina.greta.i18n.L.t("Оплатить"),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = if (canBuy) GretaColors.bg else GretaColors.textDim,
                )
            }
        }

        // ── УСПЕХ ────────────────────────────────────────────
        paySuccess?.let { msg ->
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.ok.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .border(1.5.dp, GretaColors.ok, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    msg,
                    color = GretaColors.ok,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ── ОШИБКА ───────────────────────────────────────────
        payError?.let { msg ->
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.err.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .border(1.5.dp, GretaColors.err, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    msg,
                    color = GretaColors.err,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // ── КРАСНАЯ ПЛАШКА «ПЛАТЁЖКА НЕДОСТУПНА» ─────────────
        if (payUnavailable) {
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.err.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .border(1.5.dp, GretaColors.err, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    app.lavina.greta.i18n.L.t("Платёжная система временно недоступна,\nскоро всё будет работать"),
                    color = GretaColors.err,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    lineHeight = 17.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        message?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                it, fontSize = 12.sp,
                color = if (it.startsWith(app.lavina.greta.i18n.L.t("Оплачено"))) GretaColors.ok else GretaColors.err,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(20.dp))

        // ── ПУБЛИЧНАЯ ОФЕРТА (10.12.2026) ─────────────────────
        // Заказчик: «оферту необходимо интегрировать в приложение
        // в раздел токены». Юридически: ссылка на оферту
        // обязательна при приёме платежей (54-ФЗ, 152-ФЗ, ЗоЗПП).
        //
        // ВАЖНО: текст ниже ЗАМЕНЯЕТ прежнее утверждение
        // «возврат не предусмотрен» — оно противоречило оферте
        // (там возврат описан до момента использования токенов).
        Text(
            app.lavina.greta.i18n.L.t("Токены — внутренняя условная единица для доступа к ") +
                app.lavina.greta.i18n.L.t("аналитическим функциям. Не являются денежными ") +
                app.lavina.greta.i18n.L.t("средствами или финансовым инструментом."),
            fontSize = 10.sp, color = GretaColors.textDim, lineHeight = 14.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            app.lavina.greta.i18n.L.t("Оплачивая пакет, вы принимаете условия публичной оферты."),
            fontSize = 10.sp, color = GretaColors.textDim, lineHeight = 14.sp,
        )
        Spacer(Modifier.height(6.dp))
        TextButton(
            onClick = onOpenOferta,
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
        ) {
            Text(
                app.lavina.greta.i18n.L.t("Публичная оферта ›"),
                color = GretaColors.accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun formatThousands(v: Long): String =
    v.toString().reversed().chunked(3).joinToString(" ").reversed()
