package app.lavina.greta.data

/**
 * Текущая Activity (только Android).
 * На остальных платформах возвращает null.
 */
expect fun getCurrentActivity(): Any?
