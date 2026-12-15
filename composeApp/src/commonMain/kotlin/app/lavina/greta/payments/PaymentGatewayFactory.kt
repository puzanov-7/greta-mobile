package app.lavina.greta.payments

/**
 * ФАБРИКА ПЛАТЁЖНОГО ШЛЮЗА (11.12.2026).
 *
 * Выбирает провайдера по BuildConfig.PAYMENT_PROVIDER:
 *   • "rustore"  → RuStore Billing
 *   • "external" → Ozon/Robokassa (Direct APK с сайта)
 *   • "none"     → Noop (Play-версия)
 */
expect object PaymentGatewayFactory {
    fun create(): PaymentGateway
}
