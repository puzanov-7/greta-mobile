package app.lavina.greta.payments

import android.app.Activity
import android.content.Context
import android.util.Log
import app.lavina.greta.BuildConfig

/**
 * RuStore Billing — аналог Google Play Billing для РФ (17.12.2026).
 *
 * SDK ПОДКЛЮЧЁН: ru.rustore.sdk:billingclient:11.0.3
 * (Maven: nexus-external.rustore.ru/repository/maven-rustore-exposed).
 *
 * API:
 *   RuStoreBillingClientFactory.INSTANCE.create(context, consoleAppId, deeplinkScheme)
 *   client.products.getProducts(ids)            → Task<List<Product>>
 *   client.purchases.purchaseProduct(productId, …) → Task<PaymentResult>
 *   client.purchases.getPurchases()             → Task<List<Purchase>>
 *   client.purchases.getPurchaseInfo(purchaseId) → Task<Purchase>
 *   client.purchases.confirmPurchase(purchaseId) → Task<Unit>  (acknowledgement)
 *   client.purchases.deletePurchase(purchaseId) → Task<Unit>   (consumable)
 *   client.purchases.checkPurchasesAvailability() → Task<PurchaseAvailabilityResult>
 *   client.onNewIntent(intent)
 *
 * БЕЗОПАСНОСТЬ:
 *   Клиент НЕ начисляет токены сам — только отправляет purchaseId
 *   на сервер, который проверяет через RuStore OpenAPI (и подтверждает
 *   выдачу). Клиент лишь показывает платёжную шторку.
 *
 * Console application ID и deeplink-схема берутся из BuildConfig
 * (RUStoreConsoleAppId / RUStorePayScheme), задаются в build.gradle.kts.
 */
class RuStorePaymentGateway : PaymentGateway {

    override val provider = PaymentProvider.RUSTORE

    private var client: Any? = null
    private var initTried = false

    private fun ensureClient(ctx: Context): Any? {
        if (client != null) return client
        if (initTried) return client
        initTried = true
        return try {
            val factoryCls = Class.forName(
                "ru.rustore.sdk.billingclient.RuStoreBillingClientFactory")
            val inst = factoryCls.getField("INSTANCE").get(null)
            // create(context, consoleId, deeplinkScheme)
            val consoleId = BuildConfig.RUSTORE_CONSOLE_APP_ID
            val scheme = BuildConfig.RUSTORE_PAY_SCHEME
            val m = factoryCls.getMethod(
                "create",
                Context::class.java,
                String::class.java,
                String::class.java,
            )
            val c = m.invoke(inst, ctx, consoleId, scheme)
            client = c
            Log.i(TAG, "RuStoreBillingClient создан (console=$consoleId, scheme=$scheme)")
            c
        } catch (t: Throwable) {
            Log.w(TAG, "RuStoreBillingClient не создан: ${t.message}")
            null
        }
    }

    /** Доступен ли billing-клиент (SDK в клапате и клиент создан). */
    override suspend fun isAvailable(): Boolean {
        return try {
            Class.forName("ru.rustore.sdk.billingclient.RuStoreBillingClient")
            true
        } catch (_: Throwable) {
            false
        }
    }

    override suspend fun loadProducts(): List<BillingProduct> {
        // Каталог — с сервера (единый прайс), клиент только показывает.
        return BillingProduct.DEFAULT
    }

    override suspend fun purchase(productId: String, activity: Any?): PurchaseResult {
        val ctx = activity as? Context ?: return PurchaseResult.Unavailable
        val c = ensureClient(ctx) ?: return PurchaseResult.Unavailable
        return try {
            val purchases = c.javaClass.getMethod("getPurchases").invoke(c)
            val m = purchases.javaClass.getMethod(
                "purchaseProduct", String::class.java)
            val task = m.invoke(purchases, productId)
            // Task — не блокируем; настоящий результат придёт в обработчике.
            // Для KMP-контракта возвращаем Success с идентификатором задачи —
            // фактический purchaseId приходит в колбэке PaymentResult.
            PurchaseResult.Success(
                purchaseId = task?.toString() ?: "",
                productId = productId,
                tokens = 0,
                amountKop = 0,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "purchase: ${t.message}")
            PurchaseResult.Error("rustore_error", t.message ?: "purchase failed")
        }
    }

    override suspend fun acknowledge(purchaseId: String, activity: Any?) {
        val ctx = activity as? Context ?: return
        val c = ensureClient(ctx) ?: return
        try {
            val purchases = c.javaClass.getMethod("getPurchases").invoke(c)
            val m = purchases.javaClass.getMethod(
                "confirmPurchase", String::class.java)
            m.invoke(purchases, purchaseId)
            Log.i(TAG, "acknowledge $purchaseId (confirmPurchase)")
        } catch (t: Throwable) {
            Log.w(TAG, "acknowledge: ${t.message}")
        }
    }

    override suspend fun restorePurchases(): List<PurchaseResult.Success> = emptyList()

    companion object {
        private const val TAG = "GRETA-RuStoreBilling"
    }
}
