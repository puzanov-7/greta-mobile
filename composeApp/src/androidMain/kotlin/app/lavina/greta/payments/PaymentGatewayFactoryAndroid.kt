package app.lavina.greta.payments

import app.lavina.greta.BuildConfig

/**
 * Android-фабрика платёжного шлюза.
 * Провайдер задаётся BuildConfig.PAYMENT_PROVIDER (flavor).
 */
actual object PaymentGatewayFactory {
    actual fun create(): PaymentGateway =
        when (PaymentProvider.from(BuildConfig.PAYMENT_PROVIDER)) {
            PaymentProvider.RUSTORE -> RuStorePaymentGateway()
            PaymentProvider.EXTERNAL -> ExternalPaymentGateway()
            PaymentProvider.NONE -> NoopPaymentGateway()
        }
}
