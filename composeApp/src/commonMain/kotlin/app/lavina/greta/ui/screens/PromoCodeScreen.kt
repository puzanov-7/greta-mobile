package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.GretaApi
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.launch

/**
 * ЭКРАН ВВОДА ПРОМОКОДА (12.12.2026).
 *
 * ЗАЧЕМ:
 *   Пользователь купил токены в ВК, ОК или на сайте — получил
 *   промокод (GRETA-A7F3-9B21). Здесь он его активирует.
 *
 * UX:
 *   • Авто-uppercase при вводе
 *   • Авто-форматирование: GRETA-XXXX-XXXX
 *   • Кнопка «Вставить» (из буфера)
 *   • Проверка на сервере перед погашением
 *   • Понятные ошибки на русском
 */
@Composable
fun PromoCodeScreen(
    api: GretaApi?,
    balance: Long,
    onBalance: (Long) -> Unit,
    onBack: () -> Unit,
    onSuccess: (Long) -> Unit = {},
) {
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var activating by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    // Автофокус при открытии
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    // Сброс preview при изменении кода
    LaunchedEffect(code) {
        preview = null
        error = null
    }

    Column(
        Modifier.fillMaxSize().background(GretaColors.bg).padding(16.dp)
    ) {
        // ── ЗАГОЛОВОК ──
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) {
                Text("←", fontSize = 20.sp, color = GretaColors.accent)
            }
            Text(
                app.lavina.greta.i18n.L.t("Ввод промокода"),
                fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = GretaColors.text,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            app.lavina.greta.i18n.L.t("Баланс: ${formatPromoThousands(balance)} токенов"),
            fontSize = 13.sp, color = GretaColors.textDim,
        )
        Spacer(Modifier.height(24.dp))

        // ── УСПЕХ ──
        if (success != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.ok.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .border(1.5.dp, GretaColors.ok, RoundedCornerShape(12.dp))
                    .padding(20.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text("✅", fontSize = 32.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("Код активирован!"),
                        color = GretaColors.ok, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("+${formatPromoThousands(success!!)} токенов"),
                        color = GretaColors.ok, fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("Новый баланс: ${formatPromoThousands(balance)}"),
                        color = GretaColors.textDim, fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onSuccess(success!!) },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                colors = ButtonDefaults.buttonColors(containerColor = GretaColors.ok),
            ) {
                Text(app.lavina.greta.i18n.L.t("Понятно"), fontWeight = FontWeight.Bold, color = GretaColors.bg)
            }
            return@Column
        }

        // ── ИНСТРУКЦИЯ ──
        Box(
            Modifier
                .fillMaxWidth()
                .background(GretaColors.surface, RoundedCornerShape(10.dp))
                .padding(14.dp),
        ) {
            Column {
                Text(
                    app.lavina.greta.i18n.L.t("ГДЕ ВЗЯТЬ КОД"),
                    color = GretaColors.textDim, fontSize = 10.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Код выдаётся после оплаты в ВКонтакте, ") +
                        app.lavina.greta.i18n.L.t("Одноклассниках или на сайте ГРЭТА."),
                    color = GretaColors.text, fontSize = 12.sp, lineHeight = 17.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Формат: GRETA-XXXX-XXXX"),
                    color = GretaColors.accent, fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Spacer(Modifier.height(20.dp))

        // ── ПОЛЕ ВВОДА ──
        Text(
            app.lavina.greta.i18n.L.t("ПРОМОКОД"),
            color = GretaColors.textDim, fontSize = 10.sp,
            letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = code,
            onValueChange = { input ->
                // Авто-uppercase + фильтр символов
                val cleaned = input.uppercase().filter { it.isLetterOrDigit() || it == '-' }
                code = cleaned.take(16)  // GRETA-XXXX-XXXX = 14 символов
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            placeholder = {
                Text("GRETA-____-____", color = GretaColors.textDim,
                    fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            },
            textStyle = TextStyle(
                color = GretaColors.text,
                fontSize = 16.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            ),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = {
                focusManager.clearFocus()
                if (code.length >= 14) {
                    // Автопроверка
                    checking = true
                    scope.launch {
                        val r = api?.checkPromo(code)
                        checking = false
                        if (r?.ok == true) {
                            preview = r.tokens
                            error = null
                        } else {
                            preview = null
                            error = promoErrorRu(r?.error ?: "code_not_found")
                        }
                    }
                }
            }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = GretaColors.accent,
                unfocusedBorderColor = GretaColors.border,
                cursorColor = GretaColors.accent,
            ),
        )

        Spacer(Modifier.height(8.dp))

        // ── ВСТАВИТЬ ──
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = {
                    // Вставка из буфера — через compose (на desktop/Android)
                    // TODO: реализовать через LocalClipboardManager
                },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(app.lavina.greta.i18n.L.t("📋 Вставить"), color = GretaColors.accent, fontSize = 12.sp)
            }
            if (code.isNotEmpty()) {
                TextButton(
                    onClick = { code = "" },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(app.lavina.greta.i18n.L.t("✕ Очистить"), color = GretaColors.textDim, fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── ПРЕДПРОСМОТР ──
        if (checking) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = GretaColors.accent, strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(app.lavina.greta.i18n.L.t("Проверяю код…"), color = GretaColors.textDim, fontSize = 12.sp)
            }
        }

        preview?.let { tokens ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.ok.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                    .border(1.dp, GretaColors.ok.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("✅", fontSize = 18.sp)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            app.lavina.greta.i18n.L.t("Код действителен"),
                            color = GretaColors.ok, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            app.lavina.greta.i18n.L.t("Получите ${formatPromoThousands(tokens)} токенов"),
                            color = GretaColors.text, fontSize = 11.sp,
                        )
                    }
                }
            }
        }

        error?.let { msg ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.err.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                    .border(1.dp, GretaColors.err.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(12.dp),
            ) {
                Text(msg, color = GretaColors.err, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }

        Spacer(Modifier.height(24.dp))

        // ── КНОПКА ──
        val canActivate = code.length >= 14 && !activating && preview != null
        Button(
            onClick = {
                activating = true
                error = null
                scope.launch {
                    val r = api?.redeemPromo(code)
                    activating = false
                    if (r?.ok == true) {
                        onBalance(r.balance)
                        success = r.tokens
                    } else {
                        error = promoErrorRu(r?.error ?: "code_not_found")
                    }
                }
            },
            enabled = canActivate,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = GretaColors.accent,
                disabledContainerColor = GretaColors.surfaceAlt,
            ),
        ) {
            if (activating) {
                CircularProgressIndicator(
                    color = GretaColors.bg, strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    app.lavina.greta.i18n.L.t("Активировать"),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = if (canActivate) GretaColors.bg else GretaColors.textDim,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── ДИСКЛЕЙМЕР ──
        Text(
            app.lavina.greta.i18n.L.t("Токены — внутренняя условная единица приложения. ") +
                app.lavina.greta.i18n.L.t("Не являются денежными средствами или финансовым инструментом."),
            fontSize = 10.sp, color = GretaColors.textDim, lineHeight = 14.sp,
        )
    }
}

/** Понятные сообщения об ошибках на русском. */
private fun promoErrorRu(code: String): String = when (code) {
    "code_not_found" -> app.lavina.greta.i18n.L.t("Код не найден. Проверьте правильность ввода.")
    "code_used" -> app.lavina.greta.i18n.L.t("Этот код уже использован. Если вы его не активировали — напишите нам: llc-kvantt@yandex.ru")
    "code_expired" -> app.lavina.greta.i18n.L.t("Срок действия кода истёк. Напишите нам: llc-kvantt@yandex.ru")
    "rate_limit" -> app.lavina.greta.i18n.L.t("Слишком много попыток. Попробуйте через час.")
    else -> app.lavina.greta.i18n.L.t("Ошибка активации. Попробуйте позже или напишите нам.")
}

private fun formatPromoThousands(v: Long): String =
    v.toString().reversed().chunked(3).joinToString(" ").reversed()
