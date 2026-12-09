package app.lavina.greta

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Debug
import java.io.File

/**
 * ПРОВЕРКА БЕЗОПАСНОЙ СРЕДЫ
 * =========================
 *
 * Приложение работает с финансовыми данными (токены, баланс,
 * прогнозы). Если устройство скомпрометировано, любые данные
 * можно прочитать.
 *
 * Что проверяем:
 *  1) DEBUGGER — подключён отладчик. Злоумышленник может
 *     остановить процесс и прочитать память (токен сессии).
 *  2) ROOT — суперпользователь. Через root читается внутренний
 *     кэш приложения, включая токен и кэш графиков.
 *  3) HOOKS — Xposed/Frida. Позволяют подменить любой метод:
 *     например, вернуть «подпись совпадает» при проверке APK.
 *  4) EMULATOR — обычно используется для автоматического
 *     реверса и массового съёма данных.
 *
 * ВАЖНО: проверки НЕ блокируют запуск. Мы не выкидываем
 * пользователя с root-телефона (это ломает UX и легко
 * обходится). Вместо этого:
 *   • в debug-сборке — пишем в лог;
 *   • в release — помечаем сессию как «небезопасная среда»
 *     и НЕ сохраняем кэш на диск (данные живут только в памяти).
 */
object SecurityGuard {

    data class Report(
        val debugger: Boolean,
        val root: Boolean,
        val hooks: Boolean,
        val emulator: Boolean,
    ) {
        /** Есть ли хоть одна проблема. */
        val compromised: Boolean
            get() = debugger || root || hooks || emulator

        /** Короткое описание для лога/телеметрии (без PII). */
        fun describe(): String = buildList {
            if (debugger) add("debugger")
            if (root) add("root")
            if (hooks) add("hooks")
            if (emulator) add("emulator")
        }.joinToString(",")
    }

    fun check(context: Context): Report = Report(
        debugger = isDebuggerAttached(),
        root = isRooted(),
        hooks = hasHooks(),
        emulator = isEmulator(),
    )

    // ── 1. Отладчик ────────────────────────────────────────────
    private fun isDebuggerAttached(): Boolean = runCatching {
        Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    }.getOrDefault(false)

    // ── 2. Root ────────────────────────────────────────────────
    private fun isRooted(): Boolean {
        // Наличие su в типичных путях
        val paths = listOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su",
            "/su/bin/su",
            "/magisk/.core/bin/su",
        )
        if (paths.any { runCatching { File(it).exists() }.getOrDefault(false) }) return true

        // Тест root-шелла: если `su -c id` отвечает — root есть.
        // (короткий таймаут, чтобы не тормозить старт)
        return runCatching {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val done = p.waitFor(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!done) { p.destroy(); return false }
            val out = p.inputStream.bufferedReader().readText()
            out.contains("uid=0")
        }.getOrDefault(false)
    }

    // ── 3. Хуки (Xposed / Frida) ───────────────────────────────
    private fun hasHooks(): Boolean {
        // Классы, которые появляются только при Xposed
        val xposed = listOf(
            "de.robv.android.xposed.XposedBridge",
            "de.robv.android.xposed.XC_MethodHook",
        )
        for (cls in xposed) {
            if (runCatching { Class.forName(cls) }.isSuccess) return true
        }
        // Frida: открытый порт 27042 и файлы библиотек
        if (runCatching { File("/data/local/tmp/frida-server").exists() }.getOrDefault(false)) {
            return true
        }
        // Карта памяти: библиотеки хуков
        return runCatching {
            File("/proc/self/maps").readLines().any {
                it.contains("frida", true) || it.contains("xposed", true)
            }
        }.getOrDefault(false)
    }

    // ── 4. Эмулятор ────────────────────────────────────────────
    private fun isEmulator(): Boolean {
        val fp = Build.FINGERPRINT.orEmpty()
        val model = Build.MODEL.orEmpty()
        val product = Build.PRODUCT.orEmpty()
        val hardware = Build.HARDWARE.orEmpty()
        return fp.startsWith("generic") ||
            fp.contains("emulator", true) ||
            model.contains("google_sdk", true) ||
            model.contains("Emulator", true) ||
            model.contains("Android SDK built for", true) ||
            product.contains("sdk_gphone", true) ||
            product.contains("vbox86p", true) ||
            hardware.contains("goldfish", true) ||
            hardware.contains("ranchu", true)
    }

    /** Приложение дебажное (тогда проверки — только для лога). */
    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
