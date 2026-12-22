package app.lavina.greta.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * ТЕКУЩИЙ ЯЗЫК И ФУНКЦИЯ ПЕРЕВОДА.
 *
 * Глобальное состояние (как на сайте): выбор языка сохраняется
 * в локальном хранилище и применяется ко всем экранам сразу.
 *
 * Использование в UI:
 *   Text(L.t("tab.market"))
 *   Text(L.f("tokens.low_hint", balance))
 *
 * Смена языка:
 *   L.set(Strings.Lang.EN)
 */
object L {

    /** Текущий язык (по умолчанию русский — как на сайте). */
    var current: Strings.Lang by mutableStateOf(
        // #E-323: в английской сборке (флейвор directEn, BuildFlags.forceEn)
        // язык по умолчанию — английский. В обычной — русский.
        if (app.lavina.greta.BuildFlags.forceEn) Strings.Lang.EN else Strings.Lang.RU
    )
        private set

    /** Колбэк сохранения выбора (подключается из App при старте). */
    private var persist: ((String) -> Unit)? = null

    /** Подключить хранилище и восстановить прошлый выбор. */
    fun attach(savedCode: String?, onSave: (String) -> Unit) {
        persist = onSave
        current = Strings.Lang.values().firstOrNull { it.code == savedCode }
            ?: Strings.Lang.RU
    }

    /** Сменить язык. */
    fun set(lang: Strings.Lang) {
        current = lang
        persist?.invoke(lang.code)
    }

    /** Переключить на следующий язык (для кнопки-флага). */
    fun toggle() {
        set(if (current == Strings.Lang.RU) Strings.Lang.EN else Strings.Lang.RU)
    }

    /** Перевод по ключу. Если ключа нет — возвращаем сам ключ. */
    fun t(key: String): String =
        Strings.dict(current)[key] ?: Strings.dict(Strings.Lang.RU)[key] ?: key

    /** Перевод с подстановкой параметров (%s, %d). */
    fun f(key: String, vararg args: Any): String {
        var s = t(key)
        args.forEach { a ->
            s = if (s.contains("%d")) {
                s.replaceFirst("%d", a.toString())
            } else if (s.contains("%s")) {
                s.replaceFirst("%s", a.toString())
            } else s
        }
        return s
    }

    /** Полное название языка с флагом. */
    fun currentLabel(): String = "${current.flag} ${current.label}"
}
