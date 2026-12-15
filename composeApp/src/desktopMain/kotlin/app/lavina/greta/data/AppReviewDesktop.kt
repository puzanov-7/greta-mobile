package app.lavina.greta.data

/** Desktop: открываем страницу с сайта (пока нет магазина). */
actual object AppReview {
    actual fun requestReview(activity: Any?) {
        // На десктопе нет магазина — открываем сайт
        try {
            java.awt.Desktop.getDesktop().browse(
                java.net.URI("https://www.квантъ.рф")
            )
        } catch (_: Throwable) { /* игнор */ }
    }
}
