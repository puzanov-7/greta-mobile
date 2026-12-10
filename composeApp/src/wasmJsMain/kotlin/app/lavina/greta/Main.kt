package app.lavina.greta

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import app.lavina.greta.data.GretaApi
import kotlinx.browser.document

/**
 * WASM JS ЗАПУСК В БРАУЗЕРЕ (10.12.2026).
 *
 * Тот же Compose UI, что в Android-приложении, но рендерится
 * в canvas браузера. Нужно для отладки без эмулятора/десктопа.
 *
 * Окно 420×900 — пропорции телефона. На десктопе центрируется.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // Контейнер фиксированного размера — «телефон» по центру экрана
    val root = document.createElement("div")
    root.id = "greta-root"
    root.setAttribute("style", """
        width: 420px;
        height: 900px;
        margin: 12px auto;
        position: relative;
        overflow: hidden;
        border-radius: 18px;
        box-shadow: 0 12px 48px rgba(0,0,0,.7);
        background: #0a1420;
    """.trimIndent())
    document.body?.appendChild(root)

    ComposeViewport(root) {
        App(
            api = GretaApi(),
            deviceHash = "wasm-preview-device",
            deviceModel = "Browser Preview",
        )
    }
}
