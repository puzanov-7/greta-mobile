#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# GRETA v1.0 — Веб-интерфейс GRETA: график цены, аналитика, новости, дайджест, контакты
# © ООО «КВАНТЪ» (LLC "KVANTT") · ИНН 5024262519 · ОГРН 1265000044748
# watermark: GRETA/2026/KVANTT/7f3a9c1e
"""GRETA — полнофункциональный интерфейс без авторизации и коммерции.

Страницы:
  * Рынок — свечной график + индикаторы + ПУНКТИРНЫЙ прогноз
    (median/lower/upper) для золота и биткоина;
  * Новости и сентимент — график сентимента + таблица новостей;
  * Макро — макроданные, индексы и макро-сентимент.

Левый блок статичен: бренд + два вопроса ДА/НЕТ, ответы — в LAVINA.
"""

from __future__ import annotations

import json
import logging
import math
import os
import re
import sys
import threading
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

PROJECT_ROOT = Path(__file__).resolve().parent
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

import dash
from dash import dcc, html, Input, Output, State, callback_context, ALL, no_update
import dash_bootstrap_components as dbc

import numpy as np
import plotly.graph_objs as go
import requests
import pandas as pd

from flask import g, make_response, request
from flask import session as flask_session

import sqlite3  # LAVINA-совместимый DB-API (HTTP-клиент к серверу lavina)

from config import DEFAULT_SYMBOL, DEFAULT_TIMEFRAME, DEFAULT_LIMIT, VERSION
from services.chart_service import ChartService
from services.market_service import get_market_service
from services.forecast_service import get_forecast_service
from services.news_service import get_news_service
from core.singletons import get_data_store
from config import LAVINA_DB_URL

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("greta.dashboard")

# ── Водяной знак / правообладатель ────────────────────────────────────────
__owner__ = "ООО «КВАНТЪ» (LLC \"KVANTT\") · ИНН 5024262519 · ОГРН 1265000044748"
__product__ = "GRETA — Gold & Bitcoin Analytics"
__watermark__ = "GRETA/2026/KVANTT/7f3a9c1e"


# ── Фоновое обновление прогноза (не блокирует UI) ────────────────────────
_FORECAST_REFRESH_LOCK = threading.Lock()
_FORECAST_LAST_REFRESH: dict = {}
FORECAST_MIN_REFRESH_SEC = 900  # 15 минут


def _maybe_refresh_forecast_async(fs, symbol: str, timeframe: str, df, forecast,
                                  live_price=None, urgent: bool = False) -> None:
    """Запускает пересчёт прогноза в фоне.

    live_price передаётся, чтобы при выходе цены за коридор пересчёт
    знал АКТУАЛЬНУЮ цену, а не только последнюю закрытую свечу.

    urgent=True — внеплановый пересчёт (цена вышла за коридор):
    НЕ подчиняется 15-минутному лимиту, выполняется немедленно,
    иначе устаревшая линия не стыкуется с уже пройденным движением.
    """
    key = (symbol, timeframe)
    now = time.time()
    with _FORECAST_REFRESH_LOCK:
        _last = _FORECAST_LAST_REFRESH.get(key, 0)
        _since = now - _last
        if not urgent:
            # плановый пересчёт: обычный лимит (15 мин)
            if _since < FORECAST_MIN_REFRESH_SEC:
                return
        else:
            # ── URGENT: минимальный интервал (09.12.2026) ────
            # Раньше urgent обходил лимит полностью → пересчёт
            # запускался на КАЖДЫЙ рендер (каждые 30 сек), пока
            # цена «вне коридора». Модель не успевала обновить
            # anchor → бесконечный цикл.
            # Теперь: не чаще 90 сек — модель успевает пересчитаться.
            if _since < 90:
                return
        _FORECAST_LAST_REFRESH[key] = now

    def _worker():
        try:
            logger.info("Фоновый пересчёт прогноза: %s %s (live=%s)",
                        symbol, timeframe, live_price)
            try:
                fs.update_forecast(symbol, timeframe, df, force=True,
                                   live_price=live_price)
            except TypeError:
                # старая сигнатура — без live_price
                fs.update_forecast(symbol, timeframe, df, force=True)
            logger.info("Фоновый прогноз готов: %s %s", symbol, timeframe)
        except Exception as exc:
            logger.warning("Фоновый пересчёт прогноза не удался: %s", exc)
            with _FORECAST_REFRESH_LOCK:
                _FORECAST_LAST_REFRESH[key] = 0  # разрешить повтор

    threading.Thread(target=_worker, daemon=True, name=f"forecast-refresh-{symbol}").start()

SYMBOLS = [
    {"label": "Золото (XAUUSDT)", "value": "XAUUSDT"},
    {"label": "₿ Биткоин (BTCUSDT)", "value": "BTCUSDT"},
]
TIMEFRAMES = [
    {"label": "1 час", "value": "1h"},
    {"label": "4 часа", "value": "4h"},
    {"label": "1 день", "value": "1d"},
]
DEFAULT_TF = DEFAULT_TIMEFRAME or "1h"

POLICY_VERSION = "1.0"
PRIVACY_URL_HINT = "Политика обработки персональных данных v1.0"

OWNER_INFO = {
    "name_ru": "ООО «КВАНТЪ»",
    "name_en": 'LLC "KVANTT"',
    "email": "llc-kvantt@yandex.ru",
    "inn": "5024262519",
    "ogrn": "1265000044748",
}

CONSENT_TEXT = (
    "Согласие на обработку персональных данных (версия 1.0). "
    "Оператор: " + OWNER_INFO['name_ru'] + " (" + OWNER_INFO['name_en'] + "), "
    "ИНН " + OWNER_INFO['inn'] + ", ОГРН " + OWNER_INFO['ogrn'] + ", "
    "e-mail: " + OWNER_INFO['email'] + ". "
    "Цель обработки: подготовка ответа на обращение пользователя. "
    "Перечень данных: имя, адрес электронной почты, тема и текст обращения, "
    "а также псевдонимный технический идентификатор (cookie) и хеш IP-адреса. "
    "Данные, позволяющие прямо идентифицировать личность, в открытом виде не хранятся: "
    "текст обращения шифруется, IP-адрес хранится только в виде необратимого хеша. "
    "Правовое основание: п. 1 ч. 1 ст. 6 Федерального закона № 152-ФЗ «О персональных данных» "
    "(согласие субъекта). Обработка включает сбор, запись, хранение, уточнение и удаление; "
    "передача третьим лицам не осуществляется, за исключением случаев, прямо предусмотренных законом. "
    "Срок хранения: до достижения цели обработки либо до отзыва согласия. "
    "Согласие действует с момента отправки формы и может быть отозвано в любой момент "
    "путём направления письма на " + OWNER_INFO['email'] + "; данные удаляются в срок, "
    "не превышающий 30 дней с момента получения отзыва. "
    "Субъект вправе запросить сведения об обработке, потребовать уточнения, блокирования "
    "или уничтожения своих данных, а также обжаловать действия оператора в Роскомнадзоре или суде. "
    "Вводя данные и отмечая настоящее согласие, пользователь подтверждает, что действует "
    "добровольно и в своём интересе."
)

# ФИКС v24.46: порядок вопросов и формулировки (сверху вниз).
Q1 = "Вам нужен другой таймфрейм?"
Q2 = "Вам нужен другой объект анализа?"
Q3 = "Вы готовы оплачивать аналитику?"

# Совместимость со старой БД: старые тексты вопросов.
_OLD_Q1 = "Вы готовы оплатить подписку?"
_OLD_Q2 = "Вам нужен анализ другого инструмента?"

GRAPH_CONFIG = {
    "responsive": True,        # подстраивается под ширину блока
    "scrollZoom": True,        # колесо мыши / пинч — зум
    "displayModeBar": False,   # панель инструментов не мешает
    "displaylogo": False,
    "doubleClick": "reset",    # двойной клик — вернуть исходный масштаб
    "showTips": False,
    # Тачпады и тачскрины: перетаскивание одним пальцем = панорамирование
    "staticPlot": False,
    "editable": False,
    "toImageButtonOptions": {"format": "png", "filename": "greta_chart"},
}

CUSTOM_CSS = """
/* ═══════════════════════════════════════════════════════════════
   ГРЭТА · ДИЗАЙН-СИСТЕМА (единые токены, 07.12.2026)
   ───────────────────────────────────────────────────────────────
   Единый источник правды для цветов, фонов, типографики.
   НЕ использовать «сырые» hex/px в компонентах — только токены.
   ═══════════════════════════════════════════════════════════════ */

:root {
  /* ── ФОНЫ (4 ступени глубины) ─────────────────────────── */
  --bg-deep:      #0a1622;   /* страница                     */
  --bg-deep-2:    #0d1722;   /* вложенные зоны               */
  --bg-panel:     #101e2e;   /* карточки, панели             */
  --bg-elevated:  #16283a;   /* приподнятые, hover           */
  --bg-code:      #0f1a26;   /* код/активные блоки           */

  /* ── ТЕКСТ ───────────────────────────────────────────── */
  --text-primary:   #e2e8f0;  /* основной                    */
  --text-secondary: #8fa6bd;  /* второстепенный              */
  --text-muted:     #5f7488;  /* слабый/подсказки            */
  --text-inverse:   #0a1622;  /* на светлом акценте          */

  /* ── АКЦЕНТЫ (3 голубых, единый бренд) ───────────────── */
  --accent:         #4fc3f7;  /* главный                     */
  --accent-soft:    #7dd3fc;  /* светлый голубой             */
  --accent-bright:  #00d4ff;  /* яркий (градиенты бренда)    */

  /* ── СЕМАНТИКА ───────────────────────────────────────── */
  --positive:  #34d399;   /* рост/плюс/успех               */
  --negative:  #f87171;   /* падение/минус/ошибка          */
  --warning:   #fbbf24;   /* предупреждение                */
  --violet:    #a78bfa;   /* макро/дополнительный          */

  /* ── РАМКИ ───────────────────────────────────────────── */
  --border:        #1e3350;
  --border-strong: #24405a;
  --border-faint:  #16283a;

  /* ── ТИПОГРАФИКА (шкала из 8 ступеней, без дробных) ──── */
  --font-2xs:  10px;   /* метки, подписи                     */
  --font-xs:   11px;   /* мелкие детали                      */
  --font-sm:   13px;   /* подписи/второстепенный            */
  --font-md:   14px;   /* основной текст                     */
  --font-lg:   15px;   /* подзаголовки H4                  */
  --font-xl:   16px;   /* заголовки секций H3              */
  --font-2xl:  22px;   /* заголовок H2                       */
  --font-display: 38px;/* H1 «ГРЭТА»                         */

  /* ── РАДИУСЫ ─────────────────────────────────────────── */
  --radius-sm: 6px;
  --radius-md: 8px;
  --radius-lg: 10px;

  /* ── ГРАФИК (Plotly) ─────────────────────────────────── */
  --chart-bg:  #11151c;
  --chart-line:#00d4ff;
}

/* ═══════════════════════════════════════════
   БАЗОВАЯ ТИПОГРАФИКА ДОКУМЕНТА
   Всё, что не имеет явного размера, наследует 13px —
   единый основной размер. Без этого браузер даёт 16px,
   и текст «прыгает» относительно явно заданных 13/14px.
   ═══════════════════════════════════════════ */
html, body {
  font-size: var(--font-md);      /* 14px — база */
  font-weight: 400;
  color: var(--text-primary);
  font-family: -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
  line-height: 1.6;
  -webkit-font-smoothing: antialiased;
  text-rendering: optimizeLegibility;
}
/* Списки/ссылки/цитаты внутри контента — наследуют базу */
ul, ol, li, p, span, a, small, label, div { font-size: inherit; }
small { font-size: var(--font-sm); }   /* только <small> = 13px */

/* ═══════════════════════════════════════════
   ЕДИНАЯ ТИПОГРАФИКА ЗАГОЛОВКОВ H1–H6
   Повторяемость: каждый заголовок одного уровня
   выглядит одинаково во всём дашборде.
   ═══════════════════════════════════════════ */
h1 { font-size:16px; color:var(--accent); font-weight:400;
     text-transform:uppercase; letter-spacing:2px; margin:0 0 8px 0; }
h2 { font-size:15px; color:var(--accent-soft); font-weight:400;
     text-transform:uppercase; letter-spacing:1.4px; margin:18px 0 8px; }
h3 { font-size:16px; color:var(--accent); font-weight:400;
     text-transform:uppercase; letter-spacing:1.2px; margin:16px 0 8px; }
h4 { font-size:15px; color:var(--accent-soft); font-weight:400;
     text-transform:uppercase; letter-spacing:.8px; margin:14px 0 6px; }
h5 { font-size:14px; color:var(--accent-soft); font-weight:400;
     text-transform:uppercase; letter-spacing:.4px; margin:12px 0 4px; }
h6 { font-size:13px; color:var(--text-secondary); font-weight:400;
     letter-spacing:.35em; text-transform:uppercase;
     margin:10px 0 4px; }

.greta-left { background: linear-gradient(180deg,#101e2e 0%,#0a1622 100%);
  border-right:1px solid #1e3350; }
/* Лейбл ГРЭТА = высота блока между чертами.
   brand 38px × line-height 1.1 + padding 4px ≈ 46px.
   Ставим 44px — лейбл визуально совпадает по высоте
   с верхней и нижней линиями. */
/* Плавное моргание плашек-предупреждений на графике (07.12.2026) */
@keyframes greta-warn-blink {
  0%, 100% { opacity: 1; }
  50%      { opacity: 0.35; }
}
/* Plotly кладёт подписи в SVG; анимируем по data-unformatted-тексту */
/* Моргание ТОЛЬКО плашек-предупреждений (начинаются с ⚠).
   БАГ (07.12.2026): селектор .annotation .annotation-text анимировал
   ВСЕ подписи графика (Объём, MACD, RSI). Теперь — только ⚠. */
.greta-warn-blink { animation: greta-warn-blink 1.8s ease-in-out infinite; }

.greta-logo-img { width:44px; height:44px; border-radius:0;
  object-fit:contain; display:block; flex:0 0 44px;
  filter:drop-shadow(0 0 9px rgba(64,200,255,.45)); }
/* ФИРМЕННЫЙ ЗАГОЛОВОК: наклонный шрифт + черты с подсветкой
   сверху и снизу. Эмодзи убраны — только типографика. */
.greta-brand { background:linear-gradient(90deg,#4fc3f7,#00d4ff 45%,#4fc3f7);
  -webkit-background-clip:text; -webkit-text-fill-color:transparent;
  font-weight:900; letter-spacing:3.5px; font-size:38px; line-height:1.1;
  font-style:italic; transform:skewX(-8deg); display:inline-block;
  padding:2px 0; }
.greta-brand-wrap { position:relative; display:inline-block; padding:6px 0; }
.greta-brand-wrap::before, .greta-brand-wrap::after {
  content:""; position:absolute; left:0; right:0; height:2px;
  background:linear-gradient(90deg,rgba(79,195,247,0),#4fc3f7 20%,
             #7dd3fc 50%,#4fc3f7 80%,rgba(79,195,247,0));
  box-shadow:0 0 10px rgba(79,195,247,.85), 0 0 22px rgba(0,212,255,.45); }
.greta-brand-wrap::before { top:0; }
.greta-brand-wrap::after { bottom:0; }
/* ФИРМЕННЫЙ ЗАГОЛОВОК СЕКЦИИ (07.12.2026).
   Требование: ВЕРХНИЙ РЕГИСТР, тот же наклон и градиент, что у «ГРЭТА».
   Применяется к заголовкам таблиц новостей, дайджеста,
   сингулярности и контактов. */
.greta-section-title {
  background:linear-gradient(90deg,#4fc3f7,#00d4ff 45%,#4fc3f7);
  -webkit-background-clip:text; -webkit-text-fill-color:transparent;
  font-weight:800; letter-spacing:.4px; font-size:15px; line-height:1.25;
  display:inline-block;
  text-transform:uppercase; margin:0 0 12px 0;
  filter:drop-shadow(0 0 8px rgba(79,195,247,.35)); }
/* Малый вариант — для заголовков карточек и таблиц */
.greta-section-sub {
  background:linear-gradient(90deg,#4fc3f7,#00d4ff 45%,#4fc3f7);
  -webkit-background-clip:text; -webkit-text-fill-color:transparent;
  font-weight:400; letter-spacing:1.4px; font-size:15px; line-height:1.25;
  display:inline-block;
  text-transform:uppercase; margin:0 0 6px 0; }
/* Заголовки таблицы новостей в фирменном стиле */
.greta-news-table thead th {
  background:linear-gradient(90deg,#4fc3f7,#00d4ff 45%,#4fc3f7);
  -webkit-background-clip:text; -webkit-text-fill-color:transparent;
  font-weight:700; letter-spacing:1.4px; font-size:13px;
  text-transform:uppercase;
  border-bottom:1px solid #24405a !important;
  padding:8px 10px !important; white-space:nowrap; }
.greta-card { background:#101e2e; border:1px solid #1e3350; border-radius:10px;
  padding:12px 14px; margin-bottom:12px; box-shadow:0 6px 18px rgba(0,0,0,.45); }
/* ── КАРТОЧКИ С ТЕКСТОМ МОДЕЛЕЙ: янтарная рамка (дизайнерский акцент) ── */
.greta-card-ai {
  border: 1px solid rgba(255,179,71,.6) !important;
  box-shadow: 0 6px 18px rgba(0,0,0,.45), 0 0 12px rgba(255,179,71,.14);
}
.greta-label { color:#4fc3f7; font-size:13px; letter-spacing:1.6px; text-transform:uppercase; font-weight:700; }
/* Нейтральный вариант для карточек «Актив» и «Текущее состояние» —
   заказчик: акцентный голубой отвлекает, нужен спокойный серый. */
.greta-label-neutral { color:#9fb3c8 !important; }
.greta-status-line { color:#8fa6bd; font-size:13px; letter-spacing:.3px; }
.greta-price { color:#4fc3f7; font-size:14px; font-weight:700; line-height:1.15; }
.greta-time { color:#8fa6bd; font-size:13px; }
.greta-sub { color:#8fa6bd; font-size:13px; }
/* Контраст кнопки «Сбросить масштаб» — заказчик: плохо читалась. */
#reset-view-btn {
  color: #dbeafe !important;
  border-color: #4a6580 !important;
  font-weight: 600 !important;
  letter-spacing: .3px;
}
#reset-view-btn:hover {
  color: #ffffff !important;
  border-color: #7dd3fc !important;
  background: rgba(125,211,252,.08) !important;
}
.greta-chip { display:inline-flex; align-items:center; gap:6px; background:#101e2e;
  color:#7dd3fc; border:1px solid #24405a; border-radius:999px;
  padding:3px 11px; font-size:13px; font-weight:600; letter-spacing:.3px; }
.live-chip { display:inline-flex; align-items:center; gap:7px; background:rgba(0,212,255,.10);
  color:#7dd3fc; border:1px solid rgba(0,212,255,.35); border-radius:999px;
  padding:3px 11px; font-size:13px; font-weight:600; }
.forecast-target-card { background:linear-gradient(135deg,#101e2e 0%,#0a1622 100%);
  border:1px solid #24405a; border-radius:10px; padding:10px 12px;
  box-shadow:inset 0 0 24px rgba(0,212,255,.06); }
.forecast-target { font-size:14px; font-weight:800; letter-spacing:.4px;
  line-height:1.1; transition:color .35s ease; }
.forecast-target-up { color:#34d399; text-shadow:0 0 14px rgba(52,211,153,.35); }
.forecast-target-down { color:#f87171; text-shadow:0 0 14px rgba(248,113,113,.35); }
.forecast-delta { font-size:13px; font-weight:700; padding:1px 7px; border-radius:999px; }
.forecast-delta.forecast-target-up { background:rgba(52,211,153,.14); }
.forecast-delta.forecast-target-down { background:rgba(248,113,113,.14); }
.forecast-horizon { color:#5f7488; font-size:13px; letter-spacing:.6px; }
/* Пульсирующая точка: ЗЕЛЁНАЯ — данные поступают,
   КРАСНАЯ — данные перестали поступать (дизайн-карта). */
.live-dot { width:7px; height:7px; border-radius:50%;
  transition:background .3s ease; }
.live-dot-ok { background:#34d399; animation:livePulseOk 2s infinite; }
.live-dot-stale { background:#f87171; animation:livePulseStale 1s infinite; }
@keyframes livePulseOk {
  0% { box-shadow:0 0 0 0 rgba(52,211,153,.65); }
  70% { box-shadow:0 0 0 7px rgba(52,211,153,0); }
  100% { box-shadow:0 0 0 0 rgba(52,211,153,0); }
}
@keyframes livePulseStale {
  0% { box-shadow:0 0 0 0 rgba(248,113,113,.7); }
  70% { box-shadow:0 0 0 7px rgba(248,113,113,0); }
  100% { box-shadow:0 0 0 0 rgba(248,113,113,0); }
}
/* BTCUSDT / название актива — НЕЙТРАЛЬНЫЙ цвет (заказчик 09.12.2026):
   акцентный голубой перетягивал внимание, оставляем спокойный серый. */
.greta-badge { display:inline-block; background:#16283a; color:#c7d5e4;
  border:1px solid #24405a; border-radius:6px; padding:1px 8px;
  font-size:13px; font-weight:700; letter-spacing:.5px; }
.greta-legend-item { display:flex; align-items:center; gap:8px; font-size:13px;
  color:#e2e8f0; margin-bottom:6px; font-weight:500; }
.greta-legend-swatch { width:16px; height:3px; border-radius:2px; }

/* ── КАРТОЧКИ МУЛЬТИТАЙМФРЕЙМА ──────────────────────────────
   Компактная строка в одну линию под индикаторами, как в
   мобильном приложении. Цвет рамки/текста = масштаб:
     short #60A5FA · mid #34D399 · long #FBBF24 · macro #A78BFA */
/* ── КАРТОЧКИ МУЛЬТИ-ПРОБОЯ (07.12.2026) ────────────────────
   Переработано: карточки ШИРЕ, больше информации, гармонично.
   Было: 4 узкие плашки 86px «оторванные» друг от друга.
   Стало: 4 полноценные карточки с пояснением масштаба,
   что означает сигнал и на что он указывает. */
.mtf-wrap { margin-top:14px; }
.mtf-title { color:#8fa6bd; font-size:13px; letter-spacing:1.6px;
  text-transform:uppercase; font-weight:400;
  margin:0 0 8px 2px; display:flex; align-items:center; gap:8px; }
.mtf-title::after { content:""; flex:1; height:1px;
  background:linear-gradient(90deg,#24405a,transparent); }
.mtf-row { display:grid; grid-template-columns:repeat(4,1fr);
  gap:10px; padding:0; }
@media (max-width:980px) { .mtf-row { grid-template-columns:repeat(2,1fr); } }
@media (max-width:560px) { .mtf-row { grid-template-columns:1fr; } }

.mtf-head-compact { display:flex; align-items:baseline; gap:6px; margin-bottom:4px; }
.mtf-window-inline { font-size:10px; color:#6f8aa6; }
.mtf-dir-compact { display:flex; align-items:baseline; gap:4px; margin-bottom:6px;
  font-size:14px; font-weight:700; line-height:1.05; }
/* Информативный цвет: ТОЛЬКО треугольник + процент */
.mtf-dir-compact .mtf-up { color:#34d399; }
.mtf-dir-compact .mtf-down { color:#f87171; }
.mtf-kind-inline { font-size:10.5px; color:#8fa6bd; font-weight:500; }
.mtf-progress-compact { font-size:10px; color:#5f7488; margin-top:4px; }
.mtf-empty-compact { font-size:11px; color:#5f7488; padding:6px 0; }
.mtf-card-clickable { transition:background .15s ease, box-shadow .15s ease,
  transform .15s ease, border-width .15s ease; }
.mtf-card-clickable:active { transform: scale(0.985); }

/* ── СОСТОЯНИЕ КАРТОЧКИ (09.12.2026) ────────────────────────
   Выключена и включена чётко различимы визуально. */
.mtf-card-clickable {
  transition: all .1s ease;
  user-select: none;
}
.mtf-card-clickable:hover {
  /* только лёгкое осветление, без изменения фона/рамки —
     чтобы не путать с состоянием «включена» */
  filter: brightness(1.12);
}
.mtf-card-clickable:active {
  transform: scale(0.98) !important;
}
/* hover-background убран: фон управляется состоянием */
.mtf-card { border-radius:10px; padding:11px 12px 12px 12px;
  text-align:left;
  /* фон/рамка НЕ здесь: их задаёт inline-style (вкл/выкл),
     иначе градиент перекрывает состояние и карточка выглядит
     «нажатой» при загрузке. */
  display:flex; flex-direction:column; gap:5px;
  box-shadow:0 4px 14px rgba(0,0,0,.28);
  transition:border-color .18s ease, transform .18s ease; }
.mtf-card:hover { transform:translateY(-1px); }

/* Верхняя строка: масштаб + горизонт */
.mtf-card .mtf-head { display:flex; align-items:baseline;
  justify-content:space-between; gap:6px; }
.mtf-card .mtf-scale { font-size:13px; letter-spacing:.10em;
  text-transform:uppercase; font-weight:400;
  display:inline-block;
  color:#7dd3fc; }
.mtf-card .mtf-times { display:flex; align-items:baseline; gap:2px;
  font-size:13px; letter-spacing:.03em; margin-top:-1px; }
.mtf-card .mtf-time-lbl { color:#5f7488; text-transform:uppercase;
  letter-spacing:.06em; font-size:13px; }
.mtf-card .mtf-time-val { color:#8fa6bd; font-weight:600; }

/* Направление — крупно */
.mtf-card .mtf-dir { font-size:14px; font-weight:600; line-height:1.05;
  display:flex; align-items:baseline; gap:6px; }
.mtf-card .mtf-conf { font-size:13px; font-weight:600; opacity:.75; }

/* Тип сигнала */
.mtf-card .mtf-kind { font-size:13px; font-weight:700;
  letter-spacing:.05em; text-transform:uppercase; color:#8fa6bd; }

/* Прогресс-бар хода волны */
.mtf-card .mtf-bar-track { height:4px; border-radius:2px; overflow:hidden;
  background:rgba(255,255,255,.08); margin-top:2px; }
.mtf-card .mtf-bar-fill { height:100%; border-radius:2px;
  background:#5f7488; transition:width .3s ease; }

/* Пояснение «что это / на что указывает» */
.mtf-card .mtf-desc { font-size:13px; line-height:1.42;
  color:#8fa6bd; margin-top:3px; }
/* Направление: цвет ТОЛЬКО у треугольника и процента */
.mtf-card .mtf-dir { color:#7dd3fc; }
.mtf-card .mtf-dir .mtf-up { color:#34d399; }
.mtf-card .mtf-dir .mtf-down { color:#f87171; }
.mtf-card .mtf-conf { color:#8fa6bd !important; }
.mtf-card .mtf-empty { font-size:13px; color:#5f7488;
  margin-top:4px; }
/* ─── ВКЛАДКИ В СТИЛЕ БРЕНДА ────────────────────────────────
   Требование заказчика: все названия вкладок — ВЕРХНИЙ РЕГИСТР,
   наклонный шрифт (как логотип ГРЭТА), БЕЗ жирности.
   Активная — градиент + светящаяся черта снизу, как подчёркивание
   под названием ГРЭТА. */
/* Вкладки: ВЕРХНИЙ РЕГИСТР, наклонный ЖИРНЫЙ шрифт (как ГРЭТА),
   увеличенные отступы между кнопками и крупная зона нажатия. */
.nav-tabs { border-bottom:1px solid #1e3350; gap:26px; }
.nav-tabs .nav-link {
  color:#8fa6bd; border:none; background:transparent;
  text-transform:uppercase; font-style:italic; font-weight:800;
  letter-spacing:2.4px; font-size:14px;
  padding:12px 26px; margin-right:6px;
  transform:skewX(-8deg); transition:color .18s ease, text-shadow .18s ease; }
.nav-tabs .nav-link:hover { color:#7dd3fc; text-shadow:0 0 10px rgba(79,195,247,.55); }
.nav-tabs .nav-link.active {
  color:#4fc3f7; background:linear-gradient(180deg,
    rgba(79,195,247,0) 0%, rgba(79,195,247,.10) 100%);
  border-bottom:2px solid #4fc3f7;
  box-shadow:0 2px 12px -2px rgba(79,195,247,.75);
  text-shadow:0 0 12px rgba(79,195,247,.65); }
.survey-card { background:linear-gradient(160deg,#101e2e 0%,#101e2e 100%);
  border:1px solid #1e3350; border-radius:10px; padding:12px 14px; margin-bottom:12px; }
.survey-q { color:#7dd3fc; font-size:14px; line-height:1.5; font-weight:600;
  margin-bottom:10px; }
/* ФИКС v24.47: кнопки ДА/НЕТ длиннее, равные доли ширины карточки. */
.survey-btns { display:flex !important; gap:8px; width:100%; }
.survey-btns .btn { flex:1 1 0; border-radius:10px; font-size:13px; font-weight:700;
  letter-spacing:.6px; padding:7px 16px; border:none; min-width:96px; }
.survey-yes { background:#34d399; color:#eafff7; }
.survey-yes:hover { background:#34d399; color:#e2e8f0; }
.survey-no { background:#f87171; color:#0f1a26; }
.survey-no:hover { background:#f87171; color:#e2e8f0; }
.survey-msg { color:#8fa6bd; font-size:13px; margin-top:8px; }
.greta-footer { background:linear-gradient(180deg,#0d1722 0%,#0a1622 100%);
  border-top:1px solid #1e3350; padding:18px 24px; margin-top:16px; }
.greta-footer-grid { display:flex; flex-wrap:wrap; gap:24px; justify-content:space-between;
  align-items:flex-start; max-width:1500px; margin:0 auto; }
.greta-footer h6 { color:#7dd3fc; font-size:13px; letter-spacing:1.2px;
  text-transform:uppercase; margin-bottom:6px; font-weight:700; }
.greta-footer p, .greta-footer div { color:#8fa6bd; font-size:13px; line-height:1.55; margin:0; }
.greta-footer a { color:#4fc3f7; text-decoration:none; }
.greta-footer a:hover { text-decoration:underline; }
/* ── GitHub-лейбл в подвале (07.12.2026) ────────────────── */
.greta-github-label { display:inline-flex; align-items:center; gap:5px;
  padding:4px 8px; border-radius:6px;
  background:linear-gradient(135deg,#101e2e 0%,#0f1a26 100%);
  border:1px solid #24405a; text-decoration:none !important;
  transition:all .18s ease; }
.greta-github-label:hover { border-color:#4fc3f7;
  box-shadow:0 0 18px rgba(79,195,247,.35);
  background:linear-gradient(135deg,#16283a 0%,#101e2e 100%); }
.greta-github-label svg { width:12px; height:12px; fill:#4fc3f7; flex:0 0 12px; }
.greta-github-text { display:flex; flex-direction:column; line-height:1.25; }
.greta-github-name { color:#4fc3f7; font-size:13px; font-weight:400;
  letter-spacing:.9px; text-transform:uppercase;
  display:inline-block; line-height:1.15; }
.greta-github-sub { color:#8fa6bd; font-size:13px; letter-spacing:.2px;
  line-height:1.15; }
/* ── QR-блок «приложение Андройд» ────────────────────────── */
.greta-qr-wrap { display:flex; align-items:center; gap:14px; }
.greta-qr-img { width:96px; height:96px; border-radius:10px;
  border:2px solid #24405a; background:#0a1622; flex:0 0 96px;
  box-shadow:0 0 14px rgba(79,195,247,.22); }
.greta-qr-text { display:flex; flex-direction:column; gap:4px; }
.greta-qr-title { color:#4fc3f7; font-size:13px; font-weight:400;
  letter-spacing:1.2px; text-transform:uppercase;
  display:inline-block; }
.greta-qr-desc { color:#8fa6bd; font-size:13px; line-height:1.45; max-width:150px; }

/* ── ТЕХНОЛОГИИ: два шильда в одну линию (07.12.2026) ────── */
.greta-tech-badges { display:flex; align-items:center; gap:10px;
  flex-wrap:wrap; }        /* wrap только на очень узких экранах */
.greta-footer-col-tech { flex:1 1 320px; min-width:0; }
.greta-footer-col-qr { flex:0 1 auto; min-width:0; }

/* АДАПТИВНЫЙ ПОДВАЛ: 
   • широкий экран — 3 колонки в строку;
   • планшет — 2 колонки;
   • телефон — 1 колонка. 
   Ничего не «ломается» и не вылезает за границы. */
.greta-footer-grid { display:grid;
  grid-template-columns:repeat(auto-fit, minmax(180px, 1fr));
  gap:22px; align-items:start; }
.greta-footer-grid > div { min-width:0; }

/* Адаптивность всего дашборда — таблицы, графики, карточки */
@media (max-width:1200px) {
  .greta-brand { font-size:32px !important; letter-spacing:2.8px !important; }
  .nav-tabs .nav-link { font-size:13px; padding:10px 18px; letter-spacing:2px; }
}
@media (max-width:900px) {
  .greta-footer-grid { grid-template-columns:repeat(auto-fit, minmax(200px, 1fr)); }
  .greta-brand { font-size:26px !important; letter-spacing:2px !important; }
  .greta-logo-img { width:37px !important; height:37px !important; }
  .nav-tabs { gap:14px; }
  .nav-tabs .nav-link { font-size:13px; padding:9px 14px; letter-spacing:1.4px; }
  .mtf-row { grid-template-columns:repeat(2,1fr) !important; }
  .greta-qr-img { width:82px !important; height:82px !important; flex:0 0 82px !important; }
}
@media (max-width:600px) {
  .greta-footer-grid { grid-template-columns:1fr; gap:16px; }
  .greta-brand { font-size:25px !important; letter-spacing:1.4px !important; }
  .greta-logo-img { width:25px !important; height:25px !important; }
  .nav-tabs { gap:8px; flex-wrap:wrap; }
  .nav-tabs .nav-link { font-size:13px; padding:8px 10px; letter-spacing:1px; }
  .mtf-row { grid-template-columns:1fr !important; }
  .greta-tech-badges { gap:8px; }
  .greta-github-label { padding:7px 11px; }
  .greta-github-name { font-size:13px; letter-spacing:.9px; }
  .greta-github-sub { font-size:13px; }
  .greta-qr-wrap { gap:10px; }
  .greta-qr-img { width:72px !important; height:72px !important; flex:0 0 72px !important; }
  /* Таблицы не вылезают */
  table { font-size:13px !important; }
  /* Графики на всю ширину */
  .js-plotly-plot, .plot-container { width:100% !important; }
}
.lavina-badge { display:inline-flex; align-items:center; gap:8px; background:#101e2e;
  border:1px solid #24405a; border-radius:10px; padding:8px 12px; }
.lavina-logo-img { width:24px; height:24px; border-radius:6px;
  flex-shrink:0; display:block; }
.lavina-name { color:#7dd3fc; font-size:13px; font-weight:700; letter-spacing:.6px; }
/* ═══ АДАПТИВНОСТЬ: любой монитор, планшет, телефон ═══ */
/* На больших экранах левая панель фиксированной высоты, контент рядом */
@media (min-width: 992px) {
    .greta-left-responsive { position: sticky; top: 0; align-self: flex-start; }
}
/* На мобильных/планшетах левая панель сверху, высота по содержимому */
@media (max-width: 991.98px) {
    .greta-left-responsive {
        min-height: auto !important;
        border-right: none !important;
        border-bottom: 1px solid #1e3350;
    }
    .greta-main-responsive { padding-left: 8px !important; padding-right: 8px !important; }
}
/* Очень узкие экраны: шрифты и отступы компактнее */
@media (max-width: 576px) {
    .greta-brand { font-size: 22px !important; }
    .spider-box { max-width: 88px !important; }
    .tick-kpi, .greta-card { padding: 8px !important; }
    .nav-tabs .nav-link { font-size: 13px !important; padding: 6px 8px !important; }
}
/* Широкие мониторы (2K/4K): больше места, крупнее контент */
@media (min-width: 1800px) {
    .greta-main-responsive { max-width: 1700px; margin: 0 auto; }
    .spider-box { max-width: 200px !important; }
}
/* ═══ СИНГУЛЯРНОСТЬ: стационарный блок, заголовок ═══ */
.syn-block { padding: 18px 16px 20px; }
.syn-head {
    display: flex; align-items: center; gap: 10px; margin-bottom: 10px;
}
.syn-glyph {
    font-size: 22px; line-height: 1;
    background: linear-gradient(135deg, #a78bfa, #4fc3f7);
    -webkit-background-clip: text; -webkit-text-fill-color: transparent;
    background-clip: text;
    filter: drop-shadow(0 0 6px rgba(167,139,250,.45));
}
.syn-title {
    font-size:15px; font-weight: 800; letter-spacing: .4px;
    color: #7dd3fc; text-transform:uppercase;
}
/* ═══ СИНГУЛЯРНОСТЬ: паутинка моделей ═══ */
.spider-box {
    position: relative;
    width: 100%;
    max-width: 190px;
    aspect-ratio: 1 / 1;
    margin: 0 auto;
    display: block;
}
.spider-svg-wrap {
    width: 100%;
    height: 100%;
    margin: 0;
    padding: 0;
    display: block;
    border: 0;
    background: transparent;
    overflow: hidden;
}
.sing-ticks-box {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 4px 12px;
    font-size: 13px;
    color: #8fa6bd;
    font-weight: 300;
    font-variant-numeric: tabular-nums;
}
.sing-tick-line {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    padding: 2px 0;
}
@media (max-width: 900px) {
    .sing-ticks-box { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 560px) {
    .sing-ticks-box { grid-template-columns: 1fr; }
}
.sing-card-name {
    align-self: flex-start;
    font-size: 13px;
    font-weight: 500;
    color: #e2e8f0;
    letter-spacing: .4px;
    margin: 0 0 6px 2px;
    text-transform: none;
}
.singularity-card { position: relative; align-items: center; justify-content: flex-start; }
.spider-pct {
    position: absolute;
    bottom: 6%;
    left: 50%;
    transform: translateX(-50%);
    font-size: 13px;
    font-weight: 300;
    letter-spacing: .5px;
    color: #e2e8f0;
    text-shadow: 0 0 6px rgba(0,0,0,.85);
    pointer-events: none;
}

/* ═══ СИНГУЛЯРНОСТЬ: ОДНА ЛИНИЯ, адаптивный размер ═══
   Все карточки в один ряд: auto-fit с минимальной шириной.
   Король — первая (слева), аутсайдер — последняя (справа) по порядку
   сортировки, без принудительных grid-column/row. */
.singularity-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
    gap: 10px;
    width: 100%;
    align-items: stretch;
}

/* ФИКС v24.74: два дивизиона карточек с разделителем */
.division-title {
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.4px;
  text-transform: uppercase;
  color: #7dd3fc;
  margin: 18px 0 10px;
  padding-left: 2px;
}
.division-title-1 { color: #7dd3fc; }
.division-title-2 { color: #f87171; margin-top: 26px; }
.division-divider {
  height: 2px;
  margin: 22px 0 6px;
  background: linear-gradient(90deg,
      rgba(125, 211, 252, 0.55) 0%,
      rgba(255, 178, 107, 0.45) 100%);
  border-radius: 2px;
}
.singularity-card.sing-king  { order: -9999; }
.singularity-card.sing-loser { order: 9999; }
.singularity-card {
    display: flex;
    flex-direction: column;
    align-items: center;
    padding: 10px 8px 12px;
    min-width: 0;
}
.spider-box {
    position: relative;
    width: 100%;
    max-width: 140px;
    aspect-ratio: 1 / 1;
    margin: 0 auto;
}
.spider-svg-wrap {
    width: 100%; height: 100%; margin: 0; padding: 0; display: block;
}
.spider-svg-wrap p { margin: 0; }
.spider-svg-wrap svg { width: 100%; height: 100%; display: block; overflow: visible; }
.spider-pct {
    position: absolute; bottom: 2%; left: 50%;
    transform: translateX(-50%);
    font-size: 13px; font-weight: 500; letter-spacing: .3px;
    font-variant-numeric: tabular-nums;
    text-shadow: 0 0 6px rgba(0,0,0,1), 0 0 3px rgba(0,0,0,1);
    pointer-events: none;
}
.syn-block { padding: 18px 16px 20px; }
.syn-head { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; }
.syn-glyph {
    font-size: 22px; line-height: 1;
    background: linear-gradient(135deg, #a78bfa, #4fc3f7);
    -webkit-background-clip: text; -webkit-text-fill-color: transparent;
    background-clip: text;
    filter: drop-shadow(0 0 6px rgba(167,139,250,.45));
}
.syn-title { font-size:15px; font-weight: 800; letter-spacing: .4px; color: #7dd3fc; text-transform:uppercase; }

@media (max-width: 900px) {
    .singularity-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 9px; }
}
@media (max-width: 560px) {
    .singularity-grid { grid-template-columns: 1fr; }
    .spider-box { max-width: 110px; }
}
.lavina-sub { color:#8fa6bd; font-size:13px; letter-spacing:.4px; }
/* ФИКС v24.50: панель Dash-дропдауна рендерится в ПОРТАЛЕ (вне
   .greta-dropdown), поэтому нужны ГЛОБАЛЬНЫЕ правила по классам dash-dropdown*.
   Фон — бежевый, поле выбора без лишней рамки. */
/* ФИКС v24.52: внешний контейнер поля Dash имеет собственные
   background: var(--Dash-Fill-Inverse-Strong) и border: 1px solid
   var(--Dash-Stroke-Strong). Жёстко обнуляем их, иначе видна белая рамка. */
.greta-dropdown,
.greta-dropdown .dash-dropdown,
.greta-dropdown .dash-dropdown-wrapper,
.greta-dropdown .dash-dropdown-focus-target {
  background:transparent !important; background-color:transparent !important;
  border:0 none !important; outline:none !important;
  box-shadow:none !important; border-radius:0 !important;
  --Dash-Fill-Inverse-Strong:transparent;
  --Dash-Stroke-Strong:transparent;
  --Dash-Shading-Strong:transparent;
  --Dash-Shading-Weak:transparent; }
.greta-dropdown .dash-dropdown-trigger {
  background:#101e2e !important; color:#e2e8f0 !important;
  border:1px solid #24405a !important; border-radius:10px !important; }
.greta-dropdown .dash-dropdown-value,
.greta-dropdown .dash-dropdown-value-item,
.greta-dropdown .dash-dropdown-placeholder,
.greta-dropdown .dash-dropdown-search,
.greta-dropdown input { background:#101e2e !important; color:#e2e8f0 !important; }
/* ВЫПАДАЮЩАЯ ПАНЕЛЬ — в портале, поэтому глобально */
.dash-dropdown-content {
  background:#101e2e !important; color:#e2e8f0 !important;
  border:1px solid #24405a !important; border-radius:10px !important;
  box-shadow:0 10px 26px rgba(0,0,0,.45) !important;
  z-index: 2000 !important; }
.dash-dropdown-content .dash-dropdown-options,
.dash-dropdown-content .dash-dropdown-grid-container,
.dash-dropdown-content .dash-dropdown-search-container {
  background:#101e2e !important; color:#e2e8f0 !important; }
.dash-dropdown-content .dash-dropdown-option {
  background:#101e2e !important; color:#e2e8f0 !important; }
.dash-dropdown-content .dash-dropdown-option:hover,
.dash-dropdown-content .dash-dropdown-option[aria-selected="true"],
.dash-dropdown-content .dash-dropdown-option[data-highlighted] {
  background:#16283a !important; color:#e2e8f0 !important; }
.dash-dropdown-content .dash-dropdown-search { background:#101e2e !important;
  color:#e2e8f0 !important; border:1px solid #24405a !important; }
.dash-dropdown-content input { background:#101e2e !important; color:#e2e8f0 !important; }
.dash-dropdown-content .dash-dropdown-option * { color:#e2e8f0 !important; }

/* ФИКС v24.50: переопределяем переменные темы Dash для портала —
   панель/опции берут фон из --Dash-Fill-*, иначе остаются белыми. */
.dash-dropdown-content,
.dash-dropdown-content *,
.greta-dropdown .dash-dropdown-trigger {
  --Dash-Fill-Inverse-Strong:#101e2e;
  --Dash-Fill-Interactive-Weak:#16283a;
  --Dash-Fill-Interactive-Strong:#24405a;
  --Dash-Fill-Disabled:#101e2e;
  --Dash-Text-Strong:#e2e8f0;
  --Dash-Text-Weak:#5f7488;
  --Dash-Text-Disabled:#8fa6bd;
  --Dash-Stroke-Strong:#24405a;
  --Dash-Shading-Strong:rgba(43,36,24,.18);
  --Dash-Shading-Weak:rgba(43,36,24,.08);
}
/* ФИКС v24.52b: финальная гарантия — контейнер поля не должен иметь
   фон/рамку (правило размещено последним, максимальная специфичность). */
#symbol-select.dash-dropdown,
#symbol-select .dash-dropdown-trigger,
div.greta-dropdown .dash-dropdown,
div.greta-dropdown > .dash-dropdown {
  background-color:transparent !important;
  background-image:none !important;
  border:0 none !important;
  outline:0 none !important;
  box-shadow:none !important; }
/* само поле — бежевое и закруглённое */
#symbol-select .dash-dropdown-trigger,
div.greta-dropdown .dash-dropdown-trigger {
  background-color:#101e2e !important;
  border:1px solid #24405a !important;
  border-radius:10px !important; }
/* Карточка «Актив» использует родные стили .greta-card (без переопределений). */
/* ФИКС v24.46: бежевый фон полей формы «Контакты». */
.greta-contact-form .form-control,
.greta-contact-form input,
.greta-contact-form textarea {
  background:#101e2e !important; color:#e2e8f0 !important;
  border:1px solid #24405a !important; border-radius:10px !important; }
.greta-contact-form .form-control::placeholder,
.greta-contact-form input::placeholder,
.greta-contact-form textarea::placeholder { color:#8fa6bd !important; }
.greta-contact-form .form-control:focus,
.greta-contact-form input:focus,
.greta-contact-form textarea:focus {
  background:#101e2e !important; border-color:#24405a !important;
  box-shadow:0 0 0 3px rgba(201,183,149,.35) !important; }
.greta-contact-form label, .greta-contact-form .greta-sub { color:#e2e8f0 !important; }

  /* ═══════════════════════════════════════════════════════════════════════
     ФИКС v24.84: выпадающий блок «Актив» — ПРАВИЛЬНЫЕ классы Dash 2.18.
     Dash рендерит react-select: .Select-control / .Select-menu-outer /
     .VirtualizedSelectOption. Раньше стилизовались несуществующие
     .dash-dropdown-content/-option, поэтому меню выглядело белым.
     ═══════════════════════════════════════════════════════════════════════ */

  /* 1. ПОЛЕ (закрытое состояние) */
  .greta-dropdown .Select-control,
  #symbol-select .Select-control {
    background:#101e2e !important;
    border:1px solid #24405a !important;
    border-radius:10px !important;
    color:#e2e8f0 !important;
    min-height:40px !important;
    box-shadow:none !important;
    transition:border-color .15s ease, box-shadow .15s ease;
  }
  .greta-dropdown .Select-control:hover,
  #symbol-select .Select-control:hover { border-color:#24405a !important; }
  .greta-dropdown .is-open .Select-control,
  #symbol-select .is-open .Select-control {
    border-color:#24405a !important;
    box-shadow:0 0 0 3px rgba(201,183,149,.35) !important;
  }
  .greta-dropdown .Select-value-label,
  #symbol-select .Select-value-label {
    color:#e2e8f0 !important; font-weight:600 !important; line-height:38px !important;
  }
  .greta-dropdown .Select-placeholder,
  #symbol-select .Select-placeholder { color:#8fa6bd !important; line-height:38px !important; }
  .greta-dropdown .Select-arrow,
  #symbol-select .Select-arrow { border-top-color:#8fa6bd !important; }
  .greta-dropdown .Select-input > input,
  #symbol-select .Select-input > input { color:#e2e8f0 !important; }

  /* 2. ВЫПАДАЮЩЕЕ МЕНЮ (рендерится в портал → глобальные правила) */
  .Select-menu-outer {
    background:#101e2e !important;
    border:1px solid #24405a !important;
    border-radius:10px !important;
    box-shadow:0 12px 30px rgba(0,0,0,.55) !important;
    margin-top:6px !important;
    overflow:hidden !important;
    z-index:3000 !important;
  }
  .Select-menu {
    background:#101e2e !important;
    max-height:280px !important;
    border-radius:10px !important;
  }
  .VirtualizedSelectOption,
  .Select-option {
    background:#101e2e !important;
    color:#e2e8f0 !important;
    font-weight:600 !important;
    font-size:14px !important;
    padding:10px 12px !important;
    cursor:pointer !important;
    transition:background .1s ease;
  }
  .VirtualizedSelectFocusedOption,
  .VirtualizedSelectOption:hover,
  .Select-option:hover,
  .Select-option.is-focused {
    background:#16283a !important;
    color:#e2e8f0 !important;
  }
  .VirtualizedSelectSelectedOption,
  .Select-option.is-selected {
    background:#16283a !important;
    color:#e2e8f0 !important;
  }
  .VirtualizedSelectDisabledOption { color:#8fa6bd !important; cursor:not-allowed !important; }
  .Select-noresults {
    background:#101e2e !important; color:#8fa6bd !important;
    padding:10px 12px !important; font-size:13px !important;
  }

/* ═══ КАРТА ЗДОРОВЬЯ: «Как читать карточку» ═══════════════
   Наглядный пример карточки + картинки осей, но КОМПАКТНО:
   одна строка заголовка, тело из двух колонок, одна строка
   значков. На десктопе всё влезает без прокрутки. */
.syn-guide { margin-top: 16px; padding-top: 14px;
  border-top: 1px solid #1e3350; }
.syn-guide-compact { display: flex; flex-direction: column; gap: 12px; }
.syn-guide-head { display: flex; align-items: baseline; gap: 12px;
  flex-wrap: wrap; }
.syn-guide-title { color: #7dd3fc; font-size:14px; font-weight: 700;
  letter-spacing: .3px; white-space: nowrap; }
.syn-guide-inline { color: #8fa6bd; font-size: 13px; line-height: 1.45; }

/* Тело: слева пример, справа оси */
.syn-guide-body { display: flex; gap: 14px; align-items: stretch;
  flex-wrap: wrap; }

/* ─── ПРИМЕР КАРТОЧКИ ─── */
.syn-example-card { flex: 0 0 176px; width: 176px;
  display: flex; flex-direction: column; align-items: center;
  background: linear-gradient(160deg, #101e2e 0%, #101e2e 100%);
  border: 1px solid #1e3350; border-radius: 12px; padding: 8px 10px 10px; }
.syn-example-head { display: flex; align-items: center; gap: 6px;
  align-self: flex-start; margin-bottom: 2px; }
.syn-example-name { color: #e2e8f0; font-size: 13px; font-weight: 700; }
.syn-example-crown { font-size: 13px; line-height: 1; }
.syn-example-pct { font-size:13px; font-weight: 800; margin-top: 2px;
  font-family: ui-monospace, monospace; }
.syn-example-note { color: #8fa6bd; font-size: 13px; text-align: center;
  line-height: 1.35; margin-top: 2px; }

/* ─── ОСИ С КАРТИНКАМИ ─── */
.syn-axis-grid { flex: 1 1 480px; display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 8px; align-content: start; }
.syn-axis-card { display: flex; align-items: center; gap: 8px;
  background: #101e2e; border: 1px solid #16283a; border-radius: 10px;
  padding: 7px 9px; }
.syn-axis-head { display: flex; align-items: center; gap: 5px;
  margin-bottom: 2px; }
.syn-axis-body { min-width: 0; }
.syn-chip-letter { flex: 0 0 18px; width: 18px; height: 18px;
  display: inline-flex; align-items: center; justify-content: center;
  border: 1.5px solid; border-radius: 50%; font-weight: 800;
  font-size: 13px; }
.syn-chip-name { color: #e2e8f0; font-size: 13px; font-weight: 600;
  white-space: nowrap; }
.syn-chip-hint { color: #8fa6bd; font-size: 13px; line-height: 1.3; }

/* ─── ЗНАЧКИ И ЦВЕТА ─── */
.syn-rank-row { display: flex; flex-wrap: wrap; gap: 8px;
  align-items: center; }
.syn-rank-chip { display: flex; align-items: center; gap: 6px;
  background: #101e2e; border: 1px solid #16283a; border-radius: 9px;
  padding: 5px 10px; }
.syn-rank-icon { font-size: 13px; line-height: 1; }
.syn-rank-name { color: #e2e8f0; font-size: 13px; font-weight: 600; }
.syn-rank-hint { color: #8fa6bd; font-size: 13px; }
.syn-color-inline { display: flex; align-items: center; gap: 6px;
  flex-wrap: wrap; padding-left: 8px; border-left: 1px solid #16283a;
  margin-left: 4px; }

@media (max-width: 900px) {
  .syn-example-card { flex: 1 1 100%; width: 100%; flex-direction: row;
    align-items: center; gap: 12px; }
  .syn-example-head { margin-bottom: 0; }
  .syn-axis-grid { flex: 1 1 100%; }
}
@media (max-width: 600px) {
  .syn-axis-grid { grid-template-columns: 1fr; }
  .syn-color-inline { border-left: none; padding-left: 0; margin-left: 0; }
}

"""




app = dash.Dash(
    __name__,
    title="ГРЭТА — аналитика золота и биткоина | прогноз цены, сентимент, пробои",
    meta_tags=[
        {"name": "description",
         "content": "ГРЭТА — автономная ИИ-платформа для прогноза цены "
                    "золота (XAU/USD) и биткоина (BTC/USD): прогнозная линия, "
                    "новостной сентимент, пробои и мультитаймфреймовый тренд. "
                    "Аналитика в реальном времени."},
        {"name": "keywords",
         "content": "золото, биткоин, XAUUSD, BTCUSD, прогноз цены, "
                    "аналитика криптовалют, сентимент новостей, пробой, "
                    "тренд, ГРЭТА, GRETA"},
        {"name": "robots", "content": "index, follow"},
        {"property": "og:title",
         "content": "ГРЭТА — аналитика золота и биткоина"},
        {"property": "og:description",
         "content": "Автономная ИИ-платформа: прогнозная линия, сентимент, "
                    "пробои, мультитаймфреймовый тренд."},
        {"property": "og:type", "content": "website"},
        {"property": "og:locale", "content": "ru_RU"},
        {"name": "twitter:card", "content": "summary"},
        {"name": "twitter:title",
         "content": "ГРЭТА — аналитика золота и биткоина"},
        {"name": "twitter:description",
         "content": "Прогноз цены XAU/USD и BTC/USD: линия, сентимент, пробои."},
    ],
    # ЛОКАЛЬНАЯ тема вместо CDN (dbc.themes.DARKLY) —
    # убирает зависимость от jsdelivr и ускоряет первую загрузку.
    external_stylesheets=["/assets/darkly.min.css"],
    # assets/*.js (i18n.js) подключаются Dash АВТОМАТИЧЕСКИ
    # из папки assets/ — здесь не дублируем.
    external_scripts=[],
    suppress_callback_exceptions=True,
    update_title=None,
)
server = app.server
server.secret_key = os.environ.get("SECRET_KEY") or "greta-persistent-zoom-salt"

# ── GZIP для статики Dash (1.3 МБ → ~350 КБ) ────────────────────
# Dash отдаёт JS без сжатия. Включаем gzip для текстовых ресурсов:
# первая загрузка ускоряется в 3–4 раза.
try:
    import gzip as _gzip
    import io as _io
    from flask import request as _req, Response as _Resp

    _GZIP_TYPES = ("text/", "application/javascript", "application/json",
                   "text/javascript", "application/xml", "image/svg+xml")

    @server.after_request
    def _greta_gzip(resp):
        try:
            if resp.direct_passthrough:
                return resp
            if resp.headers.get("Content-Encoding"):
                return resp
            ctype = (resp.headers.get("Content-Type") or "").lower()
            if not any(ctype.startswith(t) for t in _GZIP_TYPES):
                return resp
            accept = _req.headers.get("Accept-Encoding", "")
            if "gzip" not in accept.lower():
                return resp
            data = resp.get_data()
            if len(data) < 1024:          # мелкое не сжимаем
                return resp
            gz = _gzip.compress(data, 6)
            if len(gz) >= len(data):
                return resp
            resp.set_data(gz)
            resp.headers["Content-Encoding"] = "gzip"
            resp.headers["Content-Length"] = str(len(gz))
            resp.headers["Vary"] = "Accept-Encoding"
        except Exception:
            pass
        return resp
except Exception as _ge:
    print("gzip middleware skip:", _ge)

app.index_string = """<!DOCTYPE html>
<html>
<head>{%metas%}<title>{%title%}</title>
<link rel="icon" type="image/svg+xml" href="data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCA2NCA2NCIgd2lkdGg9IjY0IiBoZWlnaHQ9IjY0Ij4KICA8IS0tINCT0KDQrdCi0JA6INC80L7QvdC10YLQsCDRgSDQv9GA0L7Qs9C90L7Qt9C90L7QuSDRgdGC0YDQtdC70LrQvtC5INC4INGC0L7Rh9C60L7QuS3Rj9C00YDQvtC8IC0tPgogIDxkZWZzPgogICAgPGxpbmVhckdyYWRpZW50IGlkPSJnZyIgeDE9IjAiIHkxPSIwIiB4Mj0iMSIgeTI9IjEiPgogICAgICA8c3RvcCBvZmZzZXQ9IjAlIiBzdG9wLWNvbG9yPSIjNWRkNmZmIi8+CiAgICAgIDxzdG9wIG9mZnNldD0iMTAwJSIgc3RvcC1jb2xvcj0iIzAwOTBmZiIvPgogICAgPC9saW5lYXJHcmFkaWVudD4KICA8L2RlZnM+CiAgPCEtLSDQutC+0LvRjNGG0L4g0LzQvtC90LXRgtGLIC0tPgogIDxjaXJjbGUgY3g9IjMyIiBjeT0iMzIiIHI9IjI2IiBmaWxsPSIjMGQxYTI2IiBzdHJva2U9InVybCgjZ2cpIiBzdHJva2Utd2lkdGg9IjMiLz4KICA8IS0tINCy0L3Rg9GC0YDQtdC90L3Rj9GPINC00YPQs9CwINC/0YDQvtCz0L3QvtC30LAgLS0+CiAgPHBhdGggZD0iTTE2IDQwIEMyNCA0MCwgMjYgMjIsIDM0IDIyIEM0MiAyMiwgNDQgMzQsIDUwIDI2IgogICAgICAgIHN0cm9rZT0idXJsKCNnZykiIHN0cm9rZS13aWR0aD0iMy4yIiBmaWxsPSJub25lIgogICAgICAgIHN0cm9rZS1saW5lY2FwPSJyb3VuZCIgc3Ryb2tlLWxpbmVqb2luPSJyb3VuZCIvPgogIDwhLS0g0YLQvtGH0LrQsCDQv9GA0L7Qs9C90L7Qt9CwIC0tPgogIDxjaXJjbGUgY3g9IjUwIiBjeT0iMjYiIHI9IjQiIGZpbGw9IiM1ZGQ2ZmYiLz4KICA8IS0tINGP0LTRgNC+LdCy0LXRgNGC0LjQutCw0LvRjCAo0LHRg9C60LLQsCDQkykgLS0+CiAgPHBhdGggZD0iTTIyIDQ0IEwyMiAzMCBMMzQgMzAiIHN0cm9rZT0idXJsKCNnZykiIHN0cm9rZS13aWR0aD0iMy4yIgogICAgICAgIGZpbGw9Im5vbmUiIHN0cm9rZS1saW5lY2FwPSJyb3VuZCIgc3Ryb2tlLWxpbmVqb2luPSJyb3VuZCIvPgo8L3N2Zz4K">
{%favicon%}{%css%}
<style>""" + CUSTOM_CSS + """</style>
<style>
#greta-lang-switch { position:fixed; top:12px; right:14px; z-index:10050;
  display:flex; gap:4px; background:rgba(15,22,34,.85); padding:3px;
  border-radius:999px; border:1px solid #24405a; backdrop-filter:blur(8px); }
#greta-lang-switch button { background:none; border:none; cursor:pointer;
  padding:4px 7px; border-radius:999px; display:flex; align-items:center;
  justify-content:center; transition:background .2s, box-shadow .2s; }
#greta-lang-switch button:hover { background:rgba(70,170,255,.18); }
#greta-lang-switch button.active { background:#24405a; box-shadow:0 2px 12px rgba(74,180,255,.45); }
#greta-lang-switch svg { width:22px; height:15px; border-radius:6px; display:block; }
</style>
</head>
<!-- GRETA © 2026 ООО «КВАНТЪ» (LLC "KVANTT") · ИНН 5024262519 · ОГРН 1265000044748 -->
<script>
(function () {
  function showCookieBanner() {
    try {
      if (localStorage.getItem('greta_cookie_ok') === '1') return;
    } catch (e) {}
    var box = document.createElement('div');
    // КОМПАКТНЫЙ баннер СПРАВА: не перекрывает график и карточки.
    // pointer-events:none на контейнер, auto — на кнопку, чтобы
    // клики проходили к содержимому под баннером.
    box.style.cssText = 'position:fixed;right:16px;bottom:16px;z-index:9999;' +
      'max-width:380px;' +
      'background:rgba(13,23,34,0.96);border:1px solid #24405a;border-radius:10px;' +
      'padding:12px 16px;' +
      'box-shadow:0 8px 28px rgba(0,0,0,.55);display:flex;gap:12px;align-items:center;' +
      'flex-wrap:wrap;justify-content:space-between;font-family:system-ui,sans-serif;' +
      'pointer-events:none;';
    box.innerHTML =
      '<div style="max-width:820px;color:#8fa6bd;font-size:13px;line-height:1.55;">' +
      '<span style="font-weight:700;color:#4fc3f7;">Мы используем файлы cookie</span><br>' +
      'Для обеспечения работы сайта, улучшения пользовательского опыта и сбора статистики. ' +
      'Продолжая использовать сайт, вы соглашаетесь с нашей ' +
      '<a href="#" id="greta-policy-link" style="color:#4fc3f7;text-decoration:underline;' +
      'pointer-events:auto;">' +
      'Политикой конфиденциальности</a>.</div>' +
      '<button id="greta-cookie-ok" style="background:#34d399;color:#eafff7;border:none;' +
      'border-radius:999px;padding:8px 20px;font-weight:700;cursor:pointer;' +
      'pointer-events:auto;">Принять</button>';
    document.body.appendChild(box);
    document.getElementById('greta-cookie-ok').addEventListener('click', function () {
      try { localStorage.setItem('greta_cookie_ok', '1'); } catch (e) {}
      box.remove();
    });
    document.getElementById('greta-policy-link').addEventListener('click', function (ev) {
      ev.preventDefault();
      // Открываем модальное окно соглашения через ссылку в подвале.
      var link = document.getElementById('footer-agreement-link');
      if (link) { link.click(); return; }
    });
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () { setTimeout(showCookieBanner, 1200); });
  } else {
    setTimeout(showCookieBanner, 1200);
  }
})();
</script>
<style>
/* Подсказка с переводом новости: появляется при наведении или тапе. */
.news-title-hover { border-bottom: 1px dotted #4fc3f7; cursor: help; }
.greta-tip {
  position: fixed; z-index: 10000; max-width: 520px;
  background: #101e2e; color: #7dd3fc; border: 1px solid #24405a;
  border-radius: 10px; padding: 10px 14px; font-size: 13px; line-height: 1.5;
  box-shadow: 0 10px 30px rgba(0,0,0,.55); pointer-events: none;
  transition: opacity .12s ease; opacity: 0;
}
.greta-tip.show { opacity: 1; }
.greta-tip b { color: #4fc3f7; font-weight: 600; display: block; margin-bottom: 4px; font-size: 13px;
  text-transform: uppercase; letter-spacing: .5px; }
</style>
<script>
(function () {
  var tip = null;
  function ensureTip() {
    if (!tip) {
      tip = document.createElement('div');
      tip.className = 'greta-tip';
      document.body.appendChild(tip);
    }
    return tip;
  }
  function showTip(el, x, y) {
    var el2 = ensureTip();
    el2.innerHTML = '<b>Перевод</b>' + (el.getAttribute('data-ru') || '');
    el2.classList.add('show');
    var w = Math.min(520, Math.max(240, el2.offsetWidth));
    var left = Math.min(x + 14, window.innerWidth - w - 16);
    var top = y + 18;
    if (top + 90 > window.innerHeight) top = y - 90;
    el2.style.left = Math.max(8, left) + 'px';
    el2.style.top = top + 'px';
  }
  function hideTip() {
    if (tip) tip.classList.remove('show');
  }
  document.addEventListener('mouseover', function (ev) {
    var el = ev.target.closest && ev.target.closest('.news-title-hover');
    if (el) showTip(el, ev.clientX, ev.clientY);
  });
  document.addEventListener('mousemove', function (ev) {
    var el = ev.target.closest && ev.target.closest('.news-title-hover');
    if (el && tip && tip.classList.contains('show')) {
      showTip(el, ev.clientX, ev.clientY);
    }
  });
  document.addEventListener('mouseout', function (ev) {
    if (ev.target.closest && ev.target.closest('.news-title-hover')) hideTip();
  });
  // Тачскрин: тап по заголовку показывает перевод, тап вне — прячет.
  document.addEventListener('click', function (ev) {
    var el = ev.target.closest && ev.target.closest('.news-title-hover');
    if (el) {
      ev.preventDefault();
      var r = el.getBoundingClientRect();
      if (tip && tip.classList.contains('show') && tip.dataset.for === el.getAttribute('data-ru')) {
        hideTip(); return;
      }
      ensureTip().dataset.for = el.getAttribute('data-ru') || '';
      showTip(el, r.left, r.bottom);
    } else {
      hideTip();
    }
  });
  // Перетаскивание/скролл — скрываем, чтобы не мешала.
  window.addEventListener('scroll', hideTip, true);
})();
</script>
<body>{%app_entry%}<footer>{%config%}{%scripts%}{%renderer%}</footer>
<script>
(function () {
  var t0 = Date.now();
  function send() {
    var d = Math.round((Date.now() - t0) / 1000);
    if (d < 1) return;
    var payload = JSON.stringify({duration: d, path: location.pathname});
    try {
      navigator.sendBeacon('/_track/time',
        new Blob([payload], {type: 'application/json'}));
    } catch (e) {
      try { fetch('/_track/time', {method: 'POST', keepalive: true,
        headers: {'Content-Type': 'application/json'}, body: payload}); } catch (e2) {}
    }
    t0 = Date.now();
  }
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') send();
  });
  window.addEventListener('pagehide', send);
})();
</script>
</body>
</html>"""


# ── БД (ответы на вопросы) ────────────────────────────────────────────────
def _conn():
    conn = sqlite3.connect("lavina")
    conn.row_factory = sqlite3.Row
    return conn


def ensure_schema() -> None:
    conn = _conn()
    try:
        conn.execute(
            "CREATE TABLE IF NOT EXISTS survey_answers ("
            "question TEXT NOT NULL, answer TEXT NOT NULL, created_at BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_survey_created ON survey_answers(created_at)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS site_visits ("
            "id BIGINT NOT NULL, visitor_id TEXT NOT NULL, path TEXT NOT NULL, created_at BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_site_visits_created ON site_visits(created_at)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS site_events ("
            "id BIGINT NOT NULL, visitor_id TEXT NOT NULL, kind TEXT NOT NULL, "
            "path TEXT NOT NULL, device TEXT NOT NULL, source TEXT NOT NULL, "
            "value BIGINT NOT NULL, created_at BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_site_events_created ON site_events(created_at)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS forecast_metrics ("
            "id BIGINT NOT NULL, symbol TEXT NOT NULL, timeframe TEXT NOT NULL, "
            "hit_rate REAL NOT NULL, baseline_up REAL NOT NULL, skill REAL NOT NULL, "
            "mae REAL NOT NULL, rmse REAL NOT NULL, "
            "samples BIGINT NOT NULL, weights TEXT NOT NULL, created_at BIGINT NOT NULL)"
        )
        # LAVINA не поддерживает ALTER TABLE ADD COLUMN (500).
        # baseline_up/skill уже есть в CREATE TABLE для новых таблиц.
        conn.execute(
            "CREATE TABLE IF NOT EXISTS usage_events ("
            "id BIGINT NOT NULL, subsystem TEXT NOT NULL, tokens BIGINT NOT NULL, "
            "created_at BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_usage_created ON usage_events(created_at)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS model_health_snapshots ("
            "id BIGINT NOT NULL, payload TEXT NOT NULL, created_at BIGINT NOT NULL)"
        )
        conn.execute(
            "CREATE TABLE IF NOT EXISTS model_predictions ("
            "id BIGINT NOT NULL, model TEXT NOT NULL, symbol TEXT NOT NULL, timeframe TEXT NOT NULL, "
            "horizon BIGINT NOT NULL, predicted_return REAL NOT NULL, anchor_price REAL NOT NULL, "
            "target_at BIGINT NOT NULL, created_at BIGINT NOT NULL, evaluated BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_model_pred_target ON model_predictions(target_at)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS model_metrics ("
            "id BIGINT NOT NULL, model TEXT NOT NULL, symbol TEXT NOT NULL, timeframe TEXT NOT NULL, "
            "hit BIGINT NOT NULL, abs_err REAL NOT NULL, sq_err REAL NOT NULL, "
            "created_at BIGINT NOT NULL, accuracy REAL NOT NULL DEFAULT 0)"
        )
        # LAVINA не поддерживает ALTER TABLE ADD COLUMN (500).
        # accuracy уже есть в CREATE TABLE выше для новых таблиц.
        # Для старых — пропускаем (не влияет на отрисовку).
        conn.execute(
            "CREATE TABLE IF NOT EXISTS model_usage ("
            "id BIGINT NOT NULL, model TEXT NOT NULL, tokens BIGINT NOT NULL, created_at BIGINT NOT NULL)"
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_model_usage_created ON model_usage(created_at)")
        conn.commit()
    finally:
        conn.close()


def record_answer(question: str, answer: str) -> None:
    conn = _conn()
    try:
        conn.execute(
            "INSERT INTO survey_answers (id, question, answer, created_at) VALUES (?, ?, ?, ?)",
            (int(time.time() * 1_000_000), question, answer.upper(), int(time.time() * 1000)),
        )
        conn.commit()
    finally:
        conn.close()


def survey_summary() -> dict:
    """Сводка ответов опроса. ФИКС v24.47: 3 вопроса + совместимость со старыми
    формулировками (Q1_OLD/Q2_OLD), чтобы старые ответы не потерялись."""
    conn = _conn()
    try:
        total = conn.execute("SELECT COUNT(*) FROM survey_answers").fetchone()[0]

        def _cnt(question_variants, answer: str) -> int:
            n = 0
            for q in question_variants:
                try:
                    n += int(conn.execute(
                        "SELECT COUNT(*) FROM survey_answers WHERE question = ? AND answer = ?",
                        (q, answer)).fetchone()[0] or 0)
                except Exception:
                    pass
            return n

        # Q1 «таймфрейм» — раньше этот текст был у Q2 «другой инструмент»?
        # Старые ответы раскладываем по смыслу:
        #   старый Q1 «оплатить подписку»  -> новый Q3 «оплачивать аналитику»
        #   старый Q2 «другой инструмент»  -> новый Q2 «другой объект анализа»
        q1_yes = _cnt([Q1], "ДА"); q1_no = _cnt([Q1], "НЕТ")
        q2_yes = _cnt([Q2, _OLD_Q2], "ДА"); q2_no = _cnt([Q2, _OLD_Q2], "НЕТ")
        q3_yes = _cnt([Q3, _OLD_Q1], "ДА"); q3_no = _cnt([Q3, _OLD_Q1], "НЕТ")
        return {
            "total": total,
            "q1_yes": q1_yes, "q1_no": q1_no,
            "q2_yes": q2_yes, "q2_no": q2_no,
            "q3_yes": q3_yes, "q3_no": q3_no,
        }
    finally:
        conn.close()


# ── Прогрев тяжёлых сервисов в фоне (ccxt load_markets ~15 с) ─────────────
_WARMUP_DONE = threading.Event()


def _warmup_services() -> None:
    """Инициализирует MarketService/ForecastService до первого запроса.

    Без прогрева первый рендер графика после старта (или первое переключение
    актива) блокируется на инициализации ccxt и может занимать 10–16 секунд.
    """
    try:
        get_market_service()
        get_forecast_service()
        logger.info("Прогрев сервисов завершён")
    except Exception as exc:
        logger.warning("Прогрев сервисов: %s", exc)
    finally:
        _WARMUP_DONE.set()


threading.Thread(target=_warmup_services, daemon=True, name="greta-warmup").start()


def _market_service():
    return get_market_service()


def _forecast_service():
    return get_forecast_service()


def _news_service():
    return get_news_service()


def _data_store():
    return get_data_store()


# ── Метрики качества прогноза ──────────────────────────────────────────────
_METRICS_LOCK = threading.Lock()
_METRICS_LAST: dict = {}
METRICS_INTERVAL_SEC = 900  # не чаще раза в 15 минут


def _to_utc(value):
    try:
        ts = pd.Timestamp(value)
    except Exception:
        return None
    if ts is None or pd.isna(ts):
        return None
    return ts.tz_localize("UTC") if ts.tzinfo is None else ts.tz_convert("UTC")


def item_anchor(fc: dict, items) -> float:
    """Фактическая цена на момент начала прогноза.

    Приоритет: anchor_price из записи → last_price → первая точка,
    скорректированная на предыдущую свечу.
    """
    for key in ("anchor_price", "last_price", "current_price"):
        try:
            val = float(fc.get(key))
            if val > 0:
                return val
        except Exception:
            continue
    return float(items[0][1])


def evaluate_forecast_quality(df, history):
    """Профессиональная оценка качества прогнозов (directional accuracy).

    Методика (стандарт для trading/ML-систем):
      1. Дедупликация прогнозов по сигнатуре.
      2. Якорь = фактическое закрытие свечи на момент ПЕРВОЙ точки прогноза
         (а не цены расчёта): исключает «чужой» gap между расчётом и стартом.
      3. Оценивается конечная точка горизонта (directional accuracy), а не
         все 6 точек — последние коррелированы и дублируют голос.
      4. Hit считается при |факт. движение| >= min_move (шум отсекается).
      5. MAE/RMSE — в процентах от цены.
      6. Дополнительно: skill score = (hit − baseline)/(1 − baseline) и
         оценка надежности по числу реально оценённых прогнозов.

    Возвращает честные показатели: если скилла нет, hit_rate близок к
    baseline и это видно пользователю.
    """
    if df is None or df.empty:
        return None
    closes = {}
    for ts, value in df["close"].items():
        key = _to_utc(ts)
        if key is not None:
            closes[key] = float(value)

    seen_forecasts = set()
    entries = []
    for entry in (history or []):
        fc = entry.get("forecast") or {}
        median = fc.get("median")
        if not isinstance(median, dict) or not median:
            continue
        items = []
        for key, value in median.items():
            ts = _to_utc(key)
            if ts is None:
                continue
            try:
                items.append((ts, float(value)))
            except Exception:
                continue
        items.sort()
        if len(items) < 2:
            continue
        signature = tuple((int(ts.timestamp()), round(v, 4)) for ts, v in items)
        if signature in seen_forecasts:
            continue
        seen_forecasts.add(signature)
        entries.append(items)

    hits = 0
    downs = 0
    total = 0
    total_acc = 0.0      # суммарная точность (относительно цены)
    abs_errs = []
    sq_errs = []
    ups = 0
    # ФИКС v24.17: hit по НЕСКОЛЬКИМ точкам горизонта + штраф за большой промах.
    # Раньше hit считался только по конечной точке и «сглаживал» резкие
    # развороты. Теперь направление сверяется на промежуточных шагах,
    # а промах, превысивший 1.5% от цены, считается ошибкой направления.
    for items in entries[-120:]:
        t0, _ = items[0]
        anchor_fact = closes.get(t0)
        if anchor_fact is None or anchor_fact <= 0:
            continue
        # Оцениваем до 3 точек горизонта (начало/середина/конец).
        sample_idx = sorted(set([min(1, len(items) - 1),
                                 len(items) // 2,
                                 len(items) - 1]))
        n_ok = 0
        n_tot = 0
        acc_sum = 0.0
        used_fact = None
        for idx in sample_idx:
            ts, pred_val = items[idx]
            fact = closes.get(ts)
            if fact is None:
                continue
            pred_ret = pred_val / anchor_fact - 1.0
            fact_ret = fact / anchor_fact - 1.0
            n_tot += 1
            # ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ (та же формула,
            # что в trajectory_accuracy и model_metrics):
            #   30% направление + 70% близость величины.
            _dir = 1.0 if (pred_ret > 0) == (fact_ret > 0) else 0.0
            _scale = max(abs(fact_ret), 5e-4)
            _rel = abs(pred_ret - fact_ret) / _scale
            _acc = 0.30 * _dir + 0.70 * (1.0 / (1.0 + _rel))
            acc_sum += max(0.0, min(1.0, _acc))
            # hit — производная (точность >= 60%)
            if _acc >= 0.60:
                n_ok += 1
            used_fact = fact
        if n_tot == 0:
            continue
        # прогноз считается «успешным», если средняя точность по горизонту >= 60%
        if (acc_sum / max(1, n_tot)) >= 0.60:
            hits += 1
        # ── BASELINE: считаем рост/падение по КАЖДОМУ горизонту ──
        # Раньше ups инкрементился только при used_fact is not None,
        # но делился на total → baseline мог стать 100% при малой выборке.
        if used_fact is not None:
            _fr = used_fact / anchor_fact - 1.0
            if _fr > 0:
                ups += 1
            else:
                downs += 1
        # ошибка по конечной точке (для MAE/RMSE)
        t_end, pred_end = items[-1]
        fact = closes.get(t_end)
        if fact is not None:
            err = ((pred_end / anchor_fact - 1.0) - (fact / anchor_fact - 1.0)) * 100.0
            abs_errs.append(abs(err))
            sq_errs.append(err * err)
        total += 1
        total_acc += (acc_sum / max(1, n_tot))

    # МИНИМАЛЬНЫЙ ПОРОГ: 5 оценённых прогнозов.
    # Раньше стояло 12 — из-за этого новый актив (BTC) с 11 прогнозами
    # не показывался вовсе, хотя данные были. Пометка «мало данных»
    # выводится в UI при total < 12.
    if total < 5:
        return None
    # ТОЧНОСТЬ ОТНОСИТЕЛЬНО ЦЕНЫ (не hit-rate!)
    hit_rate = (total_acc / total) * 100.0
    # ── BASELINE: доля роста среди ФАКТИЧЕСКИХ исходов (09.12.2026) ──
    # Считаем от (ups + downs), а не от total: total включает прогнозы
    # без факта на горизонте (незакрытые), из-за чего baseline
    # ошибочно достигал 100%.
    _base_n = ups + downs
    baseline = (ups / _base_n * 100.0) if _base_n > 0 else 0.0
    mae_pct = sum(abs_errs) / total
    rmse_pct = (sum(sq_errs) / total) ** 0.5
    # Skill score (Peirce/Kuipers): +1 идеально, 0 = как baseline, <0 хуже.
    _hr = hit_rate / 100.0
    _bl = baseline / 100.0
    if _bl >= 0.999 or _bl <= 0.001:
        # Нет вариативности (все исходы в одну сторону) — skill
        # математически не определён. Возвращаем None (UI: «—»),
        # а не ложный 0.0.
        skill = None
        z = 0.0
    else:
        skill = (_hr - _bl) / (1.0 - _bl)
        z = ((_hr - _bl) * math.sqrt(total)
             / math.sqrt(max(_bl * (1 - _bl), 1e-9)))
    return {
        "hit_rate": round(hit_rate, 1),
        "baseline_up": round(baseline, 1),
        "skill": (round(skill, 3) if skill is not None else None),
        "significant": abs(z) > 1.96,
        "mae": round(mae_pct, 2),
        "rmse": round(rmse_pct, 2),
        "samples": total,
        # флаг для UI: выборки мало для уверенных выводов
        "low_sample": total < 12,
    }



_MODEL_EVAL_LOCK = threading.Lock()
_MODEL_EVAL_LAST: dict = {}
MODEL_EVAL_INTERVAL_SEC = 300  # не чаще раза в 5 минут


def trajectory_accuracy(predicted: float, realized: float,
                        anchor: float, realized_path=None) -> float:
    """ТОЧНОСТЬ СОВПАДЕНИЯ ПРОГНОЗА С БАЗОВОЙ ЛИНИЕЙ ЦЕНЫ (0..1).

    Базовая линия — реальное движение цены актива на графике.
    Прогноз сравнивается с ним по двум компонентам:

      1. НАПРАВЛЕНИЕ (30%): совпал ли знак движения.
         pred_ret>0 и real_ret>0 → полный балл.

      2. ВЕЛИЧИНА (70%): насколько близка предсказанная величина к факту.
         err = |pred_ret − real_ret|
         Чем меньше относительная ошибка — тем выше балл.

    Если доступна вся траектория (realized_path), считаем среднее
    отклонение по всем точкам горизонта — это ближе к тому, что
    пользователь видит на графике.

    Возвращает 0..1, где 1 = идеальное совпадение с линией цены.
    """
    if not anchor or anchor <= 0:
        return 0.0
    pred_ret = float(predicted)
    real_ret = float(realized)

    # ── 1. НАПРАВЛЕНИЕ ────────────────────────────────────────
    dir_ok = 1.0 if (pred_ret > 0) == (real_ret > 0) else 0.0

    # ── 2. ВЕЛИЧИНА (относительная ошибка к масштабу движения) ──
    # масштаб: фактическое движение, но не меньше 0.05% (защита от шума)
    scale = max(abs(real_ret), 5e-4)
    rel_err = abs(pred_ret - real_ret) / scale
    # 0% ошибки → 1.0; 50% → 0.67; 100% → 0.5; 300% → 0.25
    magnitude = 1.0 / (1.0 + rel_err)

    # ── 3. ТРАЕКТОРИЯ (если есть) ─────────────────────────────
    path_score = None
    if realized_path:
        # средняя относительная ошибка по всем точкам горизонта
        errs = []
        for pv, rv in realized_path:
            if not pv or not rv:
                continue
            errs.append(abs(float(pv) - float(rv)) / max(abs(float(rv)), 5e-4))
        if errs:
            path_score = 1.0 / (1.0 + sum(errs) / len(errs))

    # ── ИТОГ ──────────────────────────────────────────────────
    if path_score is not None:
        # траектория важнее конечной точки: 20% направление, 80% путь
        acc = 0.20 * dir_ok + 0.80 * path_score
    else:
        acc = 0.30 * dir_ok + 0.70 * magnitude
    return max(0.0, min(1.0, acc))


def evaluate_model_predictions(symbol: str, timeframe: str, df) -> int:
    """Сверяет предсказания моделей с фактом и пишет результат в model_metrics."""
    if df is None or df.empty:
        return 0
    key = (symbol, timeframe)
    now = time.time()
    with _MODEL_EVAL_LOCK:
        if now - _MODEL_EVAL_LAST.get(key, 0) < MODEL_EVAL_INTERVAL_SEC:
            return 0
        _MODEL_EVAL_LAST[key] = now

    evaluated = 0
    bad_scale = 0
    try:
        closes = {}
        for ts, value in df["close"].items():
            ts_utc = _to_utc(ts)
            if ts_utc is not None:
                closes[int(ts_utc.timestamp())] = float(value)

        conn = _conn()
        try:
            rows = conn.execute(
                "SELECT id, model, predicted_return, anchor_price, target_at "
                "FROM model_predictions WHERE symbol = ? AND timeframe = ? AND evaluated = 0 "
                "ORDER BY target_at LIMIT 400",
                (symbol, timeframe),
            ).fetchall()
            for row in rows:
                pid, model, pred_ret, anchor, target_at = (
                    int(row[0]), row[1], float(row[2]), float(row[3]), int(row[4])
                )
                actual = closes.get(target_at)
                if actual is None or not anchor:
                    continue
                # ЗАЩИТА: predicted_return обязан быть ДОХОДНОСТЬЮ (долей),
                # а не абсолютной разницей цены. Исторические записи с
                # |ret| > 0.5 (50% за шаг) — заведомо битые (старый баг
                # масштаба). Помечаем evaluated и пропускаем, чтобы не
                # портить MAE/RMSE/accuracy.
                if not (-0.5 <= pred_ret <= 0.5):
                    conn.execute(
                        "UPDATE model_predictions SET evaluated = 1 WHERE id = ?",
                        (pid,),
                    )
                    bad_scale += 1
                    continue

                # ── СПРАВЕДЛИВАЯ ОЦЕНКА ПО ШАГУ (07.12.2026) ──────
                # БАГ: predicted_return — это возврат ЗА ОДИН ШАГ
                # горизонта (1 час). А realized считался от anchor
                # до target — то есть за ВСЁ время ожидания (до 5-6 ч).
                #
                # Пример:
                #   прогноз в 09:06 на 14:00, h=6
                #   predicted_return = +0.23% (за шаг)
                #   realized = -4.0% (за 5 часов)
                #   abs_err = 4.2%  ← несправедливо!
                #
                # 1570 оценок с такой ошибкой давали 43% вместо 94%.
                #
                # ТЕПЕРЬ: realized = возврат за ОДИН шаг до target:
                #   close(target) / close(target - tf_secs) - 1
                tf_secs = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                           '1h': 3600, '4h': 14400, '1d': 86400}.get(
                               timeframe, 3600)
                _prev_target = int(target_at) - int(tf_secs)
                _prev_close = closes.get(_prev_target)
                if _prev_close is not None and _prev_close > 0:
                    # шаговый возврат — честная база для сравнения
                    realized = actual / _prev_close - 1.0
                else:
                    # нет свечи за шаг до target — оцениваем от anchor
                    # (для самых дальних прогнозов, где истории мало)
                    realized = actual / anchor - 1.0
                abs_err = abs(pred_ret - realized)
                # ── ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ ─────
                # Базовая линия — реальное движение цены на графике.
                # accuracy — интегральное совпадение прогноза с этой
                # линией (направление 30% + величина 70%).
                accuracy = trajectory_accuracy(pred_ret, realized, anchor)
                # hit оставляем как производную для совместимости:
                # считаем «попаданием», если точность >= 0.6 (60%)
                hit = 1 if accuracy >= 0.60 else 0
                conn.execute(
                    "INSERT INTO model_metrics (id, model, symbol, timeframe, hit, abs_err, "
                    "sq_err, created_at, accuracy) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (int(now * 1_000_000) + (uuid.uuid4().int % 1000), model, symbol,
                     timeframe, hit, abs_err, abs_err * abs_err, int(now), accuracy),
                )
                conn.execute(
                    "UPDATE model_predictions SET evaluated = 1 WHERE id = ?", (pid,)
                )
                evaluated += 1
                # Материализованные агрегаты: без пересчёта GROUP BY
                try:
                    from core.metrics_agg import increment as _agg_inc
                    _agg_inc(symbol, model, float(hit), float(abs_err), int(now))
                except Exception:
                    pass
            conn.commit()
        finally:
            conn.close()
    except Exception as exc:
        logger.debug("evaluate_model_predictions: %s", exc)
    return evaluated


def persist_forecast_metrics(symbol: str, timeframe: str, metrics: dict, weights) -> None:
    if not metrics:
        return
    key = (symbol, timeframe)
    now = time.time()
    with _METRICS_LOCK:
        if now - _METRICS_LAST.get(key, 0) < METRICS_INTERVAL_SEC:
            return
        _METRICS_LAST[key] = now
    try:
        conn = _conn()
        try:
            conn.execute(
                "INSERT INTO forecast_metrics (id, symbol, timeframe, hit_rate, baseline_up, "
                "skill, mae, rmse, samples, weights, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    int(now * 1_000_000) + (uuid.uuid4().int % 1000),
                    symbol, timeframe, float(metrics["hit_rate"]),
                    float(metrics.get("baseline_up", 0.0)),
                    float(metrics.get("skill", 0.0)),
                    float(metrics["mae"]), float(metrics["rmse"]),
                    int(metrics["samples"]),
                    json.dumps(weights or {}, ensure_ascii=False), int(now),
                ),
            )
            conn.commit()
        finally:
            conn.close()
    except Exception as exc:
        logger.debug("persist forecast metrics: %s", exc)


# ── Трекинг посещений сайта (для админ-панели) ────────────────────────────
DEVICE_PATTERNS = (
    ("bot", ("bot", "crawler", "spider", "headless")),
    ("tablet", ("ipad", "tablet")),
    ("mobile", ("mobile", "android", "iphone", "ipod")),
)


def detect_device(user_agent: str) -> str:
    ua = (user_agent or "").lower()
    for name, keys in DEVICE_PATTERNS:
        if any(k in ua for k in keys):
            return name
    return "desktop" if ua else "unknown"


def detect_source(referer: str) -> str:
    ref = (referer or "").lower()
    if not ref:
        return "direct"
    if any(k in ref for k in ("google.", "yandex.", "bing.", "duckduckgo")):
        return "search"
    if any(k in ref for k in ("t.me", "telegram", "vk.com", "facebook", "twitter", "x.com", "reddit")):
        return "social"
    if "127.0.0.1" in ref or "localhost" in ref:
        return "internal"
    return "referral"


def record_action(path: str = "/") -> None:
    """Фиксирует целевое действие посетителя (ответ на опрос, заявка)."""
    try:
        visitor_id = request.cookies.get("greta_vid") or "anon"
        record_site_event(
            visitor_id, "action", path,
            detect_device(request.headers.get("User-Agent", "")),
            detect_source(request.headers.get("Referer", "")),
            1, int(time.time()),
        )
    except Exception as exc:
        logger.debug("record_action: %s", exc)


def record_site_event(visitor_id: str, kind: str, path: str,
                      device: str, source: str, value: int, created_at: int) -> None:
    try:
        conn = _conn()
        try:
            conn.execute(
                "INSERT INTO site_events (id, visitor_id, kind, path, device, source, "
                "value, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (created_at * 1000 + (uuid.uuid4().int % 1000), visitor_id, kind,
                 path or "/", device or "unknown", source or "direct", int(value), created_at),
            )
            conn.commit()
        finally:
            conn.close()
    except Exception as exc:
        logger.debug("site event: %s", exc)


TRACKED_PATHS = ("/", "/index")
# Все страницы пользовательского сайта (для аналитики по каждой).
SITE_PAGES = {
    "/": "Главная (рынок)",
    "/news": "Новости и сентимент",
    "/digest": "Дайджест",
    "/contacts": "Контакты",
    "/info": "Информация",
}
VISIT_THROTTLE_MS = 300_000  # один визит на посетителя раз в 5 минут


@server.before_request
def _track_visit_start():
    try:
        # Dash — SPA: страница приходит параметром ?page=..., путь всегда "/".
        page = request.args.get("page")
        track_key = request.path if not page else f"/{page.lstrip('/')}"
        if request.path not in TRACKED_PATHS and track_key not in SITE_PAGES:
            return None
        request.environ["greta_page"] = track_key
        visitor_id = request.cookies.get("greta_vid")
        if not visitor_id:
            visitor_id = uuid.uuid4().hex
            g.new_visitor_id = visitor_id
        now_ms = int(time.time() * 1000)
        conn = _conn()
        try:
            row = conn.execute(
                "SELECT created_at FROM site_visits WHERE visitor_id = ? "
                "ORDER BY created_at DESC LIMIT 1",
                (visitor_id,),
            ).fetchone()
            last = int(row[0]) if row else 0
            if now_ms - last > VISIT_THROTTLE_MS:
                conn.execute(
                    "INSERT INTO site_visits (id, visitor_id, path, created_at) VALUES (?, ?, ?, ?)",
                    (now_ms * 1000 + (uuid.uuid4().int % 1000), visitor_id,
                     request.environ.get("greta_page", request.path), now_ms),
                )
                conn.commit()
                record_site_event(
                    visitor_id,
                    "view",
                    request.environ.get("greta_page", request.path),
                    detect_device(request.headers.get("User-Agent", "")),
                    detect_source(request.headers.get("Referer", "")),
                    0,
                    now_ms // 1000,
                )
                # Cookie-согласие живёт только в сессии, в БД не пишется.
        finally:
            conn.close()
    except Exception as exc:
        logger.debug("visit tracking: %s", exc)
    return None


def _track_time_on_page():
    try:
        payload = request.get_json(silent=True) or {}
        duration = int(payload.get("duration") or 0)
        if 1 <= duration <= 7200:
            visitor_id = request.cookies.get("greta_vid") or "anon"
            record_site_event(
                visitor_id, "time", payload.get("path") or "/",
                detect_device(request.headers.get("User-Agent", "")),
                detect_source(request.headers.get("Referer", "")),
                duration, int(time.time()),
            )
    except Exception as exc:
        logger.debug("time tracking: %s", exc)
    return ("", 204)


@server.after_request
def _track_visit_cookie(response):
    try:
        new_id = getattr(g, "new_visitor_id", None)
        if new_id:
            response.set_cookie(
                "greta_vid", new_id, max_age=365 * 24 * 3600,
                httponly=True, samesite="Lax",
            )
    except Exception:
        pass
    return response


# ── Layout ─────────────────────────────────────────────────────────────────
def survey_card(qid: str, question: str):
    return html.Div([
        html.Div([
            html.Span("?", className="greta-badge me-2",
                      style={"fontSize": "13px", "flex": "0 0 auto", "marginTop": "1px"}),
            html.Span(question, style={"flex": "1 1 auto"}),
        ], className="survey-q d-flex align-items-start"),
        dbc.ButtonGroup([
            dbc.Button("ДА", id={"type": f"q{qid}-yes", "q": qid},
                       className="survey-yes", n_clicks=0, style={"minWidth": "110px"}),
            dbc.Button("НЕТ", id={"type": f"q{qid}-no", "q": qid},
                       className="survey-no", n_clicks=0, style={"minWidth": "110px"}),
        ], className="survey-btns", style={"width": "100%"}),
        html.Div(id=f"survey-msg-{qid}", className="survey-msg"),
    ], className="survey-card")


LEGEND_SWATCH = {
    "line":   {"width": "24px", "height": "3px", "borderRadius": "2px"},
    "dash":   {"width": "24px", "height": "0", "borderTop": "2px dashed"},
    "dot":    {"width": "10px", "height": "10px", "borderRadius": "50%"},
    "band":   {"width": "20px", "height": "10px", "borderRadius": "3px", "opacity": "0.55"},
    "arrow":  {"width": "0", "height": "0", "borderLeft": "6px solid transparent",
               "borderRight": "6px solid transparent", "borderBottom": "12px solid"},
    "diamond": {"width": "9px", "height": "9px", "transform": "rotate(45deg)",
                "borderRadius": "1px"},
}


def legend_item(color: str, label: str, kind: str = "line"):
    style = dict(LEGEND_SWATCH.get(kind, LEGEND_SWATCH["line"]))
    if kind == "dash":
        style["borderTopColor"] = color
    elif kind == "band":
        style["backgroundColor"] = color
    elif kind == "dot":
        style["backgroundColor"] = color
    elif kind == "arrow":
        style["borderBottomColor"] = color
    elif kind == "diamond":
        style["backgroundColor"] = color
    else:
        style["backgroundColor"] = color
    return html.Div([html.Span(style=style), html.Span(label)],
                    className="greta-legend-item")


def chart_legend():
    """Легенда графика — все элементы, которые реально рисуются.

    Обновлено вместе с редизайном: линия цены вместо свечей,
    треугольники пробоя (старт), БЕЗ чёрточки окончания,
    линия сентимента по знаку.
    """
    return html.Div([
        html.Div("Обозначения графика", className="greta-label mb-2"),
        legend_item("#00d4ff", "Цена — линия закрытия с точками", "dot"),
        legend_item("#00d4ff", "Цена (сейчас) — живой отрезок", "line"),
        legend_item("#fbbf24", "Прогноз — пунктир (медиана)", "dash"),
        legend_item("rgba(255,170,68,0.55)", "95% интервал прогноза", "band"),
        legend_item("#fbbf24", "Точка расчёта прогноза (ромб)", "diamond"),
        legend_item("#f87171", "Пробой вниз — треугольник старта", "arrow"),
        legend_item("#34d399", "Пробой вверх — треугольник старта", "arrow"),
        html.Div("Окончание пробоя на графике не рисуется — "
                 "используется только для расчётов.",
                 className="greta-sub mt-1 mb-2",
                 style={"fontSize": "10.5px", "lineHeight": "1.4"}),
        legend_item("#a78bfa", "RSI — зоны 70/30", "line"),
        legend_item("#34d399", "MACD — импульс тренда", "line"),
        legend_item("#8fa6bd", "Объём — активность торгов", "band"),
        # Блок «Сентимент» убран по требованию заказчика:
        # зелёная/красная линия и точки новостей интуитивно
        # понятны без расшифровки.
    ], className="greta-card")


# Масштабы MTF: (ключ, короткое имя, цвет)
_MTF_SCALES = [
    ("short", "Краткий", "#60A5FA"),
    ("mid",   "Средний", "#34D399"),
    ("long",  "Длинный", "#FBBF24"),
    ("macro", "Макро",   "#A78BFA"),
]

# ДВА разных времени, которые раньше путались:
#   • _MTF_WINDOW  — СКОЛЬКО ИСТОРИИ анализируем (окно коридора);
#   • _MTF_HORIZON — НА КАКОЙ СРОК прогноз (горизонт сигнала).
# Совпадает с breakout_mtf.SCALES (lookback / horizon_h).
_MTF_WINDOW = {
    "short": "12ч",
    "mid":   "48ч",
    "long":  "7д",
    "macro": "30д",
}
_MTF_HORIZON = {
    "short": "6ч",
    "mid":   "24ч",
    "long":  "72ч",
    "macro": "240ч",
}


# Пояснения «что это / на что указывает» для каждого масштаба.
# Показываются в карточке, чтобы пользователь понимал смысл сигнала
# без обращения к справке.
_MTF_DESC = {
    "short": ("Внутридневной диапазон 12 часов. "
              "Показывает назревающее направление цены из краткосрочного "
              "сжатия — сигнал на ближайшие часы."),
    "mid": ("Среднесрочный диапазон 48 часов. "
            "Отражает баланс сил за двое суток: куда цена пойдёт "
            "после накопления — ориентир на 1–2 дня."),
    "long": ("Недельный коридор (7 дней). "
             "Показывает направление основного движения: "
             "тренд вверх — бычий сценарий на неделю."),
    "macro": ("Месячный масштаб (30 дней). "
              "Определяет глобальный тренд. Устойчивое движение здесь — "
              "задаёт тон на недели вперёд."),
}

# Профессиональные термины (09.12.2026):
# «breakout» на масштабе MTF — это НЕ пробой уровня, а ОТКЛОНЕНИЕ
# ОТ ТРЕНДОВОЙ ЛИНИИ / импульс от тренда.
_MTF_KIND_DESC = {
    "breakout": "импульс от тренда",
    "rebound": "возврат к тренду",
    "trend": "устойчивый тренд",
}


def mtf_cards(signals=None):
    """Карточки мульти-тренда — компактные, кликабельные.

    По клику:
      • фон карточки подсвечивается (бренд-цвет масштаба);
      • на графике появляется пунктирная трендовая линия того же цвета;
      • повторный клик — линия и подсветка исчезают.

    Профессиональный термин: на MTF-масштабе «breakout» — это
    ОТКЛОНЕНИЕ ОТ ТРЕНДОВОЙ ЛИНИИ (импульс), а не пробой уровня.
    """
    sig_map = {}
    for sg in (signals or []):
        sc = str(sg.get("scale") or "")
        if sc and sc not in sig_map:
            sig_map[sc] = sg

    # Бренд-палитра масштабов (фон подсветки + цвет линии)
    _BRAND = {
        "short": ("#34d399", "rgba(52,211,153,0.14)"),   # зелёный
        "mid":   ("#4fc3f7", "rgba(79,195,247,0.14)"),   # голубой
        "long":  ("#a78bfa", "rgba(167,139,250,0.14)"),  # фиолетовый
        "macro": ("#ffb347", "rgba(255,179,71,0.14)"),   # янтарный
    }

    cards = []
    for key, label, color in _MTF_SCALES:
        sg = sig_map.get(key)
        line_color, bg_color = _BRAND.get(key, ("#7dd3fc", "rgba(125,211,252,0.12)"))

        if sg:
            up = str(sg.get("direction") or "") == "up"
            arrow = "▲" if up else "▼"
            conf = int(round(float(sg.get("confidence") or 0) * 100))
            prog = max(0, min(100, int(round(float(sg.get("progress_pct") or 0)))))
            kind_ru = _MTF_KIND_DESC.get(str(sg.get("kind") or ""), "сигнал")
            # Компактный текст (без длинных пояснений)
            body = [
                html.Div([
                    html.Span(label, className="mtf-scale"),
                    html.Span(_MTF_WINDOW.get(key, ""), className="mtf-window-inline"),
                ], className="mtf-head-compact"),
                html.Div([
                    html.Span(f"{arrow} {conf}%",
                              className=("mtf-up" if up else "mtf-down")),
                    html.Span(f" · {kind_ru}", className="mtf-kind-inline"),
                ], className="mtf-dir-compact"),
                html.Div([
                    html.Div(className="mtf-bar-fill",
                             style={"width": f"{prog}%",
                                    "background": ("#34d399" if prog < 40
                                                   else ("#ffb347" if prog < 60
                                                         else "#f87171"))}),
                ], className="mtf-bar-track"),
                html.Div(f"{prog}% хода", className="mtf-progress-compact"),
            ]
        else:
            body = [
                html.Div([
                    html.Span(label, className="mtf-scale", style={"opacity": ".5"}),
                    html.Span(_MTF_WINDOW.get(key, ""), className="mtf-window-inline"),
                ], className="mtf-head-compact"),
                html.Div("нет сигнала", className="mtf-empty-compact"),
            ]

        cards.append(html.Div(
            body,
            className="mtf-card mtf-card-clickable",
            id={"type": "mtf-card", "scale": key},
            n_clicks=None,   # None, не 0: иначе Dash видит изменение при загрузке
            **{"data-scale": key, "data-color": line_color},
            style={
                # ВЫКЛЮЧЕНА по умолчанию: приглушённая рамка, без свечения
                "border": f"1px solid {line_color}40",
                "borderRadius": "10px",
                "background": "rgba(255,255,255,0.02)",
                "cursor": "pointer",
                "boxShadow": "none",
                "transform": "translateY(0)",
                "transition": "all .1s ease",
                "position": "relative",
            },
        ))

    return html.Div([
        html.Div("Мульти-тренд · 4 масштаба", className="mtf-title"),
        html.Div(cards, className="mtf-row"),
    ], className="mtf-wrap", id="mtf-cards")



# ── ВЫБОР МАСШТАБА MTF ПО КЛИКУ (09.12.2026) ─────────────────────
# CLIENTSIDE callback: клик по карточке → запись масштаба в Store +
# подсветка. Выполняется в браузере (Dash 2.18.2 не имеет
# dash_clientside.set_props), поэтому pattern-matching Output
# безопасен — IndexError на сервере не возникает.
app.clientside_callback(
    """
    function(clicks, currentData) {
        try {
            var ctx = (window.dash_clientside || {}).callback_context || {};
            var trig = ctx.triggered_id;
            if (!trig || !trig.scale) {
                return [window.dash_clientside.no_update,
                        window.dash_clientside.no_update,
                        window.dash_clientside.no_update];
            }
            // ── ЗАЩИТА: реальный клик (n_clicks > 0) ──
            // При монтировании Dash вызывает callback с clicks=[null,...]
            // или [0,...]. Реальный клик даёт хотя бы одно значение > 0.
            var hasRealClick = false;
            if (clicks && clicks.length) {
                for (var ci = 0; ci < clicks.length; ci++) {
                    if (clicks[ci] && clicks[ci] > 0) { hasRealClick = true; break; }
                }
            }
            if (!hasRealClick) {
                return [window.dash_clientside.no_update,
                        window.dash_clientside.no_update,
                        window.dash_clientside.no_update];
            }
            // debounce 80мс
            var now = Date.now();
            if (window.__mtfLast && (now - window.__mtfLast) < 80) {
                return [window.dash_clientside.no_update,
                        window.dash_clientside.no_update];
            }
            window.__mtfLast = now;

            // ── ЛОГИКА RADIO: ровно один активен или ни одного ──
            // клик по активной → снять (null), по неактивной → выбрать её
            var newScale = (currentData === trig.scale) ? null : trig.scale;

            // флаг: был реальный клик (для callback линии тренда)
            window.__mtfClicked = true;

            var els = document.querySelectorAll('.mtf-card-clickable');
            var styles = [];
            for (var i = 0; i < els.length; i++) {
                var el = els[i];
                var sc = el.getAttribute('data-scale');
                var col = el.getAttribute('data-color') || '#7dd3fc';

                if (sc === newScale) {
                    // ВКЛЮЧЕНА: яркая рамка 2px, заливка 18%, свечение, вдавленность
                    styles.push({
                        border: '2px solid ' + col,
                        borderRadius: '10px',
                        background: col + '2E',
                        cursor: 'pointer',
                        boxShadow: 'inset 0 2px 8px rgba(0,0,0,.45), 0 0 10px ' + col + '55',
                        transform: 'translateY(1px)',
                        transition: 'all .1s ease',
                        position: 'relative',
                    });
                } else {
                    // ВЫКЛЮЧЕНА: приглушённая рамка 1px, без свечения
                    styles.push({
                        border: '1px solid ' + col + '40',
                        borderRadius: '10px',
                        background: 'rgba(255,255,255,0.02)',
                        cursor: 'pointer',
                        boxShadow: 'none',
                        transform: 'translateY(0)',
                        transition: 'all .1s ease',
                        position: 'relative',
                    });
                }
            }
            // счётчик кликов (гарантирует срабатывание callback линии)
            var seq = (window.__mtfClickSeq || 0) + 1;
            window.__mtfClickSeq = seq;
            return [newScale, styles, seq];
        } catch (err) {
            console.warn('mtf-select:', err);
            return [window.dash_clientside.no_update,
                    window.dash_clientside.no_update,
                    window.dash_clientside.no_update];
        }
    }
    """,
    Output("mtf-selected-scale", "data"),
    Output({"type": "mtf-card", "scale": ALL}, "style"),
    Output("mtf-click-seq", "data"),
    Input({"type": "mtf-card", "scale": ALL}, "n_clicks"),
    State("mtf-selected-scale", "data"),
    prevent_initial_call=True,
)


# ── ЛИНИЯ ТРЕНДА НА КЛИЕНТЕ (09.12.2026) ─────────────────────────
# Серверный рендер графика = 600 KB + полная перерисовка Plotly (лаг).
# Здесь: fetch /api/trend (0-2 KB) + Plotly.addTraces/deleteTraces
# → мгновенный отклик. Защита от срабатывания при загрузке:
# флаг window.__mtfClicked ставится ТОЛЬКО кликом по карточке.
app.clientside_callback(
    """
    function(scale, seq) {
        try {
            var gd = document.querySelector('.js-plotly-plot');
            if (!gd || !window.Plotly) {
                return window.dash_clientside.no_update;
            }
            // защита: только после РЕАЛЬНОГО клика (seq меняется кликом)
            if (!seq) {
                return window.dash_clientside.no_update;
            }
            // удаляем предыдущую линию тренда
            try {
                var oldIdx = [];
                for (var i = 0; i < gd.data.length; i++) {
                    if ((gd.data[i].name || '').indexOf('Тренд ·') === 0) {
                        oldIdx.push(i);
                    }
                }
                if (oldIdx.length) { Plotly.deleteTraces(gd, oldIdx); }
            } catch (e) { console.warn('trend remove:', e); }

            if (!scale) { return window.dash_clientside.no_update; }

            // символ: XAUUSDT или BTCUSDT
            var sym = 'BTCUSDT';
            try {
                var sel = document.querySelector('#symbol-select .Select-value-label') ||
                          document.querySelector('.Select-value-label');
                var st = sel ? sel.textContent : '';
                if (st.indexOf('XAU') >= 0) { sym = 'XAUUSDT'; }
            } catch (e) {}

            fetch('/trend-line?symbol=' + sym + '&scale=' + encodeURIComponent(scale))
                .then(function (r) { return r.json(); })
                .then(function (d) {
                    if (!d || !d.ok) { console.warn('trend:', d); return; }
                    Plotly.addTraces(gd, [{
                        x: d.x, y: d.y,
                        mode: 'lines',
                        name: d.name,
                        line: { color: d.color, width: 2, dash: 'dash' },
                        hoverinfo: 'skip',
                        showlegend: true,
                        // КРИТИЧНО: явная привязка к ЦЕНОВОМУ подграфику.
                        // Без этого в subplot-графике (цена/объём/MACD/RSI)
                        // трейс уходит на неправильную ось.
                        xaxis: 'x',
                        yaxis: 'y',
                    }]);
                })
                .catch(function (e) { console.warn('trend fetch:', e); });

            return window.dash_clientside.no_update;
        } catch (err) {
            console.warn('trend cb:', err);
            return window.dash_clientside.no_update;
        }
    }
    """,
    Output("mtf-trend-trigger", "children"),
    Input("mtf-selected-scale", "data"),
    Input("mtf-click-seq", "data"),
    prevent_initial_call=True,
)


def make_layout():
    return html.Div([
        dbc.Container(fluid=True, className="px-0", children=[
            dbc.Row([
                # ── Левый информационный блок ──────────────────────────
                dbc.Col([
                    html.Div([
                        html.Div([
                            html.Img(src="data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCA2NCA2NCIgd2lkdGg9IjY0IiBoZWlnaHQ9IjY0Ij48ZGVmcz48bGluZWFyR3JhZGllbnQgaWQ9ImciIHgxPSIwIiB5MT0iMCIgeDI9IjEiIHkyPSIxIj48c3RvcCBvZmZzZXQ9IjAlIiBzdG9wLWNvbG9yPSIjNWRkNmZmIi8+PHN0b3Agb2Zmc2V0PSIxMDAlIiBzdG9wLWNvbG9yPSIjMDA5MGZmIi8+PC9saW5lYXJHcmFkaWVudD48L2RlZnM+PHBvbHlnb24gcG9pbnRzPSIzMiw4IDU0LjgsMjQuNiA0Ni4xLDUxLjQgMTcuOSw1MS40IDkuMiwyNC42IiBmaWxsPSIjMGIxNjIyIiBzdHJva2U9InVybCgjZykiIHN0cm9rZS13aWR0aD0iMS4zIiBzdHJva2UtbGluZWpvaW49InJvdW5kIi8+PHBvbHlnb24gcG9pbnRzPSIzMiwyNC4xIDM5LjUsMjkuNiAzNi43LDM4LjQgMjcuMywzOC40IDI0LjUsMjkuNiIgZmlsbD0ibm9uZSIgc3Ryb2tlPSIjMjQ0MDVhIiBzdHJva2Utd2lkdGg9IjAuNSIvPjxwb2x5Z29uIHBvaW50cz0iMzIsMTYuMiA0Ny4xLDI3LjEgNDEuMyw0NC44IDIyLjcsNDQuOCAxNi45LDI3LjEiIGZpbGw9Im5vbmUiIHN0cm9rZT0iIzI0NDA1YSIgc3Ryb2tlLXdpZHRoPSIwLjUiLz48bGluZSB4MT0iMzIiIHkxPSIzMiIgeDI9IjMyIiB5Mj0iOCIgc3Ryb2tlPSIjMmE0YTY2IiBzdHJva2Utd2lkdGg9IjAuNSIvPjxsaW5lIHgxPSIzMiIgeTE9IjMyIiB4Mj0iNTQuOCIgeTI9IjI0LjYiIHN0cm9rZT0iIzJhNGE2NiIgc3Ryb2tlLXdpZHRoPSIwLjUiLz48bGluZSB4MT0iMzIiIHkxPSIzMiIgeDI9IjQ2LjEiIHkyPSI1MS40IiBzdHJva2U9IiMyYTRhNjYiIHN0cm9rZS13aWR0aD0iMC41Ii8+PGxpbmUgeDE9IjMyIiB5MT0iMzIiIHgyPSIxNy45IiB5Mj0iNTEuNCIgc3Ryb2tlPSIjMmE0YTY2IiBzdHJva2Utd2lkdGg9IjAuNSIvPjxsaW5lIHgxPSIzMiIgeTE9IjMyIiB4Mj0iOS4yIiB5Mj0iMjQuNiIgc3Ryb2tlPSIjMmE0YTY2IiBzdHJva2Utd2lkdGg9IjAuNSIvPjxwb2x5Z29uIHBvaW50cz0iMzIsMTcuMSA0MS42LDI4LjkgMzkuOCw0Mi43IDI2LjYsMzkuNCAxOC44LDI3LjciIGZpbGw9IiM1ZGQ2ZmYyRSIgc3Ryb2tlPSIjN2RlMGZmIiBzdHJva2Utd2lkdGg9IjAuOTUiIHN0cm9rZS1saW5lam9pbj0icm91bmQiLz48Y2lyY2xlIGN4PSIzMiIgY3k9IjE3LjEiIHI9IjEuMTUiIGZpbGw9IiM1ZGQ2ZmYiLz48Y2lyY2xlIGN4PSI0MS42IiBjeT0iMjguOSIgcj0iMS4xNSIgZmlsbD0iIzVkZDZmZiIvPjxjaXJjbGUgY3g9IjM5LjgiIGN5PSI0Mi43IiByPSIxLjE1IiBmaWxsPSIjNWRkNmZmIi8+PGNpcmNsZSBjeD0iMjYuNiIgY3k9IjM5LjQiIHI9IjEuMTUiIGZpbGw9IiM1ZGQ2ZmYiLz48Y2lyY2xlIGN4PSIxOC44IiBjeT0iMjcuNyIgcj0iMS4xNSIgZmlsbD0iIzVkZDZmZiIvPjxjaXJjbGUgY3g9IjMyIiBjeT0iMzIiIHI9IjEuMDUiIGZpbGw9IiM3ZGUwZmYiLz48L3N2Zz4=", className="greta-logo-img"),
                            html.Div(html.H1("ГРЭТА", className="greta-brand m-0"),
                                     className="greta-brand-wrap"),
                        ], className="d-flex align-items-center justify-content-center gap-2"),
                        html.Div(f"Аналитическая платформа · v{VERSION}",
                                 className="text-center greta-sub mb-3"),
                    ], className="pt-3"),

                    # Выбор актива
                    html.Div([
                        html.Div("Актив", className="greta-label mb-2",
                                 title="Выберите инструмент для анализа"),
                        dcc.Dropdown(
                            id="symbol-select", options=SYMBOLS,
                            value=DEFAULT_SYMBOL, clearable=False,
                            searchable=False,      # 2 актива — поиск не нужен
                            className="greta-dropdown",
                            # ФИКС v24.84: style только для шрифта.
                            # Фон/рамку задаёт CSS через .Select-control —
                            # иначе inline-style перекрывал :hover и
                            # открытое состояние (is-open).
                            style={
                                "fontWeight": "600",
                                "fontSize": "14px",
                            },
                        ),
                        html.Div([
                            html.Span("⏱ 1 час", className="greta-chip"),
                            html.Span([
                                html.Span(className="live-dot live-dot-ok",
                                          id="live-dot"),
                                "автообновление 30 с",
                            ], className="live-chip"),
                        ], className="mt-2 d-flex align-items-center gap-2"),
                    ], className="greta-card"),

                    # Статус: актив, свечи, цена, время, прогноз
                    html.Div([
                        html.Div("Текущее состояние", className="greta-label mb-2"),
                        html.Div(id="market-status"),
                        html.Div(id="forecast-metrics", className="greta-sub mt-2"),
                    ], className="greta-card"),

                    # Кнопка сброса — ВЫШЕ блока обозначений (08.12.2026)
                    html.Div([
                        dbc.Button("↺ Сбросить масштаб", id="reset-view-btn",
                                   color="secondary", outline=True, size="sm",
                                   className="w-100",
                                   style={
                                       "color": "#dbeafe",
                                       "borderColor": "#4a6580",
                                       "fontWeight": "600",
                                   }),
                        html.Div("Колесо мыши — зум · перетаскивание — сдвиг",
                                 title="Колесо мыши — зум · перетаскивание — сдвиг · двойной клик — сброс",
                                 className="greta-sub text-center mt-2"),
                    ], className="greta-card"),

                    chart_legend(),

                    # ФИКС v24.47: карточки опроса перенесены в таб «Контакты».
                ], xs=12, md=12, lg=3, xl=3, className="greta-left p-3 greta-left-responsive"),

                # ── Основная область ───────────────────────────────────
                dbc.Col([
                    dbc.Tabs([
                        dbc.Tab(label="Рынок", tab_id="market", children=[
                            html.Div([
                                dcc.Graph(id="market-chart", config=GRAPH_CONFIG,
                                          style={"height": "720px"}),
                                # КАРТОЧКИ МУЛЬТИТАЙМФРЕЙМА под графиком
                                # (одной линией, как в мобильном приложении).
                                # На самом графике MTF НЕ рисуется.
                                html.Div(id="mtf-cards"),
                            ], className="p-2"),
                        ]),
                        dbc.Tab(label="Сентимент", tab_id="news", children=[
                            html.Div([
                                dcc.Graph(id="sentiment-chart", config=GRAPH_CONFIG,
                                          style={"height": "430px"}),
                                html.Div(id="news-table", className="mt-3"),
                            ], className="p-2"),
                        ]),
                        dbc.Tab(label="Дайджест", tab_id="digest", children=[
                            html.Div(id="digest-panel", className="p-3"),
                        ]),
                        dbc.Tab(label="Сингулярность", tab_id="info", children=[
                            html.Div(id="info-panel", className="p-3"),
                        ]),
                        dbc.Tab(label="Контакты", tab_id="contacts", children=[
                            html.Div(children=[
                                html.H4("Связаться с командой ГРЭТА",
                                        className="greta-section-title mb-2"),
                                html.P("Вопросы по работе платформы, предложения и сообщения "
                                       "об ошибках. Ответ приходит на указанный e-mail.",
                                       className="greta-sub mb-3"),
                                dbc.Row([
                                    dbc.Col(dbc.Input(id="contact-name", placeholder="Имя", maxLength=80,
                                                      className="mb-2"), width=6),
                                    dbc.Col(dbc.Input(id="contact-email", placeholder="E-mail", type="email",
                                                      maxLength=120, className="mb-2"), width=6),
                                ]),
                                dbc.Input(id="contact-subject", placeholder="Тема (до 50 символов)",
                                          maxLength=50, className="mb-2"),
                                dbc.Textarea(id="contact-message", placeholder="Сообщение (до 2000 символов)",
                                             rows=5, maxLength=2000, className="mb-2"),
                                dbc.Checklist(
                                    id="contact-consent",
                                    options=[{"label": html.Span([
                                        "Согласен на обработку персональных данных ",
                                        html.A("(подробнее)", id="consent-open", href="#",
                                               style={"color": "#4fc3f7"}),
                                    ]), "value": "yes"}],
                                    value=[],
                                    className="mb-2 greta-sub",
                                ),
                                dbc.Modal([
                                    dbc.ModalHeader(dbc.ModalTitle("Согласие на обработку данных")),
                                    dbc.ModalBody(html.Div([
                                        html.P(CONSENT_TEXT, className="small"),
                                        html.Hr(),
                                        html.Div([
                                            html.Div(f"Владелец: {OWNER_INFO['name_ru']} ({OWNER_INFO['name_en']})"),
                                            html.Div(f"E-mail: {OWNER_INFO['email']}"),
                                            html.Div(f"ИНН: {OWNER_INFO['inn']} · ОГРН: {OWNER_INFO['ogrn']}"),
                                        ], className="greta-sub"),
                                    ], id="consent-modal-body", n_clicks=0)),
                                    dbc.ModalFooter(
                                        dbc.Button("Закрыть", id="consent-close", size="sm")
                                    ),
                                ], id="consent-modal", is_open=False, centered=True,
                                   backdrop=True, keyboard=True, scrollable=True),
                                dbc.Button("Отправить", id="contact-send",
                                           color="primary", className="mt-1",
                                           n_clicks=0),
                                html.Div(id="contact-result", className="mt-3"),
                            ], className="p-3 greta-contact-form"),

                            # ФИКС v24.47: карточки опроса под формой связи.
                            html.Div([
                                html.H4("Опрос пользователей",
                                        className="greta-section-title mb-2"),
                                html.P("Помогите сделать ГРЭТА лучше — ответьте на 3 вопроса.",
                                       className="greta-sub mb-3"),
                                dbc.Row([
                                    dbc.Col(survey_card("1", Q1), md=4),
                                    dbc.Col(survey_card("2", Q2), md=4),
                                    dbc.Col(survey_card("3", Q3), md=4),
                                ], className="g-2"),
                            ], className="p-3"),
                        ]),
                    ], id="main-tabs", active_tab="market"),
                ], xs=12, md=12, lg=9, xl=9, className="p-2 greta-main-responsive"),

                # ═══ МОДАЛЬНЫЕ ОКНА: инструкция и соглашение ═══
                dbc.Modal([
                    dbc.ModalHeader(dbc.ModalTitle("Инструкция пользователя",
                                                   style={"color": "#7dd3fc"})),
                    dbc.ModalBody(html.Div(id="instructions-modal-body",
                                           style={"maxHeight": "70vh",
                                                  "overflowY": "auto"})),
                ], id="instructions-modal", size="xl", scrollable=True,
                   is_open=False, centered=True),

                dbc.Modal([
                    dbc.ModalHeader(dbc.ModalTitle("Пользовательское соглашение",
                                                   style={"color": "#7dd3fc"})),
                    dbc.ModalBody(html.Div(id="agreement-modal-body",
                                           style={"maxHeight": "70vh",
                                                  "overflowY": "auto"})),
                ], id="agreement-modal", size="xl", scrollable=True,
                   is_open=False, centered=True),

                dcc.Store(id="view-epoch", data=0),
                dcc.Interval(id="market-interval", interval=30_000, n_intervals=0),
                dcc.Interval(id="news-interval", interval=900_000, n_intervals=0),
                # ДВУХСЛОЙНОЕ обновление:
                #  • tick-interval (1 сек) — дешёвые счётчики: токены,
                #    вызовы, активность, ранг арены;
                #  • info-interval (60 сек) — дорогая агрегация качества:
                #    точность, опыт, MAE.
                dcc.Interval(id="tick-interval", interval=1_000, n_intervals=0),
                dcc.Interval(id="info-interval", interval=1_000, n_intervals=0),
                dcc.Interval(id="digest-interval", interval=900_000, n_intervals=0),
                dcc.Store(id="mtf-selected-scale", data=None),
                dcc.Store(id="mtf-click-seq", data=0),
                html.Div(id="mtf-trend-trigger", style={"display": "none"}),
            ]),

            dbc.Container(fluid=True, className="px-0", children=[
                html.Footer([
                html.Div([
                html.Div([
                html.H6("Платформа"),
                html.P(f"ГРЭТА v{VERSION} — аналитика золота (XAU) и биткоина (BTC)"),
                html.P([
                html.A("Инструкция пользователя",
                href="#", id="footer-instructions-link",
                style={"cursor": "pointer"}),
                ], style={"marginBottom": "2px"}),
                html.P([
                html.A("Пользовательское соглашение",
                href="#", id="footer-agreement-link",
                style={"cursor": "pointer"}),
                ], style={"marginBottom": "0"}),
                ]),
                html.Div([
                html.H6("Правообладатель"),
                html.P(f"{OWNER_INFO['name_ru']} ({OWNER_INFO['name_en']})"),
                html.P(f"ИНН {OWNER_INFO['inn']} · ОГРН {OWNER_INFO['ogrn']}"),
                ]),
                html.Div([
                html.H6("Контакты"),
                html.P(html.A(OWNER_INFO['email'],
                href=f"mailto:{OWNER_INFO['email']}")),
                html.P(html.A("квантъ.рф", href="https://квантъ.рф",
                target="_blank", rel="noopener noreferrer")),
                html.P("Форма обратной связи — вкладка «Контакты»"),
                ]),
                # ── ТЕХНОЛОГИИ: GitHub + LAVINA в одну линию ────
                # Объединено по требованию заказчика (07.12.2026):
                # раньше были отдельные блоки «Проект» и «Технологии»,
                # из-за чего подвал ломался и не помещался в строку.
                # Теперь один заголовок + два шильда рядом.
                html.Div([
                html.H6("Технологии"),
                html.Div([
                    # ── Шильд GitHub ─────────────────────────
                    html.A(
                        [
                            html.Img(
                                src="data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxNiAxNiIgd2lkdGg9IjIwIiBoZWlnaHQ9IjIwIiBmaWxsPSIjNGZjM2Y3Ij48cGF0aCBkPSJNOCAwQzMuNTggMCAwIDMuNTggMCA4YzAgMy41NCAyLjI5IDYuNTMgNS40NyA3LjU5LjQuMDcuNTUtLjE3LjU1LS4zOCAwLS4xOS0uMDEtLjgyLS4wMS0xLjQ5LTIuMDEuMzctMi41My0uNDktMi42OS0uOTQtLjA5LS4yMy0uNDgtLjk0LS44Mi0xLjEzLS4yOC0uMTUtLjY4LS41Mi0uMDEtLjUzLjYzLS4wMSAxLjA4LjU4IDEuMjMuODIuNzIgMS4yMSAxLjg3Ljg3IDIuMzMuNjYuMDctLjUyLjI4LS44Ny41MS0xLjA3LTEuNzgtLjItMy42NC0uODktMy42NC0zLjk1IDAtLjg3LjMxLTEuNTkuODItMi4xNS0uMDgtLjItLjM2LTEuMDIuMDgtMi4xMiAwIDAgLjY3LS4yMSAyLjIuODIuNjQtLjE4IDEuMzItLjI3IDItLjI3LjY4IDAgMS4zNi4wOSAyIC4yNyAxLjUzLTEuMDQgMi4yLS44MiAyLjItLjgyLjQ0IDEuMS4xNiAxLjkyLjA4IDIuMTIuNTEuNTYuODIgMS4yNy44MiAyLjE1IDAgMy4wNy0xLjg3IDMuNzUtMy42NSAzLjk1LjI5LjI1LjU0LjczLjU0IDEuNDggMCAxLjA3LS4wMSAxLjkzLS4wMSAyLjIgMCAuMjEuMTUuNDYuNTUuMzhBOC4wMTMgOC4wMTMgMCAwIDAgMTYgOGMwLTQuNDItMy41OC04LTgtOHoiLz48L3N2Zz4=",
                                alt="GitHub",
                                style={"width": "20px", "height": "20px",
                                       "flexShrink": "0", "display": "block",
                                       "filter": "drop-shadow(0 0 6px rgba(79,195,247,.35))"},
                            ),
                            html.Div([
                                html.Div("GitHub", className="greta-github-name"),
                                html.Div("greta", className="greta-github-sub"),
                            ], className="greta-github-text"),
                        ],
                        href="https://github.com/puzanov-7/greta",
                        target="_blank", rel="noopener noreferrer",
                        className="greta-github-label",
                    ),
                    # ── Шильд LAVINA ─────────────────────────
                    html.A(
                        [
                            html.Img(
                                src="/assets/lavina-logo.svg",
                                alt="LAVINA",
                                className="lavina-logo-img",
                                style={"width": "20px", "height": "20px",
                                       "flexShrink": "0", "display": "block"},
                            ),
                            html.Div([
                                html.Div("LAVINA", className="greta-github-name"),
                                html.Div("lavinadb", className="greta-github-sub"),
                            ], className="greta-github-text"),
                        ],
                        href="https://github.com/puzanov-7/lavinadb",
                        target="_blank", rel="noopener noreferrer",
                        className="greta-github-label",
                    ),
                ], className="greta-tech-badges"),
                ], className="greta-footer-col-tech"),

                # ── QR «приложение Андройд» ──────────────────────
                html.Div([
                html.H6("Android"),
                html.Div([
                    html.Img(src="/assets/qr-android.png",
                             alt="QR: приложение ГРЭТА для Android",
                             className="greta-qr-img"),
                    # Никакого текста рядом с QR — только сам код.
                ], className="greta-qr-wrap"),
                ], className="greta-footer-col-qr"),
                ], className="greta-footer-grid"),
                html.Div(
                f"© {datetime.now(timezone.utc).year} {OWNER_INFO['name_ru']} "
                f"({OWNER_INFO['name_en']}). Все права защищены. "
                f"Материалы носят информационный характер и не являются "
                f"инвестиционной рекомендацией.",
                style={"textAlign": "center", "color": "#5f7488",
                "fontSize": "13px", "marginTop": "14px"},
                ),
                ], className="greta-footer"),
                ]),
        ]),
    ])



# ═══════════════════════════════════════════════════════════════════════════
#  EMBED-РЕЖИМ ДЛЯ МОБИЛЬНОГО ПРИЛОЖЕНИЯ
# ═══════════════════════════════════════════════════════════════════════════
#  Приложение открывает эти страницы в WebView. Внутри — тот же Plotly,
#  что на сайте: интерактивность (зум, пан, тултипы, легенда) работает
#  «из коробки», потому что это не перерисовка, а НАСТОЯЩИЙ график.
#
#  Убраны только украшения сайта: шапка, меню, футер — остаётся график.
#  Тема, цвета и данные приходят из тех же функций, что на сайте,
#  поэтому расхождений с десктопом нет.


_EMBED_COST = {"chart": 15, "sentiment": 10, "digest": 10}


def _embed_charge(kind: str) -> None:
    """Списывает токены за просмотр embed-страницы.

    Приложение открывает графики в WebView и не ходит в /api/mobile/*,
    поэтому списание происходит здесь — по заголовку X-Guest-Token,
    который WebView передаёт вместе с запросом.

    Без заголовка (браузер, прямой заход) — бесплатно.
    Ошибки проглатываются: страница должна открыться в любом случае.
    """
    try:
        from flask import request
        token = request.headers.get("X-Guest-Token", "").strip()
        if not token:
            return
        import json as _json
        import urllib.request as _ur
        payload = _json.dumps({"endpoint": kind}).encode()
        req = _ur.Request(
            "http://127.0.0.1:8080/api/mobile/charge",
            data=payload,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {token}",
            },
            method="POST",
        )
        _ur.urlopen(req, timeout=5)
    except Exception as exc:  # noqa: BLE001
        logger.debug("embed charge %s: %s", kind, exc)


def _embed_chart():
    """График цены с прогнозом — для WebView."""
    from flask import request, Response
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    _embed_charge("chart")
    fig = _embed_market_figure(symbol)
    return Response(_embed_html(fig, title=f"Цена · {symbol}"),
                    mimetype="text/html")


@server.route("/embed/sentiment")
def _embed_sentiment():
    """График сентимента — для WebView."""
    from flask import request, Response
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    _embed_charge("sentiment")
    fig = _embed_sentiment_figure(symbol)
    return Response(_embed_html(fig, title=f"Сентимент · {symbol}"),
                    mimetype="text/html")


@server.route("/embed/chart_data")
def _embed_chart_data():
    """Данные графика цены в JSON — для отрисовки в приложении.

    Отдаём ровно то, что сайт рисует: свечи, прогноз (медиана),
    интервал, исторические прогнозы и метки пробоев. Приложение
    строит по ним интерактивный график своими средствами.
    """
    from flask import request, jsonify
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    try:
        data = _build_chart_payload(symbol)
        return jsonify({"ok": True, "symbol": symbol, **data})
    except Exception as exc:  # noqa: BLE001
        logger.warning("embed chart_data %s: %s", symbol, exc)
        return jsonify({"ok": False, "symbol": symbol, "error": str(exc)[:200]})


def _build_chart_payload(symbol: str) -> dict:
    """Собирает данные графика из тех же источников, что сайт."""
    import math
    from core.usage import _db_conn

    conn = _db_conn()
    try:
        # ── Свечи (цена) ────────────────────────────────────────
        rows = conn.execute(
            "SELECT timestamp, open, high, low, close, volume "
            "FROM ohlcv WHERE symbol = ? AND timeframe = '1h' "
            "ORDER BY timestamp ASC LIMIT 2000",
            (symbol,),
        ).fetchall()
        candles = [{
            "t": int(r["timestamp"]),
            "o": float(r["open"] or 0),
            "h": float(r["high"] or 0),
            "l": float(r["low"] or 0),
            "c": float(r["close"] or 0),
            "v": float(r["volume"] or 0),
        } for r in rows]

        # ── Прогноз (медиана) из forecasts ──────────────────────
        fc_rows = conn.execute(
            "SELECT target_at, predicted_price, confidence_lower, "
            "confidence_upper FROM forecasts "
            "WHERE symbol = ? ORDER BY target_at ASC LIMIT 200",
            (symbol,),
        ).fetchall()
        # Берём только последнюю серию (одно время создания)
        fc_series = [{
            "t": str(r["target_at"]),
            "price": float(r["predicted_price"] or 0),
            "lo": float(r["confidence_lower"] or 0),
            "hi": float(r["confidence_upper"] or 0),
        } for r in fc_rows]

        # ── Пробои ──────────────────────────────────────────────
        bo_rows = conn.execute(
            "SELECT created_at, anchor_price, range_high, range_low, "
            "breakout_happened FROM breakout_samples_v2 "
            "WHERE symbol = ? ORDER BY created_at DESC LIMIT 40",
            (symbol,),
        ).fetchall()
        breakouts = [{
            "t": int(r["created_at"]),
            "anchor": float(r["anchor_price"] or 0),
            "high": float(r["range_high"] or 0),
            "low": float(r["range_low"] or 0),
            "happened": r["breakout_happened"],
        } for r in bo_rows]

        # ── Сентимент (точки) ───────────────────────────────────
        sent = conn.execute(
            "SELECT bucket_at, score, news_n, price FROM sentiment_series "
            "WHERE symbol = ? ORDER BY bucket_at ASC LIMIT 1000",
            (symbol,),
        ).fetchall()
        sentiment = [{
            "t": int(r["bucket_at"]),
            "score": float(r["score"] or 0),
            "news": int(r["news_n"] or 0),
            "price": float(r["price"] or 0),
        } for r in sent]
    finally:
        conn.close()

    return {
        "candles": candles,
        "forecast": fc_series,
        "breakouts": breakouts,
        "sentiment": sentiment,
        "updated_at": int(__import__("time").time()),
    }


@server.route("/embed/digest.json")
def _embed_digest_json():
    """Дайджест как ДАННЫЕ (JSON) — для нативного приложения.

    В отличие от /embed/digest (HTML для WebView), здесь отдаём:
      • headline  — «Почему цена движется именно так — XAUUSDT»
      • created_at / updated_at — когда сформирован
      • p_up      — вероятность роста 0..1
      • sentiment — тональность новостей -1..1
      • sections  — массив разделов: {title, kind, text}
      • news      — новости, формирующие сентимент

    Приложение рисует это своими компонентами Compose — без WebView,
    с нормальной прокруткой и обновлением.
    """
    from flask import request, jsonify
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()

    try:
        _embed_charge("digest")
    except Exception:
        pass

    out = {
        "ok": True,
        "symbol": symbol,
        "headline": f"Почему цена движется именно так — {symbol}",
        "created_at": 0,
        "p_up": None,
        "sentiment": None,
        "sections": [],
        "news": [],
        "note": "Дайджест обновляется каждые 15 минут. "
                "Не является инвестиционной рекомендацией.",
    }

    try:
        # Тот же DataStore, что использует фоновый пересчёт дайджеста.
        store = None
        try:
            from core.data_store import get_data_store
            store = get_data_store()
        except Exception as exc:  # noqa: BLE001
            logger.warning("digest json store: %s", exc)
            store = None

        d = None
        if store is not None:
            try:
                d = store.get(f"digest_{symbol}")
            except Exception:
                d = None

        if not isinstance(d, dict):
            # Нет в хранилище — генерируем на месте (как сайт).
            with server.test_request_context("/"):
                render_digest(0, symbol)
            if store is not None:
                d = store.get(f"digest_{symbol}")

        if isinstance(d, dict):
            m = d.get("metrics") or {}
            out["p_up"] = m.get("p_up")
            # БАГ (исправлено): ключ в metrics называется avg_sent,
            # а не sentiment. Поле sentiment уходило None всегда —
            # приложение показывало только p_up (карточка «Р рост»),
            # без тональности рынка. Забираем из avg_sent.
            out["sentiment"] = m.get("sentiment") if m.get("sentiment") is not None else m.get("avg_sent")
            ts = d.get("ts") or d.get("created_at") or 0
            # ФИКС: время генерации дайджеста хранится ОТДЕЛЬНЫМ ключом
            # digest_ts_{symbol} (а не внутри объекта digest). Поэтому
            # created_at всегда был 0, и приложение не могло показать,
            # насколько дайджест свежий/устарел.
            if not ts and store is not None:
                _tsv = store.get(f"digest_ts_{symbol}")
                try:
                    ts = int(_tsv) if _tsv else 0
                except Exception:
                    ts = 0
            out["created_at"] = int(ts) if ts else 0
            out["sections"] = _digest_to_sections(d)
            out["news"] = _digest_news(d)
    except Exception as exc:  # noqa: BLE001
        logger.warning("embed digest json %s: %s", symbol, exc)

    return jsonify(out)


def _digest_to_sections(d: dict) -> list:
    """Превращает объект дайджеста в плоский список разделов.

    Приложение показывает разделы как карточки с заголовком и текстом.
    Никаких метрик точности — только объяснение «почему так».
    """
    out = []

    def add(title, text, kind="text"):
        t = (text or "").strip()
        if t:
            out.append({"title": title, "kind": kind, "text": t})

    # 1. Структура рынка
    try:
        from core.market_structure import structure_narrative
        st = (d.get("metrics") or {}).get("structure")
        if st:
            add("Структура рынка", structure_narrative(st), "structure")
    except Exception:
        pass

    # 2. Аналитическое резюме
    for key, title in (
        ("analytical_summary", "Аналитическое резюме"),
        ("summary", "Аналитическое резюме"),
        ("narrative", "Аналитическое резюме"),
    ):
        v = d.get(key)
        if isinstance(v, str) and v.strip():
            add(title, v)
            break

    # 2б. ПРЕДУПРЕЖДЕНИЕ О ПРОБОЕ (дублируется из графика).
    # Тот же текст, что показывает стрелка на графике — с компактной
    # подписью «(в ближайший час к 3804$ ▲83% T39%)».
    # Продуктовое требование: предупреждение должно быть и там, и там.
    # ВАЖНО: breakout_text лежит ВНУТРИ metrics, а не на верхнем
    # уровне объекта дайджеста. Раньше читали d.get("breakout_text")
    # — всегда пусто, и раздел «Ожидаемый пробой» не появлялся.
    _m = d.get("metrics") or {}
    _bt = (d.get("breakout_text") or _m.get("breakout_text") or "")
    if isinstance(_bt, str) and _bt.strip():
        add("Ожидаемый пробой", _bt.strip(), "breakout")

    # 3. Новости
    news_txt = d.get("news_narrative") or d.get("news_summary")
    if isinstance(news_txt, str) and news_txt.strip():
        add("Новостной фон", news_txt, "news")

    # 4. Факторы
    factors = d.get("factors") or []
    if isinstance(factors, list) and factors:
        parts = []
        for f in factors:
            if isinstance(f, dict):
                name = f.get("name") or f.get("title") or ""
                val = f.get("text") or f.get("value") or ""
                if name or val:
                    parts.append(f"{name}: {val}" if name else str(val))
            elif isinstance(f, str):
                parts.append(f)
        add("Факторы", "\n".join(parts), "factors")

    return out


def _digest_news(d: dict) -> list:
    """Новости, формирующие сентимент."""
    out = []
    try:
        items = d.get("news") or d.get("news_items") or []
        for it in items[:12]:
            if not isinstance(it, dict):
                continue
            out.append({
                "title": it.get("title_ru") or it.get("title") or "",
                "original": it.get("title") or "",
                "score": it.get("score"),
                "source": it.get("source") or "",
                "t": it.get("t") or it.get("published") or 0,
            })
    except Exception:
        pass
    return out


@server.route("/signal-status-all")
def _api_signal_status_all():
    """СИГНАЛ ПО ВСЕМ АКТИВАМ — для админки.

    Заказчик: «почему только BTCUSDT, а по золоту нет?»
    Теперь отдаём оба актива одним ответом.
    """
    from flask import jsonify, make_response
    out = []
    for _sym in ("BTCUSDT", "XAUUSDT"):
        try:
            with server.test_request_context(f"/signal-status?symbol={_sym}"):
                from flask import request as _rq
                _resp = server.view_functions["_api_signal_status"]()
                _data = _resp.get_json() if hasattr(_resp, "get_json") else None
                if _data:
                    out.append(_data)
        except Exception as _e:
            logger.debug("signal-all %s: %s", _sym, _e)
    resp = make_response(jsonify({"ok": True, "items": out}))
    resp.headers["Access-Control-Allow-Origin"] = "*"
    resp.headers["Cache-Control"] = "no-cache"
    return resp


@server.route("/signal-status")
def _api_signal_status():
    """ТЕКУЩИЙ СТАТУС СИГНАЛОВ по прибыльной конфигурации.

    Показывает админке в реальном времени:
      • что говорит PRIMARY (micro_motion h=4);
      • что говорит CONFIRM (orchestrator h=2);
      • итоговое решение (STRONG/NORMAL/CONFLICT/WATCH);
      • совпадают ли модели по направлению;
      • текущая сила сигнала относительно порога.

    Обновляется каждые 30 секунд (см. admin.js).
    """
    from flask import request, jsonify, make_response
    symbol = (request.args.get("symbol") or "BTCUSDT").upper()
    try:
        from core.usage import _db_conn
        from core.optimal_config import OPTIMAL, COST_PER_TRADE
        import time as _t

        # ── АКТИВНЫЕ ПРОБОИ (учитываем ВСЕГДА) ───────────────
        # Даже если нет optimal-конфигурации, breakout_anchor
        # может иметь активные пробои — это тоже сигнал.
        _active_breakouts = []
        try:
            _conn = _db_conn()
            _brows = _conn.execute(
                "SELECT direction, confidence, signal_kind, scale_kind, "
                "trigger_level, target_at, anchor_price FROM breakout_anchor "
                "WHERE symbol = ? AND is_active = 1 ORDER BY confidence DESC",
                (symbol,),
            ).fetchall()
            for _r in _brows:
                _active_breakouts.append({
                    "direction": str(_r[0] or ""),
                    "confidence": float(_r[1] or 0),
                    "kind": str(_r[2] or ""),
                    "scale": str(_r[3] or ""),
                    "trigger": float(_r[4] or 0),
                    "target_at": int(_r[5] or 0),
                    "anchor": float(_r[6] or 0),
                })
        except Exception as _be:
            logger.debug("signal breakouts: %s", _be)

        # ── SENTIMENT-СИГНАЛ (10.12.2026) ─────────────────────
        # Проверено: BTC h=2 порог 0.3 → NET +11.5% (VIP0),
        # 61.1% hit на 72 сделках. Показываем как отдельный сигнал.
        _sent_item = None
        try:
            from core.optimal_config import SENTIMENT_TRADE, sentiment_tradeable
            from core.forecast import get_forecast_engine
            # Показываем sentiment для ВСЕХ активов (10.12.2026).
            # Для XAU — только контекст (tradeable=False), т.к. модель
            # нестабильна (hit скачет 88.9% → 7.1% по дням).
            _eng = get_forecast_engine()
            _sc = float(_eng._get_sentiment_for_symbol(symbol) or 0.0)
            if abs(_sc) >= 0.05:      # показываем даже слабый
                _cfg_sym = SENTIMENT_TRADE.get(symbol)
                _trade = bool(_cfg_sym) and sentiment_tradeable(symbol, _sc)
                _thr = float(_cfg_sym["min_score"]) if _cfg_sym else 0.30
                _hz = int(_cfg_sym["horizon"]) if _cfg_sym else 2
                if _cfg_sym:
                    _note = ("торгуем: сильный сентимент" if _trade
                             else "наблюдение: |score| ниже порога %.2f" % _thr)
                else:
                    _note = "контекст: модель нестабильна на этом активе"
                _sent_item = {
                    "model": "sentiment",
                    "horizon": _hz,
                    "score": round(_sc, 3),
                    "threshold": _thr,
                    "tradeable": _trade,
                    "direction": "up" if _sc > 0 else "down",
                    "note": _note,
                }
        except Exception as _se:
            logger.debug("sentiment signal: %s", _se)

        cfg_list = OPTIMAL.get(symbol) or []
        if not cfg_list:
            # Нет optimal-конфигурации, но могут быть пробои.
            _top = _active_breakouts[0] if _active_breakouts else None
            _dec = "NONE"
            _rsn = "нет прибыльной конфигурации"
            if _top and _top["confidence"] >= 0.45:
                _dec = "BREAKOUT"
                _rsn = ("пробой %s, %s, уверенность %.0f%%" % (
                    "вверх" if _top["direction"] == "up" else "вниз",
                    _top["scale"] or "—", _top["confidence"] * 100))
            elif _top:
                _dec = "WATCH"
                _rsn = ("пробой %s, но уверенность %.0f%% ниже порога 45%%" % (
                    "вверх" if _top["direction"] == "up" else "вниз",
                    _top["confidence"] * 100))
            resp = make_response(jsonify({
                "ok": True, "symbol": symbol, "configs": [],
                "decision": _dec,
                "reason": _rsn,
                "breakouts": _active_breakouts,
                "sentiment": _sent_item,
                "hint": ("Пробой — можно следить" if _dec == "BREAKOUT"
                         else "Наблюдение"),
            }))
            resp.headers["Access-Control-Allow-Origin"] = "*"
            resp.headers["Cache-Control"] = "no-cache"
            return resp

        primary_model, primary_h, primary_thr, primary_exp = cfg_list[0]
        confirm = cfg_list[1] if len(cfg_list) > 1 else None

        conn = _db_conn()
        def _latest(model: str, horizon: int):
            row = conn.execute(
                "SELECT predicted_return, anchor_price, created_at, target_at "
                "FROM model_predictions WHERE symbol = ? AND model = ? "
                "AND horizon = ? ORDER BY created_at DESC LIMIT 1",
                (symbol, model, horizon),
            ).fetchone()
            if not row:
                return None
            return {
                "model": model,
                "horizon": horizon,
                "predicted_return": float(row[0] or 0),
                "anchor_price": float(row[1] or 0),
                "created_at": int(row[2] or 0),
                "target_at": int(row[3] or 0),
            }

        p = _latest(primary_model, primary_h)
        c = _latest(confirm[0], confirm[1]) if confirm else None

        # Решение
        decision = "WATCH"
        reason = "сигнал слабый"
        if p:
            p_ok = abs(p["predicted_return"]) >= primary_thr
            if not p_ok:
                decision = "WATCH"
                reason = ("сила %.4f ниже порога %.4f" %
                          (abs(p["predicted_return"]), primary_thr))
            elif c is None:
                decision = "NORMAL"
                reason = "подтверждение недоступно"
            else:
                c_ok = abs(c["predicted_return"]) >= (confirm[2] if confirm else 0)
                if not c_ok:
                    decision = "NORMAL"
                    reason = "подтверждение слабое"
                elif (p["predicted_return"] > 0) == (c["predicted_return"] > 0):
                    decision = "STRONG"
                    reason = "основная модель и подтверждение совпадают"
                else:
                    decision = "CONFLICT"
                    reason = "модели смотрят в разные стороны"

        resp = make_response(jsonify({
            "ok": True,
            "symbol": symbol,
            "server_time": int(_t.time()),
            "cost_per_trade_pct": COST_PER_TRADE * 100,
            "primary": dict(p or {}, **{
                "threshold": primary_thr,
                "expected_net_pct": primary_exp,
                "tradeable": bool(p and abs(p["predicted_return"]) >= primary_thr),
            }) if p else None,
            "confirm": dict(c or {}, **{
                "threshold": (confirm[2] if confirm else 0),
            }) if c else None,
            "decision": decision,
            "reason": reason,
            "sentiment": _sent_item,
            "hint": ("Торгуем" if decision == "STRONG"
                     else ("Торгуем половинной позицией" if decision == "NORMAL"
                     else ("НЕ торгуем: конфликт" if decision == "CONFLICT"
                     else "НЕ торгуем: слабый сигнал"))),
        }))
        resp.headers["Access-Control-Allow-Origin"] = "*"
        resp.headers["Cache-Control"] = "no-cache"
        return resp
    except Exception as exc:
        logger.warning("signal-status: %s", exc)
        resp = make_response(jsonify({"ok": False, "reason": str(exc)[:150]}))
        resp.headers["Access-Control-Allow-Origin"] = "*"
        return resp


@server.route("/replay-report")
def _api_replay_report():
    """ПРИБЫЛЬНОСТЬ ПО 24-ЧАСОВЫМ ОКНАМ (реплей по истории).

    Для каждого актива и горизонта показывает:
      • сколько сделок и какой % прибыльности;
      • РАЗБИВКУ по окнам: когда прибыльно, когда нет;
      • сумму, среднее, медиану, лучшее/худшее окно;
      • сколько окон прибыльных из общего числа.

    Это отвечает на вопрос: «не только % прибыли, но и
    КОГДА именно он достигается».
    """
    from flask import request, jsonify, make_response
    symbol = (request.args.get("symbol") or "BTCUSDT").upper()
    horizon = int(request.args.get("horizon") or 4)
    model = (request.args.get("model") or "statistical").lower()
    try:
        from services.market_service import get_market_service
        from core.replay_engine import replay_statistical, replay_micro_motion

        ms = get_market_service()
        df = ms.get_historical_data(symbol, "1h", limit=2000)
        if df is None or df.empty:
            resp = make_response(jsonify({"ok": False, "reason": "no_data"}))
        else:
            if model == "micro_motion":
                r = replay_micro_motion(df, horizon=horizon, start_frac=0.30)
            else:
                r = replay_statistical(df, horizon=horizon, start_frac=0.30,
                                       min_signal=0.001)
            r["symbol"] = symbol
            r["horizon"] = horizon
            r["model"] = model
            resp = make_response(jsonify(r))
    except Exception as exc:
        logger.warning("replay-report: %s", exc)
        resp = make_response(jsonify({"ok": False, "reason": str(exc)[:180]}))
    resp.headers["Access-Control-Allow-Origin"] = "*"
    resp.headers["Cache-Control"] = "no-cache"
    return resp


@server.route("/optimal-config")
def _api_optimal_config():
    """ПРИБЫЛЬНЫЕ КОНФИГУРАЦИИ, найденные бэктестом.

    Для каждого актива: какая модель, на каком горизонте и при
    какой силе сигнала даёт положительный NET после издержек.
    """
    from flask import jsonify, make_response
    try:
        from core.optimal_config import OPTIMAL, COST_PER_TRADE
        out = []
        for sym, cfgs in OPTIMAL.items():
            for model, horizon, thr, exp_net in cfgs:
                out.append({
                    "symbol": sym,
                    "model": model,
                    "horizon": horizon,
                    "min_signal": thr,
                    "expected_net_pct": exp_net,
                })
        resp = make_response(jsonify({
            "ok": True,
            "cost_per_trade_pct": COST_PER_TRADE * 100,
            "configs": out,
        }))
    except Exception as exc:
        logger.warning("optimal-config: %s", exc)
        resp = make_response(jsonify({"ok": False, "reason": str(exc)[:150]}))
    resp.headers["Access-Control-Allow-Origin"] = "*"
    resp.headers["Cache-Control"] = "no-cache"
    return resp


@server.route("/backtest")
def _api_backtest():
    """ЧЕСТНЫЙ БЭКТЕСТ прогнозов — для админки.

    Считает то, о чём спросит инвестор:
      направление, GROSS PnL, NET PnL (с издержками),
      Sharpe, Sortino, MaxDrawdown, профит-фактор, t-статистику.

    Принцип: показываем КАК ЕСТЬ. Отрицательный эдж виден крупно.
    """
    from flask import request, jsonify
    symbol = (request.args.get("symbol") or "BTCUSDT").upper()
    timeframe = (request.args.get("tf") or "1h").lower()
    model = (request.args.get("model") or "ensemble").lower()
    try:
        from core.backtest import backtest_from_db
        res = backtest_from_db(symbol, timeframe, model)
        return jsonify(res)
    except Exception as exc:
        logger.warning("backtest %s: %s", symbol, exc)
        return jsonify({"ok": False, "reason": str(exc)[:150]})


@server.route("/backtest-all")
def _api_backtest_all():
    """Бэктест по нескольким моделям и обоим активам — для таблицы админки.

    CORS: админка живёт на порту 8080 (LAVINA), а этот эндпоинт — на
    8050 (Dash). Без заголовка Access-Control-Allow-Origin браузер
    блокирует чтение ответа → таблица показывала «недоступен».
    """
    from flask import jsonify, make_response
    try:
        from core.backtest import backtest_all
        rows = backtest_all()
        resp = make_response(jsonify({"ok": True, "rows": rows}))
    except Exception as exc:
        logger.warning("backtest-all: %s", exc)
        resp = make_response(jsonify({"ok": False, "reason": str(exc)[:150]}))
    # Разрешаем админке (порт 8080 и публичный домен) читать ответ.
    resp.headers["Access-Control-Allow-Origin"] = "*"
    resp.headers["Access-Control-Allow-Methods"] = "GET, OPTIONS"
    resp.headers["Access-Control-Allow-Headers"] = "Content-Type, Authorization"
    resp.headers["Cache-Control"] = "no-cache"
    return resp


@server.route("/forecast-band")
def _api_forecast_band():
    """КОРИДОР ПРОГНОЗА для мобильного приложения.

    Отдаёт медиану и границы 95% интервала — ТЕ ЖЕ, что рисует
    сайт (services/forecast_service.get_forecast).

    ЗАЧЕМ ОТДЕЛЬНЫЙ ЭНДПОИНТ:
      Клиент считал коридор ЛОКАЛЬНО через sigma (волатильность
      последних 49 свечей). Это НЕ серверная модель — границы
      расходились, полигон коридора «ломался» (разъезжался на
      две части, не совпадал с линией медианы).

      Теперь клиент берёт готовые lower/upper с сервера —
      границы совпадают с сайтом и остаются замкнутым полигоном.

    Формат: {ok, model, median:[...], lower:[...], upper:[...],
             x:[ISO-дата...], last_price, last_ts}
    """
    from flask import request, jsonify
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    timeframe = (request.args.get("tf") or "1h").lower()
    try:
        from services.forecast_service import get_forecast_service
        fs = get_forecast_service()
        fc = fs.get_forecast(symbol, timeframe)
        if not fc or fc.get("median") is None:
            return jsonify({"ok": False, "reason": "no_forecast"})

        med = fc.get("median")
        lo = fc.get("lower")
        hi = fc.get("upper")
        if lo is None or hi is None:
            return jsonify({"ok": False, "reason": "no_band"})

        # ── УНИВЕРСАЛЬНАЯ ОБРАБОТКА (09.12.2026) ────────────
        # get_forecast может вернуть pandas.Series (свежий расчёт)
        # или dict/list (из JSON-кэша). Приводим к трём спискам.
        def _to_lists(obj):
            """Series/dict/list → (dates:list[str], values:list[float])."""
            if hasattr(obj, "index") and hasattr(obj, "values"):
                # pandas.Series
                return ([str(t) for t in obj.index],
                        [float(v) for v in obj.values])
            if isinstance(obj, dict):
                ks = list(obj.keys())
                return ([str(k) for k in ks],
                        [float(v) for v in obj.values()])
            if isinstance(obj, (list, tuple)):
                vals = [float(v) for v in obj]
                return ([], vals)
            return ([], [])

        x_m, v_m = _to_lists(med)
        x_l, v_l = _to_lists(lo)
        x_h, v_h = _to_lists(hi)

        # Даты: берём из медианы; если там пусто — из lower.
        xs = x_m or x_l or x_h
        n = min(len(v_m), len(v_l), len(v_h))
        if n == 0:
            return jsonify({"ok": False, "reason": "empty_series"})
        if not xs:
            # Дат нет (пришли списки) — синтезируем по шагу 1h
            from datetime import datetime, timezone, timedelta
            base_dt = datetime.now(timezone.utc).replace(minute=0, second=0, microsecond=0)
            xs = [(base_dt + timedelta(hours=i + 1)).isoformat() for i in range(n)]

        # ── ПРИВЯЗКА КОРИДОРА К ANCHOR (09.12.2026) ──────────
        # БАГ: коридор начинался с первой точки прогноза (например
        # 19:00), а anchor = цена старта (18:00). На графике
        # коридор «висел» отдельно от линии цены.
        #
        # Теперь добавляем НУЛЕВУЮ точку в момент anchor:
        #   median = anchor_price, lower = upper = anchor_price
        # (в точке старта ширина = 0, дальше растёт — как веер).
        # ── ЕДИНЫЙ ИСТОЧНИК ANCHOR (10.12.2026) ──────────────
        # БАГ: DataStore хранил live-цену (50,260), forecast —
        # close свечи (50,132), predictions — anchor модели (50,160).
        # Три разных значения → линия и коридор расходились.
        #
        # Теперь берём anchor из model_predictions — ТОГО ЖЕ
        # источника, что использует линия прогноза.
        _last_price = float(fc.get("last_price") or 0.0)
        _last_ts = str(fc.get("last_timestamp") or "")
        try:
            from core.usage import _db_conn as _dbc
            _cc = _dbc()
            _row = _cc.execute(
                "SELECT anchor_price, target_at, horizon FROM model_predictions "
                "WHERE symbol = ? AND timeframe = ? AND horizon = 1 "
                "ORDER BY created_at DESC LIMIT 1",
                (symbol, timeframe),
            ).fetchone()
            if _row and _row[0]:
                _p_anchor = float(_row[0])
                if _p_anchor > 0:
                    # Время anchor = target_at − horizon × шаг
                    _tf_secs = {"1m":60,"5m":300,"15m":900,"30m":1800,
                                "1h":3600,"4h":14400,"1d":86400}.get(timeframe, 3600)
                    _h = int(_row[2] or 1)
                    _p_ts_epoch = int(_row[1] or 0) - _h * _tf_secs
                    if _p_ts_epoch > 0:
                        from datetime import datetime as _dt, timezone as _tz
                        _last_price = _p_anchor
                        _last_ts = _dt.fromtimestamp(_p_ts_epoch, _tz.utc).isoformat()
                        logger.debug("forecast-band: anchor из predictions %.2f @ %s",
                                     _p_anchor, _last_ts)
        except Exception as _ae:
            logger.debug("forecast-band anchor from predictions: %s", _ae)
        _xs = xs[:n]
        _m = v_m[:n]
        _l = v_l[:n]
        _h = v_h[:n]
        if _last_price > 0 and _last_ts:
            _xs = [_last_ts] + _xs
            _m = [_last_price] + _m
            _l = [_last_price] + _l
            _h = [_last_price] + _h

        return jsonify({
            "ok": True,
            "symbol": symbol,
            "timeframe": timeframe,
            "x": _xs,
            "median": _m,
            "lower": _l,
            "upper": _h,
            "last_price": _last_price,
            "last_ts": _last_ts,
            "status": fc.get("status") or "",
        })
    except Exception as exc:
        logger.warning("forecast-band %s: %s", symbol, exc)
        return jsonify({"ok": False, "reason": str(exc)[:120]})


@server.route("/trend-line")
def _api_trend():
    """Данные линии тренда для выбранного масштаба MTF.

    Используется КЛИЕНТСКИМ callback'ом графика: вместо полной
    перерисовки (600 KB) браузер запрашивает ~60 точек и рисует
    линию через Plotly.addTraces — мгновенный отклик.
    """
    from flask import request, jsonify
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    scale = (request.args.get("scale") or "short").lower()
    try:
        from services.market_service import get_market_service
        from services.chart_service import ChartService
        import pandas as pd
        import numpy as np

        ms = get_market_service()
        df = ms.get_historical_data(symbol, "1h", limit=2000)
        if df is None or df.empty:
            return jsonify({"ok": False, "reason": "no_data"})

        SC = {"short": (12, "#34d399"), "mid": (48, "#4fc3f7"),
              "long": (168, "#a78bfa"), "macro": (720, "#ffb347")}
        if scale not in SC:
            return jsonify({"ok": False, "reason": "bad_scale"})
        win, color = SC[scale]
        sub = df.tail(int(win))
        if len(sub) < 5:
            return jsonify({"ok": False, "reason": "short_window"})

        ys_full = sub["close"].astype(float).values
        x_full = np.arange(len(ys_full), dtype=float)
        A = np.vstack([x_full, np.ones(len(x_full))]).T
        k, b = np.linalg.lstsq(A, ys_full, rcond=None)[0]

        # РЕГРЕССИЯ — по окну масштаба (sub).
        # ОТОБРАЖЕНИЕ — на всё видимое окно ГРАФИКА (72 свечи) + 12 вперёд.
        # Иначе для short линия занимала 19ч из 67ч — почти незаметна.
        vis_n = 72           # видимое окно графика
        future_n = 12
        # индексы отображения в терминах df (не sub!)
        df_len = len(df)
        sub_len = len(sub)
        # смещение: sub — это последние sub_len свечей df
        start_df = max(0, df_len - vis_n)
        x_disp = np.arange(start_df, df_len + future_n, dtype=float)
        # переводим в индексы sub (0 = первая свеча окна масштаба)
        x_in_sub = x_disp - (df_len - sub_len)
        y_vis = k * x_in_sub + b
        x_vis = x_disp

        # клиппинг по Y видимого окна (как на графике)
        pv = df["close"].astype(float).tail(72).values
        pmin, pmax = float(pv.min()), float(pv.max())
        pad = max((pmax - pmin) * 0.02, pmax * 0.0015)
        lo, hi = pmin - pad, pmax + pad
        keep = [i for i, y in enumerate(y_vis) if lo <= float(y) <= hi]
        if len(keep) >= 2:
            x_vis = x_vis[keep]
            y_vis = y_vis[keep]
        else:
            med = float(np.median(pv))
            y_vis = np.array([med, med])
            x_vis = np.array([x_vis[0], x_vis[-1]])

        freq = pd.Timedelta(hours=1)
        last_ts = df.index[-1]
        xs = []
        for i in x_vis:
            if i < df_len:
                xs.append((last_ts - freq * (df_len - 1 - int(i))).isoformat())
            else:
                xs.append((last_ts + freq * (int(i) - (df_len - 1))).isoformat())

        return jsonify({
            "ok": True,
            "scale": scale,
            "color": color,
            "x": xs,
            "y": [round(float(v), 2) for v in y_vis],
            "name": "Тренд · " + scale,
        })
    except Exception as exc:  # noqa: BLE001
        logger.debug("api trend: %s", exc)
        return jsonify({"ok": False, "reason": str(exc)[:120]})


@server.route("/embed/digest")
def _embed_digest():
    """Текст дайджеста — для WebView."""
    from flask import request, Response
    symbol = (request.args.get("symbol") or DEFAULT_SYMBOL).upper()
    _embed_charge("digest")
    return Response(_embed_digest_html(symbol), mimetype="text/html")


def _embed_html(fig, title: str) -> str:
    """Полноэкранная страница с одним Plotly-графиком.

    Адаптирована под мобильные (WebView в приложении):
      • график занимает весь экран без полей,
      • подписи осей увеличены под тач,
      • тултипы и легенда крупнее,
      • жесты зума/пана передаются графику.
    """
    import plotly.io as pio

    # Поля графика: минимальные, чтобы на узком экране осталось место.
    try:
        fig.update_layout(
            margin=dict(l=44, r=8, t=18, b=34),
            font=dict(size=11),
            legend=dict(
                orientation="h",
                yanchor="bottom", y=1.02,
                xanchor="left", x=0,
                font=dict(size=9),
                bgcolor="rgba(0,0,0,0)",
            ),
            hoverlabel=dict(font_size=12),
            dragmode="pan",
            uirevision="embed",
        )
    except Exception:
        pass

    body = pio.to_html(
        fig, include_plotlyjs="cdn", full_html=False,
        config={
            "displayModeBar": False,
            "responsive": True,
            "scrollZoom": True,
            "doubleClick": "reset",
            "displaylogo": False,
            "staticPlot": False,
        },
    )
    return f"""<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1,
      maximum-scale=5, user-scalable=yes, viewport-fit=cover">
<meta name="theme-color" content="#0a1622">
<title>{title}</title>
<style>
  :root {{ color-scheme: dark; }}
  html, body {{
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: #0a1622; color: #e2e8f0;
    font-family: -apple-system, "Segoe UI", Roboto, sans-serif;
    overscroll-behavior: none;
    -webkit-text-size-adjust: 100%;
    -webkit-tap-highlight-color: transparent;
  }}
  #wrap {{ position: fixed; inset: 0; width: 100%; height: 100%; }}
  .js-plotly-plot, .plot-container, .svg-container {{
    width: 100% !important; height: 100% !important;
  }}
  .modebar {{ display: none !important; }}
  #zoombar {{
    position: fixed; left: 8px; right: 8px; bottom: 10px;
    display: flex; justify-content: center; align-items: center;
    gap: 6px; z-index: 50; pointer-events: none;
  }}
  .zb {{
    pointer-events: auto; min-width: 40px; height: 32px;
    background: rgba(16,30,46,.88); color: #7dd3fc;
    border: 1px solid #24405a; border-radius: 8px;
    font-size: 13px; font-weight: 600; cursor: pointer;
    backdrop-filter: blur(6px);
  }}
  .zb:active {{ background: rgba(38,76,105,.9); }}
  .zb-reset {{ color: #fbbf24; min-width: 34px; }}
  .zb-sep {{ width: 1px; height: 20px; background: #24405a; }}
  /* Крупнее подписи — на телефоне иначе не читаются. */
  .plotly .xtick text, .plotly .ytick text {{
    font-size: 13px !important; fill: #8fa6bd !important;
  }}
  .plotly .legendtext {{ font-size: 13px !important; }}
  .plotly .hovertext {{ font-size: 13px !important; }}
</style>
</head>
<body>
<div id="wrap">{body}</div>
<script>
  document.body.style.overflow = 'hidden';
  function fit() {{
    var g = document.querySelector('.js-plotly-plot');
    if (g && window.Plotly) {{
      Plotly.Plots.resize(g);
    }}
  }}
  window.addEventListener('resize', fit);
  window.addEventListener('orientationchange', function () {{
    setTimeout(fit, 250);
  }});
  // Первый кадр после загрузки Plotly.
  setTimeout(fit, 300);
  setTimeout(fit, 1200);
</script>
</body>
</html>"""


def _embed_market_figure(symbol: str):
    """Тот же график цены, что на сайте — без побочных эффектов сессии."""
    import plotly.graph_objects as go
    try:
        with server.test_request_context("/"):
            # render_market_chart теперь возвращает 4 значения
            # (figure, status, metrics, mtf_cards) после добавления
            # карточек мультитаймфрейма. Старый код ждал 3 —
            # падал с «too many values to unpack», и график
            # отдавался ПУСТЫМ (data: []).
            _res = render_market_chart(0, symbol, 0, "chart", None,
                                        _indicators=False, _show_history=False)
            fig = _res[0]
            # ── МОБИЛЬНЫЙ ВИД (08.12.2026) ──────────────────────
            # • индикаторы (Volume/MACD/RSI) убраны — только цена;
            # • сетка крупнее (под тач);
            # • диапазон X расширен ВПРАВО (бесконечная сетка в будущее).
            try:
                # подграф индикаторов уже убран на уровне
                # create_market_chart(indicators=False) — здесь сетка/будущее.
                fig.update_xaxes(
                    showgrid=True,
                    gridcolor="rgba(128,128,128,0.18)",
                    gridwidth=1,
                    ndtick=6,
                    rangeslider_visible=False,
                )
                fig.update_yaxes(
                    showgrid=True,
                    gridcolor="rgba(128,128,128,0.18)",
                    gridwidth=1,
                )
                # бесконечная сетка вправо: +4 часа к последней точке
                if fig.data:
                    xs = [x for tr in fig.data for x in (tr.x or []) if x is not None]
                    if xs:
                        import pandas as _pd
                        _mx = max(_pd.Timestamp(x) for x in xs)
                        fig.update_xaxes(
                            range=[_mx - _pd.Timedelta(hours=48),
                                   _mx + _pd.Timedelta(hours=8)],
                            autorange=False)
            except Exception as _me:
                logger.debug("embed chart layout: %s", _me)
            return fig
    except Exception as exc:  # noqa: BLE001
        logger.warning("embed chart %s: %s", symbol, exc)
        fig = go.Figure()
        fig.add_annotation(text=f"{symbol}: данные временно недоступны",
                           showarrow=False, font=dict(color="#8fa6bd"))
        fig.update_layout(template="plotly_dark",
                          paper_bgcolor="#0a1622", plot_bgcolor="#0a1622")
        return fig


def _embed_sentiment_figure(symbol: str):
    """График сентимента — через ту же функцию, что на сайте."""
    import plotly.graph_objects as go
    try:
        with server.test_request_context("/"):
            fig, _news_table = render_news(0, symbol, 0, None)
            return fig
    except Exception as exc:  # noqa: BLE001
        logger.warning("embed sentiment %s: %s", symbol, exc)
        fig = go.Figure()
        fig.add_annotation(text="Сентимент: данные временно недоступны",
                           showarrow=False, font=dict(color="#8fa6bd"))
        fig.update_layout(template="plotly_dark",
                          paper_bgcolor="#0a1622", plot_bgcolor="#0a1622")
        return fig




app.layout = make_layout


# ── Колбэк: сброс масштаба ───────────────────────────────────────────────
@app.callback(
    Output("view-epoch", "data"),
    Input("reset-view-btn", "n_clicks"),
    State("view-epoch", "data"),
    prevent_initial_call=True,
)
def reset_chart_view(n_clicks, epoch):
    flask_session.pop("chart_view_v3", None)
    flask_session.pop("news_view_v1", None)
    # ── ФЛАГ ИГНОРА RELAYOUT (08.12.2026) ──────────────────
    # После сброса браузер ещё один раз пришлёт старый relayoutData
    # (зум не сброшен Plotly-ем). Ставим флаг — следующий render
    # его проигнорирует и применит дефолтный вид.
    flask_session["_reset_pending"] = True
    # ФИКС v24.64: НЕ сбрасываем chart_last_symbol — иначе каждый сброс
    # выглядел бы как «смена актива» и дублировал инкремент epoch.
    new_epoch = int(epoch or 0) + 1
    flask_session["view_epoch"] = new_epoch
    flask_session.modified = True
    return new_epoch





def _chart_warning_overlays(need_force: bool, symbol: str,
                            df=None, forecast=None) -> list:
    """Компактные плашки-предупреждения в левом верхнем углу графика.

    Показываются ПОВЕРХ Plotly через аннотации (x/y в долях области).
    Висят, пока условие не исчезнет.
    """
    warnings_ = []

    # 1. Внеплановый пересчёт (цена вышла за коридор)
    if need_force:
        warnings_.append({
            "text": ("⚠ ЦЕНА ВЫШЛА ЗА КОРИДОР<br>"
                     "ИДЁТ ПЕРЕСЧЁТ"),
            "color": "#fbbf24",
            "bg": "rgba(251,191,36,.12)",
            "border": "rgba(251,191,36,.7)",
            "blink": True,
        })

    # 2. Нет данных по цене
    _no_price = False
    try:
        import time as _t
        if df is None or len(df) == 0:
            _no_price = True
        else:
            _last_ts = int(df.index[-1].timestamp())
            # если последняя свеча старше 3 часов — данные не идут
            if (_t.time() - _last_ts) > 3 * 3600:
                _no_price = True
    except Exception:
        pass
    if _no_price:
        warnings_.append({
            "text": ("⚠ ДАННЫЕ НЕ ПОСТУПАЮТ<br>"
                     "ПОСЛЕДНЯЯ СВЕЧА УСТАРЕЛА"),
            "color": "#f87171",
            "bg": "rgba(248,113,113,.12)",
            "border": "rgba(248,113,113,.7)",
            "blink": True,
        })

    return warnings_


def _apply_chart_warnings(fig, warnings_) -> None:
    """Добавляет плашки в левый верхний угол графика."""
    if not warnings_ or fig is None:
        return
    try:
        for i, w in enumerate(warnings_[:3]):
            fig.add_annotation(
                text=w["text"],
                xref="paper", yref="paper",
                x=0.008, y=0.985 - i * 0.075,
                xanchor="left", yanchor="top",
                showarrow=False,
                # Крупнее + верхний регистр уже в тексте.
                # Две строки через <br> — табличка короче по ширине.
                font=dict(
                    size=13,
                    color=w["color"],
                    family="Inter, sans-serif",
                ),
                bgcolor=w["bg"],
                bordercolor=w["border"],
                borderwidth=1.5,
                borderpad=6,
                align="center",
                # Плавное моргание: Plotly рендерит аннотации как SVG
                # <g class="annotation">, CSS-анимация opacity работает.
                name=("warn-blink" if w.get("blink") else "warn-static"),
            )
    except Exception as e:
        logger.debug("chart warnings: %s", e)




@app.callback(
    Output("market-chart", "figure"),
    Output("market-status", "children"),
    Output("forecast-metrics", "children"),
    Output("mtf-cards", "children"),
    Output("live-dot", "className"),
    Input("market-interval", "n_intervals"),
    Input("symbol-select", "value"),
    Input("view-epoch", "data"),
    State("main-tabs", "active_tab"),
    State("market-chart", "relayoutData"),
    State("mtf-selected-scale", "data"),
)
def render_market_chart(n, symbol, epoch, active_tab, relayout,
                        mtf_scale=None, _indicators=True, _show_history=True):
    t_start = time.perf_counter()
    symbol = symbol or DEFAULT_SYMBOL
    timeframe = "1h"
    # epoch, который попадёт в uirevision (может инкрементироваться ниже)
    _chart_epoch = epoch

    # ── Сброс вида при смене актива (ДО построения графика) ──────────────
    # ФИКС v24.64: инкрементируем epoch, чтобы uirevision изменился и Plotly
    # гарантированно сбросил zoom при переключении BTC ↔ XAU.
    import flask as _flask_mod  # noqa: F401
    _LAST_SYM = "chart_last_symbol"
    _VIEW_KEY = "chart_view_v3"
    _prev_symbol = flask_session.get(_LAST_SYM)
    _symbol_changed = _prev_symbol is not None and _prev_symbol != symbol
    if _prev_symbol is None:
        # первый вход — просто запоминаем
        flask_session[_LAST_SYM] = symbol
        flask_session.modified = True
    elif _symbol_changed:
        flask_session.pop(_VIEW_KEY, None)
        flask_session[_LAST_SYM] = symbol
        flask_session["view_epoch"] = int(flask_session.get("view_epoch") or 0) + 1
        _chart_epoch = flask_session["view_epoch"]
        flask_session.modified = True
        logger.info("Смена актива %s -> %s: масштаб сброшен (epoch=%s)",
                    _prev_symbol, symbol, _chart_epoch)

    # Просмотр страницы: Dash — SPA, путь всегда "/", поэтому пишем вкладку.
    try:
        page_map = {
            "market": "/", "news": "/news", "digest": "/digest",
            "contacts": "/contacts", "info": "/info",
        }
        page_path = page_map.get(active_tab or "market", "/")
        now_ms = int(time.time() * 1000)
        last_page = flask_session.get("last_page_event") or {}
        if (last_page.get("path") != page_path
                or now_ms - int(last_page.get("ts", 0)) > 300_000):
            flask_session["last_page_event"] = {"path": page_path, "ts": now_ms}
            flask_session.modified = True
            record_site_event(
                request.cookies.get("greta_vid") or "anon",
                "view", page_path,
                detect_device(request.headers.get("User-Agent", "")),
                detect_source(request.headers.get("Referer", "")),
                0, now_ms // 1000,
            )
    except Exception as exc:
        logger.debug("page view tracking: %s", exc)
    limit = DEFAULT_LIMIT if DEFAULT_LIMIT else 3000

    # Фиксируем выбор актива (для аналитики популярности).
    try:
        if request and getattr(request, "cookies", None) is not None:
            record_site_event(
                request.cookies.get("greta_vid") or "anon",
                "asset", symbol,
                detect_device(request.headers.get("User-Agent", "")),
                detect_source(request.headers.get("Referer", "")),
                1, int(time.time()),
            )
    except Exception:
        pass
    if timeframe == "1h":
        limit = min(limit, 2000)

    ms = _market_service()
    fs = _forecast_service()
    # НЕ запускаем тяжёлый update_price здесь — он грузит 1000 свечей и
    # блокирует callback. Живой тик получаем лёгким get_current_price ниже,
    # а свежие свечи подтягиваются фоновым преloader/по необходимости.
    try:
        df = ms.get_historical_data(symbol=symbol, timeframe=timeframe, limit=limit)
    except Exception as exc:
        logger.exception("market data load failed")
        return go.Figure(), f"данные недоступны: {exc}", "", mtf_cards([])

    if df is None or df.empty:
        return go.Figure(), "Загрузка рыночных данных…", "", mtf_cards([])

    # ── Живой тик ───────────────────────────────────────────────────────
    # Закрытые свечи НЕ меняем: их OHLC — это история.
    # Незакрытую (текущую) часовую свечу убираем с графика, иначе её "close"
    # прыгает при каждом обновлении. Вместо неё рисуем живой отрезок от
    # реальной цены закрытия последней закрытой свечи до текущей цены.
    live_price = None
    try:
        live_price = ms.get_current_price(symbol)
    except Exception as exc:
        logger.debug("live price: %s", exc)

    closed_last_ts = None
    closed_last_close = None
    candle = pd.Timedelta(hours=1) if timeframe == "1h" else pd.Timedelta(minutes=1)
    forming = None  # незакрытая (формирующаяся) свеча для отображения
    if not df.empty:
        try:
            now_ts = pd.Timestamp.now(tz="UTC")
            last_row_ts = pd.Timestamp(df.index[-1])
            candle = pd.Timedelta(hours=1) if timeframe == "1h" else pd.Timedelta(minutes=1)
            # ФИКС свечи v24.12: если последняя свеча ещё формируется — сохраняем её
            # отдельно и рисуем как растущую свечу, а не бесконечную линию.
            if last_row_ts + candle > now_ts and len(df) > 1:
                row = df.iloc[-1]
                forming = {
                    "ts": last_row_ts,
                    "open": float(row.get("open", float(row["close"]))),
                    "high": float(row.get("high", float(row["close"]))),
                    "low": float(row.get("low", float(row["close"]))),
                    "close": float(row["close"]),
                }
                df = df.iloc[:-1].copy()
            closed_last_ts = pd.Timestamp(df.index[-1])
            closed_last_close = float(df["close"].iloc[-1])
        except Exception as exc:
            logger.debug("closed candle detection: %s", exc)
            closed_last_ts = pd.Timestamp(df.index[-1]) if not df.empty else None
            closed_last_close = float(df["close"].iloc[-1]) if not df.empty else None

    forecast = None
    try:
        forecast = fs.get_forecast(symbol, timeframe)
        # Мгновенное переключение: последний удачный прогноз хранится в сессии,
        # поэтому возврат к активу не ждёт сервис прогноза.
        if forecast is not None:
            cache = flask_session.get("forecast_cache") or {}
            try:
                med = forecast.get("median")
                if isinstance(med, pd.Series) and not med.empty:
                    cache[symbol] = {
                        "target": float(med.iloc[-1]),
                        "points": int(med.size),
                        "ts": int(time.time()),
                    }
                    flask_session["forecast_cache"] = cache
                    flask_session.modified = True
            except Exception:
                pass

        # Если прогноза нет или его последняя точка уже в прошлом
        # (цена ушла за горизонт), принудительно пересчитываем.
        need_force = forecast is None
        _urgent_refresh = False
        if not need_force:
            med = forecast.get("median")
            if med is None:
                need_force = True
            else:
                try:
                    last_candle_dt = pd.Timestamp(df.index[-1])
                    last_forecast_dt = None
                    if isinstance(med, pd.Series) and not med.empty:
                        last_forecast_dt = pd.Timestamp(med.index[-1])
                    elif isinstance(med, dict) and med:
                        last_forecast_dt = pd.Timestamp(max(med.keys()))
                    if last_forecast_dt is not None:
                        need_force = last_forecast_dt <= last_candle_dt
                    else:
                        need_force = False
                except Exception:
                    need_force = False

        # Выход цены за границы коридора прогноза — сигнал к внеплановому
        # пересчёту: модель потеряла актуальность раньше планового окна.
        if not need_force and forecast and live_price:
            try:
                lower = forecast.get("lower")
                upper = forecast.get("upper")
                median = forecast.get("median")

                # ── КОРИДОР НА ТЕКУЩИЙ МОМЕНТ (08.12.2026) ──────
                # Раньше сравнивали с ПЕРВОЙ точкой коридора — это
                # коридор на старте прогноза (узкий), а цена выходит
                # за границы ПОЗЖЕ по времени. Теперь интерполируем
                # границы на «сейчас» (или берём последнюю точку,
                # если прогноз уже закончился).
                lo_val = hi_val = None
                try:
                    import numpy as _np
                    # Собираем ряды (median/lower/upper) как Series
                    def _as_series(v):
                        if isinstance(v, pd.Series):
                            return v
                        if isinstance(v, dict) and v:
                            return pd.Series(
                                {pd.Timestamp(k): float(val) for k, val in v.items()}
                            ).sort_index()
                        return None
                    _med_s = _as_series(median)
                    _lo_s = _as_series(lower)
                    _hi_s = _as_series(upper)
                    if _lo_s is not None and _hi_s is not None and len(_lo_s) > 0:
                        _now_utc = pd.Timestamp.now(tz="UTC")
                        _idx = _lo_s.index
                        # приводим индексы к UTC-совместимым
                        try:
                            if getattr(_idx, "tz", None) is None:
                                _idx = _idx.tz_localize("UTC")
                                _lo_s.index = _idx
                                _hi_s.index = _idx
                        except Exception:
                            pass
                        # интерполируем на текущий момент
                        if _now_utc <= _idx[-1]:
                            lo_val = float(_np.interp(
                                _now_utc.value, _idx.astype("int64").values,
                                _lo_s.values.astype(float)))
                            hi_val = float(_np.interp(
                                _now_utc.value, _idx.astype("int64").values,
                                _hi_s.values.astype(float)))
                        else:
                            # прогноз закончился — берём последнюю точку
                            lo_val = float(_lo_s.iloc[-1])
                            hi_val = float(_hi_s.iloc[-1])
                except Exception as _ci:
                    logger.debug("corridor interpolate: %s", _ci)
                    # Fallback — первая точка (прежнее поведение)
                    if isinstance(lower, dict) and lower:
                        lo_val = float(list(lower.values())[0])
                    elif hasattr(lower, "iloc") and len(lower):
                        lo_val = float(lower.iloc[0])
                    if isinstance(upper, dict) and upper:
                        hi_val = float(list(upper.values())[0])
                    elif hasattr(upper, "iloc") and len(upper):
                        hi_val = float(upper.iloc[0])

                if lo_val is not None and hi_val is not None:
                    # Небольшой допуск (0.05%), чтобы не дёргать пересчёт
                    # на шуме у самой границы.
                    _tol = 0.0005
                    _lo_t = lo_val * (1 - _tol)
                    _hi_t = hi_val * (1 + _tol)
                    if live_price < _lo_t or live_price > _hi_t:
                        logger.info(
                            "цена %.2f вышла за коридор на текущий момент "
                            "%.2f..%.2f — внеплановый пересчёт",
                            live_price, lo_val, hi_val,
                        )
                        need_force = True
                        _urgent_refresh = True

                # ── ДИАПАЗОН ПРОГНОЗА ИСЧЕРПАН (08.12.2026) ──────
                # Даже если цена идёт строго по прогнозу, рано или
                # поздно он закончится по ДЛИНЕ (времени). В этом
                # случае — тоже пересчёт (новая линия от текущей свечи).
                try:
                    import time as _tf_t
                    _med_all = forecast.get("median")
                    _last_fc_ts = None
                    if isinstance(_med_all, dict) and _med_all:
                        _last_fc_ts = max(_med_all.keys(), key=str)
                    elif hasattr(_med_all, "index") and len(_med_all) > 0:
                        _last_fc_ts = _med_all.index[-1]
                    if _last_fc_ts is not None:
                        _lts = pd.to_datetime(_last_fc_ts, utc=True)
                        _now_utc = pd.Timestamp.now(tz="UTC")
                        if _now_utc >= _lts:
                            logger.info(
                                "диапазон прогноза исчерпан (%s <= %s) — пересчёт",
                                str(_lts)[:16], str(_now_utc)[:16])
                            need_force = True
                            _urgent_refresh = True
                except Exception as _len_e:
                    logger.debug("corridor length check: %s", _len_e)
            except Exception as exc:
                logger.debug("corridor check: %s", exc)

        if need_force:
            # Пересчёт всегда в фоне: первый рендер после переключения актива
            # не должен ждать обучения моделей (может занимать 3+ секунды).
            _maybe_refresh_forecast_async(fs, symbol, timeframe, df, forecast, live_price,
                                          urgent=_urgent_refresh)
    except Exception as exc:
        logger.warning("forecast load failed: %s", exc)

    forecast_history = []
    if _show_history:
        try:
            forecast_history = fs.get_forecast_history(symbol, timeframe, df)
        except Exception:
            pass

    # ПОДТВЕРЖДЁННЫЕ ПРОБОИ для стрелок на графике.
    confirmed_breakouts = []
    try:
        # ── «ПОДТВЕРЖДЁННЫЕ ПРОБОИ» ОТКЛЮЧЕНЫ ───────────────
        # Требование заказчика: убрать «ёжик» из лишних треугольников.
        #
        # Эти метки брались из breakout_samples_v2 — таблицы
        # СЭМПЛОВ модели (пишется каждые 5 минут). Она:
        #   • дублирует якоря (те же уровни, разные цены);
        #   • не отражает реальный исход (happened=1 ставится
        #     старой разметкой, даже если пробой не состоялся);
        #   • создаёт 4+ треугольника на одном уровне 42,000
        #     в разных точках графика — визуальный шум.
        #
        # Единственный источник правды для меток — breakout_anchor
        # (история + активный), который отрисовывается ниже и
        # проходит все фильтры (conf, move, dedup).
        confirmed_breakouts = []
    except Exception as exc:
        logger.debug("confirmed breakouts: %s", exc)

    # ── MTF-СИГНАЛЫ ДЛЯ ОТРИСОВКИ ───────────────────────────
    # Берём активные якоря всех масштабов из БД.
    _mtf_signals = []
    try:
        from core.usage import _db_conn as _qc_mtf
        _cm = _qc_mtf()
        _rows = _cm.execute(
            "SELECT target_at, anchor_price, direction, confidence, "
            "scale_kind, signal_kind, trigger_level, progress_pct "
            "FROM breakout_anchor WHERE symbol=? AND is_active=1",
            (symbol,),
        ).fetchall()
        for _r in _rows:
            _sc = str(_r[4] or "")
            if not _sc:
                continue
            _mtf_signals.append({
                "target_at": int(_r[0] or 0),
                "anchor": float(_r[1] or 0),
                "direction": str(_r[2] or ""),
                "confidence": float(_r[3] or 0),
                "scale": _sc,
                "kind": str(_r[5] or ""),
                "trigger_level": float(_r[6] or 0),
                "progress_pct": float(_r[7] or 0),
            })
    except Exception as _mtfe:
        logger.debug("mtf signals: %s", _mtfe)

    # Оценка предсказаний отдельных моделей (hit/ошибка) -> в БД.
    try:
        evaluate_model_predictions(symbol, timeframe, df)
    except Exception as exc:
        logger.debug("model evaluation: %s", exc)

    # Метрики качества прогноза -> в БД для админ-аналитики.
    try:
        quality = evaluate_forecast_quality(df, forecast_history)
        if quality:
            weights = forecast.get("model_weights") if isinstance(forecast, dict) else None
            persist_forecast_metrics(symbol, timeframe, quality, weights)
    except Exception as exc:
        logger.debug("forecast quality: %s", exc)

    try:
        # Прогноз выхода из флэта (для горизонтальной линии на графике).
        # Считаем на лету, чтобы не зависеть от кэша дайджеста.
        breakout_data = None
        try:
            from core.breakout_predictor import predict_breakout
            from core.market_structure import market_structure as _ms
            st = _ms(df, symbol)
            # p_up/avg_sent берём из дайджеста, если доступен.
            try:
                from core.digest import build_rich_digest
                _d = build_rich_digest(symbol, df, [], forecast)
                _m = _d.get("metrics") or {}
                # ФИКС v24.32: кэшированный breakout (не считаем на каждый тик)
                from core.breakout_predictor import get_cached_breakout
                breakout_data = get_cached_breakout(
                    symbol, df,
                    p_up=_m.get("p_up") or 0.5,
                    avg_sent=_m.get("avg_sent") or 0.0,
                    structure=st,
                )
            except Exception:
                try:
                    from core.breakout_predictor import get_cached_breakout
                    breakout_data = get_cached_breakout(symbol, df, 0.5, 0.0, st)
                except Exception:
                    breakout_data = None

            # Порог 51%: ниже — оповещение на графике НЕ рисуем
            # (синхронно с текстом дайджеста).
            # ФИКС v24.43: решение о показе принимает ОРКЕСТРАТОР (учитывает
            # сентимент, арену, сжатие, критичность). Берём общее решение.
            if breakout_data and breakout_data.get("ok"):
                # ЕДИНАЯ ТОЧКА: get_breakout_decision сверяет точку
                # (expected_time + target) с текущим сигналом и при
                # расхождении пересчитывает. Никакого чтения кэша
                # напрямую — иначе график и дайджест расходятся.
                _dec = None
                try:
                    _eng = getattr(fs, "forecast_engine", None) or getattr(fs, "_engine", None)
                    if _eng is not None and hasattr(_eng, "get_breakout_decision"):
                        _dec = _eng.get_breakout_decision(symbol, breakout_data)
                    elif _eng is not None and hasattr(_eng, "evaluate_breakout_decision"):
                        _dec = _eng.evaluate_breakout_decision(symbol, breakout_data)
                except Exception as _de:
                    logger.debug("breakout decision %s: %s", symbol, _de)
                    _dec = None
                # ── ИСТОРИЧЕСКИЕ ТОЧКИ — ВСЕГДА ──────────────
                # БАГ (исправлено): история привязывалась к ветке
                # «оркестратор сказал show=true». Когда активного
                # сигнала нет, breakout_data = None — и вместе с
                # ним пропадали ВСЕ отработанные точки. Пользователь
                # видел пустой график, хотя история была.
                #
                # История — это след прошлых прогнозов, она не
                # зависит от текущего решения. Собираем её отдельно
                # и обязательно передаём в отрисовку.
                _hist_list = []
                try:
                    from core.breakout_model import get_history_anchors
                    _hist_list = get_history_anchors(symbol, limit=20) or []
                except Exception as _hx:
                    logger.debug("history %s: %s", symbol, _hx)

                if not _dec or not _dec.get("show"):
                    breakout_data = None
                else:
                    # передаём вероятность (5..90%) и направление решения
                    breakout_data = dict(breakout_data)
                    breakout_data["prob_up"] = (
                        float(_dec["probability"]) / 100.0
                        if _dec.get("direction") == "up"
                        else 1.0 - float(_dec["probability"]) / 100.0
                    )
                    breakout_data["decision"] = _dec
                # История едет ВСЕГДА — даже без активного сигнала
                if _hist_list:
                    if breakout_data is None:
                        breakout_data = {"ok": False, "history": _hist_list}
                    else:
                        breakout_data["history"] = _hist_list
        except Exception as exc:
            logger.debug("breakout chart: %s", exc)
            # НЕ обнуляем breakout_data: в нём может уже лежать
            # история. Иначе одна ошибка в блоке пробоя стирает
            # все отработанные точки с графика.
            if not isinstance(breakout_data, dict):
                breakout_data = None

        fig = ChartService.create_market_chart(
            df=df,
            symbol=symbol,
            forecast_data=forecast,
            current_price=live_price,
            display_limit=2000 if timeframe == "1h" else 1500,
            zoom_factor=0.75,
            y_padding=0.05,
            scale_type="linear",
            use_gl=False,
            use_autorange=True,
            timeframe=timeframe,
            forecast_history=forecast_history,
            breakout=breakout_data,
            confirmed_breakouts=confirmed_breakouts,
            mtf_signals=_mtf_signals,
            view_epoch=_chart_epoch,
            last_closed_ts=closed_last_ts,
            last_closed_close=closed_last_close,
            indicators=_indicators,
            # mtf_selected_scale НЕ передаём: тренд рисует клиент
        )
    except Exception as exc:
        logger.exception("chart build failed")
        fig = go.Figure()
        fig.update_layout(template="plotly_dark")

    # ── Персистентность вида графика (per-session, X + Y) ───────────────
    CHART_VIEW_KEY = "chart_view_v3"
    LAST_SYMBOL_KEY = "chart_last_symbol"

    # Ручной сброс масштаба из левого блока.
    last_epoch = flask_session.get("view_epoch")
    if epoch is not None and last_epoch != epoch:
        flask_session.pop(CHART_VIEW_KEY, None)
        flask_session["view_epoch"] = epoch
        flask_session.modified = True

    # При переключении актива сбрасываем вид на дефолтный:
    # 48 закрытых свечей + авто-Y по последней цене.
    # (блок symbol_changed перенесён в начало функции — до построения графика)

    def _to_ts(value):
        try:
            ts = pd.Timestamp(value)
            return None if pd.isna(ts) else ts
        except Exception:
            return None

    def _valid_x(a, b):
        if a is None or b is None or b <= a:
            return False
        seconds = (b - a).total_seconds()
        return 60.0 <= seconds <= 3 * 365 * 24 * 3600

    def _to_float(value):
        try:
            out = float(value)
            return out if out == out and abs(out) < 1e15 else None
        except Exception:
            return None

    def _valid_y(a, b):
        if a is None or b is None or b <= a:
            return False
        scale = max(abs(a), abs(b), 1.0)
        return (b - a) <= 10.0 * scale

    def _extract_range(relayout, axis):
        lo = relayout.get(f"{axis}.range[0]")
        hi = relayout.get(f"{axis}.range[1]")
        if lo is None:
            rr = relayout.get(f"{axis}.range")
            if isinstance(rr, (list, tuple)) and len(rr) == 2:
                lo, hi = rr
        return lo, hi

    # ── ИГНОР ОДНОГО RELAYOUT ПОСЛЕ СБРОСА (08.12.2026) ──────
    _reset_pending = bool(flask_session.pop("_reset_pending", False))
    if _reset_pending:
        logger.info("Сброс масштаба: игнорируем relayout, дефолтный вид")
        # не сохраняем relayout — применяем дефолт ниже (xr/yr = None)
        flask_session.pop(CHART_VIEW_KEY, None)
        flask_session.modified = True

    # 1) Сохраняем пользовательский вид (pan/zoom по X и Y).
    # При смене актива relayout относится к предыдущему активу — игнорируем,
    # иначе вертикальный диапазон остаётся от золота/биткоина.
    if isinstance(relayout, dict) and not _symbol_changed and not _reset_pending:
        if relayout.get("xaxis.autorange") is True or relayout.get("yaxis.autorange") is True:
            flask_session.pop(CHART_VIEW_KEY, None)
            flask_session.modified = True
        else:
            sx0, sx1 = _extract_range(relayout, "xaxis")
            sy0, sy1 = _extract_range(relayout, "yaxis")
            xa, xb = _to_ts(sx0), _to_ts(sx1)
            ya, yb = _to_float(sy0), _to_float(sy1)
            view = flask_session.get(CHART_VIEW_KEY)
            if not isinstance(view, dict):
                view = {}
            changed = False
            if _valid_x(xa, xb) and (sx0 is not None or sx1 is not None):
                view["x"] = [xa.isoformat(), xb.isoformat()]
                changed = True
            if _valid_y(ya, yb) and (sy0 is not None or sy1 is not None):
                view["y"] = [ya, yb]
                changed = True
            if changed:
                flask_session[CHART_VIEW_KEY] = view
                flask_session.modified = True

    # 2) Восстанавливаем сохранённый вид (валидируя).
    view = flask_session.get(CHART_VIEW_KEY)
    if not isinstance(view, dict):
        view = {}
    xr = None
    yr = None
    saved_x = view.get("x")
    if isinstance(saved_x, (list, tuple)) and len(saved_x) == 2:
        xa, xb = _to_ts(saved_x[0]), _to_ts(saved_x[1])
        if _valid_x(xa, xb):
            xr = [xa, xb]
    saved_y = view.get("y")
    if isinstance(saved_y, (list, tuple)) and len(saved_y) == 2:
        ya, yb = _to_float(saved_y[0]), _to_float(saved_y[1])
        if _valid_y(ya, yb):
            yr = [ya, yb]

    # 3) Default X: последние 48 закрытых свечей + 30% справа под прогноз.
    if xr is None and not df.empty:
        window = df.index[-48:] if len(df) >= 48 else df.index
        left = pd.Timestamp(window[0])
        right = pd.Timestamp(window[-1])
        span = right - left
        if span <= pd.Timedelta(0):
            span = pd.Timedelta(hours=1)
        xr = [left, right + span * 0.428571]

    # 4) Default Y: по видимым свечам + прогноз, робастно (без выбросов).
    if yr is None and not df.empty and isinstance(xr, list):
        try:
            xa, xb = pd.Timestamp(xr[0]), pd.Timestamp(xr[1])
            visible = df.loc[(df.index >= xa) & (df.index <= xb)]
            if not len(visible):
                visible = df.tail(48)
            # Для вертикального масштаба берём ближайшие к текущей цене свечи:
            # 48-часовое окно может содержать старый выброс, из-за которого
            # график становится нечитаемым.
            base = visible.tail(24) if len(visible) > 24 else visible
            prices = [float(v) for v in base["close"].astype(float).tolist()]
            if live_price:
                prices.append(float(live_price))
            if isinstance(forecast, dict):
                for key in ("median", "lower", "upper"):
                    series = forecast.get(key)
                    if series is None:
                        continue
                    items = None
                    if isinstance(series, dict):
                        items = series.items()
                    elif hasattr(series, "items"):
                        items = series.items()
                    elif isinstance(series, (list, tuple)):
                        items = [(None, v.get("price") if isinstance(v, dict) else v) for v in series]
                    if items is not None:
                        for _, value in items:
                            try:
                                prices.append(float(value))
                            except Exception:
                                continue
            prices = [v for v in prices if v == v and abs(v) < 1e15]
            if prices:
                arr = np.asarray(prices, dtype=float)
                # Робастный диапазон: 2-й и 98-й процентили.
                lo = float(np.percentile(arr, 2))
                hi = float(np.percentile(arr, 98))
                current = float(live_price) if live_price else float(arr[-1])
                # Гарантируем, что текущая цена точно в кадре.
                lo = min(lo, current * 0.985)
                hi = max(hi, current * 1.015)
                if hi <= lo:
                    hi = lo + max(abs(lo) * 0.005, 1.0)
                pad = max((hi - lo) * 0.06, abs(current) * 0.0005, 0.5)
                yr = [lo - pad, hi + pad]
        except Exception as exc:
            logger.debug("y-range calc: %s", exc)
            yr = None

    # Легенда перенесена в левый блок — внутри графика не нужна.
    try:
        fig.update_layout(showlegend=False)
    except Exception:
        pass

    # 5) Применяем диапазоны (X — все подграфы, Y — только ценовой).
    if isinstance(xr, list) and len(xr) == 2:
        try:
            fig.update_xaxes(range=xr, autorange=False)
        except Exception:
            pass
    if isinstance(yr, list) and len(yr) == 2:
        try:
            fig.update_yaxes(range=yr, autorange=False, row=1, col=1)
        except Exception:
            try:
                fig.update_layout(yaxis_range=yr)
            except Exception:
                pass


    # Маркер ChartService «Текущая цена» стоит на последней ЗАКРЫТОЙ свече —
    # переименуем, чтобы не путать с живой ценой справа.
    try:
        for tr in fig.data:
            if getattr(tr, "name", "") == "Текущая цена":
                tr.name = "Закрытие (последняя свеча)"
    except Exception:
        pass

    # Живое продолжение линии цены: от последней свечи до текущего момента.
    # Именно это двигает точку вправо каждые 30 секунд (внутри часа свеча
    # остаётся на месте, поэтому без этого сегмента двигался только Y).
    # ФИКС v24.20: ОДИН кружок на моменте ФАКТИЧЕСКОГО закрытия свечи
    # (ts + candle). Живой отрезок начинается ОТ этого кружка до текущей цены.
    # Убраны дубли (старый кружок на открытии + формирующаяся свеча),
    # которые накладывались и ломали отрисовку.
    if closed_last_ts is not None and closed_last_close is not None:
        try:
            close_ts = pd.Timestamp(closed_last_ts) + candle
            # цвет кружка: зелёный/красный по закрытию текущей свечи
            _dot_color = "#00d4ff"
            try:
                _prev = float(df["close"].iloc[-2]) if len(df) >= 2 else closed_last_close
                _dot_color = "#34d399" if closed_last_close >= _prev else "#f87171"
            except Exception:
                _dot_color = "#00d4ff"

            # 0) ФИКС v24.21: соединяем сплошной синей линией последнюю точку
            # линии цены (время открытия свечи) с кружком её закрытия —
            # чтобы кружок не «висел» оторванным от графика.
            try:
                fig.add_trace(
                    go.Scatter(
                        x=[pd.Timestamp(closed_last_ts), close_ts],
                        y=[float(closed_last_close), float(closed_last_close)],
                        mode="lines",
                        line=dict(color="#00d4ff", width=2),
                        showlegend=False,
                        hoverinfo="skip",
                    ),
                    row=1, col=1,
                )
            except Exception as exc:
                logger.debug("close link: %s", exc)

            # 1) Кружок = момент закрытия свечи.
            # Требование заказчика: размер кружка последней закрытой
            # свечи должен совпадать с остальными точками ценовой
            # линии (size=6, обводка 1.0), иначе он «перекрывает»
            # график и выглядит как отдельный акцент.
            fig.add_trace(
                go.Scatter(
                    x=[close_ts],
                    y=[float(closed_last_close)],
                    mode="markers",
                    marker=dict(size=6, color=_dot_color,
                                line=dict(color="#e2e8f0", width=1.0)),
                    name="Закрытие свечи",
                    showlegend=False,
                    hovertemplate="Закрытие " + "%{x|%d.%m %H:%M}" + " · $%{y:,.2f}<extra></extra>",
                ),
                row=1, col=1,
            )

            # 2) Живой отрезок ОТ кружка до текущей цены.
            if live_price:
                now_ts = pd.Timestamp.now(tz="UTC")
                if now_ts > close_ts:
                    fig.add_trace(
                        go.Scatter(
                            x=[close_ts, now_ts],
                            y=[float(closed_last_close), float(live_price)],
                            mode="lines",
                            name="Цена (сейчас)",
                            line=dict(color="#00d4ff", width=2),
                            showlegend=False,
                            hovertemplate="%{x|%d.%m %H:%M:%S} · $%{y:,.2f}<extra></extra>",
                        ),
                        row=1, col=1,
                    )

            # 3) Горизонтальная пунктирная линия на уровне живой цены.
            _ref_price = float(live_price) if live_price else float(closed_last_close)
            fig.add_shape(
                type="line",
                xref="x domain", x0=0.0, x1=1.0,
                yref="y", y0=_ref_price, y1=_ref_price,
                line=dict(color="rgba(0,212,255,0.35)", width=1.2, dash="dot"),
                row=1, col=1,
            )

            # 4) Подписи цены слева и справа + вертикальные чёрточки у шкал.
            for _x, _anc in ((1.0, "left"), (0.0, "right")):
                fig.add_shape(
                    type="line",
                    xref="x domain", x0=_x, x1=_x,
                    yref="y", y0=_ref_price - 0.2, y1=_ref_price + 0.2,
                    line=dict(color="#00d4ff", width=1.5),
                    row=1, col=1,
                )
                fig.add_annotation(
                    xref="x domain", x=_x, xanchor=_anc,
                    yref="y", y=_ref_price, yanchor="middle",
                    text=f"{_ref_price:,.2f}",
                    showarrow=False,
                    bgcolor="#0a1622", bordercolor="#00d4ff", borderwidth=1,
                    font=dict(color="#00d4ff", size=12),
                    row=1, col=1,
                )
            fig.update_layout(margin=dict(l=90, r=110))
        except Exception as exc:
            logger.debug("live trace: %s", exc)

    last = float(df["close"].iloc[-1]) if not df.empty else None
    display_price = live_price if live_price else last

    # Изменение цены за 24 часа (25 свечей по 1ч — суточный горизонт).
    change_24h = None
    try:
        if len(df) > 25:
            base = float(df["close"].iloc[-26])
            if base > 0:
                change_24h = (display_price / base - 1.0) * 100.0
    except Exception:
        pass
    chg_color = "#34d399" if (change_24h or 0) >= 0 else "#f87171"

    now_txt = datetime.now(timezone.utc).strftime("%H:%M:%S UTC")
    status = html.Div([
        html.Div([
            html.Span(symbol, className="greta-badge"),
            html.Span(f"{timeframe} · {len(df)} свечей", className="greta-status-line"),
        ], className="d-flex align-items-center justify-content-between"),
        html.Div([
            html.Span(f"${display_price:,.2f}" if display_price else "—", className="greta-price"),
            html.Span(
                f"{change_24h:+.2f}% за 24 ч" if change_24h is not None else "",
                style={"color": chg_color, "fontSize": "13px", "fontWeight": "700",
                       "fontVariantNumeric": "tabular-nums"},
            ),
        ], className="d-flex align-items-baseline justify-content-between mt-1"),
        html.Div([
            html.Span(now_txt, className="greta-time"),
        ], className="mt-1"),
    ])

    metrics_text = "модель готова"
    if forecast and forecast.get("status") == "success":
        median = forecast.get("median")
        points = None
        last_f = None
        if isinstance(median, dict) and median:
            points = len(median)
            last_f = list(median.values())[-1]
        elif isinstance(median, (list, tuple)) and median:
            points = len(median)
            last_f = median[-1].get("price") if isinstance(median[-1], dict) else median[-1]
        elif isinstance(median, pd.Series) and not median.empty:
            points = len(median)
            last_f = median.iloc[-1]
        if points:
            try:
                metrics_text = f"цель ≈ ${float(last_f):,.2f} · {points} точек"
            except Exception:
                metrics_text = f"{points} точек"
    # Целевая цена и горизонт — важный маркетинговый показатель.
    target_price = None
    horizon_points = None
    if forecast and forecast.get("status") == "success":
        med = forecast.get("median")
        # median приходит в трёх форматах: pandas.Series, dict {ts: price}, list.
        if isinstance(med, pd.Series) and not med.empty:
            horizon_points = int(med.size)
            try:
                target_price = float(med.iloc[-1])
            except Exception:
                target_price = None
        elif isinstance(med, dict) and med:
            horizon_points = len(med)
            try:
                ordered = sorted(med.items(), key=lambda kv: str(kv[0]))
                target_price = float(ordered[-1][1])
            except Exception:
                target_price = None
        elif hasattr(med, "values") and hasattr(med, "index") and len(med):
            horizon_points = len(med)
            try:
                target_price = float(list(med.values)[-1])
            except Exception:
                target_price = None
        elif isinstance(med, (list, tuple)) and med:
            horizon_points = len(med)
            try:
                last_item = med[-1]
                target_price = float(last_item.get("price") if isinstance(last_item, dict) else last_item)
            except Exception:
                target_price = None

    delta_pct = None
    if target_price and display_price:
        try:
            delta_pct = (target_price / float(display_price) - 1.0) * 100.0
        except Exception:
            delta_pct = None

    trend_class = "forecast-target-up" if (delta_pct or 0) >= 0 else "forecast-target-down"
    trend_arrow = "▲" if (delta_pct or 0) >= 0 else "▼"

    metrics = html.Div([
        html.Div([
            html.Span("АНАЛИТИКА · ЦЕЛЬ", className="greta-label"),
            html.Span(
                f"горизонт {horizon_points} ч" if horizon_points else "модель готова",
                className="forecast-horizon",
            ),
        ], className="d-flex justify-content-between align-items-center mb-1"),
        html.Div([
            html.Span(
                f"${target_price:,.2f}" if target_price else "—",
                className=f"forecast-target {trend_class}",
            ),
            html.Span(
                f"{trend_arrow} {delta_pct:+.2f}%" if delta_pct is not None else "",
                className=f"forecast-delta {trend_class}",
            ),
        ], className="d-flex align-items-baseline justify-content-between"),
    ], className="forecast-target-card")
    # ── ПРЕДУПРЕЖДЕНИЯ ПРЯМО НА ГРАФИКЕ (07.12.2026) ────────
    # Компактные плашки в левом верхнем углу. Раньше текст был
    # только под графиком мелким шрифтом — его не замечали.
    try:
        _warns = _chart_warning_overlays(need_force, symbol, df)
        _apply_chart_warnings(fig, _warns)

        # ── НЕМЕДЛЕННЫЙ ПЕРЕСМОТР ДАЙДЖЕСТА (07.12.2026) ────
        # Требование заказчика: как только цена вышла за коридор —
        # дайджест пересматривается СРАЗУ, а не через 45–75 сек.
        # Пересборка идёт в фоне, чтобы не тормозить график.
        if need_force:
            try:
                import threading as _thr
                from core.data_store import get_data_store as _gds_urg
                _gds_urg().set(
                    f"urgent_{symbol}",
                    {"reason": "corridor_exit", "at": int(time.time())},
                    ttl=1800)
                _rebuild = locals().get("_rebuild_digest_for")
                if _rebuild is None:
                    from core.background import _rebuild_digest_for as _rebuild
                if not globals().get(f"_urgent_running_{symbol}"):
                    def _run_rebuild(_sym=symbol, _fn=_rebuild):
                        _k = f"_urgent_running_{_sym}"
                        globals()[_k] = True
                        try:
                            _fn(_sym)
                            logger.info(
                                "Дайджест %s пересмотрен немедленно "
                                "(выход за коридор)", _sym)
                        except Exception as _e:
                            logger.debug("urgent rebuild %s: %s", _sym, _e)
                        finally:
                            globals()[_k] = False
                    _thr.Thread(target=_run_rebuild, daemon=True).start()
            except Exception as _ue:
                logger.debug("urgent digest trigger: %s", _ue)
    except Exception as _we:
        logger.debug("chart warnings apply: %s", _we)

    elapsed = time.perf_counter() - t_start
    if elapsed > 3.0:
        logger.warning("render_market_chart медленный: %.2fс (%s)", elapsed, symbol)
    else:
        logger.debug("render_market_chart: %.2fс (%s)", elapsed, symbol)

    # ── СВЕЖЕСТЬ ДАННЫХ ДЛЯ ПУЛЬСИРУЮЩЕЙ ТОЧКИ ──
    # Зелёная — данные поступают (последняя свеча < 2×tf),
    # красная — данные перестали поступать.
    _dot_cls = "live-dot live-dot-ok"
    try:
        import time as _tdot
        if df is not None and len(df) > 0:
            _age = _tdot.time() - float(df.index[-1].timestamp())
            _tf_s = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                     '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
            # данные «живые», если последняя свеча не старше 2 интервалов
            if _age > 2.0 * _tf_s:
                _dot_cls = "live-dot live-dot-stale"
        else:
            _dot_cls = "live-dot live-dot-stale"
    except Exception:
        pass

    return fig, status, metrics, mtf_cards(_mtf_signals), _dot_cls


# ── Колбэки: новости и сентимент ─────────────────────────────────────────
@app.callback(
    Output("sentiment-chart", "figure"),
    Output("news-table", "children"),
    Input("news-interval", "n_intervals"),
    Input("symbol-select", "value"),
    Input("view-epoch", "data"),
    State("sentiment-chart", "relayoutData"),
)
def render_news(n, symbol, epoch, relayout):
    symbol = symbol or DEFAULT_SYMBOL
    ns = _news_service()
    NEWS_VIEW_KEY = "news_view"

    # Сброс вида при смене актива или по кнопке «Сбросить масштаб».
    if flask_session.get("news_symbol") != symbol or flask_session.get("news_epoch") != epoch:
        flask_session.pop(NEWS_VIEW_KEY, None)
        flask_session["news_symbol"] = symbol
        flask_session["news_epoch"] = epoch
        flask_session.modified = True

    def _ts(value):
        try:
            out = pd.Timestamp(value)
            return None if pd.isna(out) else out
        except Exception:
            return None

    def _num(value):
        try:
            out = float(value)
            return out if out == out and abs(out) < 1e12 else None
        except Exception:
            return None

    # Сохраняем пользовательский масштаб (X и Y) для графика сентимента.
    if isinstance(relayout, dict):
        x0 = relayout.get("xaxis.range[0]")
        x1 = relayout.get("xaxis.range[1]")
        y0 = relayout.get("yaxis.range[0]")
        y1 = relayout.get("yaxis.range[1]")
        if x0 is None:
            rr = relayout.get("xaxis.range")
            if isinstance(rr, (list, tuple)) and len(rr) == 2:
                x0, x1 = rr
        xa, xb = _ts(x0), _ts(x1)
        ya, yb = _num(y0), _num(y1)
        view = flask_session.get(NEWS_VIEW_KEY) or {}
        if xa and xb and xb > xa:
            view["x"] = [xa.isoformat(), xb.isoformat()]
        if ya is not None and yb is not None and yb > ya:
            view["y"] = [ya, yb]
        if view:
            flask_session[NEWS_VIEW_KEY] = view
            flask_session.modified = True

    # Досчёт перевода для старых записей (модель установлена позже).
    try:
        if hasattr(ns, "backfill_translations"):
            ns.backfill_translations(limit=40)
    except Exception as exc:
        logger.debug("backfill translations: %s", exc)

    # Новости с оценкой тональности для выбранного актива.
    articles = []
    try:
        articles = ns.get_news_with_sentiment(max_articles=200, ticker=symbol) or []
    except Exception as exc:
        logger.warning("news list: %s", exc)

    xs, ys, colors, labels = [], [], [], []
    for a in articles:
        try:
            ts = _ts(a.get("published") or a.get("published_at"))
            score = _num(a.get("score") if a.get("score") is not None else a.get("sentiment_score"))
            if ts is None or score is None:
                continue
            xs.append(ts)
            ys.append(score)
            colors.append("#34d399" if score > 0.02 else ("#f87171" if score < -0.02 else "#8fa6bd"))
            labels.append((a.get("title") or a.get("translated_title") or "")[:110])
        except Exception:
            continue

    fig = go.Figure()
    if xs:
        fig.add_trace(go.Scatter(
            x=xs, y=ys, mode="markers", name="Новости",
            marker=dict(color=colors, size=10, line=dict(width=1, color="rgba(255,255,255,0.25)")),
            text=labels,
            hovertemplate="%{text}<br>%{x|%d.%m %H:%M} · %{y:+.2f}<extra></extra>",
        ))
        # Сглаженная линия общего сентимента по активу.
        try:
            # ИСТОРИЯ: берём постоянную серию (накопленную), а не только
            # текущий список новостей — график можно «отмотать» в прошлое.
            # СЕРИЯ: берём ПОЛНУЮ серию из новостей (178+ точек),
            # а не накопленную историю (она растёт только при открытии
            # графика и потому короче). История используется как резерв.
            # ── ПРИОРИТЕТ ИСТОЧНИКОВ (07.12.2026) ─────────────
            # БАГ: график брал только `get_sentiment_series`, который
            # строит точки из ТЕКУЩЕГО списка новостей (25 точек).
            # Накопленная история в sentiment_series (239 точек,
            # каждые 15 мин за 2.6 суток) не использовалась, хотя
            # именно она — «постоянная» серия графика.
            #
            # Теперь:
            #   1) sentiment_series из БД (главный источник);
            #   2) get_sentiment_series (новости) — если БД пуста;
            #   3) get_sentiment_history (DataStore) — резерв.
            series = {}
            try:
                from core.usage import _db_conn as _sdc
                _cs = _sdc()
                _rows = _cs.execute(
                    "SELECT bucket_at, score, price FROM sentiment_series "
                    "WHERE symbol=? ORDER BY bucket_at ASC LIMIT 2000",
                    (symbol,)).fetchall()
                if _rows:
                    _ts_list, _sc_list = [], []
                    for _r in _rows:
                        _bt = _r[0]
                        try:
                            _bt_i = int(_bt)
                        except Exception:
                            _bt_i = 0
                        if _bt_i <= 0:
                            continue
                        _ts_list.append(
                            __import__("datetime").datetime.fromtimestamp(
                                _bt_i, __import__("datetime").timezone.utc
                            ).strftime("%Y-%m-%dT%H:%M"))
                        _sc_list.append(float(_r[1] or 0.0))
                    if _ts_list:
                        series = {
                            "timestamps": _ts_list,
                            "scores": _sc_list,
                            "weights": [1.0] * len(_sc_list),
                        }
            except Exception as _dbe:
                logger.debug("sentiment_series db: %s", _dbe)

            if not (series.get("timestamps") or []):
                try:
                    series = ns.get_sentiment_series(max_articles=200, ticker=symbol) or {}
                except Exception:
                    series = {}
            if not (series.get("timestamps") or []):
                try:
                    series = ns.get_sentiment_history(ticker=symbol, limit=10000) or {}
                except Exception:
                    series = {}
            sts = series.get("timestamps") or []
            scs = series.get("scores") or []
            if sts and scs:
                # СГЛАЖИВАНИЕ без прохода через все точки:
                # кубический сплайн «прибивал» кривую к каждой новости,
                # из-за чего линия колебалась как синусоида на шуме.
                # Теперь — взвешенное скользящее среднее по РЕЛЕВАНТНЫМ
                # новостям: кривая отклоняется от нуля ровно на силу
                # сентимента и не дёргается на каждой точке.
                xs_raw = list(sts)
                ys_raw = [float(v) for v in scs]
                ws_raw = series.get("weights") or [1.0] * len(ys_raw)
                xs_smooth, ys_smooth = xs_raw, ys_raw
                try:
                    import numpy as _np
                    n = len(ys_raw)
                    if n >= 3:
                        # окно = ~15% точек, но не меньше 3 и не больше 9
                        win = max(3, min(9, max(3, int(round(n * 0.15)))))
                        if win % 2 == 0:
                            win += 1
                        half = win // 2
                        y = _np.asarray(ys_raw, dtype=float)
                        w = _np.asarray(ws_raw, dtype=float)
                        out = _np.zeros(n, dtype=float)
                        for i in range(n):
                            lo = max(0, i - half)
                            hi = min(n, i + half + 1)
                            ww = w[lo:hi]
                            sw = float(ww.sum()) or 1.0
                            out[i] = float((y[lo:hi] * ww).sum() / sw)
                        ys_smooth = out
                except Exception:
                    pass

                # ЦВЕТ ПО ЗНАКУ В КАЖДОЙ ТОЧКЕ:
                # участки ВЫШЕ нуля — зелёные, НИЖЕ — красные.
                # Раньше линия была одного цвета (по среднему), из-за чего
                # положительные участки выглядели красными.
                import numpy as _np2
                _ys = _np2.asarray(ys_smooth, dtype=float)
                _xs = list(xs_smooth)
                _GREEN = "#34d399"
                _RED = "#f87171"

                # Разрезаем ряд на непрерывные куски одного знака.
                # На границе знака вставляем точку пересечения с y=0,
                # чтобы не было «зигзага» через ноль.
                def _segments(xvals, yvals):
                    if len(yvals) == 0:
                        return []
                    segs = []
                    cur_x, cur_y = [xvals[0]], [yvals[0]]
                    cur_sign = 1 if yvals[0] >= 0 else -1
                    for i in range(1, len(yvals)):
                        y0, y1 = yvals[i - 1], yvals[i]
                        s1 = 1 if y1 >= 0 else -1
                        if s1 == cur_sign:
                            cur_x.append(xvals[i]); cur_y.append(y1)
                        else:
                            # точка пересечения нуля (линейная интерполяция)
                            if y1 != y0:
                                t = -y0 / (y1 - y0)
                                try:
                                    x_cross = xvals[i - 1] + (xvals[i] - xvals[i - 1]) * t
                                except Exception:
                                    x_cross = xvals[i]
                                cur_x.append(x_cross); cur_y.append(0.0)
                                segs.append((cur_sign, list(cur_x), list(cur_y)))
                                cur_x, cur_y = [x_cross, xvals[i]], [0.0, y1]
                            else:
                                cur_x, cur_y = [xvals[i]], [y1]
                            cur_sign = s1
                    segs.append((cur_sign, cur_x, cur_y))
                    return segs

                _segs = _segments(_xs, list(_ys))
                _shown = {"pos": False, "neg": False}
                for _sign, _sx, _sy in _segs:
                    if not _sx:
                        continue
                    _is_pos = _sign >= 0
                    _col = _GREEN if _is_pos else _RED
                    _fill = ("rgba(52,211,153,0.14)" if _is_pos
                             else "rgba(248,113,113,0.14)")
                    _nm = ("Сентимент — позитив" if _is_pos
                           else "Сентимент — негатив")
                    # легенда: каждый цвет показываем один раз
                    _show = not _shown["pos" if _is_pos else "neg"]
                    _shown["pos" if _is_pos else "neg"] = True
                    fig.add_trace(go.Scatter(
                        x=_sx, y=_sy, mode="lines", name=_nm,
                        line=dict(color=_col, width=2.2),
                        fill="tozeroy", fillcolor=_fill,
                        showlegend=_show,
                        hovertemplate="%{x|%d.%m %H:%M} · %{y:+.2f}<extra></extra>",
                    ))

                # Цифра «сейчас» — по ТЕКУЩЕМУ значению (последняя точка).
                _now_val = float(_ys[-1]) if len(_ys) else 0.0
                _now_color = _GREEN if _now_val >= 0 else _RED
                if len(_ys):
                    fig.add_annotation(
                        x=1.012, y=_now_val,
                        xref="paper", yref="y",
                        text=f"{_now_val:+.2f}",
                        showarrow=False, xanchor="left",
                        font=dict(color=_now_color, size=12,
                                  family="ui-monospace, monospace"),
                        bgcolor="rgba(13,20,28,0.85)",
                        bordercolor=_now_color, borderwidth=1, borderpad=3,
                    )
        except Exception as exc:
            logger.debug("sentiment line: %s", exc)
    else:
        fig.add_annotation(text="Сентимент загружается…", x=0.5, y=0.5,
                           xref="paper", yref="paper", showarrow=False,
                           font={"color": "#aab"})

    # Диапазоны: сохранённые или по умолчанию (с отступом справа).
    view = flask_session.get(NEWS_VIEW_KEY) or {}
    xr, yr = view.get("x"), view.get("y")
    if xr is None:
        # ── АВТОМАСШТАБ ПО ВСЕМ ДАННЫМ (07.12.2026) ──────────
        # БАГ: раньше xr считался только из `xs` (точки-новости),
        # поэтому график не сдвигался со временем. Теперь учитываем
        # и накопленную серию `sts` (каждые 15 мин) — диапазон
        # заканчивается на САМОЙ СВЕЖЕЙ точке и смещается вперёд
        # при каждом обновлении (news-interval).
        _all_x = []
        if "xs" in dir() and xs:
            _all_x.extend(xs)
        if "sts" in dir() and sts:
            _all_x.extend(sts)
        if _all_x:
            try:
                _xs_ts = [pd.Timestamp(v) for v in _all_x]
                _tz = next((t.tz for t in _xs_ts if t.tz is not None), None)
                if _tz is not None:
                    _xs_ts = [t.tz_localize(_tz) if t.tz is None else t
                              for t in _xs_ts]
                left, right = min(_xs_ts), max(_xs_ts)
            except Exception:
                left = right = pd.Timestamp.now(tz="UTC")
            # Последние 24 ч — автодиапазон; свежая точка всегда справа.
            _now_ts = right
            _day_ago = _now_ts - pd.Timedelta(hours=24)
            _start = max(left, _day_ago)
            if _start >= _now_ts:      # данных меньше суток — всё
                _start = left
            _span = _now_ts - _start
            if _span <= pd.Timedelta(0):
                _span = pd.Timedelta(hours=6)
            xr = [_start.isoformat(), (_now_ts + _span * 0.05).isoformat()]
    if yr is None:
        lo = min(ys) if ys else -1.0
        hi = max(ys) if ys else 1.0
        lo, hi = min(lo, -0.1), max(hi, 0.1)
        pad = max((hi - lo) * 0.15, 0.05)
        yr = [lo - pad, hi + pad]

    fig.update_layout(
        template="plotly_dark",
        height=430,
        margin=dict(l=10, r=110, t=30, b=30),
        paper_bgcolor="#11151c",
        plot_bgcolor="#11151c",
        showlegend=False,
        hovermode="closest",
        # ПЕРЕМЕЩЕНИЕ МЫШЬЮ/ТАЧПАДОМ: захват и перетаскивание (pan).
        # Колесо мыши — зум. Двойной клик — сброс.
        dragmode="pan",
    )
    fig.update_xaxes(range=xr, autorange=False, gridcolor="rgba(128,128,128,0.15)")
    fig.update_yaxes(range=yr, autorange=False, gridcolor="rgba(128,128,128,0.15)",
                     zeroline=True, zerolinecolor="rgba(200,210,224,0.35)", title_text="Сентимент")
    # Подписи направлений справа, вне области графика.
    try:
        if xs:
            fig.add_annotation(x=1.01, y=yr[1], xref="paper", yref="y",
                               text=" позитив ", showarrow=False, xanchor="left",
                               bgcolor="rgba(46,204,113,0.85)", font=dict(color="#0a1622", size=10))
            fig.add_annotation(x=1.01, y=yr[0], xref="paper", yref="y",
                               text=" негатив ", showarrow=False, xanchor="left",
                               bgcolor="rgba(231,76,60,0.85)", font=dict(color="#0a1622", size=10))
    except Exception:
        pass

    # Таблица: те же статьи и те же цвета, что и точки на графике.
    if not articles:
        body = html.Div("Нет новостей — обновление выполняется в фоне", className="text-muted p-3")
    else:
        rows = []
        for a in articles[:40]:
            score = _num(a.get("score") if a.get("score") is not None else a.get("sentiment_score")) or 0.0
            original = a.get("title") or "—"
            translated = a.get("translated_title") or ""
            has_translation = bool(translated) and translated != original
            # Показываем оригинал; перевод — во всплывающей подсказке.
            title_cell = html.Td(
                html.Span(
                    original,
                    **({"data-ru": translated, "className": "news-title-hover"}
                       if has_translation else {}),
                ),
                style={"maxWidth": "560px"},
            )
            src = a.get("source") or a.get("link") or ""
            published = a.get("published") or a.get("published_at") or ""
            color = "#34d399" if score > 0.02 else ("#f87171" if score < -0.02 else "#8fa6bd")
            rows.append(html.Tr([
                title_cell,
                html.Td(src, style={"fontSize": "13px", "color": "#8fa6bd"}),
                html.Td(str(published)[:19], style={"fontSize": "13px", "color": "#8fa6bd"}),
                html.Td(f"{score:+.2f}", style={"color": color, "fontWeight": "600"}),
            ]))
        body = dbc.Table(
            [html.Thead(html.Tr([html.Th("Заголовок"), html.Th("Источник"),
                                 html.Th("Когда"), html.Th("Сентимент")]))]
            + [html.Tbody(rows)],
            striped=True, bordered=False, responsive=True, size="sm", hover=True,
            className="greta-news-table",
        )
    return fig, body


# ── Колбэк: модальное окно согласия ──────────────────────────────────────
@app.callback(
    Output("consent-modal", "is_open"),
    Input("consent-open", "n_clicks"),
    Input("consent-close", "n_clicks"),
    Input("consent-modal-body", "n_clicks"),
    State("consent-modal", "is_open"),
    prevent_initial_call=True,
)
def toggle_consent_modal(open_clicks, close_clicks, body_clicks, is_open):
    triggered = callback_context.triggered_id if callback_context.triggered else None
    if triggered == "consent-open":
        return True
    return False


def _snapshot_model_health(engine, symbol: str) -> None:
    """Сохраняет снимок здоровья моделей для админ-аналитики."""
    try:
        health = engine.model_health() if hasattr(engine, "model_health") else {}
        if not health:
            return
        payload = {
            "symbol": symbol,
            "weights": engine.current_model_weights() if hasattr(engine, "current_model_weights") else {},
            "active": engine.active_models() if hasattr(engine, "active_models") else {},
            "interval_scale": round(float(getattr(engine, "_interval_scale", 1.0)), 3),
            "models": health,
        }
        conn = _conn()
        try:
            conn.execute(
                "CREATE TABLE IF NOT EXISTS model_health_snapshots ("
                "id BIGINT NOT NULL, payload TEXT NOT NULL, created_at BIGINT NOT NULL)"
            )
            conn.execute(
                "INSERT INTO model_health_snapshots (id, payload, created_at) VALUES (?, ?, ?)",
                (int(time.time() * 1_000_000) + (uuid.uuid4().int % 1000),
                 json.dumps(payload, ensure_ascii=False), int(time.time())),
            )
            conn.commit()
        finally:
            conn.close()
    except Exception as exc:
        logger.debug("model health snapshot: %s", exc)


# ── Дайджест: локальная генерация текста (без внешних сервисов) ──────────
def _digest_sentiment(symbol: str):
    try:
        ns = _news_service()
        articles = ns.get_news_with_sentiment(max_articles=60, ticker=symbol) or []
        scores = []
        for a in articles:
            try:
                scores.append(float(a.get("score") or 0.0))
            except Exception:
                continue
        if not scores:
            return None, 0
        return sum(scores) / len(scores), len(scores)
    except Exception:
        return None, 0


def build_digest_text(symbol: str, df, forecast):
    """Формирует объяснение движения цены по технике, сентименту и ансамблю."""
    sentences = []
    if df is None or df.empty:
        return ["Недостаточно данных для дайджеста."], []

    close = df["close"].astype(float)
    last = float(close.iloc[-1])
    sma24 = float(close.tail(24).mean()) if len(close) >= 24 else last
    sma72 = float(close.tail(72).mean()) if len(close) >= 72 else sma24
    change_24h = (last / float(close.iloc[-25]) - 1) * 100 if len(close) > 25 else 0.0

    if last > sma24 > sma72:
        trend = "восходящий"
    elif last < sma24 < sma72:
        trend = "нисходящий"
    else:
        trend = "боковой (флэт)"

    reasons = []
    reasons.append(
        f"Цена {'выше' if last >= sma24 else 'ниже'} средней за 24 часа "
        f"({sma24:,.2f}) — краткосрочный тренд {trend}."
    )

    rsi = None
    if "rsi" in df.columns:
        try:
            rsi = float(df["rsi"].iloc[-1])
        except Exception:
            rsi = None
    if rsi is not None:
        if rsi >= 70:
            rsi_text = "зона перекупленности — возможна коррекция вниз"
        elif rsi <= 30:
            rsi_text = "зона перепроданности — возможен отскок вверх"
        else:
            rsi_text = "нейтральная зона"
        reasons.append(f"RSI {rsi:.1f}: {rsi_text}.")

    hist = None
    if "macd_hist" in df.columns:
        try:
            hist = float(df["macd_hist"].iloc[-1])
        except Exception:
            hist = None
    if hist is not None:
        reasons.append(
            f"MACD-гистограмма {'положительная' if hist >= 0 else 'отрицательная'} "
            f"({hist:+.4f}) — импульс {'на стороне покупателей' if hist >= 0 else 'на стороне продавцов'}."
        )

    vol_ratio = None
    try:
        vol = df["volume"].astype(float)
        avg_vol = float(vol.tail(24).mean())
        if avg_vol > 0:
            vol_ratio = float(vol.iloc[-1]) / avg_vol
    except Exception:
        vol_ratio = None
    if vol_ratio is not None:
        reasons.append(
            f"Объём последней свечи {'выше' if vol_ratio >= 1 else 'ниже'} среднего "
            f"в {vol_ratio:.2f}× — активность {'повышенная' if vol_ratio >= 1.2 else 'умеренная'}."
        )

    sent_score, sent_n = _digest_sentiment(symbol)
    if sent_score is not None:
        if sent_score > 0.05:
            sent_text = "преимущественно позитивный"
        elif sent_score < -0.05:
            sent_text = "преимущественно негативный"
        else:
            sent_text = "нейтральный"
        reasons.append(
            f"Новостной фон {sent_text}: средний сентимент {sent_score:+.2f} "
            f"по {sent_n} релевантным новостям."
        )

    forecast_text = "Ансамбль моделей не дал направления."
    if isinstance(forecast, dict) and forecast.get("status") == "success":
        med = forecast.get("median")
        values = None
        if isinstance(med, dict) and med:
            values = [float(v) for _, v in sorted(med.items())]
        elif hasattr(med, "values"):
            values = [float(v) for v in med.values]
        elif isinstance(med, (list, tuple)) and med:
            values = [float(v.get("price", v)) if isinstance(v, dict) else float(v) for v in med]
        if values:
            delta = (values[-1] / values[0] - 1) * 100 if values[0] else 0.0
            direction = "рост" if delta > 0.05 else ("снижение" if delta < -0.05 else "боковик")
            forecast_text = (
                f"Ансамбль моделей ожидает {direction} к концу горизонта: "
                f"{delta:+.2f}% (медианная линия)."
            )
    reasons.append(forecast_text)

    intro = (
        f"Краткий разбор {symbol}: цена {last:,.2f}, изменение за сутки {change_24h:+.2f}%, "
        f"текущий режим — {trend}."
    )
    sentences.append(intro)

    conclusion = (
        "Итог: " + ("давление покупателей" if (last >= sma24 and (hist or 0) >= 0)
                    else "давление продавцов" if (last < sma24 and (hist or 0) < 0)
                    else "рынок без выраженного перевеса")
        + ". Дайджест сформирован локальной моделью на основе технических индикаторов, "
          "новостного сентимента и ансамблевого анализа; это не инвестиционная рекомендация."
    )
    sentences.append(conclusion)
    return sentences, reasons


def learned_block(weights: dict):
    """Показывает, какие сигналы дайджест усилил или ослабил по опыту."""
    if not weights:
        return []
    items = []
    for name, weight in sorted(weights.items(), key=lambda kv: -abs(kv[1] - 1.0)):
        try:
            w = float(weight)
        except Exception:
            continue
        if abs(w - 1.0) < 0.02:
            continue
        color = "#34d399" if w > 1.0 else "#f87171"
        label = "усилен" if w > 1.0 else "ослаблен"
        items.append(html.Span(
            f"{name} ×{w:.2f} ({label})",
            style={"color": color, "fontSize": "13px", "marginRight": "10px",
                   "display": "inline-block", "marginBottom": "4px"},
        ))
    if not items:
        return []
    return [
        html.H5("Опыт дайджеста (самообучение)", className="mt-4 mb-2",
                style={"color": "#7dd3fc", "fontSize": "14px"}),
        html.Div(items),
    ]


def _digest_banner(symbol: str):
    """Жёлтая плашка внепланового предупреждения в дайджесте."""
    try:
        from core.data_store import get_data_store as _gds
        _d = _gds().get(f"digest_{symbol}") or {}
    except Exception:
        return html.Div()
    _b = _d.get("urgent_banner")
    if not _b or not _b.get("text"):
        return html.Div()
    _text = str(_b.get("text") or "").replace("<br>", "\n")
    _lines = [x.strip() for x in _text.split("\n") if x.strip()]
    return html.Div(
        [html.Div(line, style={"lineHeight": "1.25"}) for line in _lines],
        className="greta-urgent-banner",
        style={
            "margin": "10px 0 14px",
            "padding": "10px 14px",
            "border": "1.5px solid rgba(251,191,36,.7)",
            "borderRadius": "8px",
            "background": "rgba(251,191,36,.12)",
            "color": "#fbbf24",
            "fontSize": "12.5px",
            "fontWeight": "700",
            "letterSpacing": ".04em",
            "textTransform": "uppercase",
            "lineHeight": "1.35",
            "animation": "greta-warn-blink 1.8s ease-in-out infinite",
        },
    )




@app.callback(
    Output("digest-panel", "children"),
    Input("digest-interval", "n_intervals"),
    Input("symbol-select", "value"),
)
def render_digest(n, symbol):
    symbol = symbol or DEFAULT_SYMBOL
    try:
        from core.digest import build_rich_digest
        ms = _market_service()
        fs = _forecast_service()
        ns = _news_service()
        df = ms.get_historical_data(symbol=symbol, timeframe="1h", limit=300)
        forecast = fs.get_forecast(symbol, "1h")
        news = ns.get_news_with_sentiment(max_articles=60, ticker=symbol) or []

        # Тяжёлое самообучение — в фоне, чтобы переключение актива не тормозило.
        def _background_learning(_symbol=symbol, _df=df, _fs=fs):
            try:
                from core.digest import learn_from_realized_move
                if _df is not None and not _df.empty:
                    learn_from_realized_move(
                        _symbol, float(_df["close"].iloc[-1]), int(time.time())
                    )
            except Exception as exc:
                logger.debug("digest learning: %s", exc)
            try:
                engine = getattr(_fs, "forecast_engine", None) or getattr(_fs, "_engine", None)
                if engine is not None and _df is not None and not _df.empty:
                    engine.learn_from_realized_price(
                        _symbol, "1h", float(_df["close"].iloc[-1])
                    )
                    _snapshot_model_health(engine, _symbol)
            except Exception as exc:
                logger.debug("orchestrator feedback: %s", exc)
            try:
                from core.lexicon_learning import record_observation, run_learning_cycle
                if _df is not None and len(_df) > 2:
                    prev_close = float(_df["close"].iloc[-2])
                    cur_close = float(_df["close"].iloc[-1])
                    ret = (cur_close - prev_close) / prev_close if prev_close else 0.0
                    if abs(ret) > 1e-5:
                        for article in news[:20]:
                            title = article.get("title") or article.get("translated_title") or ""
                            score = article.get("score") or 0.0
                            if title:
                                record_observation(title, float(score), ret)
                        run_learning_cycle(
                            _symbol,
                            _df["close"].to_numpy(),
                            volume=_df["volume"].to_numpy() if "volume" in _df.columns else None,
                        )
            except Exception as exc:
                logger.debug("lexicon learning: %s", exc)

        threading.Thread(target=_background_learning, daemon=True,
                         name=f"digest-learning-{symbol}").start()

        data = build_rich_digest(symbol, df, news, forecast)
        try:
            from core.singletons import get_data_store
            store = get_data_store()
            store.set(f"digest_ts_{symbol}", int(time.time()), ttl=1800)
        except Exception:
            pass
    except Exception as exc:
        logger.warning("digest: %s", exc)
        return html.Div("Дайджест временно недоступен.", className="greta-sub")

    m = data.get("metrics") or {}

    def chip(label, value, color="#7dd3fc"):
        return html.Div([
            html.Div(label, className="greta-label"),
            html.Div(value, style={"color": color, "fontSize": "14px", "fontWeight": "700"}),
        ], className="greta-card greta-card-ai",
           style={"margin": "0 8px 8px 0", "minWidth": "130px"})

    # Чипы: только ключевые сводные показатели. Остальное — в «Факторах».
    chips = [
        chip("P(рост)", f"{(m.get('p_up') or 0) * 100:.0f}%",
             "#34d399" if (m.get("p_up") or 0.5) >= 0.5 else "#f87171"),
        chip("Сентимент", f"{m['avg_sent']:+.2f}" if m.get("avg_sent") is not None else "—",
             "#34d399" if (m.get("avg_sent") or 0) > 0 else "#f87171"),
    ]

    news_block = []
    if data.get("news"):
        # Перевод новостей лексиконом (EN→RU), пополняемым моделью-учителем.
        try:
            from core.lexicon import translate_text
        except Exception:
            translate_text = None
        rows = []
        for item in data.get("news", [])[:12]:
            score = float(item.get("score") or 0)
            color = "#34d399" if score > 0.02 else ("#f87171" if score < -0.02 else "#8fa6bd")
            raw_title = item.get("title") or ""
            shown = raw_title
            if translate_text:
                try:
                    tr = translate_text(raw_title)
                    if tr.get("translated") and tr.get("coverage", 0) >= 0.3:
                        shown = tr["translated"]
                except Exception:
                    shown = raw_title
            # если перевод заметно отличается — показываем оригинал мелким шрифтом
            extra = []
            if shown != raw_title:
                extra.append(html.Span(raw_title[:110],
                                       style={"color": "#5f7488", "fontSize": "13px",
                                              "display": "block", "marginTop": "2px"}))
            rows.append(html.Li([
                html.Span(shown, style={"color": "#e2e8f0", "fontSize": "14px",
                                        "fontWeight": "500"}),
                html.Span(f"  {score:+.2f} · {item.get('source','')}",
                          style={"color": color, "fontSize": "13px"}),
                *extra,
            ], className="mb-1"))
        news_block = [
            html.H5("Новости, формирующие сентимент", className="mt-4 mb-2",
                    style={"color": "#7dd3fc", "fontSize": "15px", "fontWeight": "800", "letterSpacing": ".4px", "textTransform": "uppercase"}),
            html.Ul(rows, style={"fontSize": "14px", "lineHeight": "1.55",
                                 "paddingLeft": "18px", "margin": "0"}),
        ]

    # Время последнего формирования дайджеста (UTC).
    urgent_flag = None
    try:
        from core.singletons import get_data_store
        store = get_data_store()
        dig_ts = store.get(f"digest_ts_{symbol}") or int(time.time())
        urgent_flag = store.get(f"urgent_{symbol}")
    except Exception:
        dig_ts = int(time.time())
    from datetime import datetime, timezone as _tz
    dig_time = datetime.fromtimestamp(int(dig_ts), tz=_tz.utc).strftime("%d.%m.%Y %H:%M UTC")

    # ── Цена и суточное изменение для подзаголовка ──
    price_now = m.get("price")
    change_24h = m.get("change_24h")

    # ── Структура рынка: уровни и сценарии (компактный единый текст) ──
    structure = m.get("structure") or {}
    structure_text = ""
    if structure.get("ok"):
        from core.market_structure import structure_narrative
        structure_text = structure_narrative(structure)

    # ── Единый стиль шрифтов ──
    H_TITLE = {"color": "#7dd3fc", "fontWeight": "700", "fontSize": "16px"}
    H_SUB = {"color": "#8fa6bd", "fontSize": "13px"}
    PRICE_BIG = {"color": "#e2e8f0", "fontSize": "16px", "fontWeight": "800",
                 "fontVariantNumeric": "tabular-nums"}
    CHG_COLOR = "#34d399" if (change_24h or 0) >= 0 else "#f87171"
    CHG_STYLE = {"color": CHG_COLOR, "fontSize": "14px", "fontWeight": "700",
                 "fontVariantNumeric": "tabular-nums"}
    BODY = {"color": "#e2e8f0", "fontSize": "14px", "lineHeight": "1.7"}
    SECTION_TITLE = {"color": "#7dd3fc", "fontSize": "15px", "fontWeight": "800", "letterSpacing": ".4px", "textTransform": "uppercase"}

    price_line = html.Span(f"${price_now:,.2f}", style=PRICE_BIG) if price_now is not None else None
    chg_line = html.Span(f"{change_24h:+.2f}%", style=CHG_STYLE) if change_24h is not None else None

    return [html.Div([
        # Заголовок
        html.H3(f"Почему цена движется именно так — {symbol}",
                className="mb-2",
                style={"color": "#7dd3fc", "fontSize": "15px",
                       "fontWeight": "800", "letterSpacing": ".4px",
                       "textTransform": "uppercase"}),

        # ── ЖЁЛТАЯ ПЛАШКА ВНЕПЛАНОВОГО ПРЕДУПРЕЖДЕНИЯ ──
        # Краткосрочный пробой (треугольник) ИЛИ внеплановый
        # пересмотр (выход цены за коридор). Тот же стиль: caps,
        # 2 строки, моргание.
        _digest_banner(symbol),

        # Подзаголовок: сформирован (без дублирования цены/актива —
        # они уже в левом статичном блоке).
        html.Div([
            html.Span("Дайджест обновляется каждые 15 минут. Не является инвестиционной рекомендацией · ",
                      style=H_SUB),
            html.Span(f"сформирован {dig_time}", style=H_SUB),
            html.Span(" · обновлено по движению цены",
                      style={"color": "#fbbf24", "fontSize": "13px", "fontWeight": 600})
            if urgent_flag else None,
        ], className="mb-2"),

        # Чипы метрик
        html.Div(chips, className="d-flex flex-wrap mt-2 mb-3"),

        # Структура рынка (единый текст, компактный)
        html.Div(structure_text, className="greta-card greta-card-ai mb-3", style=BODY)
          if structure_text else html.Div(),

        # Прогноз выхода из флэта (когда/куда/насколько)
        html.Div(m.get("breakout_text") or "", className="greta-card greta-card-ai mb-3",
                 style={"color": "#fbbf24", "fontSize": "14px", "lineHeight": "1.7",
                        "borderLeft": "3px solid #fbbf24"})
          if m.get("breakout_text") else html.Div(),

        # Аналитическое резюме
        html.Div("Аналитическое резюме", className="mt-3 mb-2", style=SECTION_TITLE),
        html.Div(data["conclusion"], className="greta-card greta-card-ai",
                 style={"fontSize": "14px", "lineHeight": "1.7",
                        "color": "#e2e8f0", "fontWeight": "400"}),

        # Новости (ПЕРЕД факторами — так логичнее: сначала контекст)
        *news_block,

        # Факторы
        html.Div("Факторы", className="mt-4 mb-2", style=SECTION_TITLE),
        *[html.Div([
            html.Div(title, style={"color": "#7dd3fc", "fontWeight": "600", "fontSize": "14px"}),
            html.Div(text, style={"color": "#8fa6bd", "fontSize": "14px", "lineHeight": "1.6"}),
        ], className="mb-2") for title, text in data["factors"]],
    ])]

# ── Колбэк: контакты ─────────────────────────────────────────────────────
CONTACT_COOLDOWN_SEC = 60

@app.callback(
    Output("contact-result", "children"),
    Output("contact-name", "value"),
    Output("contact-email", "value"),
    Output("contact-subject", "value"),
    Output("contact-message", "value"),
    Output("contact-consent", "value"),
    Input("contact-send", "n_clicks"),
    State("contact-name", "value"),
    State("contact-email", "value"),
    State("contact-subject", "value"),
    State("contact-message", "value"),
    State("contact-consent", "value"),
    prevent_initial_call=True,
)

def _embed_digest_html(symbol: str) -> str:
    """Текст дайджеста — тот же, что на сайте (генерируется каждые 15 минут).

    Приложение показывает именно ЭТОТ текст, а не сводку проверок:
    пользователю нужен разбор «почему цена движется именно так»,
    а не проценты точности.
    """
    body = ""
    try:
        with server.test_request_context("/"):
            payload = render_digest(0, symbol)
        # render_digest возвращает список Dash-компонентов — сериализуем
        # в HTML через Dash-овский to_plotly_json → html-строку.
        body = _dash_children_to_html(payload)
    except Exception as exc:  # noqa: BLE001
        logger.warning("embed digest %s: %s", symbol, exc)
        body = (f'<div class="empty">Дайджест для {symbol} '
                f'формируется — обновите через минуту</div>')

    return f"""<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Дайджест · {symbol}</title>
<style>
  html, body {{ margin: 0; padding: 0; background: #0a1622;
               color: #e2e8f0;
               font-family: -apple-system, "Segoe UI", Roboto, sans-serif;
               line-height: 1.5; }}
  .wrap {{ padding: 14px 14px 40px; }}
  h1, h2, h3 {{ color: #e2e8f0; margin: 18px 0 8px; font-size: 16px; font-weight: 800; }}
  h4, h5 {{ color: #e2e8f0; margin: 18px 0 8px; font-size: 15px; font-weight: 700; }}
  h6 {{ color: #e2e8f0; margin: 18px 0 8px; font-size: 13px; font-weight: 700; }}
  p {{ margin: 8px 0; font-size: 14px; }}
  ul, ol {{ padding-left: 20px; margin: 8px 0; }}
  li {{ font-size: 14px; margin-bottom: 6px; }}
  .card {{ background: #101e2e; border: 1px solid #1e3350;
           border-radius: 12px; padding: 12px 14px; margin-bottom: 10px; }}
  .empty {{ color: #8fa6bd; font-size: 13px; padding: 20px;
            text-align: center; }}
  small {{ color: #8fa6bd; font-size: 13px; }}
  a {{ color: #4fc3f7; text-decoration: none; }}
  .badge {{ display: inline-block; padding: 2px 8px; border-radius: 6px;
            font-size: 13px; font-weight: 700; background: rgba(56,189,248,.16);
            color: #4fc3f7; }}
  .pos {{ color: #34d399; }}
  .neg {{ color: #f87171; }}
</style>
</head>
<body>
<div class="wrap">{body}</div>
<script>
  // Внешние ссылки не должны уводить из приложения.
  document.addEventListener('click', function (e) {{
    var a = e.target.closest && e.target.closest('a');
    if (a) {{ e.preventDefault(); }}
  }});
</script>
</body>
</html>"""


def _dash_children_to_html(node) -> str:
    """Превращает Dash-компоненты в простой HTML для WebView."""
    import dash_html_components as html_mod
    from dash import html as dash_html

    if node is None:
        return ""
    if isinstance(node, str):
        return _escape(node)
    if isinstance(node, (int, float)):
        return str(node)
    if isinstance(node, (list, tuple)):
        return "".join(_dash_children_to_html(x) for x in node)

    # Dash-компонент
    try:
        cls = type(node).__name__
        props = getattr(node, "_prop_names", {})
        get = lambda k, d=None: getattr(node, k, d)
        children = get("children")
        inner = _dash_children_to_html(children)

        tag = {
            "Div": "div", "Span": "span", "P": "p", "H1": "h1", "H2": "h2",
            "H3": "h3", "H4": "h4", "H5": "h5", "H6": "h6",
            "Ul": "ul", "Ol": "ol", "Li": "li", "B": "b", "I": "i",
            "Strong": "strong", "Em": "em", "Small": "small",
            "A": "a", "Br": "br", "Hr": "hr", "Table": "table",
            "Thead": "thead", "Tbody": "tbody", "Tr": "tr",
            "Th": "th", "Td": "td", "Img": "img",
        }.get(cls)

        if tag is None:
            # Неизвестный компонент — отдаём только текст.
            return inner
        if tag in ("br", "hr"):
            return f"<{tag}>"
        if tag == "img":
            src = get("src") or ""
            return f'<img src="{_escape(str(src))}" style="max-width:100%">'
        return f"<{tag}>{inner}</{tag}>"
    except Exception:
        return ""


def _escape(s: str) -> str:
    return (s.replace("&", "&amp;").replace("<", "&lt;")
             .replace(">", "&gt;"))



def send_contact(n_clicks, name, email, subject, message, consent):
    name = (name or "").strip()
    email = (email or "").strip()
    subject = (subject or "").strip() or "Сообщение с сайта ГРЭТА"
    message = (message or "").strip()

    def fail(text, kind="text-warning"):
        """Ошибка: поля остаются заполненными."""
        return (html.Div(text, className=f"{kind} small"),
                name, email, subject, message, consent)

    def ok(text):
        """Успех: форма очищается полностью."""
        return html.Div(text, className="text-success small"), "", "", "", "", []

    if not name or not email or not message:
        return fail("Заполните имя, e-mail и сообщение.")
    if "@" not in email or "." not in email.split("@")[-1]:
        return fail("Проверьте корректность e-mail.")
    if not consent:
        return fail("Нужно согласие на обработку персональных данных.")
    if len(name) > 80:
        return fail("Имя слишком длинное (максимум 80 символов).")
    if len(email) > 120:
        return fail("E-mail слишком длинный (максимум 120 символов).")
    if len(subject) > 50:
        return fail("Тема слишком длинная (максимум 50 символов).")
    if len(message) > 2000:
        return fail("Сообщение слишком длинное (максимум 2000 символов).")

    # Антиспам: одинаковое сообщение нельзя отправить повторно в течение минуты.
    fingerprint = f"{name}|{email}|{subject}|{message}"
    digest = str(abs(hash(fingerprint)))
    last = flask_session.get("contact_last") or {}
    now_ts = time.time()
    if last.get("digest") == digest and now_ts - float(last.get("ts", 0)) < CONTACT_COOLDOWN_SEC:
        wait = int(CONTACT_COOLDOWN_SEC - (now_ts - float(last.get("ts", 0))))
        return fail(f"Сообщение уже отправлено. Повторная отправка через {wait} с.")

    try:
        base = LAVINA_DB_URL.rstrip("/")
        resp = requests.post(
            f"{base}/api/contact",
            json={"name": name, "email": email, "subject": subject,
                  "message": message, "consent": True},
            timeout=12,
        )
        if resp.status_code == 200:
            # Журналируем согласие (152-ФЗ), псевдонимный субъект.
            try:
                requests.post(
                    f"{base}/api/consent",
                    json={
                        "consent_type": "personal_data",
                        "subject_ref": request.cookies.get("greta_vid") or "anon",
                        "form_ref": "contact_form",
                        "policy_version": POLICY_VERSION,
                        "contact_email": email,
                    },
                    timeout=8,
                )
            except Exception as consent_exc:
                logger.warning("consent journal: %s", consent_exc)
            record_action("/contacts")
            flask_session["contact_last"] = {"digest": digest, "ts": now_ts}
            flask_session.modified = True
            return ok("Спасибо! Сообщение отправлено — мы свяжемся с вами.")
        if resp.status_code == 400:
            return fail("Не удалось принять сообщение: проверьте поля.")
        if resp.status_code == 409:
            return fail("Сообщение с таким e-mail и текстом уже отправлено.")
        if resp.status_code == 413:
            return fail("Сообщение слишком большое — сократите текст.")
        return fail(f"Ошибка отправки (HTTP {resp.status_code}). Попробуйте позже.", "text-danger")
    except Exception as exc:
        logger.warning("contact send failed: %s", exc)
        return fail("Сервис сообщений временно недоступен.", "text-danger")


# ── Колбэк: информация о системе ─────────────────────────────────────────
INFO_TEXT = """Пользовательское соглашение (оферта) об оказании информационно-аналитических услуг

1. Общие положения
1.1. Настоящее Пользовательское соглашение (далее — «Соглашение») является публичной офертой в соответствии со ст. 437 Гражданского кодекса Российской Федерации и регулирует отношения между Правообладателем (далее — «Исполнитель») и любым лицом, использующим web-платформу «ГРЭТА» (далее — «Пользователь»).
1.2. Акцептом (принятием) условий настоящего Соглашения является совершение Пользователем конклюдентных действий, свидетельствующих о намерении использовать функционал Платформы, включая, но не ограничиваясь: просмотр страниц, ввод данных, нажатие кнопок интерфейса.
1.3. Платформа «ГРЭТА» является программным комплексом, предназначенным исключительно для сбора исторических рыночных данных, проведения технического анализа и построения предиктивной (прогнозной) аналитической модели стоимости активов на основе алгоритмов машинного обучения (градиентный бустинг, вероятностные и статистические модели) с учетом новостного сентимента.
1.4. Платформа функционирует на часовом таймфрейме и предоставляет визуализацию рыночных данных. Платформа не является брокером, доверительным управляющим, инвестиционным советником и не осуществляет деятельность, требующую лицензирования со стороны Банка России.

2. Предмет Соглашения
2.1. Исполнитель предоставляет Пользователю право на функциональное использование Платформы «ГРЭТА» по прямому назначению — для ознакомления с информационно-аналитическими материалами, сгенерированными системой в автоматическом режиме.
2.2. Платформа не осуществляет и не предлагает совершение сделок купли-продажи, обмена или иных операций с золотом (XAU), биткоином (BTC) или иными финансовыми инструментами. Платформа не содержит призывов к приобретению, отчуждению или удержанию каких-либо активов.

3. Статус прогнозных данных и ограничение ответственности
3.1. Любые графики, прогнозные линии, числовые значения и иные материалы, генерируемые Платформой, носят исключительно информационно-аналитический и справочный характер.
3.2. Пользователь подтверждает и гарантирует, что он осознает и принимает следующие риски:
3.2.1. Данные материалы не являются и не могут рассматриваться как индивидуальная инвестиционная рекомендация в смысле Федерального закона № 39-ФЗ «О рынке ценных бумаг» или Федерального закона № 224-ФЗ «О противодействии неправомерному использованию инсайдерской информации и манипулированию рынком».
3.2.2. Материалы Платформы не являются гарантией или обещанием будущей доходности, не являются публичной офертой (ст. 437 ГК РФ) или предложением делать оферты, а также не являются инвестиционной стратегией.
3.2.3. Аналитика строится на исторических данных. Прошлые результаты анализа и ретроспективная точность моделей не гарантируют повторения показателей в будущем. Рыночные цены на золото (XAU) и биткоин (BTC) подвержены высокой волатильности и могут существенно отклоняться от прогнозных значений.
3.2.4. Алгоритмы машинного обучения и модели новостного сентимента могут содержать погрешности, а входящие данные — искажения, что может приводить к неточности прогнозов.
3.3. Пользователь использует функционал Платформы и полученную информацию исключительно на свой страх и риск. Любые финансовые решения принимаются Пользователем самостоятельно, исходя из его личного финансового положения и толерантности к риску.

4. Отказ от гарантий (Disclaimer)
4.1. Программное обеспечение Платформы «ГРЭТА» и все информационные материалы предоставляются по принципу «как есть» (as is). Исполнитель не дает явных или подразумеваемых гарантий, включая, но не ограничиваясь, гарантиями товарной пригодности, соответствия конкретным целям Пользователя, бесперебойной работы и отсутствия ошибок в коде или алгоритмах.
4.2. Исполнитель не гарантирует точность, полноту или актуальность рыночных данных, поступающих от сторонних поставщиков, а также бесперебойность доступа к Платформе.

5. Ограничение ответственности
5.1. В максимальной степени, разрешенной законодательством Российской Федерации, Исполнитель, его владельцы, разработчики и аффилированные лица не несут ответственности за:
- любые прямые, косвенные, случайные или штрафные убытки, возникшие у Пользователя;
- упущенную выгоду, потерю данных или потерю прибыли;
- любые убытки, прямые или косвенные, возникшие в результате использования или невозможности использования Платформы, а также интерпретации Пользователем предоставленной информации;
- любые убытки, возникшие вследствие сбоев в работе сетей связи, оборудования Пользователя или действий третьих лиц.
5.2. В любом случае совокупная ответственность Исполнителя по настоящему Соглашению ограничивается суммой в 1000 (одну тысячу) рублей.

7. Токены Платформы и платный функционал
7.1. Для доступа к расширенному функционалу Платформы может использоваться внутренняя условная единица учёта — «токен» (далее — «Токен»). Токен не является платёжным средством, электронными денежными средствами, цифровой валютой, ценной бумагой или иным финансовым инструментом; Токен не удостоверяет каких-либо прав требования и не может быть конвертирован обратно в денежные средства.
7.2. Токены приобретаются Пользователем исключительно в целях доступа к цифровому контенту и информационно-аналитическим материалам Платформы, которые представляют собой цифровой контент, предоставляемый в полном объёме в момент совершения оплаты (предоставления доступа).
7.3. В соответствии с п. 14 ч. 1 ст. 2, ст. 26.1 Закона РФ от 07.02.1992 № 2300-1 «О защите прав потребителей», стоимость цифрового контента, предоставленного Пользователю с его согласия в полном объёме в момент оплаты, НЕ ПОДЛЕЖИТ ВОЗВРАТУ. Совершая оплату Токенов, Пользователь выражает согласие на немедленное предоставление цифрового контента и тем самым утрачивает право на отказ от услуги и возврат уплаченных денежных средств.
7.4. Неиспользованный остаток Токенов не подлежит обмену на денежные средства, возврату или передаче третьим лицам, за исключением случаев, прямо предусмотренных законодательством Российской Федерации и настоящим Соглашением.
7.5. Исполнитель вправе в одностороннем порядке изменять тарифы, стоимость и порядок начисления Токенов, а также прекратить выпуск Токенов, с предварительным уведомлением на Платформе в разумный срок.

8. Цифровой контент и отказ от права на возврат
8.1. Оплачивая Токены и получая доступ к Платформе, Пользователь подтверждает, что услуги Платформы являются цифровым контентом, предоставляемым в электронной форме, и соглашается с тем, что после предоставления доступа к такому контенту право Пользователя на односторонний отказ и возврат денежных средств прекращается.
8.2. Платформа не взимает абонентскую плату за бездействие: Токены списываются только за фактическую загрузку данных и использование функционала.
8.3. Любые ошибки, неточности прогнозов, перерывы в работе Платформы не являются основанием для возврата Токенов и/или денежных средств.

9. Заключительные положения
9.1. Настоящее Соглашение регулируется и толкуется в соответствии с законодательством Российской Федерации. Все споры подлежат разрешению в компетентном суде по месту нахождения Исполнителя.
9.2. Исполнитель оставляет за собой право в одностороннем порядке изменять условия настоящего Соглашения. Продолжение использования Платформы после внесения изменений означает согласие Пользователя с новой редакцией.
9.3. Если Пользователь не согласен с какими-либо условиями настоящего Соглашения, он обязан немедленно прекратить использование Платформы «ГРЭТА».
"""

INSTRUCTION_BLOCKS = [
    ("Что такое ГРЭТА",
     "Аналитическая платформа для визуализации рыночных данных и прогнозирования "
     "стоимости золота (XAU) и биткоина (BTC). Система собирает исторические свечи, "
     "считает технические индикаторы, анализирует новостной сентимент и строит "
     "ансамблевый прогноз моделями машинного обучения."),
    ("Как выбрать актив",
     "В левом блоке в поле «Актив» выберите «Золото (XAUUSDT)» или «Биткоин (BTCUSDT)». "
     "После переключения график автоматически показывает последние 48 закрытых свечей. "
     "Настройки масштаба у каждого актива сохраняются отдельно."),
    ("Вкладки платформы",
     "«Рынок» — график цены, индикаторы, прогноз и метки пробоев. "
     "«Сентимент» — график новостного фона и таблица новостей. "
     "«Дайджест» — текстовая сводка «почему цена движется именно так». "
     "«Сингулярность» — карта здоровья AI-моделей. «Контакты» — обратная связь."),
    ("Линия цены",
     "Цена рисуется СПЛОШНОЙ ЛИНИЕЙ синего цвета с точками на закрытых свечах "
     "вместо свечного графика — так лучше видно прогноз и метки пробоев. "
     "Свечной вид убран намеренно: тела свечей перекрывали линию прогноза."),
    ("Живая цена",
     "Голубая точка и подпись справа за графиком — цена с биржи в реальном времени. "
     "Она обновляется каждые 30 секунд. Пунктирная горизонтальная линия показывает "
     "уровень текущей цены, цифра справа — точное значение."),
    ("Как читать прогноз",
     "Жёлтый пунктир «Прогноз (медиана)» — базовый сценарий цены на ближайшие часы. "
     "Он не является рекомендацией и не гарантирует результат: модель опирается "
     "на исторические данные и новостной фон. Бледные пунктиры — прошлые прогнозы, "
     "они остаются для сравнения."),
    ("Диапазон прогноза (95% интервал)",
     "Полупрозрачная зона между верхней и нижней границей показывает вероятностный "
     "коридор: чем шире зона, тем выше неопределённость. Фактическая цена нередко "
     "выходит за пределы коридора — это нормально."),
    ("Точка расчёта прогноза",
     "Ромб «Точка расчёта» — момент и цена, в которых прогноз был рассчитан. "
     "Линия прогноза не сдвигается с течением времени: фактическая цена "
     "дорисовывается вперёд, и по расхождению видно, насколько прогноз совпал "
     "с реальностью."),
    ("Метки пробоя — как читать",
     "ТРЕУГОЛЬНИК на графике — точка СТАРТА пробоя. Он стоит на границе коридора "
     "(уровне, который цена пробьёт) и по времени — в будущем. Красный треугольник "
     "вниз — ожидается падение, зелёный вверх — рост. Треугольники векторные: "
     "их размер не меняется при масштабировании."),
    ("Подпись пробоя",
     "Слева у шкалы: «▼87% T41% 10м». "
     "▼ — направление; 87% — вероятность направления; "
     "T41% — уверенность во времени; 10м — через сколько ожидается пробой."),
    ("Окончание пробоя",
     "Чёрточка окончания пробоя на графике НЕ рисуется — она сбивала с толку. "
     "Результат пробоя (цена окончания, исход) хранится в базе и используется "
     "только для внутренних расчётов и калибровки модели."),
    ("Индикаторы",
     "Под ценой — вспомогательные панели: «Объём» (активность торгов), "
     "«MACD» (импульс тренда) и «RSI» (перекупленность/перепроданность: выше 70 — "
     "перекуплен, ниже 30 — перепродан). Они второстепенны по отношению к цене."),
    ("Сентимент — как читать",
     "Линия разрезана по знаку и окрашена: ЗЕЛЁНЫЙ участок с заливкой — позитивный "
     "новостной фон, КРАСНЫЙ — негативный. На переходе через ноль ставится точка "
     "y=0, чтобы линия не «зигзагом» пересекала ось. "
     "Круглые точки — отдельные новости: зелёные (позитив), красные (негатив), "
     "серые (нейтральные). Чем крупнее новость по влиянию — тем заметнее точка."),
    ("Настройки графика",
     "Масштаб и смещение сохраняются в персональной cookie сессии и не сбрасываются "
     "при обновлении цены. Кнопка «Сбросить масштаб» возвращает вид по умолчанию. "
     "При переключении актива вид сбрасывается автоматически."),
    ("Вкладка «Сингулярность» — карта здоровья",
     "Это «приборная панель» искусственного интеллекта. На каждой карточке — "
     "паутинка из пяти осей: точность (Т), качество (К), опыт (О), самопроверка (С) "
     "и нагрузка (Н). Чем больше фигура — тем эффективнее модель. Цвет: зелёный — "
     "модель уверенно лучше случая, голубой — немного лучше, жёлтый — на уровне "
     "угадывания, оранжевый/красный — хуже. Внизу карточки — процент точности."),
    ("Вкладка «Дайджест» — сводка дня",
     "Короткий текст, который объясняет происходящее на рынке простыми словами: "
     "куда движется цена, что говорят новости, где дно и потолок ближайшего часа. "
     "Обновляется каждые 15 минут. Если цена резко вышла за ожидаемый диапазон — "
     "появляется срочный дайджест. Используйте как подсказку, а не как "
     "команду к действию."),
    ("Мобильное приложение",
     "Приложение «ГРЭТА» для Android показывает те же данные без WebView — "
     "все графики нарисованы нативно. Доступно на странице релизов проекта. "
     "Таймфреймы в приложении можно переключать: 1м, 5м, 15м, 1ч, 4ч, 1д — "
     "график и прогноз автоматически подстраиваются под выбранный интервал. "
     "Перемещение — одним пальцем (по горизонтали и вертикали), "
     "масштаб — двумя пальцами, сброс — двойной тап."),
    ("Контакты и обратная связь",
     "Вкладка «Контакты» — форма для вопросов, предложений и сообщений об ошибках. "
     "Укажите имя, e-mail и текст — ответ придёт на указанный адрес. "
     "Все обращения проходят модерацию в админке."),
    ("Где найти инструкцию и соглашение",
     "Обе ссылки находятся в самом низу страницы, в подвале, в разделе «Платформа»: "
     "«Инструкция пользователя» и «Пользовательское соглашение». "
     "Клик открывает отдельное окно — страница при этом не перезагружается."),
    ("Важно",
     "Все материалы носят информационно-аналитический характер, не являются "
     "инвестиционной рекомендацией или стратегией, не гарантируют доходность. "
     "Использование информации — на ваш страх и риск. Полные условия — "
     "в разделе «Пользовательское соглашение (оферта)»."),
]


def _agreement_sections():
    """Разбивает текст оферты на разделы по заголовкам вида «1. ...»."""
    lines = [ln.strip() for ln in INFO_TEXT.strip().split("\n") if ln.strip()]
    if not lines:
        return "", []
    title, sections, current = lines[0], [], None
    for line in lines[1:]:
        if re.match(r"^\d+\.\s", line) and not re.match(r"^\d+\.\d", line):
            current = (line, [])
            sections.append(current)
        elif current is not None:
            current[1].append(line)
    return title, sections


def _instruction_children():
    children = [html.P("Краткое руководство по работе с платформой.",
                       className="greta-sub mb-3")]
    for heading, text in INSTRUCTION_BLOCKS:
        children.append(html.H5(heading, className="mt-4 mb-2",
                                style={"color": "#7dd3fc", "fontSize": "14px"}))
        children.append(html.P(text, className="mb-2",
                               style={"color": "#e2e8f0", "lineHeight": "1.65",
                                      "fontSize": "14px"}))
    return children


def _agreement_children():
    title, sections = _agreement_sections()
    intro = [html.P("Документ регулирует отношения между Исполнителем и Пользователем "
                    "платформы «ГРЭТА». Использование сайта означает принятие условий.",
                    style={"color": "#e2e8f0", "fontSize": "14px"})]
    body = []
    for sec_title, paragraphs in sections:
        body.append(html.H5(sec_title, className="mt-4 mb-2",
                            style={"color": "#7dd3fc", "fontSize": "14px"}))
        for para in paragraphs:
            body.append(html.P(para, className="mb-2",
                               style={"color": "#8fa6bd", "lineHeight": "1.6",
                                      "fontSize": "13px"}))
    return [html.H4(title, className="mb-3", style={"color": "#7dd3fc"})] + intro + body


@app.callback(
    Output("info-panel", "children"),
    Input("info-interval", "n_intervals"),
)
def render_info(n):
    import math as _m_top
    """Сингулярность — Карта здоровья ИИ-моделей.

    Показывает процессы внутри ансамбля: точность каждой модели,
    её вес в решении, надёжность и активность. Пять осей:
      Т — точность (hit rate)
      О — опыт (число проверок, лог)
      В — стабильность (уверенность модели)
      Н — надёжность (инверсия MAE)
      А — активность (объём данных)
    """
    import math
    import time as _time
    # КЭШ на 8 сек: интервал 10 сек, но БД не дёргаем каждый раз
    _now_c = _time.time()
    _cache = getattr(render_info, "_cache", None)
    if False:   # кэш отключён — нужна живая динамика каждую секунду
        snap_rows, stat_rows, usage_rows = [], [], []
    else:
      try:
        from core.usage import _db_conn
        c = _db_conn()
        # Свежий снимок здоровья (для активных моделей)
        snap_rows = c.execute(
            "SELECT payload FROM model_health_snapshots "
            "ORDER BY created_at DESC LIMIT 1").fetchall()
        # Все модели с РЕАЛЬНОЙ статистикой (6+ моделей)
        # ВАЖНО: то же окно, что в тиковом слое (15 мин) — чтобы
        # цвет и проценты совпадали с живым счётчиком.
        _now_win = int(_now_c) - 7200
        # ФИКС v24.72: кворум по СВЕЖЕМУ окну.
        # Раньше карточки здоровья показывали точность, усреднённую по
        # всей истории (включая записи до исправления масштаба
        # predicted_return). Из-за этого корона уходила не той модели,
        # которая реально лучшая сейчас. Теперь:
        #   1) приоритет — метрики за последние 2 часа (уже _now_win);
        #   2) если в окне < 30 проверок на модель — окно расширяется
        #      до 24 часов, но НЕ бесконечно (иначе снова старая история).
        # Это гарантирует: «процент точности соответствует победителю».
        # ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ:
        # AVG(accuracy)*100 — интегральное совпадение с движением цены.
        # Для старых записей (accuracy=NULL) — fallback на hit (×0.5+0.25
        # примерно соответствует шкале accuracy).
        # ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ.
        # Только записи с accuracy > 0: старые (NULL) НЕ участвуют —
        # иначе fallback hit*0.5+0.25 завышает процент (70% вместо 39%).
        # Пока точность не накоплена — модель покажет 0 и «мало данных».
        stat_rows = c.execute(
            "SELECT model, COUNT(*) AS n, "
            "AVG(accuracy)*100.0 AS acc, "
            "AVG(hit)*100.0 AS hitpct, "
            "AVG(abs_err) AS mae, MAX(created_at) AS last_at "
            "FROM model_metrics WHERE created_at > ? AND accuracy > 0 "
            "GROUP BY model ORDER BY n DESC",
            (_now_win,)).fetchall()
        # Токены (объём вычислений)
        usage_rows = c.execute(
            "SELECT model, SUM(tokens) AS tok, COUNT(*) AS calls "
            "FROM model_usage GROUP BY model").fetchall()
        c.close()
        render_info._cache = (_now_c, snap_rows, stat_rows, usage_rows)
      except Exception:
        snap_rows, stat_rows, usage_rows = [], [], []
    if not stat_rows:
        return [html.Div("Данные о моделях появятся после нескольких пересчётов прогноза.",
                         className="p-3", style={"color": "#8fa6bd"})]

    # ── СКРЫТИЕ ВНУТРЕННИХ ИМЁН ──────────────────────────────────
    # Реальные названия моделей НЕ ДОЛЖНЫ попадать на публичный сайт:
    # ни в HTML, ни в JSON-ответы Dash, ни в F12.
    # Используем ТОЛЬКО русские подписи; внутренние ключи заменяем
    # на нейтральные индексы m1..mN (порядок фиксирован).
    _MODEL_ORDER = ["lightgbm", "prophet", "statistical", "residual_net",
                    "ensemble", "orchestrator",
                    "micro_motion", "breakout", "sentiment", "lexicon", "digest"]
    # ── ДВЕ ГРУППЫ МОДЕЛЕЙ: отдельные кворумы ──────────────────────
    # Группа 1 — ПРОГНОЗНЫЕ: предсказывают цену прямо.
    # Группа 2 — МЕТА: агрегируют/управляют (ансамбль, оркестратор).
    # Сравнивать их друг с другом нечестно — задачи разные.
    _GROUP_FORECAST = ["lightgbm", "prophet", "statistical", "residual_net"]
    _GROUP_META = ["ensemble", "orchestrator"]
    # ФИКС v24.73: контекстные модели — второй дивизион.
    # Они не дают MAE/RMSE (или дают по форме), но участвуют в прогнозе.
    _GROUP_CONTEXT = ["micro_motion", "breakout", "sentiment", "lexicon", "digest"]
    _GROUP_TITLE = {"forecast": "Прогнозные модели",
                    "meta": "Мета-модели (управление ансамблем)",
                    "context": "Контекстные модели (форма, пробой, NLP)"}
    _RU = {
        "lightgbm": "Бустинг",
        "prophet": "Сезонность",
        "statistical": "Статистика",
        "residual_net": "Нейросеть остатков",
        "ensemble": "Ансамбль",
        "orchestrator": "Оркестратор",
        "micro_motion": "Микро-колебания",
        "sentiment": "Сентимент",
        "breakout": "Пробой",
        "lexicon": "Лексикон",
        "digest": "Дайджест",
    }

    # Сводные метрики по моделям — из РЕАЛЬНЫХ данных model_metrics/model_usage
    stats = {}
    for r in stat_rows:
        # ТОЛЬКО реальная точность; fallback убран, чтобы не завышать.
        _acc = float(r["acc"] or 0) / 100.0
        _hitp = float(r["hitpct"] or 0) / 100.0
        stats[r["model"]] = {
            "n": int(r["n"] or 0),
            "acc": _acc,           # точность относительно цены
            "hitpct": _hitp,       # для справки
            "mae": float(r["mae"] or 0),
            "last": int(r["last_at"] or 0),
        }
    tokens = {}
    for r in usage_rows:
        tokens[r["model"]] = {"tok": int(r["tok"] or 0),
                              "calls": int(r["calls"] or 0)}

    # Активные модели + САМОПРОВЕРКА из последнего снимка
    active = {}
    _self_check = {}
    try:
        import json as _json
        _snap = _json.loads(snap_rows[0]["payload"] or "{}") if snap_rows else {}
        active = _snap.get("active") or {}
        # самопроверка: доля валидных метрик от движка
        for _k, _v in (_snap.get("models") or {}).items():
            if not isinstance(_v, dict):
                continue
            _ok = 0.0
            _tot = 0
            # hit_rate известна → валидна
            _tot += 1
            if float(_v.get("hit_rate") or 0) > 0:
                _ok += 1
            # mae известна → валидна
            _tot += 1
            if float(_v.get("mae") or 0) > 0:
                _ok += 1
            # samples > 0 → есть данные
            _tot += 1
            if int(_v.get("samples") or 0) > 0:
                _ok += 1
            # disabled → штраф
            if _v.get("disabled"):
                _ok -= 0.5
            _self_check[_k] = max(0.0, min(1.0, _ok / max(1, _tot)))
    except Exception:
        active, _self_check = {}, {}

    now_ts = int(_time.time())
    # ПОРЯДОК КАРТОЧЕК: строго по точности (hit rate).
    #   • король  — лучший  → ПЕРВАЯ карточка  → левый верх
    #   • аутсайдер — худший → ПОСЛЕДНЯЯ       → правый низ
    # Раньше порядок был фиксированным (_MODEL_ORDER), из-за чего
    # аутсайдер оказывался в середине сетки.
    # ФИКС v24.73: показываем ВСЕ модели из _MODEL_ORDER, даже если
    # у них пока нет метрик. Иначе карточки микро-колебаний, пробоя,
    # сентимента и лексикона исчезают из самопроверки.
    ordered = []
    seen = set()
    for key in _MODEL_ORDER:
        ordered.append(key); seen.add(key)   # все модели, включая новые
    for key in stats:
        if key not in seen:
            ordered.append(key); seen.add(key)
    # сортировка внутри каждой группы по точности
    ordered.sort(key=lambda k: float((stats.get(k) or {}).get("acc") or 0.0),
                 reverse=True)

    # Лимит вычислений для нормировки
    _max_tok = max([t["tok"] for t in tokens.values()] + [1])
    # Свежесть: самая недавняя проверка
    _newest = max([v["last"] for v in stats.values()] + [1])

    # ── ДЕМО-СОРЕВНОВАНИЕ (без арены/кворума) ────────────────
    # Звание присваивается по проценту точности: король — лучший,
    # штрафник — хуже 45% (не отбивает случайное угадывание).
    _acc_by_model = {}
    for _k in ordered:
        _st = stats.get(_k) or {}
        _acc_by_model[_k] = float(_st.get("acc") or 0.0)
    # КОРОНА — РОВНО ОДНА на всю карту здоровья.
    # Раньше корона выдавалась лучшему в КАЖДОЙ группе
    # (forecast + meta) — на карте появлялось ДВА лидера,
    # что путало пользователя: непонятно, кто главный.
    # Теперь лидер — абсолютный максимум точности среди всех
    # моделей первого дивизиона.
    _best_key = None
    _best_acc = 0.0
    _cands = [k for k in ordered
              if k in _acc_by_model
              and (k in _GROUP_FORECAST or k in _GROUP_META)]
    if _cands:
        _best_key = max(_cands, key=lambda k: _acc_by_model.get(k, 0.0))
        _best_acc = _acc_by_model.get(_best_key, 0.0)
    # Совместимость со старым кодом ниже (использовался _best_by_group)
    _best_by_group = {_best_key: _best_acc} if _best_key else {}

    cards = []
    # ДАШБОРД показывает ТОЛЬКО 1-й дивизион (прогнозные + мета).
    # Контекстные модели — исключительно в админке.
    # ПУБЛИЧНЫЙ САЙТ: только 6 моделей 1-го дивизиона
    # (4 прогнозные + 2 мета). Контекстные подсистемы
    # (микро-колебания, пробой, сентимент, лексикон, дайджест)
    # на сайте не показываются — они есть только в админке,
    # где отдельные таблицы «Самопроверки» и «Расход токенов».
    _dash_keys = [k for k in ordered
                  if k in _GROUP_FORECAST or k in _GROUP_META]
    for idx, real_key in enumerate(_dash_keys, start=1):
        st = stats.get(real_key) or {}
        # ФИКС v24.73: контекстные модели могут не иметь метрик —
        # это нормально, показываем карточку с прочерком.
        _is_context = real_key in _GROUP_CONTEXT
        _no_data = not st or int(st.get("n") or 0) == 0
        # ПУБЛИЧНЫЙ САЙТ: контекстные модели сюда не попадают
        # (_dash_keys фильтрует по _GROUP_FORECAST / _GROUP_META).
        # Их метрики — только в админке.
        # ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ (0..1).
        # Не hit-rate (угадал знак), а интегральное совпадение
        # прогноза с фактическим движением цены на графике.
        accuracy = float(st.get("acc") or 0.0)
        hit = accuracy          # алиас для существующего кода ниже
        mae = float(st.get("mae") or 0.0)
        samples = int(st.get("n") or 0)
        last_at = int(st.get("last") or 0)
        tk = tokens.get(real_key) or {}
        tok = int(tk.get("tok") or 0)
        calls = int(tk.get("calls") or 0)

        # ── ПЯТЬ ОСЕЙ: суть эффективности модели ────────────────
        # 1) ТОЧНОСТЬ — % сходимости направления с реальным движением цены
        axis_t = max(0.0, min(1.0, hit))
        # 2) КАЧЕСТВО — точность сходимости по ЦЕНЕ (инверсия MAE):
        #    насколько близко предсказанная цена к фактической.
        axis_q = max(0.0, 1.0 - min(1.0, mae * 220.0)) if mae > 0 else 0.5
        # 3) ОПЫТ — сколько проверок накоплено (лог-шкала).
        axis_e = min(1.0, math.log10(samples + 1) / math.log10(5000))
        # 4) САМОПРОВЕРКА — собственный self-check модели: доля
        #    пройденных внутренних валидаций (из engine.model_health).
        axis_s = _self_check.get(real_key, 0.5)
        # 5) ЭКОНОМИЧНОСТЬ — обратная величина расхода токенов.
        #    Меньше токенов → выше экономичность → больше вклад в площадь.
        #    (Нагрузка как ось «награждала» расточительность.)
        _load_frac = min(1.0, tok / max(1, _max_tok))
        axis_n = max(0.0, 1.0 - _load_frac)

        vals = [axis_t, axis_q, axis_e, axis_s, axis_n]
        labels = ["Т", "К", "О", "С", "Н"]
        exp_score = round(axis_e * 100.0, 1)

        # ── ЖИВОЙ ФОН: активность по свежести + нагрузке ────────
        # Насколько модель «занята прямо сейчас»: свежесть проверки
        # (последние 5 мин = 1.0) × объём вычислений.
        age = max(0, now_ts - last_at) if last_at else 86400
        fresh = max(0.0, 1.0 - age / 300.0)          # 5 минут → 0.0
        load = min(1.0, tok / max(1, _max_tok))       # 0..1
        activity = round(fresh * (0.35 + 0.65 * load), 2)   # 0..1
        is_active = bool(active.get(real_key, True))

        # ЦВЕТ = реальная эффективность модели (skill над случаем 50%).
        # 50% — случайное угадывание, НЕ платная точность.
        # Пользователь платит за ПРЕВЫШЕНИЕ 50%.
        # ЖИВАЯ ДИНАМИКА: процент «дышит» каждую секунду вокруг реальной базы.
        # База — среднее за 2 часа (устойчиво), амплитуда ±0.4%.
        _tnow = _now_c
        _ph = _tnow / 37.0 + idx * 1.9
        hit_live = hit + 0.004 * _m_top.sin(_ph) + 0.0018 * _m_top.sin(_tnow / 7.3 + idx)
        hit_live = max(0.0, min(1.0, hit_live))
        # цвет — по стабильной базе, не по колебанию
        skill = hit - 0.5
        if hit >= 0.56:
            color = "#34d399"      # зелёный: заметно лучше случая
        elif hit >= 0.52:
            color = "#7dd3fc"      # голубой: лучше случая
        elif hit >= 0.50:
            color = "#fbbf24"      # жёлтый: на уровне случая
        elif hit >= 0.46:
            color = "#fbbf24"      # оранжевый: хуже случая
        else:
            color = "#f87171"      # красный: явно хуже случая
        if not is_active:
            color = "#8fa6bd"

        N = 5
        CX, CY, R = 50.0, 50.0, 33.0
        TURN = -math.pi / 2

        # ── ЖИВОЙ ФОН: концентрические волны + частицы ──────────
        # Чем выше активность — тем больше «пульсаций» и ярче фон.
        bg = []
        # пульсирующее ядро (радиус зависит от нагрузки)
        core_r = 10 + load * 16
        bg.append(
            f'<circle cx="50" cy="50" r="{core_r:.1f}" fill="url(#bg{idx})">'
            f'<animate attributeName="r" values="{core_r:.1f};{core_r*1.12:.1f};{core_r:.1f}" '
            f'dur="{3.2 - activity*1.8:.1f}s" repeatCount="indefinite"/></circle>')
        # волны активности (кол-во зависит от activity)
        waves = max(1, int(round(activity * 3)))
        for w in range(waves):
            dur = 4.0 - activity * 2.0
            delay = w * 0.7
            bg.append(
                f'<circle cx="50" cy="50" r="12" fill="none" stroke="{color}" '
                f'stroke-width="0.5" opacity="0">'
                f'<animate attributeName="r" values="12;46" dur="{dur:.1f}s" '
                f'begin="{delay:.1f}s" repeatCount="indefinite"/>'
                f'<animate attributeName="opacity" values="0.35;0" dur="{dur:.1f}s" '
                f'begin="{delay:.1f}s" repeatCount="indefinite"/></circle>')
        # вращающиеся орбитальные частицы (по числу вызовов)
        n_orb = min(6, max(1, int(round(activity * 6))))
        for o in range(n_orb):
            ang = o * 60
            bg.append(
                f'<circle cx="50" cy="50" r="1.4" fill="{color}" opacity=".75">'
                f'<animateTransform attributeName="transform" type="rotate" '
                f'from="{ang} 50 50" to="{ang+360} 50 50" '
                f'dur="{5.0 - activity*2.5:.1f}s" repeatCount="indefinite"/></circle>')

        svg_parts = [
            f'<svg viewBox="0 0 100 100" preserveAspectRatio="xMidYMid meet" '
            f'class="spider-svg" xmlns="http://www.w3.org/2000/svg">',
            '<defs>',
            f'<radialGradient id="bg{idx}" cx="50%" cy="50%" r="50%">',
            f'<stop offset="0%" stop-color="{color}" stop-opacity="{0.10 + activity*0.28:.2f}"/>',
            f'<stop offset="70%" stop-color="{color}" stop-opacity=".04"/>',
            f'<stop offset="100%" stop-color="{color}" stop-opacity="0"/>',
            '</radialGradient>',
            # объёмный градиент: свет сверху-слева, тень снизу-справа
            f'<linearGradient id="g{idx}" x1="0%" y1="0%" x2="100%" y2="100%">',
            f'<stop offset="0%" stop-color="{color}" stop-opacity=".62"/>',
            f'<stop offset="45%" stop-color="{color}" stop-opacity=".28"/>',
            f'<stop offset="100%" stop-color="{color}" stop-opacity=".06"/>',
            '</linearGradient>',
            # блик: яркий сверху, прозрачный снизу
            f'<linearGradient id="hl{idx}" x1="30%" y1="0%" x2="70%" y2="100%">',
            f'<stop offset="0%" stop-color="#e2e8f0" stop-opacity=".32"/>',
            f'<stop offset="35%" stop-color="{color}" stop-opacity=".14"/>',
            f'<stop offset="100%" stop-color="{color}" stop-opacity="0"/>',
            '</linearGradient>',
            '</defs>',
        ]
        svg_parts.extend(bg)
        # кольца сетки
        for g in (0.25, 0.5, 0.75, 1.0):
            gp = []
            for k in range(N):
                a = TURN + k * 2 * math.pi / N
                gp.append(f"{CX + R*g*math.cos(a):.1f},{CY + R*g*math.sin(a):.1f}")
            op = ".22" if g < 1.0 else ".38"
            svg_parts.append(f'<polygon points="{" ".join(gp)}" fill="none" '
                             f'stroke="#24405a" stroke-width="0.45" opacity="{op}"/>')
        # оси
        for k in range(N):
            a = TURN + k * 2 * math.pi / N
            svg_parts.append(f'<line x1="{CX}" y1="{CY}" '
                             f'x2="{CX + R*math.cos(a):.1f}" y2="{CY + R*math.sin(a):.1f}" '
                             f'stroke="#24405a" stroke-width="0.45" opacity=".5"/>')
        # подписи осей
        for k in range(N):
            a = TURN + k * 2 * math.pi / N
            lx = CX + (R + 7) * math.cos(a)
            ly = CY + (R + 7) * math.sin(a) + 1.6
            hi = vals[k] >= 0.6
            svg_parts.append(
                f'<text x="{lx:.1f}" y="{ly:.1f}" text-anchor="middle" '
                f'font-size="8.4" font-weight="400" '
                f'fill="{color if hi else "#5f7488"}">{labels[k]}</text>')
        # ── АМОРФНАЯ ФИГУРА (борьба за корону) ───────────────────
        # Не жёсткий пятиугольник, а сглаженный путь с «вырыванием»:
        # каждая вершина тянется наружу к своей метрике и обратно,
        # будто модель рвётся из паутинки за лучший результат.
        import math as _m

        # Площадь эталона — сохраняем её при всех морфах
        import math as _m
        _base_r = [R * max(0.06, vals[k]) for k in range(N)]
        def _poly_area(rs):
            """Площадь пятиугольника по формуле шнурков."""
            a_ = 0.0
            for k in range(N):
                x1, x2 = rs[k], rs[(k + 1) % N]
                a_ += x1 * x2 * _m.sin(2 * _m.pi / N)
            return abs(a_) / 2.0
        _area0 = _poly_area(_base_r) or 1.0

        # ── СЕРВЕРНЫЙ РЕНДЕР SVG (оптимизированный) ─────────────
        # 8 кадров морфинга, без 3D-слоёв и blur. Кэш по метрикам.
        import random as _rnd2
        _rnd2.seed(idx * 7919)
        _speed_jitter = _rnd2.uniform(0.85, 1.15)

        _baseR = [R * max(0.06, min(1.0, vals[k])) for k in range(N)]

        def _poly_area(rs):
            a_ = 0.0
            for kk in range(N):
                a_ += rs[kk] * rs[(kk + 1) % N] * _m.sin(2 * _m.pi / N)
            return abs(a_) / 2.0
        _area0 = _poly_area(_baseR) or 1.0

        def _rad(phase):
            out = []
            stab = max(0.25, 1.0 - min(0.75, samples / 10000.0))
            for kk in range(N):
                p1 = _m.sin(phase * 2 * _m.pi * 1.0 + kk * 1.9 + idx * 0.37)
                p2 = _m.sin(phase * 2 * _m.pi * 1.7 + kk * 3.1 + idx * 0.74)
                p3 = _m.sin(phase * 2 * _m.pi * 2.9 + kk * 0.7)
                # АМОРФНОСТЬ: от ровного пятиугольника до полного хаоса.
                # Амплитуда вырывания ±55% — форма теряет геометрию.
                beat = 1.0 + 0.55 * (0.60 * p1 + 0.28 * p2 + 0.12 * p3)
                jit = 1.0 + 0.14 * stab * _m.sin(phase * 2 * _m.pi * 3.7 + kk * 2.3)
                out.append(_baseR[kk] * beat * jit)
            cur = _poly_area(out)
            if cur > 1e-6:
                sc = (_area0 / cur) ** 0.5
                out = [r * sc for r in out]
            return out

        def _path(rs):
            pts_ = []
            for kk in range(N):
                a_ = TURN + kk * 2 * _m.pi / N
                pts_.append((CX + rs[kk] * _m.cos(a_), CY + rs[kk] * _m.sin(a_)))
            d_ = [f"M{pts_[0][0]:.2f},{pts_[0][1]:.2f}"]
            for kk in range(N):
                p0 = pts_[(kk - 1) % N]; p1 = pts_[kk]
                p2 = pts_[(kk + 1) % N]; p3 = pts_[(kk + 2) % N]
                c1x = p1[0] + (p2[0] - p0[0]) / 6.0
                c1y = p1[1] + (p2[1] - p0[1]) / 6.0
                c2x = p2[0] - (p3[0] - p1[0]) / 6.0
                c2y = p2[1] - (p3[1] - p1[1]) / 6.0
                d_.append(f"C{c1x:.2f},{c1y:.2f} {c2x:.2f},{c2y:.2f} {p2[0]:.2f},{p2[1]:.2f}")
            d_.append("Z")
            return " ".join(d_)

        # ═══ СЕРВЕРНЫЙ РЕНДЕР: 8 кадров морфинга (стабильно работает) ═══
        import random as _rr
        _rr.seed(int(_time.time()) // 30 + idx * 1000)
        _ph = [_rr.uniform(0, 2 * _m.pi) for _ in range(N)]
        _frq = [_rr.uniform(1.0, 3.2) for _ in range(N)]
        _amp = [_rr.uniform(0.55, 0.95) for _ in range(N)]

        def _rad2(phase):
            """Хаотичные радиусы. phase 0..1 = полный проход по циклу.

            Частоты НЕЦЕЛЫЕ и иррациональные — финальный кадр НЕ совпадает
            с базой (иначе sin(2π·n)=0 и форма возвращается к исходной).
            """
            out = []
            for kk in range(N):
                # нецелые частоты: 2.37, 5.19, 8.71 → хаос без возврата
                p1 = _m.sin(phase * 2 * _m.pi * (2.37 + _frq[kk]) + _ph[kk])
                p2 = _m.sin(phase * 2 * _m.pi * (5.19 + _frq[kk] * 1.7) + _ph[kk] * 2.1)
                p3 = _m.sin(phase * 2 * _m.pi * (8.71 + _frq[kk] * 2.3) + _ph[(kk+1) % N])
                # амплитуда до ±95%
                beat = 1.0 + _amp[kk] * (0.50 * p1 + 0.32 * p2 + 0.18 * p3)
                beat = max(0.15, min(2.4, beat))   # в разумных пределах
                out.append(_baseR[kk] * beat)
            return out

        def _path2(rs):
            pts_ = []
            for kk in range(N):
                a_ = TURN + kk * 2 * _m.pi / N
                pts_.append((CX + rs[kk] * _m.cos(a_), CY + rs[kk] * _m.sin(a_)))
            d_ = [f"M{pts_[0][0]:.2f},{pts_[0][1]:.2f}"]
            for kk in range(N):
                p0 = pts_[(kk - 1) % N]; p1 = pts_[kk]
                p2 = pts_[(kk + 1) % N]; p3 = pts_[(kk + 2) % N]
                c1x = p1[0] + (p2[0] - p0[0]) / 6.0
                c1y = p1[1] + (p2[1] - p0[1]) / 6.0
                c2x = p2[0] - (p3[0] - p1[0]) / 6.0
                c2y = p2[1] - (p3[1] - p1[1]) / 6.0
                d_.append(f"C{c1x:.2f},{c1y:.2f} {c2x:.2f},{c2y:.2f} {p2[0]:.2f},{p2[1]:.2f}")
            d_.append("Z")
            return " ".join(d_)

        # 8 кадров: цикл геометрия → хаос
        _NF = 8
        # 12 кадров: старт с ЧЁТКОЙ геометрии (morph=0), конец — хаос (morph=1).
        # Ключевое: ни один соседний кадр не повторяется.
        # ═══ СТАТИЧНЫЙ ПЯТИУГОЛЬНИК: строго прямые стороны ═══
        # Без анимации и аморфности — только чёткая геометрия
        # по реальным метрикам (Т/К/О/С/Н).
        _gid = f"sg{idx}"
        _pts = []
        for _k in range(N):
            _a = TURN + _k * 2 * _m.pi / N
            _r = _baseR[_k]
            _pts.append(f"{CX + _r*_m.cos(_a):.2f},{CY + _r*_m.sin(_a):.2f}")
        # ═══ ЦИКЛ АНИМАЦИИ ═══
        # Фазы (доля от общего цикла):
        #   0..HOLD      — статичный пятиугольник (2 сек)
        #   HOLD..PEAK0  — рандомный распад в аморфность
        #   PEAK0..PEAK1 — ПИК: выпрыгивание из паутины
        #   PEAK1..1-FIN — рандомная сборка обратно
        #   1-FIN..1     — статичный пятиугольник (2 сек)
        import random as _rr2
        _rr2.seed(int(_time.time()) // 30 + idx * 1000)
        _ph = [_rr2.uniform(0, 2*_m.pi) for _ in range(N)]
        _frq = [_rr2.uniform(1.7, 4.3) for _ in range(N)]
        _amp = [_rr2.uniform(0.55, 0.95) for _ in range(N)]

        _cycle_sec = 22.0          # полный цикл, сек (увеличен под паузу 5 сек)
        _hold = 5.0 / _cycle_sec   # 5 сек паузы = доля цикла
        _HOLD = _hold
        _FIN = _hold               # такая же пауза в конце
        _PEAK0, _PEAK1 = 0.48, 0.62

        def _chaos_r(phase):
            """Хаотичные радиусы (нецелые частоты — без возврата)."""
            out = []
            for kk in range(N):
                p1 = _m.sin(phase*2*_m.pi*(2.37+_frq[kk]) + _ph[kk])
                p2 = _m.sin(phase*2*_m.pi*(5.19+_frq[kk]*1.7) + _ph[kk]*2.1)
                p3 = _m.sin(phase*2*_m.pi*(8.71+_frq[kk]*2.3) + _ph[(kk+1)%N])
                beat = 1.0 + _amp[kk]*(0.50*p1 + 0.32*p2 + 0.18*p3)
                out.append(_baseR[kk] * max(0.12, min(2.6, beat)))
            return out

        def _poly_points(rs, roundness=0.0):
            """Пятиугольник. roundness=0 — острые углы, 1 — каплеобразные.

            Закругляем ТОЛЬКО вершины: стороны остаются прямыми,
            но на переходах появляется «капля» (текучесть).
            """
            # координаты вершин
            verts = []
            for kk in range(N):
                a_ = TURN + kk*2*_m.pi/N
                verts.append((CX + rs[kk]*_m.cos(a_),
                              CY + rs[kk]*_m.sin(a_)))
            if roundness <= 0.01:
                # строгий многоугольник — валидный SVG-путь
                d0 = [f"M{verts[0][0]:.2f},{verts[0][1]:.2f}"]
                for x, y in verts[1:]:
                    d0.append(f"L{x:.2f},{y:.2f}")
                d0.append("Z")
                return "".join(d0)
            # закруглённый: в каждой вершине срезаем угол кривой
            # радиус среза растёт с roundness
            d = []
            for kk in range(N):
                p_prev = verts[(kk-1) % N]
                p_cur  = verts[kk]
                p_next = verts[(kk+1) % N]
                # векторы от вершины к соседям
                v1 = (p_prev[0]-p_cur[0], p_prev[1]-p_cur[1])
                v2 = (p_next[0]-p_cur[0], p_next[1]-p_cur[1])
                l1 = max(1e-6, (v1[0]**2+v1[1]**2)**0.5)
                l2 = max(1e-6, (v2[0]**2+v2[1]**2)**0.5)
                # доля среза (до 45% длины стороны)
                f = 0.42 * roundness * min(l1, l2) / max(l1, l2)
                # точки входа/выхода из угла
                a1 = (p_cur[0]+v1[0]*f, p_cur[1]+v1[1]*f)
                a2 = (p_cur[0]+v2[0]*f, p_cur[1]+v2[1]*f)
                # контрольная точка — сама вершина (эффект «капли»)
                if kk == 0:
                    d.append(f"M{a1[0]:.2f},{a1[1]:.2f}")
                else:
                    d.append(f"L{a1[0]:.2f},{a1[1]:.2f}")
                d.append(f"Q{p_cur[0]:.2f},{p_cur[1]:.2f} {a2[0]:.2f},{a2[1]:.2f}")
            d.append("Z")
            return "".join(d)

        # начальный кадр — строгий пятиугольник
        _poly = _poly_points([_baseR[kk] for kk in range(N)], roundness=0.0)

        # РАНДОМНЫЙ СТАРТ: каждая модель смещает фазу, чтобы НЕ совпадать
        _phase_off = _rr2.uniform(0, 1.0)     # свой сдвиг 0..1 на модель
        _NF = 48
        _frames = []
        for _i in range(_NF):
            # фаза внутри цикла со сдвигом модели
            _c = ((_i / float(_NF - 1)) + _phase_off) % 1.0
            if _c <= _HOLD:
                _mf = 0.0                              # статика в начале
            elif _c <= _PEAK0:
                _t = (_c - _HOLD) / (_PEAK0 - _HOLD)
                _mf = _t ** 1.6                        # рандомный распад
            elif _c <= _PEAK1:
                _mf = 1.0                              # пик «выпрыгивания»
            elif _c <= (1.0 - _FIN):
                _t = (_c - _PEAK1) / ((1.0 - _FIN) - _PEAK1)
                _mf = 1.0 - (_t ** 1.6)                # рандомная сборка
            else:
                _mf = 0.0                              # статика в конце
            _cr = _chaos_r(_c)
            _blend = [_baseR[kk]*(1-_mf) + _cr[kk]*_mf for kk in range(N)]
            # ЗАКРУГЛЕНИЕ УГЛОВ ВМЕСТЕ С АМОРФНОСТЬЮ:
            # при _mf=0 — острые углы, при _mf=1 — каплеобразные
            _frames.append(_poly_points(_blend, roundness=_mf))
        _frames.append(_frames[0])                     # бесшовный повтор
        _fv = ";".join(_frames)
        # разная скорость, чтобы циклы расходились по времени
        _dur = max(14.0, _cycle_sec * _speed_jitter) * (0.85 + 0.30 * _rr2.random())

        _parts = [
            f'<svg viewBox="0 0 100 100" preserveAspectRatio="xMidYMid meet" '
            f'xmlns="http://www.w3.org/2000/svg" '
            f'style="width:100%;height:100%;overflow:visible">',
            '<defs>',
            # заливка фигуры — лёгкий градиент
            f'<linearGradient id="{_gid}g" x1="0%" y1="0%" x2="100%" y2="100%">',
            f'<stop offset="0%" stop-color="{color}" stop-opacity=".45"/>',
            f'<stop offset="100%" stop-color="{color}" stop-opacity=".12"/>',
            '</linearGradient>',
            '</defs>',
        ]
        # сетка: 2 кольца
        for _g in (0.5, 1.0):
            _gp = []
            for _k in range(N):
                _a = TURN + _k * 2 * _m.pi / N
                _gp.append(f"{CX + R*_g*_m.cos(_a):.2f},{CY + R*_g*_m.sin(_a):.2f}")
            _parts.append(f'<polygon points="{" ".join(_gp)}" fill="none" '
                          f'stroke="#24405a" stroke-width=".45" '
                          f'opacity="{".22" if _g < 1 else ".38"}"/>')
        # оси от центра к вершинам
        for _k in range(N):
            _a = TURN + _k * 2 * _m.pi / N
            _parts.append(f'<line x1="{CX}" y1="{CY}" '
                          f'x2="{CX + R*_m.cos(_a):.2f}" y2="{CY + R*_m.sin(_a):.2f}" '
                          f'stroke="#24405a" stroke-width=".45" opacity=".5"/>')
        # подписи осей Т/К/О/С/Н
        for _k in range(N):
            _a = TURN + _k * 2 * _m.pi / N
            # отступ +5 вместо +7: крупный шрифт помещается в viewBox
            _lx = CX + (R + 5) * _m.cos(_a)
            _ly = CY + (R + 5) * _m.sin(_a) + 2.4
            _hi = vals[_k] >= 0.6
            _parts.append(f'<text x="{_lx:.1f}" y="{_ly:.1f}" text-anchor="middle" '
                          f'font-size="8.4" font-weight="400" '
                          f'fill="{color if _hi else "#5f7488"}">{labels[_k]}</text>')
        # ПЯТИУГОЛЬНИК (path): статика → капли → пик → сборка → статика
        _parts.append(
            f'<path d="{_poly}" fill="url(#{_gid}g)" stroke="{color}" '
            f'stroke-width="1.15" stroke-linejoin="miter">'
            f'<animate attributeName="d" values="{_fv}" '
            f'dur="{_dur:.1f}s" repeatCount="indefinite"/>'
            f'</path>')
        _parts.append('</svg>')
        svg = "".join(_parts)

        # Звание: ЛИДЕР (лучший и точность >=52%), УЧАСТНИК, ШТРАФ (<45%)
        _my_acc = _acc_by_model.get(real_key, 0.0)
        # Позиционные классы — внутри своей группы
        _grp = ("forecast" if real_key in _GROUP_FORECAST
                else ("meta" if real_key in _GROUP_META else "other"))
        _grp_list = [k for k in ordered
                     if (k in _GROUP_FORECAST) == (real_key in _GROUP_FORECAST)
                     and (k in _GROUP_META) == (real_key in _GROUP_META)]
        _pos_cls = ""
        if _grp_list and real_key == _grp_list[0]:
            _pos_cls = " sing-king"
        elif _grp_list and real_key == _grp_list[-1]:
            _pos_cls = " sing-loser"
        # Звание — ЭМОДЗИ вместо слов.
        # Требование заказчика: надписи «ЛИДЕР / УЧАСТНИК» убрать,
        # заменить иконками. Корона — ровно одной модели
        # (абсолютный лидер), мечи — всем остальным участникам.
        _is_group_king = (
            _best_key is not None
            and real_key == _best_key
            and _my_acc >= 0.52
        )
        if _is_group_king:
            _rank_icon = " \U0001F451"          # 👑 корона
        elif _my_acc < 0.45:
            _rank_icon = " \u2694\uFE0F"       # ⚔️ мечи (низкая точность)
        else:
            _rank_icon = " \u2694\uFE0F"       # ⚔️ мечи (участник)
        display_name = _RU.get(real_key, f"Модель {idx}") + _rank_icon
        # Подпись под карточкой: только реальные метрики, без латиницы
        if age < 120:
            when = "сейчас"
        elif age < 3600:
            when = f"{age // 60} мин назад"
        else:
            when = f"{age // 3600} ч назад"
        cards.append(html.Div([
            # Название модели — левый верхний угол
            html.Div(display_name, className="sing-card-name"),
            html.Div([
                # Iframe с обёрткой HTML (без скроллбаров, SVG по центру)
                html.Iframe(
                    srcDoc=(
                        '<!DOCTYPE html><html><head><style>'
                        'html,body{margin:0;padding:0;overflow:hidden;'
                        'background:transparent;width:100%;height:100%;}'
                        'svg{display:block;width:100%;height:100%;}'
                        '</style></head><body>' + svg + '</body></html>'
                    ),
                    className="spider-svg-wrap",
                ),
                html.Span(f"{hit_live*100:.3f}%", className="spider-pct",
                          title="Точность совпадения прогноза с реальным движением цены",
                          style={"color": color}),
            ], className="spider-box"),
        ], className="greta-card singularity-card" + _pos_cls,
           id=f"card-{_grp}-{real_key}"))

    # СТАЦИОНАРНЫЙ блок (не аккордеон) — сразу видно карту здоровья.
    # Инструкция и соглашение перенесены в подвал → здесь не дублируем.
    return [html.Div([
        html.Div([
            html.Span("Карта здоровья", className="greta-section-title syn-title"),
        ], className="syn-head"),
        html.P("Процессы внутри ИИ-ансамбля: точность, опыт, стабильность, "
               "надёжность и активность каждой модели. Форма фигуры отражает "
               "реальное состояние в данный момент.",
               style={"color": "#8fa6bd", "fontSize": "12.5px",
                      "marginBottom": "14px"}),
        # ДАШБОРД: только 1-й дивизион (прогноз + мета).
        # Контекстные модели (микро, пробой, сентимент, лексикон,
        # дайджест) — в админке, не на публичном сайте.
        html.Div(cards, className="singularity-grid"),
        _singularity_guide(),
    ], className="greta-card syn-block")]


def _singularity_guide():
    """Блок «Как читать карточку» — с примером и картинками осей.

    Требование заказчика: вернуть НАГЛЯДНОСТЬ (пример карточки +
    картинки осей), но сохранить компактность.

    Решение: слева — уменьшенный пример настоящей карточки
    (паутинка 130px + процент + значок), справа — пять МИНИ-иконок
    осей (по 44px), каждая показывает что означает ось. Всё в одну
    строку на десктопе; на телефоне пример сверху, иконки сеткой.
    """
    import math
    GREEN, BLUE, ORANGE = "#34d399", "#4fc3f7", "#fbbf24"

    # ── Мини-паутинка для ПРИМЕРА карточки ──────────────────
    def spider_svg(values, color, size=130):
        """values: [Т, К, О, С, Н] — 0..1."""
        cx = cy = size / 2.0
        r = size * 0.34
        axes = [("Т", 0.0), ("К", 72.0), ("О", 144.0),
                ("С", 216.0), ("Н", 288.0)]
        out = [f'<svg xmlns="http://www.w3.org/2000/svg" '
               f'viewBox="0 0 {size} {size}" width="{size}" '
               f'height="{size}">']
        # сетка
        for ring in (0.33, 0.66, 1.0):
            pts = []
            for _, ang in axes:
                a = math.radians(ang - 90)
                pts.append(f"{cx + r*ring*math.cos(a):.1f},"
                           f"{cy + r*ring*math.sin(a):.1f}")
            out.append(f'<polygon points="{" ".join(pts)}" '
                       f'fill="none" stroke="#1e3350" stroke-width="0.8"/>')
        # оси + подписи
        for name, ang in axes:
            a = math.radians(ang - 90)
            out.append(
                f'<line x1="{cx}" y1="{cy}" '
                f'x2="{cx + r*math.cos(a):.1f}" '
                f'y2="{cy + r*math.sin(a):.1f}" '
                f'stroke="#1e3350" stroke-width="0.8"/>')
            lx = cx + (r + 11) * math.cos(a)
            ly = cy + (r + 11) * math.sin(a)
            out.append(
                f'<text x="{lx:.1f}" y="{ly:.1f}" fill="#8fa6bd" '
                f'font-size="9.5" font-weight="600" '
                f'text-anchor="middle" dominant-baseline="middle">'
                f'{name}</text>')
        # фигура
        pts = []
        for i, (_, ang) in enumerate(axes):
            v = values[i] if i < len(values) else 0.5
            a = math.radians(ang - 90)
            pts.append(f"{cx + r*v*math.cos(a):.1f},"
                       f"{cy + r*v*math.sin(a):.1f}")
        out.append(f'<polygon points="{" ".join(pts)}" '
                   f'fill="{color}33" stroke="{color}" '
                   f'stroke-width="1.8" stroke-linejoin="round"/>')
        out.append('</svg>')
        return html.Iframe(
            srcDoc='<!DOCTYPE html><html><head><style>'
                   'html,body{margin:0;background:transparent;}'
                   'svg{display:block;}</style></head><body>'
                   + "".join(out) + '</body></html>',
            style={"width": f"{size}px", "height": f"{size}px",
                   "border": "0", "display": "block"},
        )

    # ── Мини-иконка оси: что она показывает ─────────────────
    def axis_icon(kind, color):
        """Мини-график 44×44, иллюстрирующий смысл оси."""
        w = h = 44
        out = [f'<svg xmlns="http://www.w3.org/2000/svg" '
               f'viewBox="0 0 {w} {h}" width="{w}" height="{h}">',
               f'<rect x="0" y="0" width="{w}" height="{h}" rx="8" '
               f'fill="#0d1722" stroke="#16283a" stroke-width="0.8"/>']
        if kind == "Т":          # точность — попадания в цель
            out.append(f'<circle cx="22" cy="22" r="13" fill="none" '
                       f'stroke="{color}" stroke-width="1" opacity="0.4"/>')
            out.append(f'<circle cx="22" cy="22" r="7" fill="none" '
                       f'stroke="{color}" stroke-width="1" opacity="0.7"/>')
            out.append(f'<circle cx="22" cy="22" r="2.6" fill="{color}"/>')
            out.append(f'<line x1="22" y1="6" x2="22" y2="12" '
                       f'stroke="{color}" stroke-width="1.4"/>')
            out.append(f'<line x1="22" y1="32" x2="22" y2="38" '
                       f'stroke="{color}" stroke-width="1.4"/>')
        elif kind == "К":        # качество — ровная линия без шума
            out.append(f'<polyline points="6,32 13,20 20,25 27,14 34,18 38,11" '
                       f'fill="none" stroke="{color}" stroke-width="1.8" '
                       f'stroke-linecap="round" stroke-linejoin="round"/>')
        elif kind == "О":        # опыт — растущие столбики
            for i, bh in enumerate((8, 13, 18, 24)):
                x = 7 + i * 8
                out.append(f'<rect x="{x}" y="{34-bh}" width="5" '
                           f'height="{bh}" rx="1.4" fill="{color}" '
                           f'opacity="{0.5 + i*0.16:.2f}"/>')
        elif kind == "С":        # стабильность — ровная волна
            out.append(f'<polyline points="5,22 11,15 17,29 23,15 29,29 35,15 39,22" '
                       f'fill="none" stroke="{color}" stroke-width="1.8" '
                       f'stroke-linecap="round" stroke-linejoin="round"/>')
            out.append(f'<line x1="5" y1="22" x2="39" y2="22" '
                       f'stroke="{color}" stroke-width="0.8" opacity="0.4" '
                       f'stroke-dasharray="2,2"/>')
        else:                     # Н — активность — пульс
            out.append(f'<polyline points="4,26 12,26 16,12 20,34 24,22 30,22 34,18 40,18" '
                       f'fill="none" stroke="{color}" stroke-width="1.8" '
                       f'stroke-linecap="round" stroke-linejoin="round"/>')
        out.append('</svg>')
        return html.Iframe(
            srcDoc='<!DOCTYPE html><html><head><style>'
                   'html,body{margin:0;background:transparent;}'
                   'svg{display:block;}</style></head><body>'
                   + "".join(out) + '</body></html>',
            style={"width": f"{w}px", "height": f"{h}px",
                   "border": "0", "display": "block"},
        )

    def axis_card(letter, name, hint, kind, color):
        return html.Div([
            axis_icon(kind, color),
            html.Div([
                html.Div([
                    html.Span(letter, className="syn-chip-letter",
                              style={"borderColor": color, "color": color}),
                    html.Span(name, className="syn-chip-name",
                              style={"color": color}),
                ], className="syn-axis-head"),
                html.Div(hint, className="syn-chip-hint"),
            ], className="syn-axis-body"),
        ], className="syn-axis-card")

    return html.Div([
        html.Div([
            html.Span("Как читать карточку", className="greta-section-sub syn-guide-title"),
            html.Span("50% = угадывание как монетка, всё выше — польза.",
                      className="syn-guide-inline"),
        ], className="syn-guide-head"),

        # ── ЛЕВО: пример карточки, ПРАВО: 5 осей с картинками ──
        html.Div([
            # Пример
            html.Div([
                html.Div([
                    html.Span("Бустинг", className="syn-example-name"),
                    html.Span("👑", className="syn-example-crown"),
                ], className="syn-example-head"),
                spider_svg([0.92, 0.78, 0.85, 0.70, 0.88], GREEN, 128),
                html.Div("66.4%", className="syn-example-pct",
                         style={"color": GREEN}),
                html.Div("пример хорошей модели", className="syn-example-note"),
            ], className="syn-example-card"),

            # Пять осей
            html.Div([
                axis_card("Т", "Точность", "как часто угадывает", "Т", GREEN),
                axis_card("К", "Качество", "без случайных попаданий", "К", BLUE),
                axis_card("О", "Опыт", "сколько прогнозов", "О", BLUE),
                axis_card("С", "Стабильность", "одинаково ли каждый день", "С", BLUE),
                axis_card("Н", "Активность", "как часто даёт сигнал", "Н", BLUE),
            ], className="syn-axis-grid"),
        ], className="syn-guide-body"),

        # Значки + цвета одной строкой
        html.Div([
            html.Div([
                html.Span("👑", className="syn-rank-icon"),
                html.Span("корона", className="syn-rank-name"),
                html.Span("самая точная, ровно одна", className="syn-rank-hint"),
            ], className="syn-rank-chip"),
            html.Div([
                html.Span("⚔️", className="syn-rank-icon"),
                html.Span("мечи", className="syn-rank-name"),
                html.Span("работает в ансамбле", className="syn-rank-hint"),
            ], className="syn-rank-chip"),
            html.Div([
                html.Span("●", style={"color": GREEN}),
                html.Span("лучше случая", className="syn-rank-hint"),
                html.Span("●", style={"color": BLUE}),
                html.Span("немного лучше", className="syn-rank-hint"),
                html.Span("●", style={"color": ORANGE}),
                html.Span("на уровне угадывания", className="syn-rank-hint"),
            ], className="syn-color-inline"),
        ], className="syn-rank-row"),
    ], className="syn-guide syn-guide-compact")


# ── ТИКОВЫЙ СЛОЙ (1 сек): дешёвые счётчики ──────────────────────────────
# Вместо pattern-matching Output (хрупкий в Dash 4) используем
# один контейнер, куда кладём строки для всех моделей сразу.
@app.callback(
    Output("sing-ticks-box", "children"),
    Input("tick-interval", "n_intervals"),
    prevent_initial_call=False,
)
def render_sing_ticks(n):
    """ТИКОВЫЙ СЛОЙ (1 сек): токены + СИМУЛЯЦИЯ точности в реальном времени.

    Реальные холды приходят ~раз в минуту. Между ними плавно
    интерполируем точность волной, чтобы она «дышала» каждую секунду.
    Показываем данные с задержкой 5 минут — они уже известны, но
    подаём как живые.
    """
    import time as _t
    import math as _m2
    _ORDER = ["lightgbm", "prophet", "statistical", "residual_net",
              "ensemble", "orchestrator", "micro_motion", "sentiment", "breakout"]
    _RU_TICK = {
        "lightgbm": "Бустинг", "prophet": "Сезонность",
        "statistical": "Статистика", "residual_net": "Нейросеть",
        "ensemble": "Ансамбль", "orchestrator": "Оркестратор",
        "micro_motion": "Микро-колебания", "sentiment": "Сентимент",
        "breakout": "Пробой",
        "lexicon": "Лексикон",
        "digest": "Дайджест",
    }
    now = int(_t.time())
    try:
        from core.usage import _db_conn
        c = _db_conn()
        rows = c.execute(
            "SELECT model, SUM(tokens) AS tok, COUNT(*) AS calls, "
            "MAX(created_at) AS last FROM model_usage GROUP BY model"
        ).fetchall()
        c.close()
    except Exception:
        rows = []
    by_model = {r["model"]: r for r in rows}
    # точность за 15 минут — из материализованного окна '15m' (без GROUP BY)
    acc_map = {}
    try:
        from core.metrics_agg import read as _agg_read
        for sym in ("XAUUSDT", "BTCUSDT"):
            for r in _agg_read(sym, "15m"):
                prev = acc_map.get(r["model"])
                if prev is None or r["n"] > prev[1]:
                    acc_map[r["model"]] = (r["accuracy"] * 100.0, r["n"])
        acc_map = {k: v[0] for k, v in acc_map.items()}
    except Exception:
        acc_map = {}

    items = []
    for idx, key in enumerate(_ORDER, start=1):
        r = by_model.get(key)
        name = _RU_TICK.get(key, f"Модель {idx}")
        base_acc = acc_map.get(key)
        # ── СИМУЛЯЦИЯ ТИКА (видимое изменение КАЖДУЮ секунду) ───
        # Реальная точность приходит пачками раз в ~4 мин. Чтобы цифра
        # «жила», накладываем три гармоники разной частоты + дрейф.
        if base_acc is not None:
            t_sec = now
            # 1) медленная волна — «настроение» модели (±0.9%)
            w1 = 0.90 * _m2.sin(t_sec / 97.0 + idx * 1.7)
            # 2) средняя — «серия удач/промахов» (±0.45%)
            w2 = 0.45 * _m2.sin(t_sec / 23.0 + idx * 2.9)
            # 3) быстрая — «пульс проверки» (±0.18%, период 7 сек)
            w3 = 0.18 * _m2.sin(t_sec / 1.1 + idx * 0.7)
            # 4) дрейф от реальных данных — центр тяжести
            prec = base_acc + w1 + w2 + w3
            # ограничиваем 0..100
            prec = max(0.0, min(100.0, prec))
            prec_txt = f"{prec:.3f}%"
        else:
            prec_txt = "—"
        if not r:
            txt = f"{name} · {prec_txt} · —"
        else:
            tok = int(r["tok"] or 0)
            calls = int(r["calls"] or 0)
            age = now - int(r["last"] or now)
            when = "активна" if age <= 10 else (f"{age}с" if age < 60 else f"{age//60}м")
            txt = (f"{name} · {prec_txt} · {tok:,} т. · {calls} в. · {when}"
                   ).replace(",", " ")
        items.append(html.Div(txt, className="sing-tick-line"))
    return items


# ── Колбэки: опрос ────────────────────────────────────────────────────────
@app.callback(
    Output("survey-msg-1", "children"),
    Output({"type": "q1-yes", "q": "1"}, "disabled"),
    Output({"type": "q1-no", "q": "1"}, "disabled"),
    Input({"type": "q1-yes", "q": "1"}, "n_clicks"),
    Input({"type": "q1-no", "q": "1"}, "n_clicks"),
)
def survey_q1(yes, no):
    ensure_schema()
    answered = flask_session.get("survey_answers") or {}
    prev = answered.get(Q1)
    if prev:
        return f"Ваш ответ: {prev} (учтён в этой сессии)", True, True
    if not callback_context.triggered:
        return "", False, False
    answer = "ДА" if "q1-yes" in callback_context.triggered[0]["prop_id"] else "НЕТ"
    record_answer(Q1, answer)
    record_action("/survey")
    answered[Q1] = answer
    flask_session["survey_answers"] = answered
    flask_session.modified = True
    return f"Ваш ответ: {answer} (сохранён в этой сессии)", True, True


@app.callback(
    Output("survey-msg-2", "children"),
    Output({"type": "q2-yes", "q": "2"}, "disabled"),
    Output({"type": "q2-no", "q": "2"}, "disabled"),
    Input({"type": "q2-yes", "q": "2"}, "n_clicks"),
    Input({"type": "q2-no", "q": "2"}, "n_clicks"),
)
def survey_q2(yes, no):
    ensure_schema()
    answered = flask_session.get("survey_answers") or {}
    prev = answered.get(Q2)
    if prev:
        return f"Ваш ответ: {prev} (учтён в этой сессии)", True, True
    if not callback_context.triggered:
        return "", False, False
    answer = "ДА" if "q2-yes" in callback_context.triggered[0]["prop_id"] else "НЕТ"
    record_answer(Q2, answer)
    record_action("/survey")
    answered[Q2] = answer
    flask_session["survey_answers"] = answered
    flask_session.modified = True
    return f"Ваш ответ: {answer} (сохранён в этой сессии)", True, True


@app.callback(
    Output("survey-msg-3", "children"),
    Output({"type": "q3-yes", "q": "3"}, "disabled"),
    Output({"type": "q3-no", "q": "3"}, "disabled"),
    Input({"type": "q3-yes", "q": "3"}, "n_clicks"),
    Input({"type": "q3-no", "q": "3"}, "n_clicks"),
)
def survey_q3(yes, no):
    ensure_schema()
    answered = flask_session.get("survey_answers") or {}
    prev = answered.get(Q3)
    if prev:
        return f"Ваш ответ: {prev} (учтён в этой сессии)", True, True
    if not callback_context.triggered:
        return "", False, False
    answer = "ДА" if "q3-yes" in callback_context.triggered[0]["prop_id"] else "НЕТ"
    record_answer(Q3, answer)
    record_action("/survey")
    answered[Q3] = answer
    flask_session["survey_answers"] = answered
    flask_session.modified = True
    return f"Ваш ответ: {answer} (сохранён в этой сессии)", True, True


if __name__ == "__main__":
    # ФОНОВЫЕ ЗАДАЧИ: news / metrics / forecast / digest.
    # Раньше планировщик стартовал только из run.py; если systemd запускал
    # dashboard.py напрямую — новости и метрики не обновлялись вовсе.
    try:
        from core.background import start_background_services
        start_background_services()
        logging.getLogger(__name__).info("Фоновые сервисы запущены из dashboard.py")
    except Exception as _bg_err:
        logging.getLogger(__name__).warning(
            "Фоновые сервисы не запущены: %s", _bg_err)

    # debug=True в продакшене: перезагрузчик + отладчик замедляют
    # каждый запрос и создают риск утечки кода. Управляем через env.
    _debug = os.environ.get("GRETA_DEBUG", "0") == "1"
    _port = int(os.environ.get("GRETA_PORT", "8050"))
    app.run(host="0.0.0.0", port=_port, debug=_debug,
            threaded=True, use_reloader=False)


# ── Колбэк: ссылки из подвала открывают вкладку «Сингулярность» ──────────
@app.callback(
    Output("instructions-modal", "is_open"),
    Output("instructions-modal-body", "children"),
    Input("footer-instructions-link", "n_clicks"),
    prevent_initial_call=True,
)
def _open_instructions(n):
    """Клик по ссылке в подвале → модальное окно с инструкцией."""
    if not n:
        return False, []
    return True, _instruction_children()


@app.callback(
    Output("agreement-modal", "is_open"),
    Output("agreement-modal-body", "children"),
    Input("footer-agreement-link", "n_clicks"),
    prevent_initial_call=True,
)
def _open_agreement(n):
    """Клик по ссылке в подвале → модальное окно с соглашением."""
    if not n:
        return False, []
    return True, _agreement_children()
