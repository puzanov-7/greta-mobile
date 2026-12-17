package app.lavina.greta

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.lavina.greta.data.GretaApi
import app.lavina.greta.data.GretaLog
import java.security.MessageDigest

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ── СКРИНШОТЫ РАЗРЕШЕНЫ ─────────────────────────────
        // По требованию заказчика FLAG_SECURE снят: пользователь
        // должен иметь возможность делать скриншоты графиков,
        // чтобы делиться анализом. Остальные меры защиты
        // (проверка подписи обновлений, HTTPS, отсутствие
        // облачного бэкапа) сохранены.

        // ── СИСТЕМНЫЕ ПАНЕЛИ ─────────────────────────────────
        // Раньше стоял голый enableEdgeToEdge(): контент рисовался
        // ПОД строкой статуса и под навигационными кнопками —
        // они накладывались на заголовок «ГРЭТА» и на нижнее меню.
        //
        // Теперь:
        //   • edge-to-edge оставляем (красиво на «чёлочных» экранах),
        //   • но бары принудительно ТЁМНЫЕ и прозрачные —
        //     иконки статуса белые, контент под ними не светится,
        //   • а сами бары получают цвет фона приложения.
        //
        // Главное — Compose-разметка учитывает inset'ы
        // (см. App.kt: Modifier.systemBarsPadding()).
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            )
        } else {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            )
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
        }

        // Для In-App Review API нужна ссылка на Activity (11.12.2026)
        app.lavina.greta.data.setCurrentActivity(this)

        val api = GretaApi()
        val hash = deviceHash()
        val model = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"

        // ── ПРОВЕРКА БЕЗОПАСНОЙ СРЕДЫ ───────────────────────
        // Не блокируем запуск: на root-телефоне приложение
        // работает, но в телеметрию уходит пометка о среде,
        // а кэш на диск не пишется (см. ChartCache).
        val sec = SecurityGuard.check(this)
        appSecurityCompromised = sec.compromised
        GretaLog.info("security: ${if (sec.compromised) sec.describe() else "ok"}")

        setContent {
            App(api = api, deviceHash = hash, deviceModel = model)
        }
    }

    // ── RuStore Pay: возврат из банка (СБП/SberPay) ────────
    // intent с результатом оплаты приходит по deeplink greta://
    // в singleTask-Activity → onNewIntent. Передаём его billing
    // клиенту, чтобы SDK считал результат платежа.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        try {
            val f = Class.forName(
                "ru.rustore.sdk.billingclient.RuStoreBillingClientFactory")
            val inst = f.getField("INSTANCE").get(null)
            val m = f.getMethod("create",
                android.content.Context::class.java,
                String::class.java, String::class.java)
            val client = m.invoke(inst, this,
                BuildConfig.RUSTORE_CONSOLE_APP_ID, BuildConfig.RUSTORE_PAY_SCHEME)
            client.javaClass.getMethod(
                "onNewIntent", android.content.Intent::class.java)
                .invoke(client, intent)
        } catch (_: Throwable) {
            // SDK нет в сборке/сбоя нет — игнорируем
        }
    }

    /** SHA-256 от android_id | package | salt — привязка к устройству. */
    private fun deviceHash(): String {
        val id = try {
            android.provider.Settings.Secure.getString(
                contentResolver,
                android.provider.Settings.Secure.ANDROID_ID,
            ) ?: ""
        } catch (_: Exception) { "" }
        val raw = "android:$id|app.lavina.greta|greta-binding-v1"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/** Признак «среда небезопасна» — выставляется при старте. */
var appSecurityCompromised: Boolean = false
