package app.lavina.greta.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * БЛОКИРОВКА ПРИ НУЛЕ ТОКЕНОВ.
 *
 * ТРЕБОВАНИЕ:
 *   Если токенов не осталось — прекращается ВСЁ:
 *     • получение цен с биржи;
 *     • новости;
 *     • прогнозная информация (рынок, сентимент, дайджест).
 *   На экране — МИГАЮЩАЯ табличка «Пополните токены для использования».
 *
 * РЕШЕНИЕ:
 *   Единый гейт, через который проходят все сетевые запросы данных.
 *   Состояние — StateFlow, UI подписывается и показывает баннер.
 *
 * Порог: MIN_TOKENS — ниже этого считаем «токенов нет».
 *   0 — строго ноль; но показываем предупреждение заранее
 *   (LOW_THRESHOLD), чтобы пользователь успел пополнить.
 */
object TokenGate {

    /** Порог «токенов нет» — блокировка. */
    const val MIN_TOKENS = 1L

    /** Порог «мало токенов» — предупреждение без блокировки. */
    const val LOW_THRESHOLD = 50L

    /** Текущий баланс (последний известный с сервера). */
    private val _balance = MutableStateFlow<Long?>(null)
    val balance: StateFlow<Long?> = _balance.asStateFlow()

    /** Заблокировано ли всё из-за нулевого баланса. */
    private val _blocked = MutableStateFlow(false)
    val blocked: StateFlow<Boolean> = _blocked.asStateFlow()

    /** Причина блокировки (для текста баннера). */
    private val _reason = MutableStateFlow(Reason.NONE)
    val reason: StateFlow<Reason> = _reason.asStateFlow()

    enum class Reason { NONE, NO_TOKENS, SERVER_REJECTED }

    /** Обновить баланс из ответа сервера. */
    fun update(balance: Long?) {
        _balance.value = balance
        val b = balance ?: return
        if (b < MIN_TOKENS) {
            _blocked.value = true
            _reason.value = Reason.NO_TOKENS
        } else {
            // ── ФИКС 15.12.2026: СНЯТИЕ БЛОКА БЕЗУСЛОВНО ──────
            // БЫЛО: снимали только если wasBlocked. Если блок был
            // поставлен не этой функцией (например markServerRejected),
            // а затем пришёл валидный баланс, блок оставался навсегда.
            // СТАЛО: при балансе >= MIN_TOKENS всегда снимаем блок.
            _blocked.value = false
            _reason.value = Reason.NONE
        }
    }

    /** Сервер ответил «недостаточно токенов» (402). */
    fun markServerRejected() {
        _blocked.value = true
        _reason.value = Reason.SERVER_REJECTED
    }

    /** Можно ли выполнять запрос данных. */
    fun canFetch(): Boolean = !_blocked.value

    /** Мало токенов (но ещё можно работать) — показать жёлтую подсказку. */
    fun isLow(): Boolean {
        val b = _balance.value ?: return false
        return b >= MIN_TOKENS && b < LOW_THRESHOLD
    }

    /** Сброс при выходе/перелогине. */
    fun reset() {
        _balance.value = null
        _blocked.value = false
        _reason.value = Reason.NONE
    }
}
