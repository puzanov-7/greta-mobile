package app.lavina.greta

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.lavina.greta.data.GretaApi

/**
 * DESKTOP-ЗАПУСК ДЛЯ ЛОКАЛЬНОГО ПРОСМОТРА (10.12.2026).
 *
 * Зачем: сервер без KVM — Android-эмулятор не стартует.
 * Этот таргет запускает ТОТ ЖЕ Compose UI на обычной JVM,
 * что позволяет проверить вёрстку, размеры окон и поведение
 * графиков без телефона.
 *
 * Запуск:
 *   ./gradlew :composeApp:run -Dorg.gradle.jvmargs=-Xmx2g
 *
 * Окно 420×900 dp — пропорции современного телефона.
 */
fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "ГРЭТА · desktop preview",
        state = rememberWindowState(width = 420.dp, height = 900.dp),
    ) {
        App(
            api = GretaApi(),
            deviceHash = "desktop-preview-device",
            deviceModel = "Desktop Preview",
        )
    }
}
