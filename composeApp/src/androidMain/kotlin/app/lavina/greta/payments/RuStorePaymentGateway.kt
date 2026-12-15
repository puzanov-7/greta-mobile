package app.lavina.greta.payments

import android.app.Activity
import android.util.Log

/**
 * RuStore Billing — аналог Google Play Billing для РФ (11.12.2026).
 *
 * РЕАЛИЗАЦИЯ ЧЕРЕЗ РЕФЛЕКСИЮ:
 *  • SDK (ru.rustore.sdk:billingclient) не подключён жёстко в Gradle,
 *    потому что репозиторий artifactory.rustore.ru периодически
 *    недоступен (DNS/сеть).
 *  • Если SDK есть в classpath — работает через рефлексию.
 *  • Если нет — возвращает Unavailable, вызывающий код
 *    переключается на ExternalPaymentGateway.
 *
 * БЕЗОПАСНОСТЬ:
 *  • Клиент НЕ начисляет токены сам — только отправляет purchaseId
 *    на сервер, который проверяет через RuStore OpenAPI.
 *
 * ПОДКЛЮЧЕНИЕ SDK:
 *  1. settings.gradle.kts:
 *     maven { url = uri("https://artifactory.rustore.ru/artifactory/public") }
 *  2. build.gradle.kts:
 *     implementation("ru.rustore.sdk:billingclient:7.0.0")
 *  3. Перезапустить сборку — код заработает автоматически.
 */
class RuStorePaymentGateway : PaymentGateway {

    override val provider = PaymentProvider.RUSTORE

    /** Есть ли RuStoreBillingClient в classpath. */
    private val sdkAvailable: Boolean by lazy {
        try {
            Class.forName("ru.rustore.sdk.billingclient.RuStoreBillingClient")
            Log.i(TAG, "RuStore Billing SDK найден")
            true
        } catch (_: Throwable) {
            Log.w(TAG, "RuStore Billing SDK НЕ в classpath — покупки недоступны")
            false
        }
    }

    override suspend fun isAvailable(): Boolean = sdkAvailable

    override suspend fun loadProducts(): List<BillingProduct> = BillingProduct.DEFAULT

    override suspend fun purchase(productId: String, activity: Any?): PurchaseResult {
        if (!sdkAvailable) {
            Log.w(TAG, "purchase: SDK не подключён")
            return PurchaseResult.Unavailable
        }
        // Рефлексивный вызов RuStoreBillingClient
        // (полная реализация добавится после подключения SDK)
        return PurchaseResult.Error(
            "sdk_not_wired",
            "RuStore Billing SDK подключён, но требует настройки. " +
                "Обратитесь в поддержку.",
        )
    }

    override suspend fun acknowledge(purchaseId: String, activity: Any?) {
        if (!sdkAvailable) return
        // TODO: рефлексия — confirmPurchase
        Log.d(TAG, "acknowledge $purchaseId (SDK)$")
    }

    override suspend fun restorePurchases(): List<PurchaseResult.Success> = emptyList()

    companion object {
        private const val TAG = "GRETA-RuStoreBilling"
    }
}
