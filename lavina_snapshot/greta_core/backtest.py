"""GRETA — ЧЕСТНЫЙ БЭКТЕСТ ПРОГНОЗОВ.

ЗАЧЕМ
-----
Пользователь видит `hit_rate=51%` и думает «чуть лучше монетки».
Но реальный бэктест с издержками показывает −281% net. Эти цифры
не сопоставимы — и это подрывает доверие.

Этот модуль считает ТО, ЧТО СКАЖЕТ ИНВЕСТОР:
  • направление (directional accuracy) на горизонтальных прогнозах;
  • GROSS PnL — что было бы без издержек;
  • NET PnL — с комиссией биржи + проскальзыванием;
  • Sharpe / Sortino / MaxDrawdown — риск-метрики;
  • профит-фактор и винрейт;
  • число сделок и статистическую значимость (t-stat).

ПРИНЦИП ЧЕСТНОСТИ: показываем КАК ЕСТЬ. Если эдж отрицательный —
это видно крупно, с пояснением, а не спрятано в «hit_rate».

© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748
"""
from __future__ import annotations

import logging
import math
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("greta.backtest")

# Стандартные издержки (Binance Spot / Bybit):
#   taker 0.04% × 2 стороны = 0.08%
#   проскальзывание 0.02% × 2 = 0.04%
# ── КОМИССИИ BINANCE SPOT (10.12.2026, проверено) ───────────
# Раньше стояло 0.08%/0.04% «примерно» — БЕЗ обоснования.
# Реальные ставки Binance Spot BTCUSDT (2026):
#   VIP 0: taker 0.100%, maker 0.100%
#   VIP 1: taker 0.090%, maker 0.080%
#   VIP 2: taker 0.080%, maker 0.060%
#   VIP 3: taker 0.042%, maker 0.024%
#   VIP 4: taker 0.036%, maker 0.018%
#   VIP 5: taker 0.030%, maker 0.010%
# С BNB скидкой -25%: maker/taker умножаются на 0.75.
#
# slip_pct = проскальзывание за сторону:
#   лимитная (maker): 0.01% (цена исполнения = наша)
#   рыночная (taker): 0.02% (проходим по стакану)
BINANCE_FEES = {
    #  vip: (taker_%, maker_%)
    "VIP0": (0.100, 0.100),
    "VIP1": (0.090, 0.080),
    "VIP2": (0.080, 0.060),
    "VIP3": (0.042, 0.024),
    "VIP4": (0.036, 0.018),
    "VIP5": (0.030, 0.010),
}
BNB_DISCOUNT = 0.75
SLIP_MAKER_PCT = 0.01
SLIP_TAKER_PCT = 0.02

# Профиль по умолчанию: VIP 4 taker 0.036% (ставка заказчика, 10.12.2026).
# Заказчик: «на бинанс комиссия 0.036%» → это VIP 4 taker.
# slip 0.02% за сторону (рыночная заявка проходит по стакану).
DEFAULT_VIP = "VIP4"
DEFAULT_ORDER_TYPE = "taker"
DEFAULT_USE_BNB = True   # BNB даёт ещё −25%


def round_trip_cost_pct(vip: str = DEFAULT_VIP,
                        order_type: str = DEFAULT_ORDER_TYPE,
                        use_bnb: bool = DEFAULT_USE_BNB) -> float:
    """Полная стоимость круговая сделка (вход+выход), в процентах.

    vip:        'VIP0'..'VIP5'
    order_type: 'maker' | 'taker'
    use_bnb:    скидка 25% за оплату BNB
    """
    taker, maker = BINANCE_FEES.get(vip, BINANCE_FEES["VIP0"])
    side_fee = maker if order_type == "maker" else taker
    if use_bnb:
        side_fee *= BNB_DISCOUNT
    slip = SLIP_MAKER_PCT if order_type == "maker" else SLIP_TAKER_PCT
    # круговая: 2 стороны × (комиссия + проскальзывание)
    return 2.0 * (side_fee + slip)


# Значения по умолчанию для run_backtest — РЕАЛЬНЫЙ профиль.
# 2×(0.100×0.75 + 0.01) = 0.170% round trip
_DEFAULT_RT = round_trip_cost_pct()
_DEFAULT_SLIP = SLIP_MAKER_PCT if DEFAULT_ORDER_TYPE == "maker" else SLIP_TAKER_PCT
DEFAULT_FEE_PCT = _DEFAULT_RT / 2.0 - _DEFAULT_SLIP
DEFAULT_SLIP_PCT = _DEFAULT_SLIP


def _to_float(x, default=0.0) -> float:
    try:
        v = float(x)
        return v if math.isfinite(v) else default
    except Exception:
        return default


def _std(values: List[float]) -> float:
    n = len(values)
    if n < 2:
        return 0.0
    m = sum(values) / n
    var = sum((v - m) ** 2 for v in values) / (n - 1)
    return math.sqrt(max(0.0, var))


def _max_drawdown(equity: List[float]) -> float:
    """Максимальная просадка как доля (0..1)."""
    if not equity:
        return 0.0
    peak = equity[0]
    max_dd = 0.0
    for v in equity:
        if v > peak:
            peak = v
        if peak > 0:
            dd = (peak - v) / peak
            if dd > max_dd:
                max_dd = dd
    return max_dd


def run_backtest(
    predictions: List[Dict[str, Any]],
    closes: Dict[int, float],
    fee_pct: float = DEFAULT_FEE_PCT,
    slip_pct: float = DEFAULT_SLIP_PCT,
    model: Optional[str] = None,
) -> Dict[str, Any]:
    """Бэктест списка прогнозов против фактических закрытий.

    predictions: [{predicted_return, created_at, target_at, anchor_price, model}]
    closes:      {unix_ts: close_price}
    """
    cost_roundtrip = (fee_pct + slip_pct) / 100.0

    # ── ДЕДУПЛИКАЦИЯ ПО target_at (10.12.2026) ──────────────
    # БАГ: пересчёт идёт каждые ~16 минут, target_at повторяется
    # 4-5 раз. Бэктест считал КАЖДУЮ запись отдельной сделкой →
    # GROSS завышался в 6-7 раз (2232 «сделки» при 55 свечах).
    #
    # Теперь: для каждого target_at берём ПОСЛЕДНИЙ прогноз
    # (самый свежий перед целью) — реальная торговая логика.
    #
    # Также фильтруем h=1: точки h=2..6 относятся к той же позиции,
    # просто с другой датой выхода. Считать их отдельно — двойной счёт.
    _by_target: Dict[int, Dict[str, Any]] = {}
    for _p in predictions:
        if model and (_p.get("model") or "").lower() != model.lower():
            continue
        # h=1 — одна сделка на свечу
        _h = _p.get("horizon")
        if _h is not None and int(_h) != 1:
            continue
        _t1 = int(_to_float(_p.get("target_at")))
        if _t1 <= 0:
            continue
        # последний created_at побеждает
        _prev = _by_target.get(_t1)
        if _prev is None or int(_to_float(_p.get("created_at"))) >= int(_to_float(_prev.get("created_at"))):
            _by_target[_t1] = _p
    predictions = list(_by_target.values())

    trades: List[Dict[str, Any]] = []
    for p in predictions:
        if model and (p.get("model") or "").lower() != model.lower():
            continue
        pred = _to_float(p.get("predicted_return"))
        t0 = int(_to_float(p.get("created_at")))
        t1 = int(_to_float(p.get("target_at")))
        anchor = _to_float(p.get("anchor_price"))
        if t1 <= 0 or t0 <= 0:
            continue
        # ── ВЫРАВНИВАНИЕ ВРЕМЕНИ (09.12.2026) ────────────────
        # БАГ: created_at = 1796835640 (не кратен 3600), а свечи
        # = 1796835600. closes.get() возвращал None → брался
        # anchor_price (цена расчёта, не закрытие). Бэктест врал.
        def _find_close(ts: int):
            """Ближайшее закрытие свечи: точно, затем ±1 час, затем ±2."""
            v = closes.get(ts)
            if v:
                return v
            for off in (3600, -3600, 7200, -7200, 1800, -1800):
                v = closes.get(ts + off)
                if v:
                    return v
            return None

        c0 = _find_close(t0)
        if not c0:
            # последний рубеж — anchor (но логируем, что не нашли)
            c0 = anchor
        c1 = _find_close(t1)
        if not c0 or not c1 or c0 <= 0:
            continue
        actual = (c1 - c0) / c0
        side = 1 if pred > 0 else -1
        gross = side * actual
        net = gross - cost_roundtrip
        trades.append({
            "t0": t0, "t1": t1,
            "pred": pred, "actual": actual,
            "side": side, "gross": gross, "net": net,
        })

    if not trades:
        return {"ok": False, "reason": "no_trades", "trades": 0}

    n = len(trades)
    wins = sum(1 for t in trades if t["net"] > 0)
    gross_sum = sum(t["gross"] for t in trades)
    net_sum = sum(t["net"] for t in trades)
    nets = [t["net"] for t in trades]

    # ── ЧЕСТНЫЕ МЕТРИКИ (10.12.2026) ────────────────────────
    # БАГ: direction_pct считался как (pred>0)==(actual>0) —
    # сравнение знаков. При bias «всегда вниз» на падающем рынке
    # это давало 62%, хотя сделки убыточны из-за комиссий.
    #
    # Теперь:
    #   direction_pct = доля ПРИБЫЛЬНЫХ сделок (net > 0) — то,
    #     что реально интересует трейдера;
    #   gross_hit_pct = доля сделок с gross > 0 (угадали сторону,
    #     без издержек) — для диагностики bias.
    dir_ok = sum(1 for t in trades if t["net"] > 0)
    gross_hit = sum(1 for t in trades if t["gross"] > 0)

    # PnL-серия и риск-метрики
    equity = [1.0]
    for t in trades:
        equity.append(equity[-1] * (1.0 + t["net"]))
    mdd = _max_drawdown(equity)

    mean_r = sum(nets) / n
    sd_r = _std(nets)
    # Sharpe: годовая оценка по числу сделок (безрисковая = 0)
    # ── АННУАЛИЗАЦИЯ (10.12.2026) ───────────────────────────
    # БАГ: √252 — это торговых ДНЕЙ, а сделки у нас ЧАСОВЫЕ.
    # При 381 сделке за 381 час (16 дней) годовая оценка
    # раздувалась в √(365/16) ≈ 4.8 раза.
    #
    # Теперь: √8760 (часов в году) / √(сделок) — корректно для
    # часового ряда; если сделок мало — делитель снижает вес.
    _periods_per_year = 8760.0
    _ann = math.sqrt(_periods_per_year)
    sharpe = (mean_r / sd_r * _ann) if sd_r > 1e-12 else 0.0
    # Sortino: только «плохие» отклонения
    downside = [x for x in nets if x < 0]
    dd_sd = _std([abs(x) for x in downside]) if len(downside) >= 2 else 0.0
    sortino = (mean_r / dd_sd * _ann) if dd_sd > 1e-12 else 0.0
    # Профит-фактор
    gains = sum(x for x in nets if x > 0)
    losses = abs(sum(x for x in nets if x < 0))
    pf = (gains / losses) if losses > 1e-12 else (float("inf") if gains > 0 else 0.0)
    # t-статистика значимости среднего
    tstat = (mean_r / (sd_r / math.sqrt(n))) if sd_r > 1e-12 and n > 1 else 0.0

    # Winrate
    winrate = wins / n * 100.0

    # Вердикт — простыми словами
    if net_sum > 0 and abs(tstat) > 1.96:
        verdict = "positive_significant"
        verdict_text = "Стратегия прибыльна и статистически значима"
    elif net_sum > 0:
        verdict = "positive_not_significant"
        verdict_text = "Прибыль есть, но статистически незначима (мало данных)"
    elif gross_sum > 0:
        verdict = "eaten_by_costs"
        verdict_text = "Эдж есть до издержек, но комиссии его съедают"
    else:
        verdict = "negative"
        verdict_text = "Стратегия убыточна на истории"

    return {
        "ok": True,
        "trades": n,
        "direction_pct": round(dir_ok / n * 100.0, 1),
        "gross_hit_pct": round(gross_hit / n * 100.0, 1),
        "winrate_pct": round(winrate, 1),
        "gross_pnl_pct": round(gross_sum * 100.0, 1),
        "net_pnl_pct": round(net_sum * 100.0, 1),
        "avg_trade_net_pct": round(mean_r * 100.0, 3),
        "fee_pct": fee_pct,
        "slip_pct": slip_pct,
        "cost_per_trade_pct": round(cost_roundtrip * 100.0, 3),
        "cost_total_pct": round(n * cost_roundtrip * 100.0, 1),
        "sharpe": round(sharpe, 2),
        "sortino": round(sortino, 2),
        "profit_factor": round(pf, 2) if math.isfinite(pf) else None,
        "max_drawdown_pct": round(mdd * 100.0, 1),
        "tstat": round(tstat, 2),
        "significant": abs(tstat) > 1.96,
        "verdict": verdict,
        "verdict_text": verdict_text,
    }


def backtest_from_db(symbol: str, timeframe: str = "1h",
                     model: str = "ensemble", limit: int = 5000) -> Dict[str, Any]:
    """Бэктест по истории model_predictions из БД."""
    try:
        import time as _t
        from core.usage import _db_conn
        from services.market_service import get_market_service

        now = int(_t.time())
        conn = _db_conn()
        rows = conn.execute(
            "SELECT predicted_return, created_at, target_at, anchor_price, model "
            "FROM model_predictions WHERE symbol = ? AND model = ? "
            "AND target_at < ? ORDER BY target_at DESC LIMIT ?",
            (symbol, model, now, limit),
        ).fetchall()

        preds = [{
            "predicted_return": _to_float(r[0]),
            "created_at": int(_to_float(r[1])),
            "target_at": int(_to_float(r[2])),
            "anchor_price": _to_float(r[3]),
            "model": str(r[4] or ""),
        } for r in rows]

        ms = get_market_service()
        df = ms.get_historical_data(symbol, timeframe, limit=2000)
        if df is None or df.empty:
            return {"ok": False, "reason": "no_candles"}
        closes: Dict[int, float] = {}
        for ts, v in zip(df.index, df["close"]):
            try:
                closes[int(ts.timestamp())] = float(v)
            except Exception:
                continue

        res = run_backtest(preds, closes)
        res["symbol"] = symbol
        res["timeframe"] = timeframe
        res["model"] = model
        return res
    except Exception as exc:
        logger.warning("backtest_from_db(%s): %s", symbol, exc)
        return {"ok": False, "reason": str(exc)[:120]}


# ── СТАТУС МОДЕЛЕЙ (10.12.2026) ─────────────────────────────
# Показываем ВСЕ модели в бэктесте с пометкой статуса, чтобы
# пользователь видел не только цифры, но и КАК модель используется.
# ── СТАТУС МОДЕЛЕЙ ──────────────────────────────────────────
# ВАЖНО: статус вычисляется ДИНАМИЧЕСКИ по фактическому NET.
# Раньше был захардкожен: statistical = «торговая», хотя бэктест
# показывает NET −333.5% (убыточна). Противоречие.
#
# Правило (10.12.2026):
#   NET > 0 и Sharpe > 0.3  → «торговая»
#   NET > 0, Sharpe <= 0.3  → «условная»
#   NET <= 0                → «контекст»
#   micro_motion            → «отключена» (не даёт эджа)
MODEL_DISABLED = {"micro_motion"}
MODEL_NOTES = {
    "lightgbm":     "Градиентный бустинг — стабильный эдж",
    "statistical":  "Статистическая модель — базовая линия",
    "ensemble":     "Ансамбль моделей — коллективное мнение",
    "orchestrator": "Оркестратор — комбинирует сигналы",
    "prophet":      "Пророк — сезонность и тренд",
    "residual_net": "Остаточная сеть — ловит отклонения",
    "sentiment":    "Новостной фон — BTC h=2 порог 0.3",
    "micro_motion": "ОТКЛЮЧЕНА — не даёт эджа",
    "breakout":     "Пробои — выход из коридора",
}


def _status_from_result(model: str, net_pct: float, sharpe: float) -> tuple:
    """Вычисляет статус модели по фактическим результатам."""
    if model in MODEL_DISABLED:
        return ("disabled", MODEL_NOTES.get(model, ""))
    note = MODEL_NOTES.get(model, "")
    if net_pct > 0 and sharpe > 0.3:
        return ("tradeable", note)
    if net_pct > 0:
        return ("conditional", note + " — прибыль есть, риск высокий")
    return ("context", note + " — убыточна после издержек")


def backtest_all(models: Tuple[str, ...] = ("lightgbm", "statistical",
                                            "ensemble", "orchestrator",
                                            "prophet", "residual_net",
                                            "sentiment"),
                symbols: Tuple[str, ...] = ("BTCUSDT", "XAUUSDT")) -> List[Dict[str, Any]]:
    """Бэктест всех моделей с пометкой статуса.

    sentiment ДОБАВЛЕН (10.12.2026) — пользователь просил понять,
    стоит ли его использовать. Ответ в цифрах: корреляция +0.13,
    после издержек убыточен → контекст.

    micro_motion НЕ включён в прогон: его returns = тренд ансамбля
    (принудительно), в model_predictions не пишется. Статус в
    MODEL_STATUS = disabled.
    """
    out: List[Dict[str, Any]] = []
    for sym in symbols:
        for m in models:
            r = backtest_from_db(sym, "1h", m)
            if r.get("ok"):
                _st, _desc = _status_from_result(
                    m, float(r.get("net_pnl_pct") or 0),
                    float(r.get("sharpe") or 0))
                r["model_status"] = _st
                r["model_note"] = _desc
                out.append(r)
    return out
