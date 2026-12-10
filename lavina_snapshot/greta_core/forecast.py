#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# GRETA v1.0 — Движок аналитики: ансамбль моделей, сентимент, TDA-режимы
# © ООО «КВАНТЪ» (LLC "KVANTT") · ИНН 5024262519 · ОГРН 1265000044748
# watermark: GRETA/2026/KVANTT/7f3a9c1e

# ============================================================================
# УСТАНОВКА ПУТИ ДЛЯ ИМПОРТА config.py
# ============================================================================
import sys
from pathlib import Path
PROJECT_ROOT = Path(__file__).resolve().parent.parent
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

"""
GRETA Forecast Engine v24.11 – ИСПРАВЛЕННАЯ ВЕРСИЯ (ПОДДЕРЖКА ДИНАМИЧЕСКИХ НАСТРОЕК)
========================================================================================
Ансамбль моделей с весами:
- LightGBM (0.35)
- Prophet (0.25)
- Statistical model (0.15)
- Residual Network (0.25)
Техники улучшения:
- Bayesian Model Averaging (BMA) – динамическое взвешивание
- Adaptive Kalman Filter – онлайн‑коррекция ошибки
- Trimmed Quantile Regression – устойчивые доверительные интервалы
- Market Regime Detector – определение режима (trending/ranging/volatile)
- Sentiment Adjuster – коррекция на основе сентимента новостей (макс 12%)
- Macro adjustment – коррекция на основе макро-данных (по умолчанию ВКЛЮЧЕНА)
- Добавлены макропризнаки как входные данные для моделей
- Добавлены лаговые доходности и волатильность BTC, S&P 500, NASDAQ, Dow Jones, VIX
- Многомерный прогноз (VAR) для всех активов с сохранением в БД
- Поддержка специфичных весов ансамбля для разных символов
- ИНТЕГРАЦИЯ VAR: ансамблевый прогноз комбинируется с многомерным (адаптивный вес)
- ДИНАМИЧЕСКИЙ ГОРИЗОНТ: максимальное количество свечей (не дней)
- ИСТОРИЯ ПРОГНОЗОВ: сохранение до 200 записей для отображения пунктиром

ИЗМЕНЕНИЯ v24.11 (2026-09-02):
- В add_macro_features и add_external_features гарантировано добавление всех ожидаемых колонок
  со значением 0.0, даже если данные недоступны. Это устраняет предупреждения о пропущенных
  признаках и обеспечивает корректную работу моделей.
- Улучшена обработка пустых серий внешних активов.
- Все временные метки приведены к UTC.
- ДОБАВЛЕНО: поддержка индивидуальных TTL кэша и интервалов ретренинга по таймфреймам.
  Используются функции get_forecast_ttl() и get_model_retrain_interval() из config.py.
- ИСПРАВЛЕНИЕ: замена жёсткого пути FORECAST_CACHE_DIR на использование CACHE_DIR из config.
- ИСПРАВЛЕНИЕ: в _train_models добавлена обработка ошибок для Prophet (try-except),
  чтобы сбой одной модели не останавливал обучение всего ансамбля.
- ИСПРАВЛЕНИЕ: добавлен импорт CACHE_DIR, TEMP_DIR из config (если используется).
- ИСПРАВЛЕНИЕ (2026-09-02): перенесена установка self._initialized в самый конец __init__,
  добавлен метод _ensure_initialized для восстановления частично инициализированного объекта,
  исправлен метод get_current_horizon для вызова _ensure_initialized перед возвратом значения.
- ИСПРАВЛЕНИЕ (2026-09-02): добавлены проверки наличия опциональных зависимостей (LightGBM, Prophet,
  scikit-learn, statsmodels, DatabasePool, SentimentAnalyzer) с корректными флагами.
- ИСПРАВЛЕНИЕ (2026-09-02): исправлена синтаксическая ошибка в методе ProphetModel.train –
  блок создания временной директории теперь находится внутри метода с правильным отступом,
  удалены дублирующиеся строки. Добавлена гарантия существования временной директории
  с использованием tempfile.mkdtemp для создания уникальной папки, что предотвращает
  ошибки FileNotFoundError при работе Prophet.

================================================================================
© 2025-2026 ООО "КВАНТЪ" | ИНН 5024262519 | ОГРН 1265000044748
================================================================================
"""

import os
import sys
import json
import time
import logging
import pickle
import warnings
import threading
import sqlite3
import functools
import hashlib
import tempfile
import shutil
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from typing import Dict, List, Optional, Any, Union, Callable, Tuple
from pathlib import Path
from collections import OrderedDict
from dataclasses import dataclass, field
from core.async_forecast import log_execution_time

import math
import numpy as np
import pandas as pd

warnings.filterwarnings('ignore')

logger = logging.getLogger(__name__)

# ============================================================================
# ПРОВЕРКА НАЛИЧИЯ ОПЦИОНАЛЬНЫХ ЗАВИСИМОСТЕЙ
# ============================================================================
try:
    import lightgbm as lgb
    LIGHTGBM_AVAILABLE = True
except ImportError:
    LIGHTGBM_AVAILABLE = False
    logger.warning("LightGBM не установлен. Установите: pip install lightgbm")

try:
    from prophet import Prophet
    PROPHET_AVAILABLE = True
except ImportError:
    PROPHET_AVAILABLE = False
    logger.warning("Prophet не установлен. Установите: pip install prophet")

try:
    from sklearn.preprocessing import StandardScaler
    SKLEARN_AVAILABLE = True
except ImportError:
    SKLEARN_AVAILABLE = False
    logger.warning("scikit-learn не установлен. Установите: pip install scikit-learn")

try:
    from statsmodels.tsa.vector_ar.var_model import VAR
    STATSMODELS_AVAILABLE = True
except ImportError:
    STATSMODELS_AVAILABLE = False
    logger.warning("statsmodels не установлен. Установите: pip install statsmodels")

try:
    from core.db_pool import get_db_pool
    DB_POOL_AVAILABLE = True
except ImportError:
    DB_POOL_AVAILABLE = False
    logger.warning("DatabasePool не доступен")

try:
    from ml.models import get_sentiment_analyzer
    SENTIMENT_AVAILABLE = True
except ImportError:
    SENTIMENT_AVAILABLE = False
    logger.warning("Sentiment analyzer не доступен")

# ============================================================================
# ИМПОРТ КОНФИГУРАЦИИ С ДОБАВЛЕНИЕМ НОВЫХ ФУНКЦИЙ И ПЕРЕМЕННЫХ
# ============================================================================
try:
    from config import (
        PROJECT_ROOT as CFG_ROOT,
        FORECAST_CACHE_TTL as CFG_FORECAST_CACHE_TTL,
        MODEL_RETRAIN_INTERVAL as CFG_MODEL_RETRAIN_INTERVAL,
        FORECAST_USE_SENTIMENT,
        FORECAST_USE_MACRO,
        DEFAULT_MODEL_WEIGHTS,
        SENTIMENT_IMPACT_MAX,
        MACRO_IMPACT_MAX,
        DEFAULT_LIMIT as CFG_DEFAULT_LIMIT,
        VAR_WEIGHT,
        FORECAST_FIXED_FEATURES,
        VAR_WEIGHT_ADAPTIVE,
        VAR_WEIGHT_MIN,
        VAR_WEIGHT_MAX,
        FORECAST_CACHE_INDICATORS,
        FORECAST_INDICATOR_CACHE_TTL,
        BTC_MODEL_WEIGHTS,
        BTC_FORECAST_FEATURES,
        BTC_OUTLIER_ZSCORE_THRESHOLD,
        BTC_RETRAIN_MAE_WINDOW_DAYS,
        BTC_RETRAIN_MAE_STD_MULTIPLIER,
        FORECAST_INITIAL_HORIZON,
        FORECAST_MAX_HORIZON_CANDLES,
        FORECAST_HORIZON_STEP,
        FORECAST_HORIZON_STABILITY_WINDOW,
        FORECAST_HORIZON_MAE_THRESHOLD,
        FORECAST_HORIZON_MIN_VALIDATED,
        FORECAST_HISTORY_LIMIT,
        # НОВЫЕ ИМПОРТЫ
        get_forecast_ttl,
        get_model_retrain_interval,
        FORECAST_MAX_INTERVAL_PCT,
        FORECAST_MIN_INTERVAL_PCT,
        FORECAST_INTERVAL_ATR_MULT,
        FORECAST_INTERVAL_SCALE_MAX,
        CACHE_DIR,
        TEMP_DIR,
    )
    CONFIG_LOADED = True
except ImportError:
    PROJECT_ROOT = Path(__file__).resolve().parent.parent.absolute()
    CFG_FORECAST_CACHE_TTL = 300
    CFG_MODEL_RETRAIN_INTERVAL = 600
    FORECAST_USE_SENTIMENT = True
    FORECAST_USE_MACRO = True
    DEFAULT_MODEL_WEIGHTS = {
        'lightgbm': 0.35,
        'prophet': 0.25,
        'statistical': 0.15,
        'residual_net': 0.25
    }
    SENTIMENT_IMPACT_MAX = 0.12
    MACRO_IMPACT_MAX = 0.08
    CFG_DEFAULT_LIMIT = 3000
    VAR_WEIGHT = 0.1
    FORECAST_MAX_INTERVAL_PCT = 0.01
    FORECAST_MIN_INTERVAL_PCT = 0.0015
    FORECAST_INTERVAL_ATR_MULT = 0.7
    FORECAST_INTERVAL_SCALE_MAX = 1.0
    FORECAST_FIXED_FEATURES = None
    VAR_WEIGHT_ADAPTIVE = True
    VAR_WEIGHT_MIN = 0.02
    VAR_WEIGHT_MAX = 0.25
    FORECAST_CACHE_INDICATORS = True
    FORECAST_INDICATOR_CACHE_TTL = 60
    BTC_MODEL_WEIGHTS = {"lightgbm": 0.6, "prophet": 0.1, "statistical": 0.05, "residual_net": 0.25}
    BTC_FORECAST_FEATURES = None
    BTC_OUTLIER_ZSCORE_THRESHOLD = 3.0
    BTC_RETRAIN_MAE_WINDOW_DAYS = 3
    BTC_RETRAIN_MAE_STD_MULTIPLIER = 1.5
    FORECAST_INITIAL_HORIZON = 6
    FORECAST_MAX_HORIZON_CANDLES = 2000
    FORECAST_HORIZON_STEP = 6
    FORECAST_HORIZON_STABILITY_WINDOW = 10
    FORECAST_HORIZON_MAE_THRESHOLD = 0.15
    FORECAST_HORIZON_MIN_VALIDATED = 20
    FORECAST_HISTORY_LIMIT = 1000
    logger.warning("config.py not found, using fallback constants")
    # Заглушки для функций-геттеров
    def get_forecast_ttl(timeframe: str) -> int:
        return CFG_FORECAST_CACHE_TTL
    def get_model_retrain_interval(timeframe: str) -> int:
        return CFG_MODEL_RETRAIN_INTERVAL
    # Заглушки для путей.
    # ВАЖНО: не делаем `CACHE_DIR = CACHE_DIR` (самоссылка → NameError).
    CACHE_DIR = PROJECT_ROOT.parent / "data" / "cache"
    TEMP_DIR = CACHE_DIR / "tmp"

# Используем CACHE_DIR для каталога кэша прогнозов
FORECAST_CACHE_DIR = CACHE_DIR / "forecast"
FORECAST_CACHE_DIR.mkdir(parents=True, exist_ok=True)

# Устанавливаем TMPDIR для Prophet и др. (если ещё не установлена)
os.environ.setdefault('TMPDIR', str(TEMP_DIR))
os.environ.setdefault('CMDSTAN_TMP', str(TEMP_DIR))

DEFAULT_FORECAST_HORIZON = 24

# РАСШИРЕННЫЙ СПИСОК ПРИЗНАКОВ (используется, если FORECAST_FIXED_FEATURES = None)
DEFAULT_FEATURES = [
    # Технические индикаторы
    'rsi', 'macd', 'macd_signal', 'macd_hist',
    'volume_ratio', 'close_ma_7', 'close_ma_25',
    'bb_upper', 'bb_lower', 'bb_position',
    'atr', 'volatility',
    'williams_r', 'cci', 'obv', 'mfi', 'aroon_up', 'aroon_down',
    # Лаги доходностей золота
    'return_lag_1', 'return_lag_2', 'return_lag_3',
    # Отношения
    'high_low_ratio', 'close_open_ratio',
    # Статистики скользящего окна
    'rolling_vol_5', 'rolling_vol_10', 'rolling_skew_20', 'rolling_kurt_20',
    # ВНЕШНИЕ АКТИВЫ (BTC) – добавляются через add_external_features
    'btc_return_lag_1', 'btc_return_lag_2', 'btc_return_lag_3',
    'btc_volatility_5',
]

# Используем фиксированный список признаков из конфига, если он задан
if FORECAST_FIXED_FEATURES is not None and isinstance(FORECAST_FIXED_FEATURES, list):
    DEFAULT_FEATURES = FORECAST_FIXED_FEATURES
    logger.info(f"Using fixed feature list from config: {len(DEFAULT_FEATURES)} features")
else:
    logger.info("Using default feature list (not fixed, may vary)")

DEFAULT_MODEL_WEIGHTS = DEFAULT_MODEL_WEIGHTS

# Используем значения из конфига, но теперь они будут атрибутами экземпляра
SENTIMENT_IMPACT_MAX_DEFAULT = SENTIMENT_IMPACT_MAX
MACRO_IMPACT_MAX_DEFAULT = MACRO_IMPACT_MAX
KALMAN_PROCESS_NOISE = 0.02
KALMAN_MEASUREMENT_NOISE = 0.03
BMA_WINDOW = 50
BMA_LEARNING_RATE = 0.15

# Используем значение из config или по умолчанию
FORECAST_CACHE_TTL = CFG_FORECAST_CACHE_TTL
MODEL_RETRAIN_INTERVAL = CFG_MODEL_RETRAIN_INTERVAL
VAR_WEIGHT = VAR_WEIGHT

# Параметры адаптивного VAR
VAR_WEIGHT_ADAPTIVE = VAR_WEIGHT_ADAPTIVE
VAR_WEIGHT_MIN = VAR_WEIGHT_MIN
VAR_WEIGHT_MAX = VAR_WEIGHT_MAX
FORECAST_CACHE_INDICATORS = FORECAST_CACHE_INDICATORS
FORECAST_INDICATOR_CACHE_TTL = FORECAST_INDICATOR_CACHE_TTL

# Параметры динамического горизонта
FORECAST_INITIAL_HORIZON = FORECAST_INITIAL_HORIZON
FORECAST_MAX_HORIZON_CANDLES = FORECAST_MAX_HORIZON_CANDLES
FORECAST_HORIZON_STEP = FORECAST_HORIZON_STEP
FORECAST_HORIZON_STABILITY_WINDOW = FORECAST_HORIZON_STABILITY_WINDOW
FORECAST_HORIZON_MAE_THRESHOLD = FORECAST_HORIZON_MAE_THRESHOLD
FORECAST_HORIZON_MIN_VALIDATED = FORECAST_HORIZON_MIN_VALIDATED

# Лимит истории прогнозов (в свечах)
FORECAST_HISTORY_LIMIT = FORECAST_HISTORY_LIMIT

# ============================================================================
# ВСПОМОГАТЕЛЬНЫЕ ФУНКЦИИ
# ============================================================================

def ensure_utc(dt):
    """Приводит datetime к UTC."""
    if dt is None:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)

def safe_infer_freq(df_index: pd.DatetimeIndex) -> str:
    """Безопасное определение частоты данных."""
    try:
        if len(df_index) < 2:
            return '1h'
        diff = (df_index[1] - df_index[0]).total_seconds()
        if diff <= 60:
            return '1min'
        elif diff <= 300:
            return '5min'
        elif diff <= 900:
            return '15min'
        elif diff <= 1800:
            return '30min'
        elif diff <= 3600:
            return '1h'
        elif diff <= 7200:
            return '2h'
        elif diff <= 14400:
            return '4h'
        elif diff <= 21600:
            return '6h'
        elif diff <= 28800:
            return '8h'
        elif diff <= 43200:
            return '12h'
        elif diff <= 86400:
            return '1D'
        else:
            return '1D'
    except Exception as e:
        logger.warning(f"Failed to infer frequency: {e}")
        return '1h'

def ensure_utc_index(df: pd.DataFrame) -> pd.DataFrame:
    """Приводит индекс DataFrame к UTC."""
    if df is None or df.empty:
        return df
    if df.index.tz is None:
        df.index = df.index.tz_localize('UTC')
    else:
        df.index = df.index.tz_convert('UTC')
    return df

def format_price(price: float) -> str:
    """Форматирует цену с символом доллара."""
    return f"${price:.2f}"

def safe_parse_dates(history: List[Dict]) -> pd.DataFrame:
    """
    Преобразует список словарей {timestamp, price} в DataFrame с UTC-индексом.
    Используется для загрузки истории индексов и активов.
    """
    if not history:
        return pd.DataFrame()
    df = pd.DataFrame(history)
    if 'timestamp' in df.columns:
        df['timestamp'] = pd.to_datetime(df['timestamp'], format='mixed', errors='coerce', utc=True)
        df = df.dropna(subset=['timestamp'])
        if not df.empty:
            if df['timestamp'].dt.tz is not None:
                df['timestamp'] = df['timestamp'].dt.tz_convert('UTC')
            else:
                df['timestamp'] = df['timestamp'].dt.tz_localize('UTC')
    return df

# ============================================================================
# НОВАЯ РЕАЛИЗАЦИЯ add_macro_features С ДИНАМИЧЕСКИМИ ВРЕМЕННЫМИ РЯДАМИ
# ============================================================================

def add_macro_features(df: pd.DataFrame, lookback_hours: int = 24) -> pd.DataFrame:
    """
    Добавляет динамические макропризнаки с историческими временными рядами.
    Загружает исторические данные макропоказателей и синхронизирует их с OHLCV-индексом.
    ИСПРАВЛЕНИЕ v24.10: гарантированно добавляет все ожидаемые колонки, даже если данные недоступны.
    """
    df = df.copy()
    # Удаляем дубликаты индекса и сортируем (гарантируем уникальность и порядок)
    df = df[~df.index.duplicated(keep='last')]
    df = df.sort_index()
    
    # Список всех макропризнаков, которые должны быть добавлены
    macro_columns = [
        'real_yield', 'm2_money_supply', 'nonfarm_payrolls',
        'consumer_confidence', 'industrial_production', 'ppi',
        'vix', 'inflation', 'unemployment', 'gdp'
    ]
    macro_feature_names = [f'macro_{col}' for col in macro_columns]
    
    try:
        from core.di_container import get_greta
        greta = get_greta()
        if greta is None:
            logger.warning("DI container not available, adding zero macro features")
            for col in macro_feature_names:
                df[col] = 0.0
            return df
        
        macro_service = greta.macro_service
        if macro_service is None:
            logger.warning("MacroService not available, adding zero macro features")
            for col in macro_feature_names:
                df[col] = 0.0
            return df

        historical = macro_service.get_historical_macro(days=7)
        if not historical or 'macro' not in historical:
            logger.debug("No historical macro data available, adding zero macro features")
            for col in macro_feature_names:
                df[col] = 0.0
            return df

        macro_df = historical['macro']
        if macro_df.empty:
            logger.debug("Macro DataFrame is empty, adding zero macro features")
            for col in macro_feature_names:
                df[col] = 0.0
            return df

        if macro_df.index.tz is None:
            macro_df.index = macro_df.index.tz_localize('UTC')
        else:
            macro_df.index = macro_df.index.tz_convert('UTC')

        macro_df = macro_df[~macro_df.index.duplicated(keep='last')]
        macro_df = macro_df.sort_index()

        rename_map = {col: f'macro_{col}' for col in macro_columns if col in macro_df.columns}
        macro_df = macro_df.rename(columns=rename_map)

        macro_aligned = macro_df.reindex(df.index, method='ffill')
        macro_aligned = macro_aligned.fillna(method='bfill')

        for col in macro_feature_names:
            if col in macro_aligned.columns:
                df[col] = macro_aligned[col]
            else:
                df[col] = 0.0

        logger.debug(f"Added {len(macro_aligned.columns)} dynamic macro features, "
                    f"aligned {len(macro_aligned)} rows")
        return df

    except ImportError as e:
        logger.warning(f"DI container not available for macro features: {e}")
    except Exception as e:
        logger.warning(f"Failed to add dynamic macro features: {e}", exc_info=True)

    for col in macro_feature_names:
        df[col] = 0.0
    return df

def add_external_features(df: pd.DataFrame, target_symbol: str) -> pd.DataFrame:
    """
    Добавляет признаки из внешних активов и индексов (BTC, S&P 500, NASDAQ, Dow Jones, VIX)
    для заданного целевого символа. Загружает истории из DataStore,
    синхронизирует по времени с целевым символом.
    Все индексы приводятся к UTC.
    ИСПРАВЛЕНИЕ v24.10: гарантированно добавляет все ожидаемые колонки со значением 0.0,
    если данные недоступны.
    """
    from core.singletons import get_data_store
    ds = get_data_store()
    df = df.copy()
    df = df[~df.index.duplicated(keep='last')]
    df = df.sort_index()
    gold_index = df.index

    if gold_index.tz is None:
        gold_index = gold_index.tz_localize('UTC')
    else:
        gold_index = gold_index.tz_convert('UTC')

    gold_index = gold_index.sort_values()
    gold_index = gold_index[~gold_index.duplicated(keep='last')]
    gold_index = gold_index[~pd.isna(gold_index)]

    if not gold_index.is_unique:
        logger.warning("gold_index still has duplicates after filtering, forcing unique")
        gold_index = gold_index[~gold_index.duplicated(keep='last')]

    symbols = ['BTCUSDT']

    def get_series(sym: str) -> pd.Series:
        if sym == 'BTCUSDT':
            history = ds.get_btc_history()
            if history:
                hist_df = safe_parse_dates(history)
                if not hist_df.empty:
                    return hist_df.set_index('timestamp')['price']
            return pd.Series(dtype=float)
        else:
            return pd.Series(dtype=float)

    for sym in symbols:
        series = get_series(sym)
        loaded = False
        
        if series.empty:
            for attempt in range(3):
                try:
                    logger.info(f"Attempt {attempt+1}/3 to force load missing data for {sym}")
                    if sym == 'BTCUSDT':
                        from services.market_service import MarketService
                        market_service = MarketService()
                        df_btc = market_service.get_historical_data(symbol='BTCUSDT', limit=5000, interval='1h', force_refresh=True)
                        if df_btc is not None and not df_btc.empty:
                            ds.set_btc_history([{'timestamp': ts.isoformat(), 'price': float(row['close'])} for ts, row in df_btc.iterrows()])
                            history = ds.get_btc_history()
                            if history:
                                hist_df = safe_parse_dates(history)
                                if not hist_df.empty:
                                    series = hist_df.set_index('timestamp')['price']
                                    loaded = True
                    if loaded:
                        break
                except Exception as e:
                    logger.warning(f"Attempt {attempt+1} failed for {sym}: {e}")
                    time.sleep(2)
        
        if series.empty:
            logger.warning(f"Series for {sym} is empty, adding zero columns")
            base_name = sym.lower()
            df[f'{base_name}_return_lag_1'] = 0.0
            df[f'{base_name}_return_lag_2'] = 0.0
            df[f'{base_name}_return_lag_3'] = 0.0
            df[f'{base_name}_volatility_5'] = 0.0
            continue

        if series.index.tz is None:
            series.index = series.index.tz_localize('UTC')
        else:
            series.index = series.index.tz_convert('UTC')

        series = series[~series.index.duplicated(keep='last')]
        series = series.sort_index()

        if not series.index.is_unique:
            logger.warning(f"series index for {sym} still has duplicates, forcing unique")
            series = series[~series.index.duplicated(keep='last')]

        if series.empty:
            logger.warning(f"Series for {sym} empty after dedup, adding zero columns")
            base_name = sym.lower()
            df[f'{base_name}_return_lag_1'] = 0.0
            df[f'{base_name}_return_lag_2'] = 0.0
            df[f'{base_name}_return_lag_3'] = 0.0
            df[f'{base_name}_volatility_5'] = 0.0
            continue

        if not gold_index.is_unique:
            gold_index = gold_index[~gold_index.duplicated(keep='last')]

        try:
            try:
                series = series.reindex(gold_index).ffill().bfill()
            except TypeError:
                series = series.reindex(gold_index, method='ffill').fillna(method='bfill')
        except ValueError as e:
            logger.warning(f"Reindex failed for {sym}: {e}. Adding zero columns.")
            base_name = sym.lower()
            df[f'{base_name}_return_lag_1'] = 0.0
            df[f'{base_name}_return_lag_2'] = 0.0
            df[f'{base_name}_return_lag_3'] = 0.0
            df[f'{base_name}_volatility_5'] = 0.0
            continue

        if series.empty:
            logger.warning(f"Series for {sym} empty after reindex, adding zero columns")
            base_name = sym.lower()
            df[f'{base_name}_return_lag_1'] = 0.0
            df[f'{base_name}_return_lag_2'] = 0.0
            df[f'{base_name}_return_lag_3'] = 0.0
            df[f'{base_name}_volatility_5'] = 0.0
            continue

        returns = series.pct_change().fillna(0)
        base_name = sym.lower()
        df[f'{base_name}_return_lag_1'] = returns.shift(1).fillna(0)
        df[f'{base_name}_return_lag_2'] = returns.shift(2).fillna(0)
        df[f'{base_name}_return_lag_3'] = returns.shift(3).fillna(0)
        df[f'{base_name}_volatility_5'] = returns.rolling(5).std().fillna(0)

    expected_columns = [
        'btc_return_lag_1', 'btc_return_lag_2', 'btc_return_lag_3', 'btc_volatility_5',
    ]
    for col in expected_columns:
        if col not in df.columns:
            df[col] = 0.0

    return df

def add_spectral_features(df: pd.DataFrame, window: int = 64, n_bands: int = 4) -> pd.DataFrame:
    """Гармонический анализ: извлекает из log-return доминирующие
    спектральные моды (FFT). Это даёт компактные "физика-inspired"
    признаки цикличности без хранения полного спектра.

    Возвращает новый DataFrame с колонками:
      fft_band_0..n             — энергии по частотным полосам,
      fft_dom_amp                — амплитуда доминирующей моды,
      fft_dom_freq               — нормированная частота доминирующей моды.
    """
    out = df.copy()
    try:
        log_ret = np.log(out['close'] / out['close'].shift(1)).fillna(0).values
        n = len(log_ret)
        if n < window:
            for i in range(n_bands):
                out[f"fft_band_{i}"] = 0.0
            out["fft_dom_amp"] = 0.0
            out["fft_dom_freq"] = 0.0
            return out
        # Скользящее FFT окно: высчитываем спектр для последнего окна
        # (лёгкая аппроксимация): признаки постоянны по всему ряду для
        # стабильности, обновляем по последнему окну.
        signal = log_ret[-window:]
        signal = signal - np.mean(signal)
        # Применяем окно Ханна для подавления утечки спектра.
        w = np.hanning(window)
        fft = np.fft.rfft(signal * w)
        power = np.abs(fft) ** 2
        freqs = np.fft.rfftfreq(window, d=1.0)
        # Исключаем нулевую частоту.
        if len(power) > 1:
            power = power[1:]
            freqs = freqs[1:]
        # Энергии по полосам.
        band_edges = np.linspace(0.0, 0.5, n_bands + 1)[1:]
        energies = np.zeros(n_bands)
        for i in range(n_bands):
            lo = (i / n_bands) * 0.5
            hi = ((i + 1) / n_bands) * 0.5
            mask = (freqs >= lo) & (freqs < hi)
            energies[i] = float(np.sum(power[mask])) if np.any(mask) else 0.0
        total = float(np.sum(energies)) + 1e-9
        energies = energies / total
        dom_idx = int(np.argmax(energies))
        dom_amp = float(np.max(energies))
        dom_freq = float(band_edges[dom_idx])
        for i in range(n_bands):
            out[f"fft_band_{i}"] = energies[i]
        out["fft_dom_amp"] = dom_amp
        out["fft_dom_freq"] = dom_freq
    except Exception as e:
        logger.debug(f"fft features skipped: {e}")
        for i in range(n_bands):
            out[f"fft_band_{i}"] = 0.0
        out["fft_dom_amp"] = 0.0
        out["fft_dom_freq"] = 0.0
    return out


def calculate_technical_features(df: pd.DataFrame, symbol: str = 'XAUUSDT') -> pd.DataFrame:
    """
    Расчёт технических индикаторов с расширенным набором, включая лаги доходностей.
    Также добавляет макропризнаки и внешние активы (с учётом символа).
    Aroon использует .argmax() и .argmin() вместо .idxmax()/.idxmin()
    ИСПРАВЛЕНИЕ v24.8: гарантирует уникальность индекса.
    """
    df = df.copy()
    df = df.sort_index()
    df = df[~df.index.duplicated(keep='last')]
    close = df['close'].values
    high = df['high'].values
    low = df['low'].values
    volume = df['volume'].values

    # --- RSI ---
    delta = df['close'].diff()
    gain = (delta.where(delta > 0, 0)).rolling(window=14).mean()
    loss = (-delta.where(delta < 0, 0)).rolling(window=14).mean()
    rs = gain / loss
    df['rsi'] = 100 - (100 / (1 + rs))
    df['rsi'] = df['rsi'].fillna(50)

    # --- MACD ---
    exp1 = df['close'].ewm(span=12, adjust=False).mean()
    exp2 = df['close'].ewm(span=26, adjust=False).mean()
    df['macd'] = exp1 - exp2
    df['macd_signal'] = df['macd'].ewm(span=9, adjust=False).mean()
    df['macd_hist'] = df['macd'] - df['macd_signal']
    df['macd'] = df['macd'].fillna(0)
    df['macd_signal'] = df['macd_signal'].fillna(0)
    df['macd_hist'] = df['macd_hist'].fillna(0)

    # --- MA ---
    df['close_ma_7'] = df['close'].rolling(7).mean()
    df['close_ma_25'] = df['close'].rolling(25).mean()

    # --- BB ---
    bb_middle = df['close'].rolling(20).mean()
    bb_std = df['close'].rolling(20).std()
    df['bb_upper'] = bb_middle + 2 * bb_std
    df['bb_lower'] = bb_middle - 2 * bb_std
    df['bb_position'] = (df['close'] - df['bb_lower']) / (df['bb_upper'] - df['bb_lower'] + 1e-8)

    # --- ATR ---
    high_low = df['high'] - df['low']
    high_close = (df['high'] - df['close'].shift()).abs()
    low_close = (df['low'] - df['close'].shift()).abs()
    tr = pd.concat([high_low, high_close, low_close], axis=1).max(axis=1)
    df['atr'] = tr.rolling(14).mean()

    # --- Волатильность ---
    df['volatility'] = df['close'].pct_change().rolling(20).std()

    # --- Объёмный индикатор ---
    df['volume_ratio'] = df['volume'] / df['volume'].rolling(20).mean()

    # --- Williams %R ---
    highest_high = df['high'].rolling(14).max()
    lowest_low = df['low'].rolling(14).min()
    df['williams_r'] = -100 * (highest_high - df['close']) / (highest_high - lowest_low + 1e-8)
    df['williams_r'] = df['williams_r'].fillna(-50)

    # --- CCI ---
    tp = (df['high'] + df['low'] + df['close']) / 3
    sma_tp = tp.rolling(20).mean()
    mad = tp.rolling(20).apply(lambda x: np.abs(x - x.mean()).mean(), raw=True)
    df['cci'] = (tp - sma_tp) / (0.015 * mad + 1e-8)
    df['cci'] = df['cci'].fillna(0)

    # --- OBV (векторизованный расчёт вместо цикла) ---
    close_c = close
    direction = np.zeros(len(df), dtype=np.float64)
    # Маска на 1 короче массива: применяем к срезу, а не к целому direction.
    if len(close_c) > 1:
        up = close_c[1:] > close_c[:-1]
        down = close_c[1:] < close_c[:-1]
        direction[1:][up] = 1.0
        direction[1:][down] = -1.0
    obv = np.cumsum(direction * volume)
    df['obv'] = obv / (np.max(np.abs(obv)) + 1e-8)

    # --- MFI ---
    typical_price = (df['high'] + df['low'] + df['close']) / 3
    money_flow = typical_price * df['volume']
    positive_flow = money_flow.where(typical_price > typical_price.shift(1), 0).rolling(14).sum()
    negative_flow = money_flow.where(typical_price < typical_price.shift(1), 0).rolling(14).sum()
    money_ratio = positive_flow / (negative_flow + 1e-8)
    df['mfi'] = 100 - (100 / (1 + money_ratio))
    df['mfi'] = df['mfi'].fillna(50)

    # --- Aroon ---
    period = 25
    aroon_up = np.zeros(len(df))
    aroon_down = np.zeros(len(df))
    for i in range(period, len(df)):
        window_high = df['high'].iloc[i-period:i+1]
        window_low = df['low'].iloc[i-period:i+1]
        high_pos = window_high.argmax()
        low_pos = window_low.argmin()
        aroon_up[i] = 100 * (period - high_pos) / period
        aroon_down[i] = 100 * (period - low_pos) / period
    df['aroon_up'] = aroon_up
    df['aroon_down'] = aroon_down
    df['aroon_up'] = df['aroon_up'].fillna(50)
    df['aroon_down'] = df['aroon_down'].fillna(50)

    # --- Лаги доходностей ---
    returns = df['close'].pct_change().fillna(0)
    df['return_lag_1'] = returns.shift(1).fillna(0)
    df['return_lag_2'] = returns.shift(2).fillna(0)
    df['return_lag_3'] = returns.shift(3).fillna(0)

    # --- Отношения ---
    df['high_low_ratio'] = (df['high'] / df['low']).fillna(1)
    df['close_open_ratio'] = (df['close'] / df['open']).fillna(1)

    # --- Статистики скользящего окна ---
    df['rolling_vol_5'] = returns.rolling(5).std().fillna(0)
    df['rolling_vol_10'] = returns.rolling(10).std().fillna(0)
    df['rolling_skew_20'] = returns.rolling(20).skew().fillna(0)
    df['rolling_kurt_20'] = returns.rolling(20).kurt().fillna(0)

    # Спектральные признаки (FFT) — компактное представление циклов.
    df = add_spectral_features(df)

    # Добавляем внешние активы (с учётом символа)
    df = add_external_features(df, target_symbol=symbol)

    # Заполнение NaN
    df = df.bfill().fillna(0)
    return df


# ============================================================================
# КЭШИРОВАНИЕ ИНДИКАТОРОВ
# ============================================================================

def _get_indicator_cache_key(df_hash: str, symbol: str, timeframe: str) -> str:
    """Генерирует ключ для кэша индикаторов."""
    return f"indicators_{symbol}_{timeframe}_{df_hash[:12]}"

def _cache_indicators(df: pd.DataFrame, symbol: str, timeframe: str) -> None:
    """Сохраняет рассчитанные индикаторы в DataStore (если включено)."""
    if not FORECAST_CACHE_INDICATORS:
        return
    try:
        from core.singletons import get_data_store
        ds = get_data_store()
        df_hash = hashlib.md5(df.values.tobytes()).hexdigest()
        key = _get_indicator_cache_key(df_hash, symbol, timeframe)
        indicator_cols = [c for c in df.columns if c not in ['open', 'high', 'low', 'close', 'volume']]
        if indicator_cols:
            ds.set(key, df[indicator_cols].copy(), autosave=False)
            logger.debug(f"Кэшированы индикаторы для {symbol} {timeframe} (ключ {key[:16]})")
    except Exception as e:
        logger.debug(f"Ошибка кэширования индикаторов: {e}")

def _get_cached_indicators(df: pd.DataFrame, symbol: str, timeframe: str) -> Optional[pd.DataFrame]:
    """Пытается загрузить индикаторы из кэша."""
    if not FORECAST_CACHE_INDICATORS:
        return None
    try:
        from core.singletons import get_data_store
        ds = get_data_store()
        df_hash = hashlib.md5(df.values.tobytes()).hexdigest()
        key = _get_indicator_cache_key(df_hash, symbol, timeframe)
        cached = ds.get(key)
        if cached is not None and isinstance(cached, pd.DataFrame) and not cached.empty:
            logger.debug(f"Загружены индикаторы из кэша для {symbol} {timeframe}")
            return cached
        return None
    except Exception as e:
        logger.debug(f"Ошибка получения индикаторов из кэша: {e}")
        return None

# ============================================================================
# 1. БАЗОВЫЕ МОДЕЛИ
# ============================================================================

class LightGBMModel:
    """LightGBM модель для прогнозирования доходностей."""

    def __init__(self, features: Optional[List[str]] = None) -> None:
        self.features: List[str] = features or DEFAULT_FEATURES.copy()
        self.model: Optional[lgb.LGBMRegressor] = None
        self.scaler: Optional[StandardScaler] = StandardScaler() if SKLEARN_AVAILABLE else None
        self.is_trained: bool = False
        self.params: Dict[str, Any] = {}
        self._feature_hash: Optional[str] = None

    def _get_feature_hash(self) -> str:
        return hashlib.md5(','.join(sorted(self.features)).encode()).hexdigest()

    def _check_and_fill_features(self, df: pd.DataFrame) -> pd.DataFrame:
        df = df.copy()
        missing = set(self.features) - set(df.columns)
        if missing:
            logger.warning(f"Отсутствуют признаки: {missing}. Добавляем их со значением 0.0.")
            for col in missing:
                df[col] = 0.0
        return df

    def prepare_data(self, df: pd.DataFrame, horizon: int = 1, symbol: str = 'XAUUSDT') -> Tuple[np.ndarray, np.ndarray]:
        df = df.copy()
        df = df.sort_index()
        df = df[~df.index.duplicated(keep='last')]
        df_feat = calculate_technical_features(df, symbol=symbol)
        df_feat = self._check_and_fill_features(df_feat)

        available = [f for f in self.features if f in df_feat.columns]
        if not available:
            available = ['rsi', 'macd', 'close']

        X_df = df_feat[available].copy()
        for col in X_df.columns:
            try:
                X_df[col] = pd.to_numeric(X_df[col], errors='coerce')
            except Exception as e:
                logger.warning(f"Column {col} cannot be converted to numeric, dropping: {e}")
                X_df.drop(columns=[col], inplace=True)

        X_df = X_df.dropna()
        if X_df.empty:
            raise ValueError("No valid numeric features after cleaning")

        X = X_df.values.astype(float)

        log_returns = np.log(df['close'] / df['close'].shift(1)).fillna(0).values
        y = np.full(len(log_returns), np.nan)
        for i in range(len(log_returns) - horizon):
            y[i] = np.sum(log_returns[i+1:i+1+horizon])
        y = y[:-horizon]
        X = X[:-horizon]

        mask = ~(np.isnan(y) | np.isnan(X).any(axis=1))
        return X[mask], y[mask]

    def train(self, df: pd.DataFrame, horizon: int = 1, symbol: str = 'XAUUSDT') -> Dict[str, Any]:
        if not LIGHTGBM_AVAILABLE:
            return {'error': 'LightGBM not installed'}

        try:
            X, y = self.prepare_data(df, horizon, symbol=symbol)
        except Exception as e:
            logger.error(f"Data preparation failed: {e}", exc_info=True)
            return {'error': str(e)}

        if len(X) < 100:
            return {'error': f'Insufficient data: {len(X)} rows'}

        # ── ПРОВЕРКА СМЕЩЕНИЯ TARGET (08.12.2026) ──────────────
        # Если y_train — почти константа (рынок двигался однонаправленно),
        # модель выучит константу и будет «всегда падать» (или расти).
        # Логируем — для диагностики.
        try:
            _y_mean = float(np.mean(y))
            _y_std = float(np.std(y))
            _y_pos = float(np.mean(y > 0))
            logger.info(
                "LightGBM train: y mean=%.5f%% std=%.5f%% доля_рост=%.0f%% n=%d",
                _y_mean * 100, _y_std * 100, _y_pos * 100, len(y))
            if _y_std < 1e-5:
                logger.warning(
                    "LightGBM: target почти константа (std=%.6f) — "
                    "модель выучит смещение", _y_std)
        except Exception:
            pass

        if self.scaler:
            X = self.scaler.fit_transform(X)

        # ── НОРМАЛИЗАЦИЯ TARGET (08.12.2026) ───────────────────
        # y = сумма лог-доходностей за горизонт: std≈1.5%, выбросы ±5%.
        # Без обработки LightGBM останавливается на 1 дереве и выдаёт
        # константу с неверным знаком.
        # 1) клип по 3σ — убираем выбросы;
        # 2) центрируем — модель учит ОТКЛОНЕНИЕ от медианы типичного хода.
        try:
            _y_med = float(np.median(y))
            _y_std0 = float(np.std(y)) or 1e-9
            _lo, _hi = _y_med - 3.0 * _y_std0, _y_med + 3.0 * _y_std0
            y = np.clip(y, _lo, _hi)
            self._y_offset = _y_med          # запоминаем смещение
            y = y - _y_med                   # центрируем
            logger.info(
                "LightGBM target: median=%.5f%% std=%.5f%% → "
                "центрирован, clip 3σ [%.5f%%, %.5f%%]",
                _y_med * 100, _y_std0 * 100, _lo * 100, _hi * 100)
        except Exception as _ye:
            self._y_offset = 0.0
            logger.debug("target normalize: %s", _ye)

        self._feature_hash = self._get_feature_hash()

        params = self.params.copy()
        if not params:
            params = {
                'objective': 'regression',
                'metric': 'mae',
                'verbose': -1,
                'n_jobs': -1,
                'n_estimators': 600,
                'learning_rate': 0.02,
                'num_leaves': 15,
                'max_depth': 6,
                'min_child_samples': 20,
                # ── ИСПРАВЛЕНО (08.12.2026) ─────────────────────
                # min_split_gain=0.01 при target std=1.47%
                # (MSE ≈ 2e-4) → гейт НИКОГДА не пройден →
                # «No further splits», обучение [1] итерацию,
                # предсказания-константа. Теперь 0 (без гейта).
                'min_split_gain': 0.0,
                'reg_lambda': 0.1,
                'reg_alpha': 0.0,
                'subsample': 0.8,
                'colsample_bytree': 0.8,
                'early_stopping_rounds': 60,
            }
        else:
            if 'n_estimators' in params:
                params['n_estimators'] = int(params['n_estimators'])
            if 'num_leaves' in params:
                params['num_leaves'] = int(params['num_leaves'])
            if 'max_depth' in params:
                params['max_depth'] = int(params['max_depth'])
            if 'min_child_samples' in params:
                params['min_child_samples'] = int(params['min_child_samples'])

        train_data = lgb.Dataset(X, label=y)
        split = int(0.8 * len(X))
        X_train, X_val = X[:split], X[split:]
        y_train, y_val = y[:split], y[split:]
        val_data = lgb.Dataset(X_val, label=y_val, reference=train_data)

        _evals = {}
        self.model = lgb.train(
            params, train_data,
            num_boost_round=2000,
            valid_sets=[val_data],
            callbacks=[lgb.early_stopping(100), lgb.log_evaluation(0),
                       lgb.record_evaluation(_evals)]
        )
        self.is_trained = True
        # ОПЫТ: журнал обучения LightGBM (эпохи=деревья, loss train/val).
        try:
            from core.training_log import record_training
            _best_iter = int(getattr(self.model, "best_iteration", 0) or 0) or 2000
            _metric = "l2" if "l2" in (_evals.get("valid_0") or {}) else next(iter(_evals.get("valid_0") or {}), None)
            _val_hist = (_evals.get("valid_0") or {}).get(_metric) or []
            _val_loss = float(_val_hist[-1]) if _val_hist else 0.0
            # train loss: нет отдельного valid на train, оценим по первым итерациям
            _train_loss = float(_val_hist[0]) if _val_hist else _val_loss
            record_training(symbol, "lightgbm", epochs=_best_iter,
                            batch_size=max(1, int(len(X) * 0.8)),
                            train_loss=_train_loss, val_loss=_val_loss,
                            best_epoch=_best_iter, lr=float(params.get("learning_rate", 0.05)),
                            samples=len(X))
        except Exception as _te:
            logger.debug("lightgbm training log: %s", _te)
        return {'status': 'success', 'samples': len(X)}

    def predict(self, df: pd.DataFrame, horizon: int = DEFAULT_FORECAST_HORIZON, symbol: str = 'XAUUSDT') -> Optional[np.ndarray]:
        if not self.is_trained or not LIGHTGBM_AVAILABLE or self.model is None:
            return None

        current_hash = self._get_feature_hash()
        if self._feature_hash is None or current_hash != self._feature_hash:
            logger.warning(f"Feature set changed for LightGBM (hash {current_hash[:8]} vs {self._feature_hash[:8] if self._feature_hash else 'None'}). Re-training...")
            try:
                result = self.train(df, horizon, symbol)
                if result.get('status') != 'success':
                    logger.error(f"Re-train failed: {result.get('error')}")
                    return None
                self._feature_hash = current_hash
            except Exception as e:
                logger.error(f"Re-train error: {e}", exc_info=True)
                return None

        df_feat = calculate_technical_features(df, symbol=symbol)
        df_feat = self._check_and_fill_features(df_feat)

        available = [f for f in self.features if f in df_feat.columns]
        if not available:
            return None

        X_df = df_feat[available].iloc[-1:].copy()
        for col in X_df.columns:
            try:
                X_df[col] = pd.to_numeric(X_df[col], errors='coerce')
            except Exception:
                X_df.drop(columns=[col], inplace=True)

        if X_df.empty:
            return None

        X = X_df.values.astype(float)
        if self.scaler:
            if X.shape[1] != self.scaler.n_features_in_:
                logger.warning(f"Scaler expects {self.scaler.n_features_in_} features, got {X.shape[1]}. Re-fitting scaler...")
                try:
                    X_all, _ = self.prepare_data(df, horizon, symbol)
                    if X_all.shape[1] == X.shape[1]:
                        self.scaler.fit(X_all)
                    else:
                        logger.error("Feature count mismatch even after re-fit")
                        return None
                except Exception as e:
                    logger.error(f"Scaler re-fit failed: {e}")
                    return None
            X = self.scaler.transform(X)

        cum_return = self.model.predict(X)[0]
        # ── ВОЗВРАТ ЦЕНТРИРОВАНИЯ (08.12.2026) ─────────────────
        # Модель обучалась на (y - median(y)), поэтому к прогнозу
        # добавляем медиану обратно — иначе систематическое смещение.
        try:
            cum_return = float(cum_return) + float(getattr(self, "_y_offset", 0.0) or 0.0)
        except Exception:
            pass
        step_return = cum_return / horizon
        return np.full(horizon, step_return)


class ProphetModel:
    """Prophet модель для прогнозирования логарифма цены."""

    def __init__(self) -> None:
        self.model: Optional[Prophet] = None
        self.is_trained: bool = False
        self._train_df = None
        self.changepoint_prior_scale: float = 0.05
        self.seasonality_prior_scale: float = 10.0

    def train(self, df: pd.DataFrame, horizon: int = 1) -> Dict[str, Any]:
        if not PROPHET_AVAILABLE:
            return {'error': 'Prophet not installed'}

        import tempfile
        import shutil
        import os
        from pathlib import Path

        # TMPDIR мог быть удалён предыдущим обучением — пересоздаём
        # базовую папку, иначе cmdstanpy не найдёт рабочую директорию.
        base_tmp = Path('/tmp/greta_tmp')
        try:
            base_tmp.mkdir(parents=True, exist_ok=True)
        except Exception:
            base_tmp = Path(tempfile.gettempdir())
        base_tmp.mkdir(parents=True, exist_ok=True)
        # НЕ удаляем предыдущие временные папки: cmdstanpy/prophet могут
        # ещё обращаться к ним (параллельные потоки reloader). Просто создаём
        # новую уникальную папку на каждый train.
        prophet_tmp = Path(tempfile.mkdtemp(prefix='prophet_', dir=str(base_tmp)))
        self._prophet_tmp = str(prophet_tmp)
        # Устанавливаем переменные окружения для cmdstanpy.
        os.environ['TMPDIR'] = str(prophet_tmp)
        os.environ['CMDSTAN_TMP'] = str(prophet_tmp)
        # Python кэширует tempfile.tempdir — сбрасываем, иначе будут
        # попытки писать в уже удалённую папку.
        tempfile.tempdir = None
        logger.debug(f"Prophet временная директория: {prophet_tmp}")

        try:
            # Подготовка данных
            ds = df.index.tz_localize(None) if df.index.tz is not None else df.index
            prophet_df = pd.DataFrame({'ds': ds, 'y': np.log(df['close'].values)})

            self.model = Prophet(
                yearly_seasonality=False,
                weekly_seasonality=True,
                daily_seasonality=False,
                changepoint_prior_scale=self.changepoint_prior_scale,
                seasonality_prior_scale=self.seasonality_prior_scale
            )
            self.model.fit(prophet_df)
            self.is_trained = True
            # Сохраняем историю: нужна для повторного обучения
            # при потере внутренних параметров Prophet.
            self._train_df = df.copy()
            return {'status': 'success', 'samples': len(prophet_df)}
        except Exception as e:
            logger.error(f"Prophet training failed: {e}")
            raise
        finally:
            # Папку НЕ удаляем сразу: Prophet/cmdstanpy могут обращаться к ней
            # при последующих predict. Удаляется при следующем train.
            pass

    def predict(self, df: pd.DataFrame, horizon: int = DEFAULT_FORECAST_HORIZON) -> Optional[np.ndarray]:
        if not self.is_trained or not PROPHET_AVAILABLE or self.model is None:
            return None

        freq = safe_infer_freq(df.index)
        last_date = df.index[-1]
        last_date_naive = last_date.tz_localize(None) if last_date.tz is not None else last_date
        future_dates = pd.date_range(start=last_date_naive + pd.Timedelta(freq), periods=horizon, freq=freq)
        future = pd.DataFrame({'ds': future_dates})
        try:
            forecast = self.model.predict(future)
        except (KeyError, FileNotFoundError, OSError):
            # Prophet после сериализации/чистки tmp теряет состояние —
            # переобучаем на сохранённой истории и повторяем прогноз.
            logger.warning("Prophet потерял состояние — переобучение (%s)", 
                           type(...).__name__)
            hist = getattr(self, "_train_df", None)
            if hist is None or len(hist) < 30:
                return None
            self.model = None
            self.train(hist)
            if self.model is None:
                return None
            forecast = self.model.predict(future)
        log_price_pred = forecast['yhat'].values

        if len(log_price_pred) == 1:
            return np.zeros(horizon)

        log_returns = np.diff(log_price_pred, prepend=log_price_pred[0] - (log_price_pred[1]-log_price_pred[0])/2)
        return log_returns


class StatisticalModel:
    """Статистическая модель: средняя доходность + сезонность/автокорреляция.

    ФИКС v24.63: раньше возвращала ОДНУ константу на все шаги -> cumsum давал
    идеально прямую линию (невозможно на практике). Теперь добавляем:
      * дневную сезонность (если данных ≥ 48);
      * затухающую автокорреляцию (лаг-1);
      * микроосцилляцию (реалистичные колебания).
    """

    def predict(self, df: pd.DataFrame, horizon: int = DEFAULT_FORECAST_HORIZON) -> np.ndarray:
        returns = df['close'].pct_change().dropna()
        if len(returns) < 24:
            mean_return = float(returns.mean()) if len(returns) else 0.0
            return np.full(horizon, mean_return)
        # ── ОСЛАБЛЕНИЕ ДРЕЙФА (08.12.2026) ──────────────────
        # Среднее за 24ч — это ДРЕЙФ, он не продолжается на горизонте.
        # Раньше mean_return шёл в прогноз целиком → 64% прогнозов
        # в одну сторону (bias), направление 47.4%.
        # Ослабляем в 3 раза: дрейф учитывается, но не доминирует.
        mean_return = float(returns.iloc[-24:].mean()) * 0.33
        if pd.isna(mean_return):
            mean_return = 0.0
        sigma = float(returns.tail(96).std()) or 1e-5
        # ── КЛИП BIAS (10.12.2026) ──────────────────────────
        # ПРОБЛЕМА: при нисходящем тренде mean_return стабильно
        # отрицательный → ВСЕ шаги прогноза «вниз». Модель
        # залипает в одном направлении (93-100% прогнозов).
        #
        # РЕШЕНИЕ: дрейф не может превышать 40% обычного шума.
        # Порог 0.4·sigma означает «дрейф слабее половины
        # типичного движения» — модель видит тренд, но не
        # подменяет им весь прогноз.
        _bias_cap = 0.4 * sigma
        if abs(mean_return) > _bias_cap:
            logger.debug(
                "statistical bias clip: %.5f → %.5f (sigma=%.5f)",
                mean_return, _bias_cap if mean_return > 0 else -_bias_cap, sigma)
            mean_return = _bias_cap if mean_return > 0 else -_bias_cap
        out = np.zeros(horizon)
        # автокорреляция лаг-1 (затухает по горизонту)
        try:
            ac1 = float(returns.tail(96).autocorr(lag=1))
            if not np.isfinite(ac1):
                ac1 = 0.0
            # автокорреляция — реальная краткосрочная память,
            # усиливаем её вес (clip расширен)
            ac1 = float(np.clip(ac1, -0.6, 0.6)) * 1.5
        except Exception:
            ac1 = 0.0
        last_ret = float(returns.iloc[-1])

        # ── ФАЗА ЦИКЛА ОТ РЫНКА (09.12.2026) ─────────────────
        # ПРОБЛЕМА: `np.sin(phase * 1.7)` с фиксированной phase
        # (0, 1.7, 3.4…) давал ОДИН И ТОТ ЖЕ «горб» на каждом
        # пересчёте. Форма линии не менялась, даже когда цена
        # падала на 3%.
        #
        # РЕШЕНИЕ: фаза = позиция внутри текущего движения:
        #   • находим последний локальный экстремум (min/max);
        #   • считаем сколько свечей прошло с него;
        #   • фаза = (прошло / 8) * 2π — «отскок» или «продолжение».
        # Амплитуда = текущая σ × сила импульса.
        _phase0 = 0.0
        _cycle_strength = 1.0
        try:
            _closes = df['close'].astype(float).values[-60:]
            if len(_closes) >= 12:
                # Найдём последний локальный экстремум в окне 12
                _win = _closes[-12:]
                _last_idx = len(_win) - 1
                # min/max позиция
                _min_pos = int(np.argmin(_win))
                _max_pos = int(np.argmax(_win))
                # берём ближайший к концу экстремум
                _ext_pos = max(_min_pos, _max_pos)
                _steps = _last_idx - _ext_pos
                # фаза: 0 = был на экстремуме (сильный отскок),
                # π = далеко от экстремума (продолжение)
                _phase0 = (min(_steps, 8) / 8.0) * np.pi
                # сила цикла: чем резче отход от экстремума — тем сильнее
                _ext_val = _win[_ext_pos]
                _cur = _win[-1]
                _move = abs(_cur - _ext_val) / max(_ext_val, 1e-9)
                _cycle_strength = float(np.clip(0.5 + _move * 200, 0.3, 2.0))
        except Exception:
            _phase0 = 0.0
            _cycle_strength = 1.0

        for i in range(horizon):
            seasonal = 0.0
            if len(returns) >= 48:
                # дневная сезонность: средняя доходность этого часа суток
                try:
                    same_hour = returns[returns.index.hour == df.index[-1].hour]
                    if len(same_hour) >= 3:
                        seasonal = float(same_hour.mean()) - mean_return
                except Exception:
                    seasonal = 0.0
            decay = 0.75 ** (i + 1)
            out[i] = mean_return + seasonal * decay + ac1 * last_ret * decay
        # ── ЧЕСТНАЯ ФОРМА (09.12.2026, финальная) ─────────────
        # УБРАН синус `sin(_phase0 + phase*1.7)`: он ИСКАЖАЛ прогноз.
        # Проверено на живых данных:
        #   чистая модель:  +0.491% (плавный рост)
        #   с синусом:      −0.660% (падение с «горбом»)
        # Синус переворачивал направление и рисовал горб, которого
        # нет в данных.
        #
        # Теперь форма = ТОЛЬКО реальные компоненты модели:
        #   • mean_return * 0.33 — ослабленный дрейф;
        #   • seasonal * decay — дневная сезонность;
        #   • ac1 * last_ret * decay — автокорреляция.
        #
        # Линия плавная и честная. Если модель меняет мнение —
        # меняется знак mean_return или ac1 → форма другая.
        return out


# ============================================================================
# RESIDUAL NETWORK (УЛУЧШЕННАЯ ВЕРСИЯ)
# ============================================================================

class ResidualNetwork:
    """Двухслойная нейросеть с Dropout, LR schedule и early stopping."""

    def __init__(self, input_dim: int = 10, hidden_dim: int = 128, lr: float = 0.001, dropout: float = 0.2) -> None:
        self.input_dim: int = input_dim
        self.hidden_dim: int = hidden_dim
        self.lr: float = lr
        self.dropout: float = dropout
        self.W1: np.ndarray = np.random.randn(input_dim, hidden_dim) * np.sqrt(2.0 / input_dim)
        self.b1: np.ndarray = np.zeros(hidden_dim)
        self.W2: np.ndarray = np.random.randn(hidden_dim, 1) * np.sqrt(2.0 / hidden_dim)
        self.b2: np.ndarray = np.zeros(1)
        self.is_trained: bool = False
        self.best_loss: float = np.inf
        self.patience: int = 30
        self.epochs_no_improve: int = 0

    def _relu(self, x: np.ndarray) -> np.ndarray:
        return np.maximum(0, x)

    def _relu_deriv(self, x: np.ndarray) -> np.ndarray:
        return (x > 0).astype(float)

    def _apply_dropout(self, x: np.ndarray, training: bool = True) -> Tuple[np.ndarray, Optional[np.ndarray]]:
        if training and self.dropout > 0:
            mask = np.random.binomial(1, 1 - self.dropout, size=x.shape) / (1 - self.dropout)
            return x * mask, mask
        return x, None

    def forward(self, X: np.ndarray, training: bool = True) -> Tuple[np.ndarray, Tuple]:
        z1 = np.dot(X, self.W1) + self.b1
        a1 = self._relu(z1)
        a1_drop, mask1 = self._apply_dropout(a1, training)
        z2 = np.dot(a1_drop, self.W2) + self.b2
        return z2.flatten(), (z1, a1, a1_drop, mask1)

    def train(self, X: np.ndarray, y: np.ndarray, epochs: int = 300,
              batch_size: int = 64, val_split: float = 0.2,
              symbol: str = "XAUUSDT", weight_decay: float = 1e-4,
              gap: int = 24, patience: int = 15) -> None:
        """Обучение с WALK-FORWARD валидацией и L2-регуляризацией.

        ФИКС v24.60: устранение переобучения
          * walk-forward split: train = прошлое, gap = зазор (горизонт),
            val = будущее. Исключает утечку будущего и даёт честную оценку.
          * L2 (weight_decay) — штраф за большие веса.
          * сохранение ЛУЧШЕЙ модели по val_loss (а не последней).
          * patience 15 (раньше 30) — раньше останавливаемся.
        """
        n_samples = len(X)
        # ── Walk-forward split с зазором ──
        n_val = max(20, int(n_samples * val_split))
        val_start = n_samples - n_val
        train_end = max(10, val_start - int(gap))
        X_train, y_train = X[:train_end], y[:train_end]
        X_val, y_val = X[val_start:], y[val_start:]
        if len(X_train) < 10 or len(X_val) < 5:
            # fallback: обычный split, если данных совсем мало
            split = int((1 - val_split) * n_samples)
            X_train, X_val = X[:split], X[split:]
            y_train, y_val = y[:split], y[split:]

        self.patience = int(patience)
        best_params = None
        best_val = float("inf")
        best_epoch = 0
        last_train_loss = 0.0
        last_val_loss = 0.0
        ep = 0

        for epoch in range(epochs):
            ep = epoch + 1
            indices = np.random.permutation(len(X_train))
            total_loss = 0.0
            batch_count = 0

            for start in range(0, len(X_train), batch_size):
                end = min(start + batch_size, len(X_train))
                idx = indices[start:end]
                X_batch = X_train[idx]
                y_batch = y_train[idx]

                pred, cache = self.forward(X_batch, training=True)
                loss = np.mean((pred - y_batch) ** 2)
                total_loss += loss
                batch_count += 1

                grad_pred = 2 * (pred - y_batch) / len(y_batch)
                z1, a1, a1_drop, mask1 = cache

                grad_z2 = grad_pred.reshape(-1, 1)
                grad_W2 = np.dot(a1_drop.T, grad_z2)
                grad_b2 = np.sum(grad_z2, axis=0)

                grad_a1 = np.dot(grad_z2, self.W2.T)
                if mask1 is not None:
                    grad_a1 *= mask1
                grad_z1 = grad_a1 * self._relu_deriv(z1)
                grad_W1 = np.dot(X_batch.T, grad_z1)
                grad_b1 = np.sum(grad_z1, axis=0)

                # L2-регуляризация (weight decay)
                grad_W2 += weight_decay * self.W2
                grad_W1 += weight_decay * self.W1

                self.W2 -= self.lr * grad_W2
                self.b2 -= self.lr * grad_b2
                self.W1 -= self.lr * grad_W1
                self.b1 -= self.lr * grad_b1

            last_train_loss = float(total_loss / max(1, batch_count))
            val_pred, _ = self.forward(X_val, training=False)
            last_val_loss = float(np.mean((val_pred - y_val) ** 2))

            if last_val_loss < best_val:
                best_val = last_val_loss
                best_epoch = ep
                best_params = (self.W1.copy(), self.b1.copy(),
                               self.W2.copy(), self.b2.copy())
                self.epochs_no_improve = 0
            else:
                self.epochs_no_improve += 1
                if self.epochs_no_improve > self.patience:
                    logger.debug("ResNet early stopping at epoch %s", ep)
                    break
                if self.epochs_no_improve % 5 == 0:
                    self.lr *= 0.85

            if ep % 50 == 0:
                logger.debug("ResNet epoch %s: train=%.6f val=%.6f best=%.6f",
                             ep, last_train_loss, last_val_loss, best_val)

        # Восстанавливаем ЛУЧШУЮ модель (по val_loss), а не последнюю.
        if best_params is not None:
            self.W1, self.b1, self.W2, self.b2 = best_params
        self.best_loss = best_val
        self.is_trained = True
        self._last_epochs = ep
        self._last_train_loss = last_train_loss
        self._last_val_loss = best_val
        self._best_epoch = best_epoch

        # ОПЫТ: журнал обучения нейросети (реальные эпохи и loss train/val).
        # ФИКС v24.60b: используем актуальные переменные (было NameError).
        try:
            from core.training_log import record_training
            record_training(
                symbol, "residual_net",
                epochs=int(ep), batch_size=int(batch_size),
                train_loss=float(last_train_loss), val_loss=float(best_val),
                best_epoch=int(best_epoch),
                lr=float(self.lr), samples=int(len(X)),
            )
        except Exception as _te:
            logger.debug("resnet training log: %s", _te)

    def predict(self, X: np.ndarray) -> np.ndarray:
        pred, _ = self.forward(X, training=False)
        return pred


class ResidualNetworkForecast:
    """Residual Network модель для прогнозирования доходностей."""

    def __init__(self, features: Optional[List[str]] = None) -> None:
        self.features: List[str] = features or DEFAULT_FEATURES.copy()
        self.net: Optional[ResidualNetwork] = None
        self.scaler_X: Optional[StandardScaler] = StandardScaler() if SKLEARN_AVAILABLE else None
        self.scaler_y: Optional[StandardScaler] = StandardScaler() if SKLEARN_AVAILABLE else None
        self.is_trained: bool = False
        # ФИКС v24.60: меньше параметров + сильнее регуляризация.
        # Было: lag=20, hidden=128 (≈2700 параметров на ~1000 примеров -> overfit).
        # Стало: lag=12, hidden=32 (≈430 параметров, ≤ 1/2 от данных).
        self.lag: int = 12
        self.horizon: int = 1
        self.hidden_dim: int = 32
        self.lr: float = 0.001
        self.dropout: float = 0.4
        self.epochs: int = 250
        self.weight_decay: float = 1e-4
        self.val_gap: int = 24
        self._feature_hash: Optional[str] = None

    def _get_feature_hash(self) -> str:
        return hashlib.md5(','.join(sorted(self.features)).encode()).hexdigest()

    def _check_and_fill_features(self, df: pd.DataFrame) -> pd.DataFrame:
        df = df.copy()
        missing = set(self.features) - set(df.columns)
        if missing:
            logger.warning(f"Отсутствуют признаки: {missing}. Добавляем их со значением 0.0.")
            for col in missing:
                df[col] = 0.0
        return df

    def prepare_sequences(self, df: pd.DataFrame, horizon: int = 1, symbol: str = 'XAUUSDT') -> Tuple[np.ndarray, np.ndarray]:
        df = df.copy()
        df = df.sort_index()
        df = df[~df.index.duplicated(keep='last')]
        log_returns = np.log(df['close'] / df['close'].shift(1)).fillna(0).values
        X_list: List[np.ndarray] = []
        y_list: List[float] = []
        for i in range(self.lag, len(log_returns) - horizon):
            X_list.append(log_returns[i - self.lag:i])
            y_list.append(np.sum(log_returns[i+1:i+1+horizon]))
        X = np.array(X_list).reshape(-1, self.lag)
        y = np.array(y_list)
        return X, y

    def train(self, df: pd.DataFrame, horizon: int = 1, symbol: str = 'XAUUSDT') -> Dict[str, Any]:
        X, y = self.prepare_sequences(df, horizon, symbol=symbol)
        if len(X) < 100:
            return {'error': f'Need at least 100 samples, got {len(X)}'}

        # ФИКС v24.60: нормализация на ЛОКАЛЬНУЮ волатильность.
        # Раньше y масштабировался глобально, и сдвиг режима (val волатильнее
        # train в 1.7x) давал val_loss в 4-5 раз выше -> фиктивный overfit.
        try:
            lr_series = np.log(df['close'] / df['close'].shift(1)).fillna(0).values
            vol = pd.Series(lr_series).rolling(24, min_periods=8).std().bfill().ffill().values
            vol = np.where(vol > 0, vol, np.nanmedian(vol) or 1e-6)
            # выравниваем по длине X (первые lag отброшены, последние horizon)
            v = vol[self.lag:self.lag + len(X)]
            if len(v) == len(X) and np.all(v > 0):
                X = X / v[:, None]
                y = y / v
                self._vol_scale = v
                self._vol_train_median = float(np.median(v[v > 0]))
        except Exception as _ve:
            logger.debug("vol-normalisation: %s", _ve)

        if self.scaler_X and self.scaler_y:
            X = self.scaler_X.fit_transform(X)
            y = self.scaler_y.fit_transform(y.reshape(-1, 1)).flatten()

        self.net = ResidualNetwork(
            input_dim=self.lag,
            hidden_dim=self.hidden_dim,
            lr=self.lr,
            dropout=self.dropout
        )
        self.net.train(X, y, epochs=self.epochs, batch_size=64, val_split=0.2,
                       symbol=symbol, weight_decay=self.weight_decay,
                       gap=self.val_gap, patience=15)
        self.is_trained = True
        self._feature_hash = self._get_feature_hash()
        return {'status': 'success', 'samples': len(X)}

    def predict(self, df: pd.DataFrame, horizon: int = DEFAULT_FORECAST_HORIZON, symbol: str = 'XAUUSDT') -> Optional[np.ndarray]:
        if not self.is_trained or self.net is None:
            return None

        log_returns = np.log(df['close'] / df['close'].shift(1)).fillna(0).values
        if len(log_returns) < self.lag:
            return None

        # ФИКС v24.63: при обучении X и y делились на ЛОКАЛЬНУЮ волатильность
        # (vol-normalisation). При предсказании нужно сделать то же самое и
        # затем УМНОЖИТЬ результат обратно — иначе модель выдаёт шаги в 100 раз
        # больше реальных (BTC -90% за 6ч, XAU +25%).
        _vol_train = getattr(self, "_vol_train_median", None)
        try:
            _vr = pd.Series(log_returns).rolling(24, min_periods=8).std()
            _vol_now = float(_vr.iloc[-1]) if len(_vr) and not pd.isna(_vr.iloc[-1]) else None
        except Exception:
            _vol_now = None
        if _vol_now is None or _vol_now <= 0:
            _vol_now = float(_vol_train) if _vol_train else float(np.std(log_returns[-24:]) or 1e-4)

        window = (log_returns[-self.lag:].copy()) / _vol_now
        preds: List[float] = []

        for _ in range(horizon):
            X = window.reshape(1, -1)
            if self.scaler_X:
                X = self.scaler_X.transform(X)
            p = self.net.predict(X)[0]
            if self.scaler_y:
                p = self.scaler_y.inverse_transform([[p]])[0, 0]
            # денормализация: возвращаем в исходные единицы лог-доходности
            p = float(p) * _vol_now
            # физический предел: шаг на 1 свечу не больше 5 σ
            p = float(np.clip(p, -5 * _vol_now, 5 * _vol_now))
            preds.append(p)
            window = np.roll(window, -1)
            window[-1] = p / _vol_now

        return np.array(preds)


# ============================================================================
# 2. ТЕХНИКИ УЛУЧШЕНИЯ
# ============================================================================

class BayesianModelAveraging:
    """Байесовское усреднение моделей с динамическим взвешиванием."""

    def __init__(self, model_names: List[str], window: int = BMA_WINDOW, lr: float = BMA_LEARNING_RATE) -> None:
        self.model_names: List[str] = model_names
        self.window: int = window
        self.lr: float = lr
        self.weights: Dict[str, float] = {name: 1.0 / len(model_names) for name in model_names}
        self.errors: Dict[str, List[float]] = {name: [] for name in model_names}

    def update(self, model_name: str, error: float) -> None:
        self.errors[model_name].append(error)
        if len(self.errors[model_name]) > self.window:
            self.errors[model_name] = self.errors[model_name][-self.window:]

        if all(len(self.errors[n]) > 0 for n in self.model_names):
            recent_mae = {n: np.mean(self.errors[n]) for n in self.model_names}
            exp_vals = {n: np.exp(-mae) for n, mae in recent_mae.items()}
            total = sum(exp_vals.values())
            if total > 0:
                new_weights = {n: exp_vals[n] / total for n in self.model_names}
                for n in self.model_names:
                    self.weights[n] = (1 - self.lr) * self.weights[n] + self.lr * new_weights[n]
                total_w = sum(self.weights.values())
                for n in self.model_names:
                    self.weights[n] /= total_w

    def get_weights(self) -> Dict[str, float]:
        return self.weights.copy()


class AdaptiveKalmanFilter:
    """Адаптивный фильтр Калмана для коррекции прогнозов."""

    def __init__(self, process_noise: float = KALMAN_PROCESS_NOISE,
                 measurement_noise: float = KALMAN_MEASUREMENT_NOISE) -> None:
        self.x: float = 0.0
        self.P: float = 1.0
        self.Q: float = process_noise
        self.R: float = measurement_noise
        self.alpha: float = 0.1

    def update(self, error: float) -> None:
        self.Q = (1 - self.alpha) * self.Q + self.alpha * abs(error) * 0.1
        x_pred = self.x
        P_pred = self.P + self.Q
        K = P_pred / (P_pred + self.R)
        self.x = x_pred + K * (error - x_pred)
        self.P = (1 - K) * P_pred

    def correct(self, prediction: Union[float, np.ndarray]) -> Union[float, np.ndarray]:
        if isinstance(prediction, np.ndarray):
            return prediction + self.x
        return prediction + self.x


class TrimmedQuantileRegression:
    """Обрезная квантильная регрессия для доверительных интервалов."""

    @staticmethod
    def intervals(actual: np.ndarray, predicted: np.ndarray, horizon: int,
                  alpha: float = 0.05) -> Tuple[np.ndarray, np.ndarray]:
        residuals = actual - predicted
        low_q = np.percentile(residuals, 100 * alpha / 2)
        high_q = np.percentile(residuals, 100 * (1 - alpha / 2))
        sqrt_t = np.sqrt(np.arange(1, horizon + 1))
        # ── ГРАНИЦЫ ПАРАЛЛЕЛЬНЫ МЕДИАНЕ (08.12.2026) ──────────
        # Медиана — волнообразная линия. Границы должны ПОВТОРЯТЬ
        # её форму (быть параллельны), а не строиться вокруг
        # линейного тренда — иначе они «искривляются» относительно
        # линии и выглядят неестественно.
        #
        #   lower = median + low_q  * sqrt(t)
        #   upper = median + high_q * sqrt(t)
        #
        # где sqrt(t) — расширение веером к горизонту.
        _med = np.asarray(predicted, dtype=float)
        lower = _med + low_q * sqrt_t
        upper = _med + high_q * sqrt_t
        return lower, upper


class MarketRegimeDetector:

    """Детектор рыночных режимов."""

    def __init__(self, lookback: int = 50) -> None:
        self.lookback: int = 50
        self.regime: str = "unknown"

    def detect(self, df: pd.DataFrame) -> str:
        if df is None or len(df) < self.lookback:
            return "unknown"

        high, low, close = df['high'].values[-self.lookback:], df['low'].values[-self.lookback:], df['close'].values[-self.lookback:]
        tr = np.maximum(high[1:]-low[1:], np.abs(high[1:]-close[:-1]), np.abs(low[1:]-close[:-1]))
        atr = np.mean(tr[-14:])
        plus_dm = np.maximum(high[1:]-high[:-1], 0)
        minus_dm = np.maximum(low[:-1]-low[1:], 0)
        plus_di = 100 * np.mean(plus_dm[-14:]) / (atr + 1e-8)
        minus_di = 100 * np.mean(minus_dm[-14:]) / (atr + 1e-8)
        adx = 100 * np.abs(plus_di - minus_di) / (plus_di + minus_di + 1e-8)
        volatility = np.std(np.diff(np.log(close)))

        if adx > 25:
            self.regime = "trending"
        elif volatility > 0.02:
            self.regime = "volatile"
        else:
            self.regime = "ranging"
        return self.regime


class TopologicalRegimeDetector(MarketRegimeDetector):
    """TDA-режим: добавляет топологическую шероховатость из многомерного
    облака точек (лог-доходность, волатильность, объёмный ratio) через
    статистику парных расстояний.

    Идея: в ranging-режиме точки образуют плотный шар (малые расстояния),
    в trending — вытянутое многообразие, в volatile — разорванное облако
    (большие зазоры). Аппроксимируем персистентные признаки через
    квантили парных расстояний и максимальный скачок в ближайших соседях.
    """

    def __init__(self, lookback: int = 50, grid: int = 30):
        super().__init__(lookback)
        self.grid = grid

    def _topological_roughness(self, df: pd.DataFrame) -> float:
        if df is None or len(df) < 24:
            return 0.0
        try:
            # Многомерное облако точек.
            ret = np.log(df['close']).diff().fillna(0).values[-self.lookback:]
            vol_proxy = np.abs(ret)
            vol_ratio = (df['volume'] / (df['volume'].rolling(20).mean() + 1e-9)).fillna(0).values[-self.lookback:]
            points = np.column_stack([ret, vol_proxy, vol_ratio])
            # Дистанционная матрица (подвыборка для скорости).
            n = len(points)
            step = max(1, n // self.grid)
            idx = np.arange(0, n, step)
            pts = points[idx]
            d = np.linalg.norm(pts[:, None, :] - pts[None, :, :], axis=2)
            # Верхний треугольник без диагонали.
            iu = np.triu_indices_from(d, k=1)
            dists = d[iu]
            if len(dists) == 0:
                return 0.0
            q10, q50, q90 = np.quantile(dists, [0.1, 0.5, 0.9])
            spread = q90 - q10
            # Скачки между отсортированными ближайшими соседями.
            sorted_d = np.sort(d, axis=1)
            nn = sorted_d[:, 1] if sorted_d.shape[1] > 1 else sorted_d[:, 0]
            nn_sorted = np.sort(nn)
            gaps = np.diff(nn_sorted)
            max_gap = float(np.max(gaps)) if len(gaps) else 0.0
            roughness = float(0.7 * spread + 0.3 * max_gap)
            return roughness
        except Exception as e:
            logger.debug(f"tda roughness failed: {e}")
            return 0.0

    # Пороги по умолчанию; калибруются инструментом market_regime_calibration.
    VOLATILE_THRESHOLD = 0.35
    RANGING_THRESHOLD = 0.12

    def __init__(self, lookback: int = 50, grid: int = 30):
        super().__init__(lookback)
        self.grid = grid
        self._load_calibrated_thresholds()

    def _load_calibrated_thresholds(self) -> None:
        """Подхватывает пороги, подобранные по фактическим разворотам."""
        try:
            from core.lexicon_learning import load_state
            state = load_state()
            calib = (state.get("tools") or {}).get("market_regime_calibration") or {}
            params = calib.get("params") or {}
            volatile = params.get("volatile_threshold")
            ranging = params.get("ranging_threshold")
            if volatile:
                self.VOLATILE_THRESHOLD = float(volatile)
            if ranging:
                self.RANGING_THRESHOLD = float(ranging)
        except Exception:
            pass

    def detect(self, df: pd.DataFrame) -> str:
        base = super().detect(df)
        roughness = self._topological_roughness(df)
        # Интеграция: TDA уточняет режим.
        if roughness > self.VOLATILE_THRESHOLD:
            return "volatile" if base != "trending" else base
        if roughness < self.RANGING_THRESHOLD:
            return "ranging"
        return base

    def score(self, df: pd.DataFrame) -> float:
        return self._topological_roughness(df)


class SentimentAdjuster:
    """Самообучающийся корректор прогнозов на основе сентимента.

    Вместо линейного `1 + score*impact*t` используем ограниченную
    нелинейную форму и настраиваемый фактор силы сигнала
    `strength_factor`. Фактор обновляется по направленным ошибкам:
    если прошлые прогнозы с сентиментом систематически двигались против
    рынка, сила сентимента автоматически уменьшается (и наоборот).
    """

    @staticmethod
    def adjust(forecast: np.ndarray, sentiment_score: float, horizon: int,
               strength_factor: float = 1.0) -> np.ndarray:
        if forecast is None or len(forecast) == 0:
            return forecast
        # tanh сжимает большие значения и сохраняет знак; сила ограничена.
        magnitude = float(np.tanh(abs(sentiment_score) * 3.0))
        impact = magnitude * SENTIMENT_IMPACT_MAX_DEFAULT * strength_factor
        t = np.linspace(0.0, 1.0, horizon)
        adjustment = 1.0 + (impact if sentiment_score >= 0 else -impact) * t
        return forecast * adjustment

    @staticmethod
    def update_strength_from_error(
        previous_strength: float,
        sentiment_score: float,
        actual_error_ratio_sum: float,
        window: int,
        direction_ratio: float = 1.0,
    ) -> float:
        """Адаптирует силу сентимента на основе прошлых ошибок.

        previous_strength: текущий множитель силы (обычно ~1.0);
        actual_error_ratio_sum: накопленная сумма, где положительные
            значения означают переоценку (прогноз дальше, чем оказалось),
            отрицательные — недооценку;
        window: число наблюдений в окне;
        direction_ratio: 1, если прошлый сентимент чаще совпадал с
            направлением рынка, <1 если ошибался.
        """
        mean_error = actual_error_ratio_sum / max(1, window)
        # Чем больше нереализованной переоценки, тем сильнее снижаем фактор.
        factor = 1.0 - 0.5 * np.tanh(mean_error * 2.0)
        # Учёт качества направления.
        factor *= 0.5 + 0.5 * max(0.0, min(2.0, direction_ratio))
        return max(0.15, min(2.0, previous_strength * factor))


class MacroAdjuster:
    """Корректор прогнозов на основе макро-данных (использует MacroService через DI)."""

    @staticmethod
    def adjust(forecast: np.ndarray, macro_score: float, horizon: int) -> np.ndarray:
        impact = macro_score * MACRO_IMPACT_MAX_DEFAULT
        t = np.linspace(0, 1, horizon)
        adjustment = 1 + impact * t
        return forecast * adjustment


# ============================================================================
# 3. ГЛАВНЫЙ ДВИЖОК ПРОГНОЗИРОВАНИЯ (АНСАМБЛЬ) С КЭШИРОВАНИЕМ В SQLite
# ============================================================================

class ForecastEngine:
    """
    Главный движок прогнозирования (ансамбль).
    Использует ансамбль моделей с динамическим взвешиванием.
    В конце прогноза комбинирует с многомерным (VAR) прогнозом, если он доступен.
    Кэширует готовые прогнозы в SQLite (таблица forecast_cache).
    Поддерживает фиксацию признаков и адаптивный вес VAR.

    НОВОЕ v24.5: динамический горизонт по свечам, история прогнозов.
    ПОТОКОБЕЗОПАСНОСТЬ v24.3: все критические методы защищены RLock.
    v24.7: добавлено поле last_timestamp в результат прогноза.
    v24.8: усилена защита от дубликатов индекса при всех операциях реиндексации.
    v24.9: добавлена защита VAR от пустой модели (IndexError).
    v24.10: гарантированное добавление всех колонок признаков.
    v24.11: поддержка индивидуальных TTL и интервалов ретренинга по таймфреймам.
            использование CACHE_DIR вместо жесткого пути.
            обработка ошибок Prophet в _train_models.
    ИСПРАВЛЕНИЕ (2026-09-02): self._initialized перенесён в конец __init__,
            добавлен метод _ensure_initialized для переинициализации частично созданных объектов,
            исправлен get_current_horizon.
    """

    _instance: Optional['ForecastEngine'] = None
    _lock: threading.Lock = threading.Lock()

    def __new__(cls) -> 'ForecastEngine':
        if cls._instance is None:
            with cls._lock:
                if cls._instance is None:
                    cls._instance = super().__new__(cls)
                    cls._instance._initialized = False
        return cls._instance

    def __init__(self) -> None:
        if self._initialized:
            return
        # Не устанавливаем _initialized = True здесь, а только в конце успешной инициализации

        # Блокировка для потокобезопасности
        self._engine_lock: threading.RLock = threading.RLock()

        # Фиксированный список признаков (из config или DEFAULT_FEATURES)
        if FORECAST_FIXED_FEATURES is not None and isinstance(FORECAST_FIXED_FEATURES, list):
            self.features = FORECAST_FIXED_FEATURES
        else:
            self.features = DEFAULT_FEATURES
        logger.info(f"ForecastEngine using {len(self.features)} features (fixed={FORECAST_FIXED_FEATURES is not None})")

        # Инициализация моделей
        self.models: Dict[str, object] = {}
        if LIGHTGBM_AVAILABLE:
            self.models['lightgbm'] = LightGBMModel(self.features)
        if PROPHET_AVAILABLE:
            self.models['prophet'] = ProphetModel()
        self.models['statistical'] = StatisticalModel()
        self.models['residual_net'] = ResidualNetworkForecast(self.features)

        self.weights: Dict[str, float] = DEFAULT_MODEL_WEIGHTS.copy()
        # Веса для разных символов
        self.symbol_weights: Dict[str, Dict[str, float]] = {
            'XAUUSDT': self.weights.copy(),
            'BTCUSDT': BTC_MODEL_WEIGHTS.copy(),
        }
        self.bma: BayesianModelAveraging = BayesianModelAveraging(list(self.models.keys()))
        # Восстановление накопленного опыта BMA из DataStore (спутник-режим:
        # веса переживают перезапуски сервиса).
        try:
            from core.singletons import get_data_store
            store = get_data_store()
            bma_map = store.get("bma_weights_v1") or {}
            for sym, wmap in bma_map.items():
                if isinstance(wmap, dict):
                    total = sum(wmap.values()) or 1.0
                    for name, w in wmap.items():
                        if name in self.bma.weights:
                            self.bma.weights[name] = float(w) / total if total else self.bma.weights[name]
                    # Сброс принудительно к 0.25 не делаем: берём последний известный.
            # Если есть хотя бы одна карта весов — сигнализируем в лог.
            if bma_map:
                logger.info("BMA восстановлен из DataStore: %s",
                            {k: {n: round(w,3) for n,w in v.items()} for k,v in bma_map.items()})
            # Восстановление накопленного опыта моделей (hit-rate, ошибки).
            try:
                _ms = store.get("model_stats_v1")
                if isinstance(_ms, dict) and _ms:
                    for _mname, _mstat in _ms.items():
                        if isinstance(_mstat, dict):
                            self._model_stats[_mname] = _mstat
                    logger.info("Опыт моделей восстановлен из DataStore: %s",
                                {k: len(v.get("hits") or []) for k, v in self._model_stats.items()})
            except Exception:
                pass
        except Exception:
            pass
        self.kalman: AdaptiveKalmanFilter = AdaptiveKalmanFilter()

        self.regime_detector: TopologicalRegimeDetector = TopologicalRegimeDetector()

        # Кэш-менеджер (старый, для совместимости)
        self._cache_manager: Optional[object] = None
        self._cache_lock: threading.RLock = threading.RLock()
        self._cache: Dict[str, Dict] = {}
        self._max_cache_size: int = 100

        try:
            from core.singletons import get_cache_manager
            self._cache_manager = get_cache_manager()
            logger.info("CacheManager initialized for forecast")
        except Exception as e:
            logger.warning(f"CacheManager not available: {e}")

        # Провайдеры для сентимента и макро
        self._sentiment_analyzer: Optional[object] = None
        if SENTIMENT_AVAILABLE:
            try:
                self._sentiment_analyzer = get_sentiment_analyzer()
                logger.info("Sentiment analyzer linked for sentiment adjustment.")
            except Exception as e:
                logger.warning(f"Sentiment analyzer initialization failed: {e}")

        # Макро-сервис – инициализируем лениво через DI (только для признаков)
        self._macro_service: Optional[object] = None

        # Самообучение сентимента (per-symbol).
        # Ожидающие проверки предсказания отдельных моделей (для BMA).
        self._pending_model_predictions: Optional[Dict] = None
        # Калибровка ширины доверительного интервала (цель — 95% покрытия).
        self._interval_scale: float = 1.0
        self._interval_scale_max: float = FORECAST_INTERVAL_SCALE_MAX
        # Отключённые модели: имя -> {since, reason, probes}
        self._disabled_models: Dict[str, Dict] = {}
        # Статистика попаданий и ошибок каждой модели.
        self._model_stats: Dict[str, Dict] = {}
        self._calibration_total: int = 0
        self._calibration_hits: int = 0
        # Пробное включение отключённых моделей (shadow-режим).
        self._shadow_enabled: bool = True
        self._sentiment_strength: Dict[str, float] = {'XAUUSDT': 1.0, 'BTCUSDT': 1.0}
        # (последняя свеча, прошлый сигнал) — для самообучения сентимента
        self._sentiment_prev: Dict[str, tuple] = {}
        self._sentiment_score_hist: Dict[str, List[float]] = {'XAUUSDT': [], 'BTCUSDT': []}
        self._sentiment_err_hist: Dict[str, List[float]] = {'XAUUSDT': [], 'BTCUSDT': []}

        # ИСПРАВЛЕНИЕ: замена глобального времени на словарь по таймфреймам
        self._last_train_time_by_timeframe: Dict[str, float] = {}
        self._residuals_history: List[float] = []
        self._bias_history: List[float] = []
        self._last_df: Optional[pd.DataFrame] = None
        self._validator: Optional[object] = None
        self._last_metrics_log_time: float = 0

        # Отслеживание последнего символа для принудительного переобучения
        self._last_symbol: Optional[str] = None

        # Оптимизированные параметры
        self.applied_params: Dict[str, Any] = {}

        # Вес многомерного прогноза (адаптивный)
        self.var_weight: float = VAR_WEIGHT
        self.var_weight_adaptive: bool = VAR_WEIGHT_ADAPTIVE
        self.var_weight_min: float = VAR_WEIGHT_MIN
        self.var_weight_max: float = VAR_WEIGHT_MAX
        self._var_rmse_history: List[float] = []
        self._var_rmse_window: int = 20

        # Настройки кэширования прогнозов в SQLite
        self._forecast_cache_ttl: int = FORECAST_CACHE_TTL  # общее значение по умолчанию
        self._db_pool = None
        if DB_POOL_AVAILABLE:
            try:
                self._db_pool = get_db_pool()
                self._ensure_cache_table()
                logger.info("Forecast cache in SQLite enabled")
            except Exception as e:
                logger.warning(f"Failed to initialize forecast cache in SQLite: {e}")
                self._db_pool = None

        # ====================================================================
        # ДИНАМИЧЕСКИЙ ГОРИЗОНТ (по свечам)
        # ====================================================================
        self.initial_horizon = FORECAST_INITIAL_HORIZON
        self.max_horizon_candles = FORECAST_MAX_HORIZON_CANDLES
        self.horizon_step = FORECAST_HORIZON_STEP
        self.stability_window = FORECAST_HORIZON_STABILITY_WINDOW
        self.mae_threshold = FORECAST_HORIZON_MAE_THRESHOLD
        self.min_validated = FORECAST_HORIZON_MIN_VALIDATED

        # Загружаем текущий горизонт из DataStore или используем начальный
        self.current_horizon = self._load_current_horizon() or self.initial_horizon
        self._horizon_expansion_history = []
        self._last_horizon_check = time.time()
        self._horizon_check_interval = 300  # каждые 5 минут

        # Лимит истории прогнозов (в свечах)
        self.history_limit = FORECAST_HISTORY_LIMIT

        logger.info(f"ForecastEngine v24.11 initialized with fixed features={len(self.features)}, "
                    f"var_weight_adaptive={self.var_weight_adaptive}, "
                    f"SQLite cache TTL: {self._forecast_cache_ttl}s, "
                    f"initial horizon={self.initial_horizon}, max horizon={self.max_horizon_candles} candles")

        # ====================================================================
        # Устанавливаем флаг инициализации в самом конце
        # ====================================================================
        self._initialized = True

    # ========================================================================
    # МЕТОД ДЛЯ ВОССТАНОВЛЕНИЯ ЧАСТИЧНО ИНИЦИАЛИЗИРОВАННОГО ОБЪЕКТА
    # ========================================================================

    def _ensure_initialized(self) -> None:
        """
        Проверяет, что объект полностью инициализирован, и при необходимости
        пересоздаёт его, копируя атрибуты из нового экземпляра.
        Это исправляет ситуацию, когда __init__ прервался из-за исключения,
        но _initialized остался True, и объект оказался в невалидном состоянии.
        """
        if getattr(self, '_initialized', False) and hasattr(self, 'current_horizon'):
            return

        logger.warning("ForecastEngine found in partially initialized state, reinitializing...")
        with ForecastEngine._lock:
            # Удаляем текущий экземпляр из синглтона
            if ForecastEngine._instance is self:
                ForecastEngine._instance = None
            try:
                # Создаём новый полностью инициализированный экземпляр
                new_engine = ForecastEngine()
                # Копируем все атрибуты из нового в текущий (self)
                for key, value in new_engine.__dict__.items():
                    setattr(self, key, value)
                # Убеждаемся, что флаг _initialized установлен
                self._initialized = True
                logger.info("ForecastEngine successfully reinitialized")
            except Exception as e:
                logger.critical(f"Failed to reinitialize ForecastEngine: {e}", exc_info=True)
                # В случае ошибки создаём новый объект через синглтон
                new_obj = ForecastEngine.__new__(ForecastEngine)
                new_obj.__init__()
                # Копируем атрибуты из нового в текущий
                for key, value in new_obj.__dict__.items():
                    setattr(self, key, value)
                self._initialized = True
                logger.info("ForecastEngine reinitialized via fallback")

    # ========================================================================
    # ДИНАМИЧЕСКИЙ ГОРИЗОНТ: ЗАГРУЗКА/СОХРАНЕНИЕ
    # ========================================================================

    def _load_current_horizon(self) -> Optional[int]:
        """Загружает сохранённый горизонт из DataStore."""
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            return ds.get('forecast_current_horizon')
        except Exception:
            return None

    def _save_current_horizon(self) -> None:
        """Сохраняет текущий горизонт в DataStore."""
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            ds.set('forecast_current_horizon', self.current_horizon)
        except Exception as e:
            logger.warning(f"Failed to save forecast horizon: {e}")

    def get_current_horizon(self) -> int:
        """Возвращает текущий доступный горизонт."""
        self._ensure_initialized()
        with self._engine_lock:
            return self.current_horizon

    def _can_expand_horizon(self, symbol: str, timeframe: str) -> bool:
        """
        Проверяет, можно ли увеличить горизонт.
        Критерии:
        1. Достаточно подтверждённых прогнозов в валидаторе.
        2. Стабильность ошибки (MAE) на последних N прогнозах.
        3. Текущий горизонт меньше максимального (по свечам).
        """
        with self._engine_lock:
            if self.current_horizon >= self.get_max_horizon_for_timeframe(timeframe):
                return False

            validator = self._get_validator()
            if validator is None:
                return False

            # Получаем метрики за последние stability_window дней
            days = max(1, int(self.stability_window * 0.5))
            metrics = validator.get_metrics(symbol, timeframe, window_days=days)
            if metrics.get('count', 0) < self.min_validated:
                return False

            mae = metrics.get('mae')
            if mae is None:
                return False

            avg_price = metrics.get('mean_actual', 1.0)
            if avg_price <= 0:
                return False

            mae_pct = mae / avg_price
            if mae_pct > self.mae_threshold:
                return False

            corr = metrics.get('correlation')
            if corr is not None and corr < 0.5:
                return False

            return True

    def _expand_horizon(self) -> None:
        """Увеличивает горизонт на шаг."""
        with self._engine_lock:
            new_horizon = min(self.current_horizon + self.horizon_step, self.max_horizon_candles)
            if new_horizon != self.current_horizon:
                old = self.current_horizon
                self.current_horizon = new_horizon
                self._save_current_horizon()
                logger.info(f"📈 Горизонт прогноза расширен: {old} → {self.current_horizon} свечей")
                self._horizon_expansion_history.append({
                    'timestamp': datetime.now(timezone.utc).isoformat(),
                    'old_horizon': old,
                    'new_horizon': new_horizon
                })

    def _check_and_expand_horizon(self, symbol: str, timeframe: str) -> None:
        """Периодическая проверка и расширение горизонта."""
        now = time.time()
        if now - self._last_horizon_check < self._horizon_check_interval:
            return
        self._last_horizon_check = now

        if self._can_expand_horizon(symbol, timeframe):
            self._expand_horizon()

    def get_max_horizon_for_timeframe(self, timeframe: str) -> int:
        """
        Возвращает максимальное количество свечей для таймфрейма,
        исходя из ограничения в FORECAST_MAX_HORIZON_CANDLES.
        """
        hard_limit = 2000
        limit = min(self.max_horizon_candles, hard_limit)
        step = self.horizon_step
        limit = (limit // step) * step
        if limit < step:
            limit = step
        return limit

    # ========================================================================
    # ПРОВЕРКА НЕОБХОДИМОСТИ ОБНОВЛЕНИЯ (ПО СВЕЧАМ)
    # ========================================================================

    def should_update_forecast(self, symbol: str, timeframe: str, current_len: int) -> bool:
        """
        Проверяет, нужно ли обновить прогноз, исходя из количества свечей,
        прошедших с момента последнего прогноза.
        """
        with self._engine_lock:
            history_key = f"forecast_history_{symbol}_{timeframe}"
            try:
                from core.singletons import get_data_store
                ds = get_data_store()
                history = ds.get(history_key) or {}
                last_index = history.get('last_index', 0)
                last_horizon = history.get('last_horizon', self.current_horizon)
            except Exception:
                return True

            if last_index == 0:
                return True

            if current_len - last_index >= last_horizon:
                return True

            return False

    # ========================================================================
    # СОХРАНЕНИЕ ИСТОРИИ ПРОГНОЗОВ
    # ========================================================================

    def _save_forecast_history(self, symbol: str, timeframe: str, forecast: Dict, current_index: int) -> None:
        """Сохраняет прогноз в историю (DataStore) с индексом последней свечи."""
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            history_key = f"forecast_history_{symbol}_{timeframe}"

            history = ds.get(history_key) or {}
            entries = history.get('history', [])

            # ── ЗАЩИТА ОТ АНОМАЛЬНЫХ ПРОГНОЗОВ (07.12.2026) ──
            # БАГ: из-за полной замены ансамбля micro_motion (см. §31)
            # прогноз уходил на +2.1% за 6 часов при реальных +0.1%.
            # Такие линии рисовались на графике и уходили в космос.
            #
            # Теперь: если наклон медианы превышает допустимый для
            # таймфрейма — запись НЕ сохраняется в историю (чтобы не
            # засорять график). Сам прогноз при этом не блокируется.
            try:
                _med_raw = forecast.get('median')
                if _med_raw is not None and hasattr(_med_raw, '__len__'):
                    _mv = (list(_med_raw.values())
                           if isinstance(_med_raw, dict) else list(_med_raw))
                    if len(_mv) >= 2:
                        _m0 = float(_mv[0]); _m1 = float(_mv[-1])
                        if _m0 > 0:
                            _chg_pct = abs(_m1 / _m0 - 1.0) * 100.0
                            # 1h: горизонт 6ч, норма < 1.5%;
                            # остальные TF — пропорционально шире
                            _tf_max = {'1m': 0.3, '5m': 0.5, '15m': 0.8,
                                       '30m': 1.0, '1h': 1.5, '4h': 4.0,
                                       '1d': 8.0}.get(timeframe, 2.0)
                            if _chg_pct > _tf_max:
                                logger.warning(
                                    "История прогноза %s %s: наклон %.2f%% "
                                    "> лимита %.1f%% — запись НЕ сохранена",
                                    symbol, timeframe, _chg_pct, _tf_max)
                                return
            except Exception as _sc:
                logger.debug("sanity check: %s", _sc)

            serialized_forecast = {
                'median': self._serialize_forecast_dict(forecast.get('median')),
                'lower': self._serialize_forecast_dict(forecast.get('lower')),
                'upper': self._serialize_forecast_dict(forecast.get('upper')),
                'horizon': forecast.get('horizon', self.current_horizon),
                'status': forecast.get('status', 'success'),
                'last_price': forecast.get('last_price'),
                'last_timestamp': forecast.get('last_timestamp'),
            }

            entry = {
                'index': current_index,
                'forecast': serialized_forecast,
                'timestamp': datetime.now(timezone.utc).isoformat()
            }

            # ── ФИКС v25.5: история прогнозов живёт и на диске. ──
            # Раньше она хранилась ТОЛЬКО в DataStore (память) и терялась
            # при каждом перезапуске сервиса. Из-за этого «Качество
            # ансамбля» и график исторических прогнозов были пустыми:
            # evaluate_forecast_quality получал history=[] и возвращал None.
            try:
                import json as _json
                import uuid as _uuid
                from core.usage import _db_conn
                _c = _db_conn()
                try:
                    _c.execute(
                        "CREATE TABLE IF NOT EXISTS forecast_history ("
                        "id INTEGER PRIMARY KEY, symbol TEXT NOT NULL, "
                        "timeframe TEXT NOT NULL, idx INTEGER NOT NULL, "
                        "payload TEXT NOT NULL, created_at INTEGER)"
                    )
                    _c.execute(
                        "INSERT INTO forecast_history "
                        "(id, symbol, timeframe, idx, payload, created_at) "
                        "VALUES (?, ?, ?, ?, ?, ?)",
                        (_uuid.uuid4().int & ((1 << 62) - 1), symbol,
                         timeframe, int(current_index),
                         _json.dumps(serialized_forecast),
                         int(datetime.now(timezone.utc).timestamp())),
                    )
                    # Держим не больше 500 записей на пару (symbol, tf).
                    # ВАЖНО: LAVINA НЕ поддерживает подзапросы
                    # (`NOT IN (SELECT ...)` → HTTP 400). Поэтому
                    # делаем двумя запросами: сначала список id
                    # на удаление, потом DELETE по каждому.
                    _keep_ids = set()
                    try:
                        for _r in _c.execute(
                            "SELECT id FROM forecast_history "
                            "WHERE symbol = ? AND timeframe = ? "
                            "ORDER BY idx DESC LIMIT 500",
                            (symbol, timeframe),
                        ).fetchall():
                            _keep_ids.add(int(_r[0]))
                        _all_ids = [
                            int(_r[0]) for _r in _c.execute(
                                "SELECT id FROM forecast_history "
                                "WHERE symbol = ? AND timeframe = ?",
                                (symbol, timeframe),
                            ).fetchall()
                        ]
                        for _oid in _all_ids:
                            if _oid not in _keep_ids:
                                _c.execute(
                                    "DELETE FROM forecast_history WHERE id = ?",
                                    (_oid,),
                                )
                    except Exception as _ce:
                        logger.debug("forecast_history cleanup: %s", _ce)
                    _c.commit()
                finally:
                    _c.close()
            except Exception as _exc:
                logger.debug("forecast_history persist: %s", _exc)

            # ── Дедупликация отрисовки: не плодим визуальные линии ──
            # Пересчёт идёт каждые 15 минут, но на графике новую линию рисуем
            # только когда предыдущий прогноз ИСТЁК (index превысил горизонт)
            # ИЛИ цена вышла за коридор (внеплановый пересчёт). Иначе —
            # обновляем текущий прогноз, не добавляя в историю-отрисовку.
            horizon = int(serialized_forecast.get('horizon') or self.current_horizon or 6)
            last_price = float(serialized_forecast.get('last_price') or 0)
            lower = serialized_forecast.get('lower') or {}
            upper = serialized_forecast.get('upper') or {}
            lo = min(lower.values()) if lower else last_price
            hi = max(upper.values()) if upper else last_price
            # ФИКС: дедупликация по index. Раньше при каждом пересчёте с тем же
            # index добавлялась НОВАЯ запись (130 записей при 31 уникальном) —
            # на графике 5 «последних» линий были одной и той же.
            if entries:
                prev = entries[-1]
                prev_index = int(prev.get('index') or 0)
                # Тот же индекс — просто ОБНОВЛЯЕМ последнюю запись (не плодим)
                if current_index == prev_index:
                    entries[-1] = entry
                    history['history'] = entries
                    history['last_index'] = current_index
                    history['last_horizon'] = forecast.get('horizon', self.current_horizon)
                    ds.set(history_key, history, autosave=False)
                    logger.debug(
                        "История %s %s: index %d уже есть — запись обновлена",
                        symbol, timeframe, current_index)
                    return
                prev_fc = prev.get('forecast') or {}
                # Предыдущий ещё не истёк и цена в коридоре — НЕ сохраняем новый.
                if (current_index - prev_index) < horizon and (lo <= last_price <= hi):
                    # Обновляем «текущий» прогноз без добавления в историю.
                    history['current'] = entry
                    ds.set(history_key, history, autosave=False)
                    logger.debug(
                        "История %s %s: прогноз обновлён, отрисовка не дублируется "
                        "(index %d → %d, до истечения %d св.)",
                        symbol, timeframe, prev_index, current_index,
                        horizon - (current_index - prev_index),
                    )
                    return

            entries.append(entry)

            if len(entries) > 200:
                entries = entries[-200:]

            history['history'] = entries
            history['last_index'] = current_index
            history['last_horizon'] = forecast.get('horizon', self.current_horizon)

            ds.set(history_key, history, autosave=False)

            logger.info(f"📌 Сохранение истории для {symbol} {timeframe}: last_index={current_index}, записей={len(entries)}")

        except Exception as e:
            logger.warning(f"Не удалось сохранить историю прогнозов: {e}")

    def _serialize_forecast_dict(self, series: Union[pd.Series, Dict, None]) -> Dict[str, float]:
        """Сериализует pandas Series или dict в словарь {timestamp_str: value}."""
        if series is None:
            return {}
        if isinstance(series, dict):
            return {str(k): float(v) for k, v in series.items() if isinstance(v, (int, float)) and not pd.isna(v)}
        if isinstance(series, pd.Series):
            if series.empty:
                return {}
            result = {}
            for idx, val in series.items():
                if pd.isna(idx) or pd.isna(val):
                    continue
                if not isinstance(val, (int, float)) or pd.isna(val):
                    continue
                try:
                    if isinstance(idx, pd.Timestamp):
                        if idx.tz is None:
                            idx = idx.tz_localize('UTC')
                        else:
                            idx = idx.tz_convert('UTC')
                        key = idx.strftime('%Y-%m-%d %H:%M:%S')
                    else:
                        key = str(idx)
                    result[key] = float(val)
                except Exception:
                    continue
            return result
        return {}

    # ========================================================================
    # ПРИВЕДЕНИЕ ИНДЕКСА К UTC
    # ========================================================================

    # TF → секунды (для определения закрытия свечи)
    _TF_SECONDS = {
        '1m': 60, '3m': 180, '5m': 300, '15m': 900, '30m': 1800,
        '1h': 3600, '2h': 7200, '4h': 14400, '6h': 21600,
        '8h': 28800, '12h': 43200, '1d': 86400, '1w': 604800,
    }

    def _last_closed_index(self, df: pd.DataFrame, timeframe: str) -> int:
        """АБСОЛЮТНЫЙ номер последней ЗАКРЫТОЙ свечи.

        ФИКС: раньше возвращал `i+1` от ДЛИНЫ df — при разном объёме истории
        (500 vs 1080 свечей) индекс скакал (499 ↔ 1078), и история прогнозов
        перемешивалась. Теперь индекс = unix-время свечи / длительность ТФ —
        он не зависит от того, сколько свечей загружено.
        """
        from datetime import datetime, timezone
        if df is None or len(df) == 0:
            return 0
        tf_secs = self._TF_SECONDS.get(str(timeframe).lower(), 3600)
        now = datetime.now(timezone.utc)
        for i in range(len(df) - 1, -1, -1):
            ts = pd.Timestamp(df.index[i])
            if ts.tz is None:
                ts = ts.tz_localize('UTC')
            else:
                ts = ts.tz_convert('UTC')
            if (now - ts.to_pydatetime()).total_seconds() >= tf_secs:
                # абсолютный номер = unix/ТФ (стабилен между перезагрузками)
                return int(ts.timestamp()) // max(1, tf_secs)
        # fallback: последняя свеча
        ts = pd.Timestamp(df.index[-1])
        if ts.tz is None:
            ts = ts.tz_localize('UTC')
        return int(ts.timestamp()) // max(1, tf_secs)

    def _last_closed_candle(self, df: pd.DataFrame, timeframe: str):
        """
        Возвращает (цена_закрытия, время) ПОСЛЕДНЕЙ ЗАКРЫТОЙ свечи.

        Свеча считается закрытой, если с её открытия прошло >= длительности ТФ.
        Если последняя свеча ещё формируется — берём предпоследнюю.
        Это гарантирует, что точка расчёта не смещается внутри горизонта
        и не «прыгает» от живого тика.
        """
        from datetime import datetime, timezone
        if df is None or len(df) == 0:
            raise ValueError("empty df")
        tf_secs = self._TF_SECONDS.get(str(timeframe).lower(), 3600)
        now = datetime.now(timezone.utc)
        # проходим с конца: первая свеча, чей интервал уже истёк
        for i in range(len(df) - 1, -1, -1):
            ts = df.index[i]
            try:
                ts_utc = pd.Timestamp(ts)
                if ts_utc.tz is None:
                    ts_utc = ts_utc.tz_localize('UTC')
                else:
                    ts_utc = ts_utc.tz_convert('UTC')
                age = (now - ts_utc.to_pydatetime()).total_seconds()
            except Exception:
                continue
            if age >= tf_secs:
                return float(df['close'].iloc[i]), ts
        # fallback: всё «свежее» — берём предпоследнюю, если есть
        idx = -2 if len(df) > 1 else -1
        return float(df['close'].iloc[idx]), df.index[idx]

    def _ensure_utc_index(self, df: pd.DataFrame) -> pd.DataFrame:
        if df is None or df.empty:
            return df
        if df.index.tz is None:
            df.index = df.index.tz_localize('UTC')
        else:
            df.index = df.index.tz_convert('UTC')
        return df

    # ========================================================================
    # МЕТОДЫ КЭШИРОВАНИЯ В SQLite
    # ========================================================================

    def _ensure_cache_table(self) -> None:
        if self._db_pool is None:
            return
        try:
            with self._db_pool.using_connection() as conn:
                conn.execute("""
                    CREATE TABLE IF NOT EXISTS forecast_cache (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        symbol TEXT NOT NULL,
                        timeframe TEXT NOT NULL,
                        horizon INTEGER NOT NULL,
                        forecast_json TEXT NOT NULL,
                        created_at TIMESTAMP,
                        expires_at TIMESTAMP,
                        UNIQUE(symbol, timeframe, horizon)
                    )
                """)
                cursor = conn.execute("PRAGMA table_info(forecast_cache)")
                columns = [row[1] for row in cursor.fetchall()]
                if 'horizon' not in columns:
                    logger.info("Добавляем колонку horizon в таблицу forecast_cache")
                    conn.execute("ALTER TABLE forecast_cache ADD COLUMN horizon INTEGER DEFAULT 24")
                    conn.commit()
                    logger.info("Колонка horizon добавлена")

                conn.execute("CREATE INDEX IF NOT EXISTS idx_forecast_cache_lookup ON forecast_cache(symbol, timeframe, horizon)")
                conn.execute("CREATE INDEX IF NOT EXISTS idx_forecast_cache_expires ON forecast_cache(expires_at)")
                conn.commit()
                logger.debug("Forecast cache table verified/created")
        except Exception as e:
            logger.error(f"Failed to create/update forecast_cache table: {e}", exc_info=True)

    def _serialize_forecast_dict_cache(self, forecast: Dict) -> Dict:
        result = forecast.copy()
        for key in ['median', 'lower', 'upper']:
            if key in result and result[key] is not None:
                if isinstance(result[key], pd.Series):
                    result[key] = {
                        str(k): float(v) for k, v in result[key].items()
                        if not pd.isna(v)
                    }
                elif isinstance(result[key], dict):
                    result[key] = {
                        str(k): float(v) for k, v in result[key].items()
                        if isinstance(v, (int, float)) and not pd.isna(v)
                    }
                else:
                    result[key] = None
        return result

    def _deserialize_forecast_dict_cache(self, forecast: Dict) -> Dict:
        result = forecast.copy()
        for key in ['median', 'lower', 'upper']:
            if key in result and result[key] is not None and isinstance(result[key], dict):
                try:
                    idx = pd.to_datetime(list(result[key].keys()), utc=True)
                    values = list(result[key].values())
                    result[key] = pd.Series(values, index=idx)
                except Exception as e:
                    logger.debug(f"Failed to deserialize {key}: {e}")
                    pass
        return result

    def _save_forecast_to_db(self, symbol: str, timeframe: str, horizon: int, forecast: Dict) -> None:
        """
        Сохраняет прогноз в SQLite-кэш с индивидуальным TTL для таймфрейма.
        """
        if self._db_pool is None:
            return
        try:
            ttl = get_forecast_ttl(timeframe)
            forecast_serializable = self._serialize_forecast_dict_cache(forecast)
            forecast_json = json.dumps(forecast_serializable, default=str)
            now = datetime.now(timezone.utc)
            expires_at = now + timedelta(seconds=ttl)
            with self._db_pool.using_connection() as conn:
                conn.execute(
                    "INSERT OR REPLACE INTO forecast_cache (symbol, timeframe, horizon, forecast_json, created_at, expires_at) "
                    "VALUES (?, ?, ?, ?, ?, ?)",
                    (symbol, timeframe, horizon, forecast_json, now.isoformat(), expires_at.isoformat())
                )
                conn.commit()
                logger.debug(f"Forecast for {symbol} {timeframe} saved to SQLite cache (TTL={ttl}s)")
        except Exception as e:
            logger.warning(f"Failed to save forecast to SQLite cache: {e}")

    def _load_forecast_from_db(self, symbol: str, timeframe: str, horizon: int) -> Optional[Dict]:
        if self._db_pool is None:
            return None
        try:
            now = datetime.now(timezone.utc)
            with self._db_pool.using_connection() as conn:
                cursor = conn.execute(
                    "SELECT forecast_json, created_at, expires_at FROM forecast_cache "
                    "WHERE symbol=? AND timeframe=? AND horizon=? AND expires_at > ?",
                    (symbol, timeframe, horizon, now.isoformat())
                )
                row = cursor.fetchone()
                if row:
                    forecast = json.loads(row[0])
                    forecast = self._deserialize_forecast_dict_cache(forecast)
                    logger.debug(f"Forecast for {symbol} {timeframe} loaded from SQLite cache (created {row[1]})")
                    return forecast
                else:
                    conn.execute("DELETE FROM forecast_cache WHERE expires_at <= ?", (now.isoformat(),))
                    conn.commit()
                    return None
        except Exception as e:
            logger.warning(f"Failed to load forecast from SQLite cache: {e}")
            return None

    def _delete_old_forecasts(self) -> None:
        if self._db_pool is None:
            return
        try:
            now = datetime.now(timezone.utc)
            with self._db_pool.using_connection() as conn:
                deleted = conn.execute("DELETE FROM forecast_cache WHERE expires_at <= ?", (now.isoformat(),))
                conn.commit()
                if deleted.rowcount:
                    logger.debug(f"Deleted {deleted.rowcount} expired forecast cache entries")
        except Exception as e:
            logger.warning(f"Failed to delete old forecasts: {e}")

    # ========================================================================
    # МЕТОДЫ КЭШИРОВАНИЯ В ПАМЯТИ (ОБРАТНАЯ СОВМЕСТИМОСТЬ)
    # ========================================================================

    def _get_cache_key(self, symbol: str, timeframe: str, horizon: int) -> str:
        return f"forecast_{symbol}_{timeframe}_{horizon}"

    def _save_to_cache(self, key: str, value: Dict) -> None:
        if self._cache_manager is not None:
            try:
                self._cache_manager.set(key, value, ttl=FORECAST_CACHE_TTL)
                logger.debug(f"Cached forecast for {key}")
                return
            except Exception as e:
                logger.warning(f"CacheManager set failed: {e}")

        with self._cache_lock:
            self._cache[key] = value
            if len(self._cache) > self._max_cache_size:
                for _ in range(len(self._cache) // 5):
                    self._cache.popitem(last=False)

    def _get_from_cache(self, key: str) -> Optional[Dict]:
        if self._cache_manager is not None:
            try:
                cached = self._cache_manager.get(key)
                if cached is not None:
                    logger.debug(f"Cache hit for {key}")
                    return cached
            except Exception as e:
                logger.warning(f"CacheManager get failed: {e}")

        with self._cache_lock:
            return self._cache.get(key)

    # ========================================================================
    # МЕТОДЫ ДЛЯ РАБОТЫ С ВАЛИДАТОРОМ
    # ========================================================================

    def _get_validator(self) -> Optional[object]:
        if self._validator is None:
            try:
                from core.forecast_validator import get_forecast_validator
                self._validator = get_forecast_validator()
                self._validator.set_forecast_engine(self)
                logger.info("ForecastValidator initialized and linked.")
            except Exception as e:
                logger.warning(f"Failed to initialize ForecastValidator: {e}")
                return None
        return self._validator

    def _log_metrics(self, symbol: str, timeframe: str) -> None:
        try:
            validator = self._get_validator()
            if validator is None:
                return

            metrics = validator.get_metrics(symbol, timeframe, window_days=7)
            count = metrics.get('count', 0)
            if count == 0:
                logger.debug(f"Нет проверенных прогнозов для {symbol} {timeframe}")
                return

            mae = metrics['mae']
            rmse = metrics['rmse']
            avg_price = 0.0
            if self._last_df is not None and not self._last_df.empty:
                avg_price = self._last_df['close'].mean()
            else:
                avg_price = self._get_avg_price(symbol, timeframe)

            if avg_price > 0:
                accuracy_pct = max(0.0, 100.0 * (1.0 - (mae / avg_price)))
            else:
                accuracy_pct = 0.0

            prev = validator.get_last_aggregated_metrics(symbol, timeframe)
            validator.save_aggregated_metrics(symbol, timeframe, mae, rmse, accuracy_pct, count)

            if prev:
                prev_mae = prev.get('mae', mae)
                prev_accuracy = prev.get('accuracy', accuracy_pct)
                mae_change = ((mae - prev_mae) / prev_mae) * 100 if prev_mae > 0 else 0.0
                accuracy_change = accuracy_pct - prev_accuracy
                trend_icon = "📈" if accuracy_change > 0 else "📉" if accuracy_change < 0 else "➡️"
                trend_text = f"изменение точности {accuracy_change:+.2f} п.п."
            else:
                mae_change = 0.0
                accuracy_change = 0.0
                trend_icon = "➡️"
                trend_text = "нет предыдущих данных"

            logger.info(
                f"📊 [Validator] Точность прогнозов {symbol} {timeframe}:\n"
                f"   • MAE = ${mae:.2f}  |  RMSE = ${rmse:.2f}\n"
                f"   • Проверено прогнозов: {count}\n"
                f"   • Относительная точность: {accuracy_pct:.1f}% (MAE / средняя цена)\n"
                f"   • Динамика: MAE изменилась на {mae_change:+.1f}% | {trend_icon} {trend_text}"
            )
        except Exception as e:
            logger.warning(f"Failed to log metrics: {e}", exc_info=True)

    def _get_avg_price(self, symbol: str, timeframe: str) -> float:
        try:
            from services import MarketService
            market_service = MarketService()
            df = market_service.get_historical_data(symbol=symbol)
            if df is not None and not df.empty:
                return df['close'].mean()
        except Exception as e:
            logger.debug(f"Failed to get avg price: {e}")
            return 0.0

    # ========================================================================
    # ДИНАМИЧЕСКАЯ КОРРЕКЦИЯ СМЕЩЕНИЯ
    # ========================================================================

    def _update_bias_history(self, error: float) -> None:
        self._bias_history.append(error)
        if len(self._bias_history) > 1000:
            self._bias_history = self._bias_history[-1000:]

    def _get_bias_correction(self) -> float:
        if len(self._bias_history) > 50:
            return float(np.mean(self._bias_history[-100:]))
        return 0.0

    # ========================================================================
    # ЗАГРУЗКА МНОГОМЕРНОГО ПРОГНОЗА (VAR) И АДАПТИВНЫЙ ВЕС
    # ========================================================================

    def _load_multivariate_forecast(self, symbol: str) -> Optional[Dict]:
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            key = f"multivariate_forecast_{symbol.lower()}"
            forecast = ds.get(key)
            if forecast and forecast.get('status') == 'success':
                logger.debug(f"Loaded multivariate forecast for {symbol} from DataStore")
                return forecast
            else:
                logger.debug(f"No multivariate forecast found for {symbol}")
                return None
        except Exception as e:
            logger.warning(f"Failed to load multivariate forecast: {e}")
            return None

    def _update_adaptive_var_weight(self, symbol: str, current_df: pd.DataFrame, horizon: int) -> None:
        if not self.var_weight_adaptive:
            return
        try:
            var_forecast = self._load_multivariate_forecast(symbol)
            if var_forecast is None:
                return

            var_median = var_forecast.get('median')
            if var_median is None:
                return

            if isinstance(var_median, dict):
                var_series = pd.Series(var_median)
            elif isinstance(var_median, pd.Series):
                var_series = var_median
            else:
                return

            if current_df is None or current_df.empty or len(current_df) < horizon + 1:
                return

            actual_prices = current_df['close'].iloc[-horizon-1:-1].values
            if len(actual_prices) != horizon:
                return

            var_pred = var_series.values[:horizon]
            if len(var_pred) != horizon:
                return

            rmse = np.sqrt(np.mean((var_pred - actual_prices) ** 2))
            if np.isnan(rmse) or rmse <= 0:
                return

            self._var_rmse_history.append(rmse)
            if len(self._var_rmse_history) > self._var_rmse_window:
                self._var_rmse_history.pop(0)

            avg_rmse = np.mean(self._var_rmse_history)
            if avg_rmse <= 0:
                return

            avg_price = np.mean(actual_prices)
            if avg_price <= 0:
                return

            normalized_rmse = avg_rmse / avg_price
            weight = self.var_weight_max * np.exp(-normalized_rmse * 5)
            new_weight = np.clip(weight, self.var_weight_min, self.var_weight_max)

            self.var_weight = 0.9 * self.var_weight + 0.1 * new_weight
            self.var_weight = np.clip(self.var_weight, self.var_weight_min, self.var_weight_max)

            logger.debug(f"Adaptive VAR weight updated: {self.var_weight:.3f} (RMSE={avg_rmse:.2f}, norm={normalized_rmse:.3f})")
        except Exception as e:
            logger.debug(f"Failed to update adaptive VAR weight: {e}")

    # ========================================================================
    # ПОЛУЧЕНИЕ МАКРО-СЕНТИМЕНТА ИЗ DATASTORE
    # ========================================================================

    def _get_macro_score(self, symbol: Optional[str] = None) -> float:
        try:
            if symbol:
                from core.singletons import get_data_store
                ds = get_data_store()
                key = f"macro_sentiment_{symbol}"
                sentiment_data = ds.get(key)
                if sentiment_data and isinstance(sentiment_data, dict):
                    score = sentiment_data.get('score')
                    if score is not None:
                        logger.debug(f"Получен макро-сентимент для {symbol} из DataStore: {score:.3f}")
                        return float(score)
                logger.debug(f"Макро-сентимент для {symbol} не найден в DataStore, возвращаем 0.0")
                return 0.0
            else:
                logger.debug("Символ не указан для получения макро-сентимента, возвращаем 0.0")
                return 0.0
        except Exception as e:
            logger.debug(f"Ошибка получения макро-сентимента из DataStore: {e}")
            return 0.0

    # ========================================================================
    # ОСНОВНЫЕ МЕТОДЫ
    # ========================================================================

    def evaluate_breakout_decision(self, symbol: str, breakout_signal: Optional[Dict] = None) -> Dict:
        """ОРКЕСТРАТОР решает: показывать пробой или нет, и с какой вероятностью.

        Учитывает ВСЕ факторы: сентимент новостей, значимость сигнала, силу
        сжатия, критичность, подтверждение уровня и уверенность арены (спрут).
        Результат кэшируется в DataStore (ключ breakout_decision_{symbol}),
        чтобы график и дайджест использовали ОДНО решение, а не фильтровали
        по-своему.

        Возвращает: {show: bool, direction, probability (5..90), reason, ...}.
        """
        out = {"show": False, "direction": None, "probability": 0.0, "reason": "no_signal"}
        if not breakout_signal or not breakout_signal.get("ok"):
            self._store_breakout_decision(symbol, out)
            return out
        try:
            prob = float(breakout_signal.get("prob_up", 0.5))
            flat = bool(breakout_signal.get("is_flat"))
            lvl = bool(breakout_signal.get("breakout_level"))
            signif = bool(breakout_signal.get("significant", False))
            comp = float(breakout_signal.get("compression", 0) or 0)
            crit = float(breakout_signal.get("criticality", 0) or 0)
            conf_up = abs(prob - 0.5)
            direction = "up" if prob > 0.5 else "down"

            # сентимент: против направления пробоя = осторожность
            try:
                sent = float(self._get_sentiment_for_symbol(symbol) or 0.0)
            except Exception:
                sent = 0.0
            sent_conflict = (direction == "up" and sent < -0.25) or (direction == "down" and sent > 0.25)
            sent_support = (direction == "up" and sent > 0.25) or (direction == "down" and sent < -0.25)

            # уверенность арены (спрут)
            arena_conf = 0.5
            try:
                from core.arena import get_orchestrator_context
                arena_conf = float((get_orchestrator_context(symbol) or {}).get("confidence", 0.5))
            except Exception:
                arena_conf = 0.5

            # вероятность направления с потолком 90% (защита)
            dir_prob = prob if direction == "up" else (1.0 - prob)
            dir_prob = min(0.90, max(0.10, dir_prob))

            # штраф сентимента к вероятности (до −10 п.п.)
            if sent_conflict:
                dir_prob = max(0.10, dir_prob - 0.10)
            elif sent_support:
                dir_prob = min(0.90, dir_prob + 0.03)

            # --- решение о показе ---
            show = False
            reason = ""
            if lvl:
                show, reason = True, "breakout_level"
            elif flat and (signif or conf_up > 0.08):
                show, reason = True, "flat_squeeze"
            elif signif and conf_up > 0.10:
                show, reason = True, "strong_probability"
            elif (comp >= 0.5 or crit > 0.5) and conf_up > 0.12:
                show, reason = True, "compression_criticality"

            # сентимент против + слабая арена -> скрыть (если не подтверждён уровнем)
            if show and sent_conflict and arena_conf < 0.55 and not lvl:
                show, reason = False, "sentiment_conflict"
            # очень слабый сигнал -> скрыть
            DISPLAY_MIN_DIR_PROB = 0.51
            if show and dir_prob < DISPLAY_MIN_DIR_PROB and not lvl:
                show, reason = False, "weak_probability"

            # ── ПОРОГИ ОТОБРАЖЕНИЯ (решение ОРКЕСТРАТОРА) ─────────
            # Продуктовые ограничения, согласованные с заказчиком.
            # Живут ЗДЕСЬ, а не в настройках админки: оркестратор —
            # центр принятия решений, график и дайджест только
            # исполняют show=true/false.
            #
            #   1) не далее 6 часов до момента пробоя;
            #   2) уверенность ВРЕМЕНИ больше 20%.
            DISPLAY_MAX_HOURS = 6.0
            DISPLAY_MIN_TIME_CONF = 0.20
            _exp = int(breakout_signal.get("expected_time") or 0)
            _hours_to = (_exp - time.time()) / 3600.0 if _exp else 0.0
            _tconf = float(breakout_signal.get("confidence")
                           or breakout_signal.get("time_confidence") or 0.0)
            # ── ТРЕБОВАНИЕ СОГЛАСИЯ ИСТОЧНИКОВ ────────────────
            # Умеренный режим: сигнал показываем, если его
            # подтверждает ХОТЯ БЫ ОДИН независимый источник —
            # сентимент новостей ИЛИ уверенность арены.
            # Так отсекается шум, но не теряются реальные сигналы
            # (эталон BTCUSDT проходил по обоим критериям).
            _agree = bool(sent_support) or (arena_conf >= 0.55)

            if show and _exp > 0:
                if _hours_to > DISPLAY_MAX_HOURS:
                    show, reason = False, "too_far"
                elif _hours_to < -0.25:
                    show, reason = False, "expired"
                elif _tconf <= DISPLAY_MIN_TIME_CONF:
                    show, reason = False, "low_time_confidence"
                elif not _agree and not lvl:
                    show, reason = False, "no_confirmation"

            out = {
                "show": bool(show),
                "direction": direction,
                "probability": round(dir_prob * 100, 1),  # проценты 5..90
                "prob_raw_up": round(prob, 4),
                "reason": reason,
                "sentiment": round(sent, 3),
                "sentiment_support": sent_support,
                "sentiment_conflict": sent_conflict,
                "arena_confidence": round(arena_conf, 3),
                "flat": flat, "level": lvl, "significant": signif,
                "compression": comp, "criticality": crit,
                "target": breakout_signal.get("target"),
                "horizon": breakout_signal.get("horizon_candles"),
                "move_pct": breakout_signal.get("move_pct"),
                # Поля для отображения — считает ОРКЕСТРАТОР,
                # клиенты только показывают.
                "hours_to": round(_hours_to, 2),
                "time_confidence": round(_tconf, 3),
                "expected_time": _exp,
                "generated_at": int(time.time()),
            }
        except Exception as exc:
            logger.debug("breakout decision: %s", exc)
        self._store_breakout_decision(symbol, out)
        return out

    def get_breakout_decision(self, symbol: str,
                              breakout_signal: Optional[Dict] = None) -> Dict:
        """Возвращает АКТУАЛЬНОЕ решение оркестратора.

        ЕДИНАЯ ТОЧКА ВХОДА для графика и дайджеста.

        Проблема, которую решает
        ------------------------
        Раньше дашборд и дайджест просто читали
        breakout_decision_{symbol} из кэша. Но сигнал breakout
        пересчитывается каждые 5 минут, а решение жило 30 минут —
        и клиенты показывали УСТАРЕВШЕЕ решение: другую цель,
        другое время, другой процент. Предупреждение «висело»
        у старой точки даже после того, как цена её прошла.

        Теперь: если кэшированное решение описывает ДРУГУЮ точку
        (другой expected_time или target), чем текущий сигнал —
        решение пересчитывается немедленно.
        """
        if not breakout_signal or not breakout_signal.get("ok"):
            out = {"show": False, "direction": None,
                   "probability": 0.0, "reason": "no_signal"}
            self._store_breakout_decision(symbol, out)
            return out

        cached = None
        try:
            from core.data_store import get_data_store
            cached = get_data_store().get(f"breakout_decision_{symbol}")
        except Exception:
            cached = None

        # Сверяем точку: время и цель
        _cur_et = int(breakout_signal.get("expected_time") or 0)
        _cur_tgt = float(breakout_signal.get("target") or 0)
        if isinstance(cached, dict) and cached.get("show") is not None:
            _c_et = int(cached.get("expected_time") or 0)
            _c_tgt = float(cached.get("target") or 0)
            _same_point = (
                abs(_cur_et - _c_et) <= 300
                and (_cur_tgt <= 0 or _c_tgt <= 0
                     or abs(_cur_tgt - _c_tgt) / max(_cur_tgt, 1e-9) <= 0.005)
            )
            if _same_point:
                return cached
            logger.debug("breakout decision %s: устарело (%s/%s → %s/%s), "
                         "пересчёт", symbol, _c_et, _c_tgt, _cur_et, _cur_tgt)

        return self.evaluate_breakout_decision(symbol, breakout_signal)

    def _store_breakout_decision(self, symbol: str, decision: Dict) -> None:
        """Сохраняет решение оркестратора.

        ВАЖНО: TTL решения должен совпадать с TTL САМОГО сигнала
        (breakout кэшируется на 5 минут). Раньше решение жило 30 минут
        при свежем сигнале в 5 минут — и график с дайджестом брали
        УСТАРЕВШЕЕ решение (другая цель, другое время, другой процент).
        Именно поэтому предупреждение «висело» у старой точки.
        """
        try:
            from core.data_store import get_data_store
            get_data_store().set(f"breakout_decision_{symbol}", decision, ttl=60)
        except Exception:
            pass

    def _get_sentiment_for_symbol(self, symbol: str) -> float:
        """Возвращает сглаженную оценку сентимента с учётом тренда.

        Итог = 0.7 * последнее значение + 0.3 * (изменение за окно).
        Это делает сигнал менее шумным и немного опережающим.

        FALLBACK (10.12.2026): если _last_df пуст (например, запрос
        /signal-status вне цикла пересчёта), читаем последние scores
        из sentiment_series напрямую. Раньше возвращалось 0.0
        и карточка показывала «нет данных», хотя в БД были свежие
        значения (−0.574 у BTC).
        """
        def _db_fallback() -> float:
            try:
                from core.usage import _db_conn as _dbc
                _c = _dbc()
                _rows = _c.execute(
                    "SELECT score FROM sentiment_series WHERE symbol = ? "
                    "ORDER BY bucket_at DESC LIMIT 10",
                    (str(symbol).upper(),),
                ).fetchall()
                if not _rows:
                    return 0.0
                _vals = [float(r[0] or 0) for r in reversed(_rows)]
                if not _vals:
                    return 0.0
                # ── ЦЕНТРИРОВАНИЕ (10.12.2026) ────────────────
                # БАГ: sentiment_series систематически негативен
                # (BTC средн −0.126, XAU −0.206). Модель копировала
                # знак → 100% прогнозов «вниз».
                #
                # Новостной фон почти всегда «плохой» — это свойство
                # источника, а не предсказание. Вычитаем средний
                # уровень: сигнал = «лучше или хуже обычного».
                _mean = sum(_vals) / len(_vals)
                _centered = [v - _mean for v in _vals]
                _score = float(_centered[-1])
                _trend = float(_centered[-1] - _centered[0])
                return 0.7 * _score + 0.3 * _trend
            except Exception:
                return 0.0

        if self._sentiment_analyzer is None:
            return _db_fallback()
        try:
            if self._last_df is not None and not self._last_df.empty:
                index = self._last_df.index[-100:]
                series = self._sentiment_analyzer.get_sentiment_series(
                    df_index=index,
                    max_articles=200,
                    use_smoothing=True,
                    ticker=symbol
                )
                if series is not None and not series.empty:
                    recent = series[-10:]
                    # ── ЦЕНТРИРОВАНИЕ (10.12.2026) ────────────
                    # sentiment_series систематически негативен.
                    # Вычитаем средний уровень окна: сигнал =
                    # «лучше или хуже обычного», а не «всегда плохо».
                    _m = float(recent.mean())
                    _cent = recent - _m
                    score = float(_cent.iloc[-1])
                    trend = float(_cent.iloc[-1] - _cent.iloc[0])
                    combined = 0.7 * score + 0.3 * trend
                    # Обновляем самообучающуюся силу сентимента.
                    # Самообучение: сверяем прошлый сигнал с фактическим движением.
                    try:
                        last_ts = self._last_df.index[-1]
                        prev = self._sentiment_prev.get(symbol)
                        if prev is not None:
                            prev_ts, prev_score = prev
                            if last_ts > prev_ts:
                                try:
                                    prev_close = float(self._last_df.loc[prev_ts, "close"])
                                except Exception:
                                    prev_close = None
                                if prev_close:
                                    cur_close = float(self._last_df["close"].iloc[-1])
                                    realized = (cur_close - prev_close) / prev_close
                                    if hasattr(self._sentiment_analyzer, "record_feedback"):
                                        self._sentiment_analyzer.record_feedback(
                                            symbol, prev_score, realized
                                        )
                        self._sentiment_prev[symbol] = (last_ts, combined)
                    except Exception as exc:
                        logger.debug("sentiment feedback hook: %s", exc)

                    if symbol in self._sentiment_strength:
                        hist = self._sentiment_score_hist.setdefault(symbol, [])
                        hist.append(combined)
                        if len(hist) > 300:
                            hist.pop(0)
                        # Сила адаптируется по стабильности сигнала:
                        # сильный сигнал чаще прав, но не даём «взрываться».
                        stability = 1.0
                        if len(hist) >= 20:
                            last = hist[-20:]
                            var = float(np.var(last)) if len(last) > 1 else 0.0
                            stability = 1.0 / (1.0 + var * 25.0)
                        self._sentiment_strength[symbol] = max(0.15, min(1.5, stability))
                    return combined
            # FALLBACK (10.12.2026): серия пустая или _last_df нет —
            # берём последние значения из sentiment_series.
            return _db_fallback()
        except Exception as e:
            logger.debug(f"Sentiment error for {symbol}: {e}")
            return _db_fallback()

    def _sentiment_strength_for(self, symbol: str) -> float:
        return self._sentiment_strength.get(symbol, 1.0)

    def _train_models(self, df: pd.DataFrame, symbol: str, timeframe: str) -> None:
        """
        Обучение моделей с учётом индивидуального интервала ретренинга для таймфрейма.
        ИСПРАВЛЕНИЕ: добавлена обработка ошибок Prophet.
        """
        with self._engine_lock:
            interval = get_model_retrain_interval(timeframe)
            last_time = self._last_train_time_by_timeframe.get(timeframe, 0)
            if time.time() - last_time < interval:
                return

            df = self._ensure_utc_index(df)
            df = df[~df.index.duplicated(keep='last')]
            df = df.sort_index()

            with log_execution_time(f"Training models for {symbol} {timeframe}"):
                logger.info(f"Training models for {symbol} {timeframe} (v24.11)")
                if symbol in self.symbol_weights:
                    self.weights = self.symbol_weights[symbol].copy()

                for name, model in self.models.items():
                    if hasattr(model, 'train') and callable(model.train):
                        try:
                            if name == 'lightgbm' and 'lgb_' in self.applied_params:
                                lgb_params = {}
                                for key, val in self.applied_params.items():
                                    if key.startswith('lgb_'):
                                        param_name = key[4:]
                                        lgb_params[param_name] = val
                                if hasattr(model, 'params'):
                                    model.params = lgb_params
                            elif name == 'prophet' and 'prophet_' in self.applied_params:
                                if 'prophet_changepoint_prior_scale' in self.applied_params:
                                    model.changepoint_prior_scale = self.applied_params['prophet_changepoint_prior_scale']
                                if 'prophet_seasonality_prior_scale' in self.applied_params:
                                    model.seasonality_prior_scale = self.applied_params['prophet_seasonality_prior_scale']
                            elif name == 'residual_net' and 'resnet_' in self.applied_params:
                                if 'resnet_hidden_dim' in self.applied_params:
                                    model.hidden_dim = int(self.applied_params['resnet_hidden_dim'])
                                if 'resnet_lr' in self.applied_params:
                                    model.lr = self.applied_params['resnet_lr']
                                if 'resnet_dropout' in self.applied_params:
                                    model.dropout = self.applied_params['resnet_dropout']
                                if 'resnet_epochs' in self.applied_params:
                                    model.epochs = int(self.applied_params['resnet_epochs'])

                            # Вызов train с обработкой ошибок
                            if name == 'lightgbm':
                                result = model.train(df, symbol=symbol)
                            elif name == 'residual_net':
                                result = model.train(df, symbol=symbol)
                            else:
                                result = model.train(df)

                            if result and result.get('error'):
                                logger.warning(f"Model {name} training failed: {result['error']}")
                            else:
                                logger.debug(f"Model {name} trained successfully")
                        except Exception as e:
                            logger.warning(f"Model {name} training failed: {e}", exc_info=True)
                            # Продолжаем с другими моделями

            self._last_train_time_by_timeframe[timeframe] = time.time()
            logger.debug(f"Retrain interval for {timeframe}: {interval}s, last_train_time updated")

    def predict(
        self,
        symbol: str,
        timeframe: str,
        horizon: Optional[int] = None,
        df: Optional[pd.DataFrame] = None,
        use_sentiment: bool = True,
        use_macro: bool = True,
        force_refresh: bool = False,
        live_price: Optional[float] = None,
    ) -> Dict[str, Any]:
        """
        Основной метод прогнозирования (ансамбль).

        live_price — АКТУАЛЬНАЯ цена с биржи. Если она задана и отличается
        от закрытия последней свечи (цена вышла за коридор / идёт движение
        внутри формирующейся свечи), мы:
          • подменяем последнюю точку df на live_price (текущее состояние);
          • якорим прогноз от ПОСЛЕДНЕЙ свечи, а не от предыдущей закрытой —
            иначе линия не стыкуется с уже пройденным движением цены.
        """
        with self._engine_lock:
            with log_execution_time(f"ForecastEngine.predict for {symbol} {timeframe}"):
                try:
                    if self._last_symbol != symbol:
                        logger.info(f"Символ изменился: {self._last_symbol} -> {symbol}, принудительное переобучение")
                        self._last_train_time_by_timeframe.clear()
                        self._last_symbol = symbol

                    if horizon is None:
                        horizon = self.current_horizon

                    # ── LIVE-ЦЕНА В df ДО ОБУЧЕНИЯ (08.12.2026) ──────
                    # Применяем актуальную цену к последней свече СРАЗУ,
                    # чтобы модели, ансамбль и оркестратор видели текущее
                    # состояние рынка (а не закрытие предыдущей свечи).
                    # Это согласует прогноз с уже пройденным движением.
                    try:
                        if (live_price is not None and df is not None
                                and len(df) > 0):
                            _lp0 = float(live_price)
                            _lc0 = float(df['close'].iloc[-1])
                            if (_lp0 > 0 and _lc0 > 0
                                    and abs(_lp0 - _lc0) / _lc0 > 0.0005):
                                df = df.copy()
                                df.iloc[-1, df.columns.get_loc('close')] = _lp0
                                if 'high' in df.columns:
                                    df.iloc[-1, df.columns.get_loc('high')] = max(
                                        float(df['high'].iloc[-1]), _lp0)
                                if 'low' in df.columns:
                                    df.iloc[-1, df.columns.get_loc('low')] = min(
                                        float(df['low'].iloc[-1]), _lp0)
                                logger.info(
                                    "LIVE в df: последняя свеча %.2f -> %.2f",
                                    _lc0, _lp0)
                    except Exception as _lv0:
                        logger.debug("live df: %s", _lv0)

                    # Ограничение горизонта
                    max_allowed = self.get_max_horizon_for_timeframe(timeframe)
                    if horizon > max_allowed:
                        logger.warning(f"Запрошенный горизонт {horizon} превышает максимум {max_allowed} для {timeframe}, ограничиваем.")
                        horizon = max_allowed

                    if not force_refresh and self._db_pool is not None:
                        cached = self._load_forecast_from_db(symbol, timeframe, horizon)
                        if cached is not None:
                            logger.info(f"Returning cached forecast from SQLite for {symbol} {timeframe}")
                            return cached

                    cache_key = self._get_cache_key(symbol, timeframe, horizon)
                    if not force_refresh and df is None:
                        cached = self._get_from_cache(cache_key)
                        if cached is not None:
                            logger.info(f"Returning cached forecast from memory for {symbol} {timeframe}")
                            return cached

                    if df is None:
                        try:
                            # БАГ (найдено 07.12.2026): `from services
                            # import MarketService` не работает —
                            # services/__init__.py экспортирует только
                            # ChartService. Импорт падал, df оставался
                            # None, прогноз отдавался из кэша, и
                            # record_sample для оркестратора НЕ
                            # вызывался часами (orchestrator_samples
                            # не пополнялись → breakout_prob и
                            # sentiment оставались константами
                            # в обучающей выборке).
                            #
                            # Правильный путь — фабрика
                            # get_market_service().
                            from services.market_service import get_market_service
                            market_service = get_market_service()
                            df = market_service.get_historical_data(symbol=symbol)
                            if df is None or df.empty:
                                df = market_service.refresh_market_data(symbol, timeframe)
                                if df is not None:
                                    df = market_service.get_historical_data(symbol=symbol)
                        except Exception as e:
                            logger.error(f"Failed to fetch data: {e}", exc_info=True)
                            df = None

                    if df is None or df.empty:
                        return {
                            'status': 'insufficient_data',
                            'error': f'No data for {symbol} {timeframe}',
                            'symbol': symbol,
                            'timeframe': timeframe
                        }

                    df = df[~df.index.duplicated(keep='last')]
                    df = df.sort_index()

                    if len(df) < 500:
                        logger.warning(f"Недостаточно данных для прогноза: {len(df)} свечей (минимум 500)")
                        return {
                            'status': 'insufficient_data',
                            'error': f'Insufficient data: {len(df)} candles (need >= 500)',
                            'symbol': symbol,
                            'timeframe': timeframe,
                            'candles_count': len(df)
                        }

                    df = self._ensure_utc_index(df)
                    self._last_df = df

                    self._update_adaptive_var_weight(symbol, df, horizon)

                    # Передаём timeframe в обучение
                    self._train_models(df, symbol, timeframe)

                    # ФИКС: точка расчёта — ТОЛЬКО последняя ЗАКРЫТАЯ свеча.
                    # Раньше бралась формирующаяся свеча (iloc[-1]), из-за чего
                    # точка «прыгала» при каждом перерасчёте и живая цена
                    # выходила за её начало.
                    # ── ТОЧКА СТАРТА (08.12.2026, уточнено) ──────────
                    # ПРАВИЛО 1: точка меняет координаты ТОЛЬКО когда
                    # появилась НОВАЯ незакрытая свеча. Если последняя
                    # свеча та же — anchor остаётся прежним (не дёргается
                    # от каждого тика внутри той же свечи).
                    last_price = float(df['close'].iloc[-1])
                    last_date = df.index[-1]
                    # прежний anchor хранится в DataStore
                    try:
                        from core.data_store import get_data_store as _gds_a
                        _dsa = _gds_a()
                        _prev_anchor = _dsa.get(f"anchor_{symbol}_{timeframe}") or {}
                        _prev_ts = _prev_anchor.get("last_df_ts")
                        _cur_ts = str(last_date)
                        # ── СТАБИЛЬНЫЙ ANCHOR (09.12.2026) ──────────
                        # ПРАВИЛО: пока цена ВНУТРИ коридора — ромб и
                        # коридор НЕ двигаются, даже при новой свече.
                        # Новый anchor — только если:
                        #   • цена вышла за границы коридора, ИЛИ
                        #   • прогноз исчерпан по времени (горизонт).
                        _keep_anchor = False
                        if _prev_anchor:
                            _pa_keep = _prev_anchor.get("price")
                            _pd_keep = _prev_anchor.get("date")
                            if _pa_keep and _pd_keep:
                                try:
                                    _anchor_dt = pd.Timestamp(_pd_keep)
                                    # сколько часов прошло с anchor
                                    _age_h = (pd.Timestamp(last_date) - _anchor_dt).total_seconds() / 3600.0
                                    # горизонт прогноза (часы)
                                    _hz = 6.0
                                    try:
                                        from services.forecast_service import get_forecast_service as _gfs_k
                                        _fck = _gfs_k().get_forecast(symbol, timeframe)
                                        if _fck and _fck.get("median") is not None:
                                            _hz = float(len(_fck.get("median"))) or 6.0
                                    except Exception:
                                        pass
                                    # ── ПРОВЕРКА КОРИДОРА (09.12.2026) ──
                                    # Держим anchor ТОЛЬКО если цена внутри
                                    # коридора. Иначе (цена вышла) — фиксируем
                                    # новый anchor, иначе пересчёт крутится
                                    # вхолостую каждые 30 секунд.
                                    _in_corridor = True
                                    try:
                                        from services.forecast_service import (
                                            get_forecast_service as _gfs_c)
                                        _fcc = _gfs_c().get_forecast(symbol, timeframe)
                                        if _fcc and _fcc.get("lower") is not None                                                 and _fcc.get("upper") is not None:
                                            _lo_c = _fcc.get("lower")
                                            _hi_c = _fcc.get("upper")
                                            # берём ПОСЛЕДНЮЮ точку коридора
                                            # (на текущий момент прогноза)
                                            _lo_v = float(_lo_c.iloc[-1]) if hasattr(_lo_c, "iloc") else float(list(_lo_c.values())[-1])
                                            _hi_v = float(_hi_c.iloc[-1]) if hasattr(_hi_c, "iloc") else float(list(_hi_c.values())[-1])
                                            # расширяем на 5% для устойчивости к шуму
                                            _pad_c = (_hi_v - _lo_v) * 0.05
                                            _live_now = float(live_price) if live_price else float(last_price)
                                            if _live_now < (_lo_v - _pad_c) or _live_now > (_hi_v + _pad_c):
                                                _in_corridor = False
                                    except Exception as _cc_e:
                                        logger.debug("anchor corridor check: %s", _cc_e)
                                        _in_corridor = True

                                    # ── УБРАНО ДЛИТЕЛЬНОЕ УДЕРЖАНИЕ (10.12.2026) ──
                                    # РАНЬШЕ: `_keep_anchor = True` пока
                                    # _age_h < _hz (6ч). Из-за этого при НОВОЙ
                                    # закрытой свече anchor оставался старым
                                    # до 6 часов → коридор и линия от разных
                                    # свечей, расхождение $235.
                                    #
                                    # ТЕПЕРЬ: anchor обновляется при КАЖДОЙ
                                    # новой закрытой свече — это и есть
                                    # «новый пересчёт со своей формой».
                                    # _keep_anchor оставлен только как флаг
                                    # для логирования выхода за коридор.
                                    if not _in_corridor:
                                        logger.info(
                                            "anchor: цена %.2f вне коридора "
                                            "(age=%.1fч) — пересчёт", last_price, _age_h)
                                    else:
                                        logger.debug(
                                            "anchor: цена в коридоре (age=%.1fч), "
                                            "но свеча новая — обновляем", _age_h)
                                except Exception as _ke:
                                    logger.debug("anchor keep check: %s", _ke)

                        # ── ПРОВЕРКА УСТАРЕВШЕГО ANCHOR (09.12.2026) ──
                        # БАГ: если свеча ПЕРЕЗАПИСАЛАСЬ (например после
                        # очистки дублей ohlcv), timestamp тот же, но
                        # цена ДРУГАЯ. Логика «та же свеча — не меняем»
                        # держала старый anchor → график и коридор
                        # показывали разные цены ($411 разницы).
                        #
                        # Теперь: если цена изменилась >0.1% — anchor
                        # ОБНОВЛЯЕМ, даже при том же timestamp.
                        _same_candle = bool(_prev_ts and str(_prev_ts) == _cur_ts)
                        _price_stale = False
                        if _same_candle:
                            _pa_chk = _prev_anchor.get("price")
                            if _pa_chk:
                                _diff = abs(float(last_price) - float(_pa_chk))
                                if _diff / max(float(_pa_chk), 1e-9) > 0.001:
                                    _price_stale = True
                                    logger.info(
                                        "anchor устарел: свеча та же, но цена "
                                        "%.2f → %.2f (%.2f%%) — обновляю",
                                        float(_pa_chk), float(last_price),
                                        _diff / float(_pa_chk) * 100)

                        # ── УСТАРЕВШИЙ ANCHOR → ОБНОВЛЯЕМ ПРИНУДИТЕЛЬНО ──
                        # Если цена свечи изменилась (перезапись/очистка
                        # дублей), держать старый anchor НЕЛЬЗЯ: график
                        # и коридор покажут разные цены.
                        if _price_stale:
                            _dsa.set(f"anchor_{symbol}_{timeframe}", {
                                "last_df_ts": _cur_ts,
                                "price": float(last_price),
                                "date": str(last_date),
                                "at": int(time.time()),
                            }, autosave=False)
                            logger.info("anchor принудительно обновлён: %.2f @ %s",
                                        float(last_price), _cur_ts)
                            _keep_anchor = False
                            _same_candle = False

                        if _same_candle and not _price_stale:
                            # та же свеча и цена не изменилась — не трогаем
                            _pa = _prev_anchor.get("price")
                            if _pa:
                                last_price = float(_pa)
                            _pd = _prev_anchor.get("date")
                            if _pd:
                                try:
                                    last_date = pd.Timestamp(_pd)
                                except Exception:
                                    pass
                        elif _keep_anchor:
                            # ── ЦЕНА В КОРИДОРЕ: anchor НЕ двигаем ──
                            # Новую свечу НЕ фиксируем — ромб и коридор
                            # остаются на прежнем месте до пересчёта
                            # по реальной причине (выход за коридор
                            # или истечение горизонта).
                            _pa = _prev_anchor.get("price")
                            if _pa:
                                last_price = float(_pa)
                            _pd = _prev_anchor.get("date")
                            if _pd:
                                try:
                                    last_date = pd.Timestamp(_pd)
                                except Exception:
                                    pass
                            logger.debug(
                                "anchor удержан (цена в коридоре, age=%.1fч)",
                                _age_h if '_age_h' in dir() else -1)
                        else:
                            # новая свеча ВНЕ горизонта — фиксируем привязку
                            _dsa.set(f"anchor_{symbol}_{timeframe}", {
                                "last_df_ts": _cur_ts,
                                "price": float(last_price),
                                "date": str(last_date),
                                "at": int(time.time()),
                            }, autosave=False)
                    except Exception as _an_e:
                        logger.debug("anchor persist: %s", _an_e)
                    # ── СТАТИЧНЫЙ ЯКОРЬ (08.12.2026, восстановлено) ──
                    # last_price = close последней ЗАКРЫТОЙ свечи.
                    # live-цена НЕ подменяет якорь — иначе ромб и линия
                    # «ползут» с каждым тиком без выхода за границы.
                    # (live override был ошибочен и возвращён.)
                    # ── АКТУАЛИЗАЦИЯ ПО LIVE-ЦЕНЕ ОТКЛЮЧЕНА (08.12.2026) ──
                    # Статичный якорь: close закрытой свечи. live-цена НЕ
                    # подменяет данные df и не сдвигает якорь.
                    # Пересчёт за выход цены за коридор сохраняется отдельно.
                    # (Если нужно — live-цена используется только для кружка
                    # «Цена (сейчас)», но НЕ для якоря прогноза.)

                    individual_forecasts: Dict[str, np.ndarray] = {}
                    for name, model in self.models.items():
                        try:
                            if name == 'lightgbm':
                                pred = model.predict(df, horizon, symbol=symbol)
                            elif name == 'residual_net':
                                pred = model.predict(df, horizon, symbol=symbol)
                            else:
                                pred = model.predict(df, horizon)
                            if pred is not None and len(pred) == horizon:
                                individual_forecasts[name] = pred
                        except Exception as e:
                            logger.warning(f"Model {name} prediction error: {e}", exc_info=True)
                            # Фиксируем попытку, чтобы модель не «пропадала» из аналитики.
                            try:
                                from core.usage import record_model_tokens
                                record_model_tokens(name, 1)
                            except Exception:
                                pass

                    if not individual_forecasts:
                        fallback = StatisticalModel().predict(df, horizon)
                        individual_forecasts['statistical'] = fallback

                    # ── По-модельный учёт: предсказание каждой точки горизонта ──
                    # Каждая точка пишется со своим target_at: опыт накапливается
                    # каждый час (а не раз в 6 часов), BMA обновляется чаще.
                    try:
                        from core.usage import record_model_prediction, record_model_tokens
                        tf_seconds = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                                      '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
                        anchor = float(df['close'].iloc[-1])
                        base_ts = int(last_date.timestamp())
                        for m_name, m_pred in individual_forecasts.items():
                            try:
                                arr = np.asarray(m_pred, dtype=float)
                                # Отдельная точка на каждый шаг горизонта.
                                for step, ret in enumerate(arr, start=1):
                                    target_at = base_ts + step * tf_seconds
                                    # БАГ (исправлено): горизонт был
                                    # захардкожен в 1. Из-за этого ВСЕ
                                    # прогнозы в БД имели horizon=1,
                                    # и график схлопывался в одну
                                    # точку — «примитивный» вид.
                                    # Теперь пишем реальный шаг.
                                    record_model_prediction(
                                        m_name, symbol, timeframe, int(step),
                                        float(ret), anchor, target_at,
                                    )
                                record_model_tokens(m_name, self._model_token_cost(m_name, df, horizon))
                            except Exception:
                                continue
                    except Exception as exc:
                        logger.debug("model prediction accounting: %s", exc)

                    weights = self.symbol_weights.get(symbol, self.weights).copy()
                    # ── КВОРУМ: байесовская оптимизация весов ──────────
                    # Заменяем статические веса на рассчитанные
                    # GRETAHybridOptimizer'ом по реальной истории.
                    # Работает только для моделей, у которых есть
                    # достаточно проверок (QUORUM_MIN_SAMPLES).
                    try:
                        _qw = self.bayesian_quorum_weights(symbol)
                        if _qw:
                            for _nm, _wv in _qw.items():
                                if _nm in weights:
                                    weights[_nm] = _wv
                            _tot = sum(weights.values()) or 1.0
                            for _nm in list(weights):
                                weights[_nm] /= _tot
                            logger.debug("Кворум %s применён: %s", symbol,
                                         {k: round(v, 3) for k, v in weights.items()})
                    except Exception as _qe:
                        logger.debug("quorum apply: %s", _qe)

                    bma_weights = self.bma.get_weights()
                    for name in weights:
                        if name in bma_weights:
                            weights[name] = bma_weights[name] * 0.7 + weights[name] * 0.3

                    # ФИКС №3 (v24.12): динамический множитель по накопленному
                    # hit-rate — с течением времени модель с устойчиво высоким
                    # процентом верных направлений получает больший вес.
                    for name in list(weights):
                        mstats = self._model_stats.get(name)
                        if mstats and mstats.get("hits"):
                            hr = sum(mstats["hits"]) / len(mstats["hits"])
                            # плавный множитель: hr=0.5 → 1.0; 0.6 → 1.1; 0.4 → 0.9
                            weights[name] *= (0.5 + hr)
                    if any(w != w for w in weights.values()):  # NaN-защита
                        weights = self.symbol_weights.get(symbol, self.weights).copy()

                    # ФИКС v24.25 «борьба за трон»: отключённая модель НЕ
                    # обнуляется полностью, а получает теневой вес — она
                    # продолжает участвовать в ансамбле и доказывать право
                    # вернуть трон. Лидер (hit-rate выше порога) получает премию.
                    disabled_now = [
                        n for n in weights
                        if n in self._disabled_models and n in individual_forecasts
                    ]
                    if disabled_now and len(disabled_now) < len(individual_forecasts):
                        for n in disabled_now:
                            weights[n] = self.MODEL_PROBE_WEIGHT
                        logger.debug("Оркестратор: модели %s в теневом режиме (вес %.2f)",
                                     disabled_now, self.MODEL_PROBE_WEIGHT)

                    # ── МАТЕМАТИЧЕСКИЙ РЕГУЛЯТОР ВЕСОВ ──────────
                    # Многофазная оптимизация (9 дисциплин): Beta-апостериор,
                    # графы, TDA, автоматы, энтропия, Ляпунов, квантовый
                    # коллапс. Заменяет простые эвристики ×1.35/×0.6.
                    try:
                        from core.weight_opt import optimal_weights
                        _models_in = []
                        for _n in individual_forecasts:
                            _st = self._model_stats.get(_n) or {}
                            _h = _st.get("hits") or []
                            _r = _st.get("recent") or _h[-60:]
                            _accs = _st.get("accuracies") or []
                            _errs = _st.get("errors") or []
                            _models_in.append({
                                "name": _n,
                                "hits": int(sum(_h)) if _h else 0,
                                "n": len(_h),
                                "recent": [int(bool(x)) for x in _r],
                                # ОРИЕНТИР: точность совпадения с ценой
                                "accuracy_sum": float(sum(_accs)) if _accs else None,
                                "avg_err": (sum(_errs) / len(_errs)) if _errs else None,
                            })
                        _opt = optimal_weights(_models_in, prev_weights=weights)
                        _w = _opt.get("weights") or {}
                        if _w and any(_w.values()):
                            for _n in individual_forecasts:
                                if _n in _w:
                                    weights[_n] = _w[_n]
                            logger.debug("weight_opt: %s точность=%.1f%% энтропия=%.2f",
                                         {k: round(v, 3) for k, v in _w.items()},
                                         _opt.get("expected_accuracy", 0) * 100,
                                         _opt.get("entropy", 0))
                    except Exception as _wex:
                        logger.debug("weight_opt: %s", _wex)
                        # fallback — прежние эвристики
                        for n in list(weights):
                            _st = self._model_stats.get(n) or {}
                            _h = _st.get("hits") or []
                            if len(_h) >= 8:
                                _hr = sum(_h) / len(_h)
                                if _hr >= self.MODEL_LEADER_BONUS:
                                    weights[n] *= 1.35
                                elif _hr < self.MODEL_DISABLE_HIT_RATE:
                                    weights[n] *= 0.6

                    total = sum(weights.get(n, 0) for n in individual_forecasts)
                    if total > 0:
                        for n in individual_forecasts:
                            weights[n] = weights.get(n, 0) / total

                    ensemble_returns = np.zeros(horizon)
                    for name, pred in individual_forecasts.items():
                        ensemble_returns += weights.get(name, 0) * pred

                    # ОБУЧЕНИЕ ОРКЕСТРАТОРА: сохраняем обучающий пример
                    # (прогнозы базовых моделей + контекст). Факт появится позже.
                    try:
                        from core.orchestrator_model import record_sample
                        _tf_secs = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                                    '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
                        _preds = {n: float(np.sum(p)) for n, p in individual_forecasts.items()}
                        _vol = float(np.std(np.log(df['close'] / df['close'].shift(1)).dropna().tail(24)))
                        _arena_c = 0.5
                        try:
                            from core.arena import get_orchestrator_context
                            _arena_c = float((get_orchestrator_context(symbol) or {}).get("confidence", 0.5))
                        except Exception:
                            pass
                        # ФИКС v25.15: реальные sentiment и breakout_prob.
                        # Раньше здесь стояли заглушки 0.0 и 0.5 — ОДИНАКОВЫЕ
                        # для всех 229 обучающих примеров. Из-за этого
                        # Ridge-стекер получал нулевую дисперсию по этим
                        # признакам и обнулял их веса: оркестратор не видел
                        # ни новостной фон, ни готовность к пробою, хотя
                        # доступ к данным у него неограничен.
                        _sent = 0.0
                        try:
                            from services.news_service import get_news_service
                            _ns = get_news_service()
                            _series = _ns.get_sentiment_series(
                                max_articles=40, ticker=symbol) or {}
                            _scs = _series.get("scores") or []
                            if _scs:
                                _sent = float(sum(float(x) for x in _scs[-10:])
                                              / max(1, len(_scs[-10:])))
                        except Exception as _se:
                            logger.debug("orchestrator sentiment: %s", _se)

                        # ── breakout_prob: РЕАЛЬНАЯ ВЕРОЯТНОСТЬ ────
                        # БАГ (найдено 06.12.2026): код искал ключи
                        # "probability" и "p_breakout", которых в
                        # breakout_{symbol} НЕТ. Реальный ключ —
                        # "prob_up" (вероятность движения вверх).
                        # Из-за этого ВСЕ 526 обучающих примеров
                        # содержали breakout_prob = 0.5 (константа),
                        # Ridge-стекер обнулял вес признака —
                        # оркестратор не видел готовность к пробою.
                        #
                        # Теперь: берём prob_up, а если его нет —
                        # восстанавливаем из prob_up_ml / up_score.
                        _bo_prob = 0.5
                        try:
                            from core.data_store import get_data_store as _gds
                            _bk = _gds().get(f"breakout_{symbol}")
                            if isinstance(_bk, dict):
                                for _k in ("prob_up", "probability",
                                           "p_breakout", "prob_up_ml",
                                           "up_score"):
                                    _v = _bk.get(_k)
                                    if _v is not None:
                                        try:
                                            _fv = float(_v)
                                        except Exception:
                                            continue
                                        if 0.0 <= _fv <= 1.0:
                                            _bo_prob = _fv
                                            break
                            if _bo_prob == 0.5:
                                logger.debug(
                                    "orchestrator breakout: prob_up "
                                    "не найден для %s (ключи: %s)",
                                    symbol,
                                    list((_bk or {}).keys())[:8])
                        except Exception as _be:
                            logger.debug("orchestrator breakout: %s", _be)

                        # ── MTF-КОНТЕКСТ ДЛЯ ОРКЕСТРАТОРА ────────
                        # Передаём лучший сигнал мультимасштаба,
                        # чтобы стэкер учился взвешивать масштабы.
                        _mtf_scale = ""
                        _mtf_kind = ""
                        _mtf_prog = 0.0
                        try:
                            from core.breakout_mtf import analyze_all, best_signal
                            from services.market_service import get_market_service as _gms2
                            _mdf = df if df is not None else None
                            _mpx = float(last_date_price) if "last_date_price" in dir() else 0.0
                            if _mdf is not None and len(_mdf) > 20:
                                if _mpx <= 0:
                                    _mpx = float(_mdf["close"].iloc[-1])
                                _msigs = analyze_all(
                                    _mdf, _mpx,
                                    model_confidence=0.5)
                                _mb = best_signal(_msigs)
                                if _mb:
                                    _mtf_scale = str(_mb["scale"])
                                    _mtf_kind = str(_mb["signal_kind"])
                                    _mtf_prog = float(_mb["progress_pct"]) / 100.0
                        except Exception as _mte:
                            logger.debug("mtf for orchestrator: %s", _mte)

                        record_sample(symbol, timeframe, _preds,
                                      sentiment=_sent, breakout_prob=_bo_prob,
                                      arena_conf=_arena_c, volatility=_vol,
                                      target_at=int(last_date.timestamp()) + horizon * _tf_secs,
                                      mtf_scale=_mtf_scale, mtf_kind=_mtf_kind,
                                      mtf_progress=_mtf_prog)
                    except Exception as _ose:
                        logger.debug("orchestrator sample: %s", _ose)

                    # ── ФИКС v24.13/24.14: breakout учитывает РЕАЛЬНЫЕ p_up и
                    # сентимент ансамбля, а не заглушку 0.5. Сначала считаем
                    # предварительную вероятность направления из ансамбля.
                    breakout_signal = None
                    try:
                        ens_sum = float(np.sum(ensemble_returns))
                        p_up_est = 0.5 + 0.5 * float(np.tanh(ens_sum * 20.0))
                        avg_sent_est = 0.0
                        try:
                            if use_sentiment and FORECAST_USE_SENTIMENT:
                                avg_sent_est = float(self._get_sentiment_for_symbol(symbol) or 0.0)
                        except Exception:
                            avg_sent_est = 0.0
                        _struct = None
                        try:
                            import core.market_structure as _ms
                            _struct = _ms.market_structure(df, symbol)
                        except Exception:
                            _struct = None
                        import core.breakout_predictor as _bp
                        # ФИКС v24.32: кэшированный breakout (без повторных
                        # токенов, если пересчёт был <5 мин назад).
                        breakout_signal = _bp.get_cached_breakout(
                            symbol, df, p_up=p_up_est,
                            avg_sent=avg_sent_est, structure=_struct
                        )
                        self._last_breakout = breakout_signal
                        # ФИКС v24.43: ОРКЕСТРАТОР принимает решение о показе пробоя.
                        try:
                            self._last_breakout_decision = self.evaluate_breakout_decision(
                                symbol, breakout_signal)
                        except Exception as _de:
                            logger.debug("breakout decision call: %s", _de)
                        # ФИКС v24.34: ОРКЕСТРАТОР-СПРУТ — собираем контекст
                        # всех подсистем (метрики, король, аутсайдеры) и
                        # используем уверенность для силы коррекции.
                        _spider_conf = 0.5
                        try:
                            from core.arena import get_orchestrator_context
                            _ctx = get_orchestrator_context(symbol)
                            _spider_conf = float(_ctx.get("confidence", 0.5))
                            self._last_arena_context = _ctx
                        except Exception as _se:
                            logger.debug("orchestrator arena context: %s", _se)
                        if breakout_signal and breakout_signal.get("ok"):
                            bprob = float(breakout_signal.get("prob_up", 0.5))
                            # ФИКС v24.42: учитываем пробой, если это сжатие
                            # ИЛИ подтверждённый уровень, и сигнал значим
                            # (а не только при |prob-0.5|>0.06).
                            _conf = abs(bprob - 0.5)
                            _flat = bool(breakout_signal.get("is_flat"))
                            _lvl = bool(breakout_signal.get("breakout_level"))
                            _signif = bool(breakout_signal.get("significant", True))
                            # ФИКС: применяем пробой, только если он БЛИЗОК
                            # (breakout_imminent). Далёкий прогноз (10+ свечей)
                            # не должен влиять на линию и рисовать предупреждение.
                            _imminent = bool((breakout_signal or {}).get("breakout_imminent", True))
                            _apply = (_flat or _lvl) and (_conf > 0.03 or _signif or _lvl) and _imminent
                            if _apply:
                                direction = 1.0 if bprob > 0.5 else -1.0
                                # вес: база от уверенности + бонус за сжатие/критичность
                                _base_w = min(0.40, max(0.10, _conf * 1.8))
                                _comp = float(breakout_signal.get("compression", 0) or 0)
                                _crit = float(breakout_signal.get("criticality", 0) or 0)
                                _base_w += 0.08 * _comp + 0.05 * _crit
                                if _lvl:
                                    _base_w += 0.10  # подтверждённый пробой уровня
                                brk_weight = min(0.45, _base_w)
                                # «спрут»: при слабой арене — мягче
                                brk_weight *= (0.6 + 0.8 * _spider_conf)
                                mv = float(breakout_signal.get("move_pct", 0.0)) / 100.0
                                if mv <= 0:
                                    # если магнитуда не задана — берём ATR-прокси
                                    mv = max(0.002, _conf * 0.05)
                                # ФИКС: move_pct — это АМПЛИТУДА волатильности, а не
                                # направленный прогноз. Раньше 4.43% превращались в
                                # сдвиг ~2.3% за 6ч («обрыв» линии). Ограничиваем
                                # вклад пробоя долей σ горизонта.
                                try:
                                    _lr_b = np.log(df['close'] / df['close'].shift(1)).dropna()
                                    _sig_b = float(_lr_b.tail(168).std()) or 1e-4
                                except Exception:
                                    _sig_b = 0.01
                                _mv_cap = min(mv, 1.5 * _sig_b * np.sqrt(horizon))
                                if _mv_cap < mv:
                                    logger.info(
                                        "Оркестратор: амплитуда пробоя ограничена "
                                        "%.2f%% -> %.2f%% (σ=%.4f)",
                                        mv * 100, _mv_cap * 100, _sig_b)
                                mv = max(0.0, _mv_cap)
                                # ФИКС БАГА: сдвиг от пробоя добавляем ТОЛЬКО
                                # начиная с момента пробоя (expected_time), а не
                                # на весь горизонт сразу. До пробоя линия идёт
                                # микроколебаниями, после — резко отклоняется.
                                step = direction * (mv / max(1, horizon))
                                # ФИКС: expected_time отсчитывается от predicted_at
                                # (момент генерации), а last_date — начало последней
                                # ЗАКРЫТОЙ свечи. Разница ~1 ТФ давала лишний шаг.
                                # Считаем от predicted_at, чтобы шаги совпадали.
                                _expected = float(breakout_signal.get("expected_time") or 0)
                                _pred_ts = float(breakout_signal.get("predicted_at") or 0)
                                _now_ts = _pred_ts if _pred_ts > 0 else (
                                    float(last_date.timestamp()) if hasattr(last_date, "timestamp") else 0.0)
                                _tf_s = {'1m':60,'5m':300,'15m':900,'30m':1800,
                                         '1h':3600,'4h':14400,'1d':86400}.get(timeframe, 3600)
                                if _expected > 0 and _now_ts > 0 and _expected > _now_ts:
                                    # индекс первого шага после времени пробоя
                                    _lead = int(round((_expected - _now_ts) / _tf_s))
                                    _lead = max(0, min(horizon, _lead))
                                else:
                                    _lead = 0   # время пробоя неизвестно/прошло
                                # ФИКС: вместо резкого «лома» (mask 0/1) —
                                # ПЛАВНОЕ нарастание вклада пробоя от _lead.
                                # До пробоя — микроколебания (вклад 0),
                                # в момент пробоя — 50%, затем 100%.
                                # Так линия не разрывается, а ускоряется
                                # в сторону пробоя — визуально честнее.
                                _mask = np.zeros(horizon)
                                if _lead < horizon:
                                    _n = horizon - _lead
                                    # ramp: 0.5, 0.75, 1.0, 1.0...
                                    for _j in range(_n):
                                        _mask[_lead + _j] = min(1.0, 0.5 + 0.5 * (_j / max(1, _n - 1)))
                                # ФИКС v24.73: пробой — самостоятельная модель.
                                # Его вклад — brk_weight * step * _mask (по шагам).
                                _breakout_contrib = brk_weight * step * _mask
                                ensemble_returns = ensemble_returns + _breakout_contrib
                                # Пишем предсказания пробоя в БД для карточки.
                                try:
                                    from core.usage import record_model_prediction as _rmp_brk
                                    _brk_anchor = float(df['close'].iloc[-1])
                                    _brk_base = int(last_date.timestamp())
                                    for _s, _rv in enumerate(_breakout_contrib, start=1):
                                        _rr = float(_rv)
                                        if abs(_rr) <= 0.5:
                                            _rmp_brk(
                                                'breakout', symbol, timeframe, 1,
                                                _rr, _brk_anchor, _brk_base + _s * _tf_s,
                                            )
                                except Exception as _brke:
                                    logger.debug("breakout record: %s", _brke)
                                logger.info(
                                    "Оркестратор: пробой %s начнётся через %.1f ч "
                                    "(шаг %d из %d), вес %.2f",
                                    "up" if direction > 0 else "down",
                                    (_lead * _tf_s) / 3600.0, _lead, horizon, brk_weight)
                                logger.info(
                                    "Оркестратор: ПРОБОЙ учтён %s (p=%.2f, flat=%s, lvl=%s, "
                                    "comp=%.1f, crit=%.2f, w=%.2f)",
                                    "up" if direction > 0 else "down", bprob,
                                    _flat, _lvl, _comp, _crit, brk_weight)
                    except Exception as exc:
                        logger.debug("breakout->ensemble adjust: %s", exc)

                    # ОБУЧЕННЫЙ ОРКЕСТРАТОР (стекер): если модель обучена,
                    # применяем её поверх ансамбля (учитывает контекст).
                    try:
                        from core.orchestrator_model import predict_stacked
                        _tf_secs2 = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                                     '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
                        # ── ПРИЗНАКИ ДЛЯ СТЕКЕРА — КАК ПРИ ОБУЧЕНИИ ──
                        # БАГ (найдено 06.12.2026): при применении
                        # стекера подавались ДРУГИЕ значения, чем
                        # при обучении:
                        #   • sentiment = 0.0 ВСЕГДА, хотя модель
                        #     обучалась на реальном сентименте
                        #     (корреляция r=-0.18, признак значим);
                        #   • arena_conf брался через хрупкую
                        #     проверку `'_arena_c' in dir()`, которая
                        #     вне области видимости давала 0.5.
                        #
                        # Стекер «видел» искажённый вход и давал
                        # бессмысленный скейл (Ridge R²=0.936 на
                        # обучении → мусор в бою).
                        # Теперь передаём РЕАЛЬНЫЕ значения.
                        # breakout_prob для применения стекера —
                        # тот же путь, что при обучении (prob_up).
                        _bo_prob_feat = 0.5
                        try:
                            from core.data_store import get_data_store as _gdsf
                            _bkf = _gdsf().get(f"breakout_{symbol}")
                            if isinstance(_bkf, dict):
                                for _kf in ("prob_up", "probability",
                                            "p_breakout", "prob_up_ml",
                                            "up_score"):
                                    _vf = _bkf.get(_kf)
                                    if _vf is not None:
                                        try:
                                            _fvf = float(_vf)
                                        except Exception:
                                            continue
                                        if 0.0 <= _fvf <= 1.0:
                                            _bo_prob_feat = _fvf
                                            break
                        except Exception:
                            pass

                        _sent_val = 0.0
                        try:
                            # sentiment_score определяется ПОЗЖЕ в этой
                            # функции, поэтому берём напрямую из
                            # анализатора — тем же путём, каким его
                            # получает обучение (orchestrator_samples).
                            _sent_val = float(
                                self._get_sentiment_for_symbol(symbol) or 0.0)
                        except Exception as _se:
                            logger.debug("sentiment feat: %s", _se)
                            _sent_val = 0.0
                        _arena_val = 0.5
                        try:
                            _arena_val = float(_arena_c)
                        except Exception:
                            _arena_val = 0.5

                        _feats = {
                            "pred_lightgbm": float(np.sum(individual_forecasts.get("lightgbm", np.zeros(horizon)))),
                            "pred_prophet": float(np.sum(individual_forecasts.get("prophet", np.zeros(horizon)))),
                            "pred_statistical": float(np.sum(individual_forecasts.get("statistical", np.zeros(horizon)))),
                            "pred_residual_net": float(np.sum(individual_forecasts.get("residual_net", np.zeros(horizon)))),
                            "sentiment": _sent_val,
                            "breakout_prob": _bo_prob_feat,
                            "arena_conf": _arena_val,
                            "volatility": float(np.std(np.log(df['close'] / df['close'].shift(1)).dropna().tail(24))),
                        }
                        # ── MTF-КОНТЕКСТ ДЛЯ СТЕКЕРА ────────────
                        # Без этих полей стэкер получал 0 и не мог
                        # выучить, какой масштаб надёжнее. Берём
                        # ЛУЧШИЙ ранний сигнал мультитаймфрейма.
                        try:
                            from core.breakout_mtf import (
                                analyze_all as _ma, best_signal as _bs)
                            _mpx2 = float(price_for_indicator or df["close"].iloc[-1])
                            _ms2 = _ma(df, _mpx2, model_confidence=0.5)
                            _mb2 = _bs(_ms2)
                            if _mb2:
                                _sc2 = str(_mb2.get("scale") or "")
                                _kd2 = str(_mb2.get("signal_kind") or "")
                                _feats["mtf_scale_short"] = 1.0 if _sc2 == "short" else 0.0
                                _feats["mtf_scale_mid"] = 1.0 if _sc2 == "mid" else 0.0
                                _feats["mtf_scale_long"] = 1.0 if _sc2 == "long" else 0.0
                                _feats["mtf_scale_macro"] = 1.0 if _sc2 == "macro" else 0.0
                                _feats["mtf_kind_breakout"] = 1.0 if _kd2 == "breakout" else 0.0
                                _feats["mtf_kind_rebound"] = 1.0 if _kd2 == "rebound" else 0.0
                                _feats["mtf_kind_trend"] = 1.0 if _kd2 == "trend" else 0.0
                                _feats["mtf_progress"] = float(_mb2.get("progress_pct") or 0) / 100.0
                        except Exception as _mfe:
                            logger.debug("mtf feats: %s", _mfe)
                        # ══ ОРКЕСТРАТОР-АРБИТР (ЭТАП 5, 07.12.2026) ══
                        # ЗАМЕНА: вместо predict_stacked (Ridge,
                        # обучался на «факте цены» — то есть дублировал
                        # работу прогнозистов) используем АРБИТРА,
                        # который взвешивает сигналы моделей по
                        # режиму рынка, волатильности и согласию.
                        #
                        # Арбитр принимает решение о:
                        #   • базовой модели;
                        #   • форме линии (trend/corridor/wide/...);
                        #   • направлении и масштабе;
                        #   • уверенности.
                        # Его решение объяснимо, работает без обучения,
                        # и НЕ пытается предсказать цену сам.
                        _arb = None
                        try:
                            from core.orchestrator_arbiter import decide as _arb_decide
                            # Собираем сигналы моделей
                            _model_signals = {}
                            for _mn, _mp in individual_forecasts.items():
                                try:
                                    _arr = np.asarray(_mp, dtype=float)
                                    # суммарный ход на горизонте
                                    _model_signals[_mn] = float(np.sum(_arr))
                                except Exception:
                                    pass
                            # Контекст рынка
                            # ── КОНТЕКСТ ДЛЯ АРБИТРА ──────────
                            # forecast.py знает только цену, волатильность,
                            # сентимент и горизонт. RSI/ADX/Hurst/BB —
                            # НЕ его зона (их считает digest.py, где они
                            # уже есть). Передаём None — арбитр устойчив
                            # к отсутствию (context.get(...) → None).
                            _vol_v = float(np.std(
                                np.diff(np.log(df['close'].tail(25).values))
                            )) if len(df) > 25 else 0.01
                            _mctx = {
                                "price": float(last_price),
                                "volatility": _vol_v,
                                "sentiment": float(_sent_val or 0.0),
                                "horizon": int(horizon),
                                "change_24h": float(
                                    df['close'].iloc[-1] /
                                    df['close'].iloc[-25] - 1) if len(df) > 25 else 0.0,
                                "n_models": len(_model_signals),
                                # индикаторы — заполнит digest.py
                                "regime": None,
                                "rsi": None,
                                "adx": None,
                                "hurst": None,
                                "bb_percentile": None,
                            }
                            # MTF-сигналы для арбитра пробоя
                            _mtf_for_arb = []
                            try:
                                from core.breakout_mtf import analyze_all as _ma2
                                _mtf_for_arb = _ma2(
                                    df, float(last_price),
                                    model_confidence=0.5) or []
                            except Exception:
                                pass

                            _arb = _arb_decide(_model_signals, _mtf_for_arb, _mctx)
                            _line = _arb.get("line") or {}
                            _line_dir = _line.get("direction")
                            _line_scale = float(_line.get("scale_pct") or 0.0) / 100.0

                            if _line_dir and _line_dir != "neutral" and abs(_line_scale) > 1e-6:
                                # ── ЗАЩИТА ОТ ВЗРЫВА (08.12.2026, 3-й фикс) ──
                                # БАГ: `scale_pct * horizon` завышал масштаб в
                                # horizon раз (scale_pct уже суммарный), а clip
                                # до 5.0 допускал ×5 ансамбля → -163844%.
                                #
                                # Теперь арбитр УТОЧНЯЕТ направление и мягко
                                # подстраивает амплитуду в узком коридоре:
                                #   scale ∈ [0.5, 1.5]  (максимум ±50%)
                                # Знак меняется ТОЛЬКО при направлении up/down
                                # (не при neutral), и НЕ инвертируем при конфликте.
                                _ens_sum = float(np.sum(ensemble_returns)) or 1e-9
                                _ens_mag = abs(_ens_sum)
                                # scale_pct — суммарный % на горизонт, БЕЗ ×horizon
                                _needed_mag = abs(_line_scale)
                                # ── ЗАЩИТА ОТ ВЫБРОСОВ (08.12.2026) ──
                                # Замерено: median(orc/ens)=2.03, но mean=23,
                                # std=314 — деление на почти-ноль давало
                                # взрыв масштаба. Теперь:
                                #  • _ens_mag < 1e-6 → НЕ масштабируем;
                                #  • scale жёстко в [0.5, 2.0];
                                #  • _needed_mag ограничен разумным ходом.
                                if _ens_mag < 1e-6:
                                    _scale = 1.0
                                else:
                                    _need_cap = min(_needed_mag, 0.05)  # ≤5% хода
                                    _scale = float(np.clip(
                                        _need_cap / _ens_mag, 0.5, 2.0))
                                # Согласование знака (только не conflict/neutral)
                                _arb_sign = 1.0 if _line_dir == "up" else -1.0
                                _ens_sign = 1.0 if _ens_sum >= 0 else -1.0
                                if _arb_sign != _ens_sign:
                                    ensemble_returns = -ensemble_returns
                                    logger.info(
                                        "Арбитр: разворот ансамбля "
                                        "(направление=%s, было %+.6f)",
                                        _line_dir, -_ens_sum)
                                # ПРИМЕНЯЕМ масштаб с жёсткой страховкой:
                                # ── АДАПТИВНЫЙ КОЭФФИЦИЕНТ (08.12.2026) ──
                                # Замерено: orchestrator MAE 0.00871 vs
                                # ensemble 0.00722 (+20% хуже). Арбитр
                                # разворачивает знак в 40% случаев —
                                # это и есть основной источник ухудшения.
                                # Пока истории пользы нет — применяем
                                # мягко (gain≈0.3), потом адаптивно.
                                _arb_gain = self._correction_gain("arbiter")
                                _scale_eff = 1.0 + (_scale - 1.0) * _arb_gain
                                ensemble_returns = ensemble_returns * _scale_eff
                                # страховка от выбросов арбитра:
                                # сумма НЕ дальше 3σ√h
                                try:
                                    _lr_safe = np.log(
                                        df['close'] / df['close'].shift(1)).dropna()
                                    _s_safe = float(_lr_safe.tail(168).std()) or 1e-4
                                    _cap = min(3.0 * _s_safe * np.sqrt(horizon), 0.10)
                                    _s_sum = float(np.sum(ensemble_returns))
                                    if abs(_s_sum) > _cap:
                                        ensemble_returns = ensemble_returns * (_cap / abs(_s_sum))
                                except Exception:
                                    pass
                                logger.info(
                                    "Арбитр: линия %s %.2f%%, база=%s, "
                                    "форма=%s, конф=%s (scale=%.2f)",
                                    _line_dir, float(_line.get("scale_pct") or 0),
                                    _line.get("base_model"),
                                    _line.get("shape"),
                                    _line.get("consensus"), _scale)

                            # Сохраняем решение в DataStore для дайджеста
                            try:
                                from core.data_store import get_data_store as _gds2
                                _gds2().set(
                                    f"arbiter_decision_{symbol}",
                                    {"line": _line,
                                     "breakout": _arb.get("breakout"),
                                     "digest": _arb.get("digest"),
                                     "ts": int(time.time())},
                                    autosave=False)
                            except Exception:
                                pass

                            # Сохраняем решение в БД для проверки фактом
                            try:
                                from core.orchestrator_arbiter import save_decision
                                save_decision(
                                    symbol, _arb,
                                    anchor_price=float(last_price),
                                    horizon=int(horizon),
                                    timeframe=timeframe)
                            except Exception as _sde:
                                logger.debug("save arbiter decision: %s", _sde)
                        except Exception as _arbe:
                            logger.debug("arbiter: %s", _arbe)
                    except Exception as _oae:
                        logger.debug("stacker apply: %s", _oae)

                    # ── АДАПТИВНЫЕ КОРРЕКЦИИ (08.12.2026) ──────
                    # Замерено: orchestrator MAE 0.00871 vs ensemble
                    # 0.00722 (+20% хуже). Все коррекции (bias,
                    # residual, арбитр, форма) применялись безусловно
                    # и портили ансамбль. Теперь каждая масштабируется
                    # коэффициентом пользы (0..1), стартует с 0.30.
                    _bias_gain = self._correction_gain("bias")
                    bias = self._get_bias_correction()
                    ensemble_returns -= bias * 0.5 * _bias_gain

                    if len(self._residuals_history) > 10:
                        _res_gain = self._correction_gain("residual")
                        avg_residual = np.mean(self._residuals_history[-50:])
                        ensemble_returns += avg_residual * 0.3 * _res_gain

                    # «Ансамбль» — коллективное мнение моделей ДО внешних коррекций
                    # (сентимент/макро/калман). Это и есть финальный сигнал оркестратора:
                    # пост-обработка знак не меняет, чтобы direction-hit не деградировал.
                    raw_ensemble_returns = np.asarray(ensemble_returns, dtype=float).copy()

                    # Внешние коррекции вычисляем только для аналитики/логирования,
                    # но НЕ применяем к median-прогнозу (иначе знак инвертируется
                    # и точность оркестратора падает ниже ансамбля).
                    regime = self.regime_detector.detect(df)

                    sentiment_score = 0.0
                    if use_sentiment and FORECAST_USE_SENTIMENT:
                        sentiment_score = self._get_sentiment_for_symbol(symbol)

                    # ── СЕНТИМЕНТ-КОРРЕКЦИЯ (08.12.2026) ─────────────
                    # ПРОВЕРЕНО В ПЕСОЧНИЦЕ на реальных данных:
                    #   BTC: 48.1% → 54.2% (+6.1 пп направления)
                    #   XAU: 46.7% → 50.8% (+4.2 пп)
                    #   Walk-forward: улучшение растёт со временем.
                    # Вес base=0.002, масштабируется адаптивным
                    # коэффициентом (доля улучшений → 0.6..1.5).
                    # Это НЕ ломает знак: коррекция мала (±0.2% при
                    # sentiment=±1) по сравнению с ходом ансамбля.

                    # ФИКС v24.73: сентимент — контекстная модель.
                    # Пишем его "прогноз" как малый вклад на весь горизонт:
                    # доля шага = sentiment_score * 0.1% (консервативно).
                    # Это даёт сентименту собственную карточку самопроверки.
                    try:
                        from core.usage import record_model_prediction as _rmp_sent
                        _s_anchor = float(df['close'].iloc[-1])
                        _s_base = int(last_date.timestamp())
                        _s_tfs = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                                  '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
                        _s_step = float(sentiment_score or 0.0) * 0.001  # ±0.1% на шаг
                        for _s in range(1, horizon + 1):
                            _rmp_sent(
                                'sentiment', symbol, timeframe, int(_s),
                                _s_step, _s_anchor, _s_base + _s * _s_tfs,
                            )
                    except Exception as _sent_e:
                        logger.debug("sentiment record: %s", _sent_e)

                    macro_score = 0.0
                    if use_macro and FORECAST_USE_MACRO:
                        macro_score = self._get_macro_score(symbol)

                    # ФИКС v24.12: median = чистый ансамбль (без пост-обработки знака).
                    ensemble_returns = raw_ensemble_returns.copy()

                    # ── СЕНТИМЕНТ-КОРРЕКЦИЯ (08.12.2026) ─────────────
                    # Проверено в песочнице: +4-6 пп направления, MAE −1..−4%.
                    # Каждый шаг получает малый вклад от новостного фона.
                    try:
                        if abs(float(sentiment_score or 0.0)) > 0.01:
                            _s_gain = self._correction_gain("sentiment")
                            _s_base = 0.002
                            # шаг = base * gain (sentiment ±1 → ±0.2%)
                            # делим на sqrt(horizon) — влияние убывает
                            _s_step = float(sentiment_score) * _s_base * _s_gain
                            ensemble_returns = ensemble_returns + _s_step
                            logger.debug(
                                "sentiment correction: s=%.3f gain=%.2f "
                                "step=%+.5f%%", sentiment_score, _s_gain,
                                _s_step * 100)
                    except Exception as _sc_e:
                        logger.debug("sentiment correction: %s", _sc_e)

                    # ФИКС v24.63: ФИЗИЧЕСКИЙ ПРЕДЕЛ прогноза.
                    # За горизонт цена не может уйти больше ~3σ*√horizon.
                    # Раньше XAU давал -19% за 6ч при реальной σ(6ч)=0.66%.
                    try:
                        _lr = np.log(df['close'] / df['close'].shift(1)).dropna()
                        _sigma = float(_lr.tail(168).std()) or 1e-4
                        _max_total = min(3.0 * _sigma * np.sqrt(horizon), 0.10)
                        _sum_ens = float(np.sum(ensemble_returns))
                        if abs(_sum_ens) > _max_total and _max_total > 0:
                            _k = _max_total / abs(_sum_ens)
                            ensemble_returns = ensemble_returns * _k
                            logger.info(
                                "Оркестратор: прогноз ограничен физическим пределом "
                                "(%.2f%% -> %.2f%%, σ=%.4f)",
                                _sum_ens * 100, float(np.sum(ensemble_returns)) * 100, _sigma)
                    except Exception as _ce:
                        logger.debug("ensemble cap: %s", _ce)

                    # Защита от нечисловых значений.
                    if not np.all(np.isfinite(ensemble_returns)):
                        logger.warning(
                            "Обнаружены нечисловые доходности ансамбля — "
                            "применяю статистический fallback"
                        )
                        fallback = StatisticalModel().predict(df, horizon)
                        if fallback is None or not np.all(np.isfinite(fallback)):
                            fallback = np.zeros(horizon)
                        ensemble_returns = np.asarray(fallback, dtype=float)

                    # ФИКС v24.64: ОТДЕЛЬНАЯ МОДЕЛЬ КРАТКОСРОЧНЫХ КОЛЕБАНИЙ.
                    # Ансамбль даёт ТРЕНД (часто константа на шаг -> прямая).
                    # MicroMotion разбивает тренд на микро-колебания: OU-возврат,
                    # часовая сезонность, затухающий импульс, волатильностная
                    # кластеризация. Сумма сохраняется, форма становится живой.
                    try:
                        from core.micro_motion_model import MicroMotionModel, extract_features
                        _trend_total = float(np.sum(ensemble_returns))
                        _mm = MicroMotionModel.load(horizon=horizon)
                        _res = _mm.predict(df, horizon=horizon, trend_hint=_trend_total,
                                           symbol=symbol)
                        if _res.get("ok"):
                            # ── КРИТИЧЕСКИЙ ФИКС (06.12.2026) ─────────
                            # БАГ: строка ниже ПЕРЕЗАПИСЫВАЛА ансамбль
                            # прогнозом micro_motion:
                            #     ensemble_returns = _res["returns"]
                            #
                            # Следствия (проверено на данных):
                            #   • orchestrator писал в model_predictions
                            #     РОВНО тот же прогноз, что micro_motion
                            #     (проверка: 3 из 3 записей совпали
                            #     бит-в-бит);
                            #   • hit-rate оркестратора = 35.5%,
                            #     micro_motion = 35.3% — идентичны;
                            #   • собственный стекер оркестратора
                            #     (Ridge, R²=0.936, 522 примера) НЕ
                            #     применялся к финальному прогнозу;
                            #   • «центр принятия решений» фактически
                            #     отсутствовал — им управляла одна
                            #     из моделей.
                            #
                            # ПРАВИЛЬНО: micro_motion — ОДНА из моделей,
                            # её вклад идёт через веса ансамбля, а не
                            # заменой результата.
                            #
                            # Сохраняем «сырой» ансамбль и добавляем
                            # micro_motion как СЛАГАЕМОЕ с весом.
                            _mm_returns = np.asarray(_res["returns"], dtype=float)
                            if _mm_returns.shape == ensemble_returns.shape:
                                # ── ФОРМА-СЛОЙ С КАЛИБРОВКОЙ (08.12.2026) ──
                                # Форма micro_motion несёт ЖИВЫЕ колебания,
                                # но её амплитуда была занижена (0.8σ × 0.15
                                # = 0.12σ). Реальная волатильность часовых
                                # свечей BTC ~0.7-1.3%, а линия была 0.03%.
                                #
                                # Калибруем форму к РЕАЛЬНОЙ σ окна графика
                                # (24 свечи для 1h): std(формы) = 0.55 × σ.
                                # Форма строго sum=0 → не смещает тренд,
                                # тренд/излом остаются за ансамблем+пробоем.
                                _shape = _mm_returns - float(np.mean(_mm_returns))  # sum=0
                                try:
                                    _lr_sh = np.log(df['close'] / df['close'].shift(1)).dropna()
                                    _sig_sh = float(_lr_sh.tail(24).std()) or 1e-4
                                    _sh_std = float(np.std(_shape)) or 1e-9
                                    _target_std = 0.55 * _sig_sh
                                    # ── ТОЧНАЯ НОРМАЛИЗАЦИЯ (08.12.2026) ──
                                    # Масштабируем форму так, чтобы её std
                                    # ТОЧНО равнялся target (без clip):
                                    # amp = target / std(shape).
                                    # Форма сглажена от пилы, а финальный
                                    # физический предел страхует от взрыва.
                                    _mm_gain = self._correction_gain("micro_motion_form")
                                    _shape_amp = (_target_std / _sh_std) * _mm_gain
                                    _shape = _shape * _shape_amp
                                except Exception:
                                    _shape_amp = 1.0
                                ensemble_returns = ensemble_returns + _shape
                                logger.debug(
                                    "MM FORM amp=%.2f target=%.5f shstd=%.5f sig24=%.5f",
                                    _shape_amp,
                                    _target_std if '_target_std' in dir() else 0.0,
                                    _sh_std if '_sh_std' in dir() else 0.0,
                                    _sig_sh if '_sig_sh' in dir() else 0.0)
                            # ФИКС v24.73: micro_motion — самостоятельная модель.
                            # Пишем её предсказания в БД для карточки самопроверки.
                            # ФИКС (08.12.2026): НЕ записываем шаги
                            # micro_motion в model_predictions.
                            #
                            # ПРИЧИНА: внутри predict() сумма прогноза
                            # ПРИНУДИТЕЛЬНО приводится к trend_hint
                            # (тренду ансамбля):
                            #     means = means + (trend_hint - sum)/H
                            # То есть возвращаемые «returns» — это тренд
                            # АНСАМБЛЯ, а не собственный прогноз модели.
                            # При сверке с фактом ошибки ансамбля
                            # записывались на micro_motion (hit 39%,
                            # корреляция 0.06) — цифра не отражала
                            # качество самой модели.
                            #
                            # Теперь метрика micro_motion ведётся её
                            # собственным отчётом (report()), а в общую
                            # таблицу прогнозов она не попадает.
                            # сохраняем фичи и прогноз для онлайн-обучения по факту
                            self._last_micro = {
                                "features": _res.get("features") or {},
                                "returns": _res["returns"],
                                "ts": int(time.time()),
                                "confidence": _res.get("confidence", 0.0),
                            }
                            logger.debug("MicroMotion: conf=%.2f (%s), обновлений=%s",
                                         _res.get("confidence", 0), _res.get("reason", ""),
                                         _res.get("n_updates", 0))
                    except Exception as _oe2:
                        logger.debug("micro_motion: %s", _oe2)

                    # ── ФИНАЛЬНАЯ СТРАХОВКА (08.12.2026, 3-й фикс) ──
                    # Все коррекции уже применены (bias, residual,
                    # пробой, micro_motion форма). Ещё раз жёстко
                    # ограничиваем суммарный ход 3σ√h (не >10%),
                    # чтобы НИКАКАЯ будущая коррекция не взорвала линию.
                    try:
                        _lr_fin = np.log(df['close'] / df['close'].shift(1)).dropna()
                        _s_fin = float(_lr_fin.tail(168).std()) or 1e-4
                        _cap_fin = min(3.0 * _s_fin * np.sqrt(max(horizon,1)), 0.10)
                        _fin_sum = float(np.sum(ensemble_returns))
                        if abs(_fin_sum) > _cap_fin and _cap_fin > 0:
                            ensemble_returns = ensemble_returns * (_cap_fin / abs(_fin_sum))
                            logger.info(
                                "Финальный предел после всех коррекций: "
                                "сумма %.3f%% клипнута до %.3f%%",
                                _fin_sum * 100, float(np.sum(ensemble_returns)) * 100)
                    except Exception:
                        pass

                    # ── СТЫКОВКА ПЕРВОГО ШАГА С ANCHOR (08.12.2026) ──
                    # Первый шаг не должен «прыгать» от точки расчёта:
                    # ограничиваем его 0.15% (линия начинается рядом
                    # с anchor и плавно уходит по тренду).
                    try:
                        if len(ensemble_returns) > 0:
                            _first = float(ensemble_returns[0])
                            _max_first = 0.0015  # 0.15%
                            if abs(_first) > _max_first:
                                ensemble_returns = np.asarray(
                                    ensemble_returns, dtype=float).copy()
                                ensemble_returns[0] = (
                                    _max_first if _first > 0 else -_max_first)
                                logger.info(
                                    "Стыковка: первый шаг ограничен "
                                    "%.3f%% -> %.3f%%",
                                    _first * 100,
                                    float(ensemble_returns[0]) * 100)
                    except Exception as _st_e:
                        logger.debug("stitch: %s", _st_e)

                    cum_returns = np.cumsum(ensemble_returns)
                    predicted_prices = last_price * np.exp(cum_returns)
                    if not np.all(np.isfinite(predicted_prices)):
                        predicted_prices = last_price * np.exp(np.cumsum(
                            np.zeros(horizon)
                        ))

                    # ФИКС v24.17: учёт ансамбля и оркестратора ПО КАЖДОМУ ШАГУ
                    # горизонта (как у моделей), чтобы их опыт накапливался
                    # с той же частотой (раньше: 1 запись на прогноз -> 256
                    # проверок против 1400 у моделей).
                    try:
                        from core.usage import record_model_prediction, record_model_tokens
                        tf_secs = {'1m': 60, '5m': 300, '15m': 900, '30m': 1800,
                                   '1h': 3600, '4h': 14400, '1d': 86400}.get(timeframe, 3600)
                        _anchor = float(df['close'].iloc[-1])
                        _base_ts = int(last_date.timestamp())
                        for _step in range(1, min(horizon, len(raw_ensemble_returns)) + 1):
                            _tgt = _base_ts + _step * tf_secs
                            # Горизонт = РЕАЛЬНЫЙ шаг, а не 1 (иначе
                            # на графике все точки складывались в одну).
                            record_model_prediction(
                                'ensemble', symbol, timeframe, int(_step),
                                float(raw_ensemble_returns[_step - 1]), _anchor, _tgt,
                            )
                            record_model_prediction(
                                'orchestrator', symbol, timeframe, int(_step),
                                float(ensemble_returns[_step - 1]), _anchor, _tgt,
                            )
                    except Exception as exc:
                        logger.debug("ensemble/orchestrator accounting: %s", exc)

                    if len(self._residuals_history) > 10:
                        residuals = np.array(self._residuals_history[-BMA_WINDOW:])
                        lower, upper = TrimmedQuantileRegression.intervals(residuals, ensemble_returns, horizon)
                        lower_prices = last_price * np.exp(np.cumsum(lower))
                        upper_prices = last_price * np.exp(np.cumsum(upper))
                    else:
                        returns_hist = df['close'].pct_change().dropna()
                        vol = returns_hist.std()
                        sqrt_t = np.sqrt(np.arange(1, horizon + 1))
                        lower_prices = predicted_prices * (1 - 1.96 * vol * sqrt_t)
                        upper_prices = predicted_prices * (1 + 1.96 * vol * sqrt_t)

                    freq = safe_infer_freq(df.index)
                    forecast_index = pd.date_range(start=last_date + pd.Timedelta(freq), periods=horizon, freq=freq, tz='UTC')

                    # ── ФИКС v24.13: ограничение 95% коридора ──
                    # 1) Калибровочный множитель (ограничен сверху).
                    # 2) Максимальная/минимальная полуширина в долях цены,
                    #    динамически привязанная к ATR (волатильность).
                    try:
                        scale = float(getattr(self, "_interval_scale", 1.0))
                        if scale != 1.0:
                            center = (lower_prices + upper_prices) / 2.0
                            half = (upper_prices - lower_prices) / 2.0 * scale
                            lower_prices = center - half
                            upper_prices = center + half
                    except Exception:
                        pass

                    try:
                        # Динамический предел полуширины: ATR% * множитель,
                        # но не более FORECAST_MAX_INTERVAL_PCT и не менее MIN.
                        atr_now = 0.0
                        try:
                            hi = df["high"].astype(float)
                            lo = df["low"].astype(float)
                            cl = df["close"].astype(float)
                            tr = np.maximum(hi.diff().abs(),
                                            np.maximum((hi - lo).abs(),
                                                       (cl.shift(1) - lo).abs()))
                            atr_now = float(tr.tail(14).mean())
                        except Exception:
                            atr_now = 0.0
                        atr_pct = (atr_now / last_price) if last_price > 0 else 0.0
                        dyn_pct = min(FORECAST_MAX_INTERVAL_PCT,
                                      max(FORECAST_MIN_INTERVAL_PCT,
                                          atr_pct * FORECAST_INTERVAL_ATR_MULT))
                        max_half = last_price * dyn_pct
                        mid = (lower_prices + upper_prices) / 2.0
                        half = (upper_prices - lower_prices) / 2.0
                        # ФИКС: коридор не должен быть УЖЕ физической
                        # волатильности горизонта (1.5σ√h). Раньше остатки BMA
                        # давали ±0.15% -> коридор выглядел ниткой, а линия —
                        # «обрывом».
                        try:
                            _lr_c = np.log(df['close'] / df['close'].shift(1)).dropna()
                            _sig_c = float(_lr_c.tail(168).std()) or 1e-4
                            _min_half = last_price * 1.5 * _sig_c * np.sqrt(horizon)
                            half = np.maximum(half, _min_half)
                        except Exception:
                            pass
                        half = np.clip(half, last_price * FORECAST_MIN_INTERVAL_PCT, max_half)
                        lower_prices = mid - half
                        upper_prices = mid + half
                        logger.debug(
                            "Коридор ограничен: ATR%%=%.4f dyn_pct=%.4f max_half=%.2f",
                            atr_pct, dyn_pct, max_half)
                    except Exception as _e:
                        logger.debug("Коридор: ограничение не применено: %s", _e)

                    median_series = pd.Series(predicted_prices, index=forecast_index)
                    lower_series = pd.Series(lower_prices, index=forecast_index)
                    upper_series = pd.Series(upper_prices, index=forecast_index)

                    if median_series.empty:
                        return {
                            'status': 'error',
                            'error': 'Median forecast series is empty',
                            'symbol': symbol,
                            'timeframe': timeframe
                        }

                    var_forecast = self._load_multivariate_forecast(symbol)
                    if var_forecast and var_forecast.get('status') == 'success':
                        var_median = var_forecast.get('median')
                        if var_median is not None:
                            if isinstance(var_median, dict):
                                var_series = pd.Series(var_median)
                                var_series = var_series.reindex(forecast_index, method='ffill')
                            elif isinstance(var_median, pd.Series):
                                var_series = var_median.reindex(forecast_index, method='ffill')
                            else:
                                var_series = None

                            if var_series is not None and not var_series.empty:
                                current_var_weight = self.var_weight
                                combined_median = (1 - current_var_weight) * median_series + current_var_weight * var_series
                                spread_factor = 1 + current_var_weight * 0.5
                                combined_lower = lower_series - (lower_series - median_series) * (spread_factor - 1)
                                combined_upper = upper_series + (upper_series - median_series) * (spread_factor - 1)

                                median_series = combined_median
                                lower_series = combined_lower
                                upper_series = combined_upper
                                logger.info(f"Combined ensemble with VAR for {symbol}, weight={current_var_weight:.3f}")

                    # Запоминаем индивидуальные предсказания: по ним
                    # обновляются веса ансамбля (BMA) после факта.
                    try:
                        self._pending_model_predictions = {
                            "symbol": symbol,
                            "timeframe": timeframe,
                            "horizon": horizon,
                            "anchor": float(df['close'].iloc[-1]),
                            "anchor_ts": str(last_date),
                            "per_model": {
                                m: float(sum(float(x) for x in pred))
                                for m, pred in individual_forecasts.items()
                            },
                            "lower_at_anchor": float(lower_series.iloc[0]) if len(lower_series) else None,
                            "upper_at_anchor": float(upper_series.iloc[0]) if len(upper_series) else None,
                            "interval_scale": self._interval_scale,
                            "created_at": time.time(),
                        }
                        # ФИКС v24.23: НЕ перезаписываем pending, пока он не
                        # «созрел» для сверки (age < 30 мин). Иначе created_at
                        # сдвигался при каждом пересчёте прогноза, и сверка
                        # с фактом НИКОГДА не наступала (BMA не обучался).
                        try:
                            from core.singletons import get_data_store
                            store = get_data_store()
                            pend = store.get("bma_pending_v1") or {}
                            _existing = pend.get(symbol)
                            _keep_existing = False
                            if isinstance(_existing, dict):
                                _age = time.time() - float(_existing.get("created_at", 0) or 0)
                                if _age < 900 and _existing.get("per_model"):
                                    _keep_existing = True
                            if not _keep_existing:
                                pend[symbol] = self._pending_model_predictions
                                store.set("bma_pending_v1", pend, autosave=True)
                            else:
                                # продолжаем использовать уже ждущий сверки прогноз
                                self._pending_model_predictions = _existing
                        except Exception:
                            pass
                    except Exception:
                        self._pending_model_predictions = None

                    result = {
                        'median': median_series,
                        'lower': lower_series,
                        'upper': upper_series,
                        'symbol': symbol,
                        'timeframe': timeframe,
                        'horizon': horizon,
                        'model_weights': weights,
                        'market_regime': regime,
                        'sentiment_used': sentiment_score,
                        'sentiment_corrected': use_sentiment and abs(sentiment_score) > 0.05,
                        'macro_used': macro_score,
                        'macro_adjustment_applied': abs(macro_score) > 0.05,
                        'last_price': last_price,
                        'anchor_price': last_price,
                        'last_timestamp': last_date.isoformat(),
                        # ── ЗАФИКСИРОВАННАЯ LIVE-ТОЧКА (08.12.2026) ──
                        # Момент пересчёта + живая цена в этот момент.
                        # Рендер использует ТОЛЬКО её (не тянется за ценой).
                        'live_anchor': {
                            'ts': datetime.now(timezone.utc).isoformat(),
                            'price': float(live_price) if live_price is not None else float(last_price),
                        },
                        'expected_time': (breakout_signal or {}).get('expected_time'),
                        'first_prediction': float(median_series.iloc[0]) if len(median_series) > 0 else None,
                        'timestamp': datetime.now(timezone.utc).isoformat(),
                        'status': 'success',
                        'var_integrated': var_forecast is not None,
                        'var_weight_used': self.var_weight,
                        # ── РЕЖИМ РЫНКА и ВРЕМЯ ПРОБОЯ (v2) ──
                        'regime': (breakout_signal or {}).get('regime'),
                        'regime_label': (breakout_signal or {}).get('regime_label'),
                        'regime_confidence': (breakout_signal or {}).get('regime_confidence'),
                        'changepoint_prob': (breakout_signal or {}).get('changepoint_prob'),
                        'squeeze_score': (breakout_signal or {}).get('squeeze_norm'),
                        'candles_to_breakout': (breakout_signal or {}).get('candles_to_breakout'),
                        'time_confidence': (breakout_signal or {}).get('time_confidence'),
                        'time_method': (breakout_signal or {}).get('time_method'),
                        'breakout_imminent': (breakout_signal or {}).get('breakout_imminent'),
                    }

                    # Учёт вычислений: признаки×свечи (технический анализ)
                    # и горизонт×модели (оркестратор ансамбля).
                    # ФИКС v24.107: УБРАН ДВОЙНОЙ УЧЁТ ТОКЕНОВ.
                    #
                    # Было (дубли и двойной счёт):
                    # ФИКС v25.4: ВОЗВРАЩЁН учёт ensemble и orchestrator.
                    #
                    # v24.107 убрал двойной счёт (был и в usage_events,
                    # и в model_usage), но вместе с дублями пропал и
                    # ЕДИНСТВЕННЫЙ учёт этих двух моделей: в админке
                    # «Эффективность моделей» у Ансамбля и Оркестратора
                    # было 0 токенов, хотя они реально работают.
                    #
                    # Причина: individual_forecasts содержит только
                    # прогнозные модели (lightgbm, prophet, statistical,
                    # residual_net). Ансамбль и оркестратор собирают их
                    # результаты ПОСЛЕ, поэтому в цикл учёта не попадали.
                    #
                    # Теперь они пишут свой расход в model_usage — ровно
                    # один раз на пересчёт, без дублей в usage_events.
                    try:
                        from core.usage import record_model_tokens as _rmt
                        _rmt("ensemble", self._model_token_cost("ensemble", df, horizon))
                        _rmt("orchestrator",
                             self._model_token_cost("orchestrator", df, horizon))
                    except Exception as _exc:
                        logger.debug("ensemble/orchestrator tokens: %s", _exc)

                    self._save_forecast_to_db(symbol, timeframe, horizon, result)
                    self._save_to_cache(cache_key, result)

                    # ФИКС: индекс привязан к последней ЗАКРЫТОЙ свече, а не к
                    # длине df (которая растёт с формирующейся свечой и сдвигает
                    # точку расчёта на каждом перерасчёте).
                    current_index = self._last_closed_index(df, timeframe)
                    self._save_forecast_history(symbol, timeframe, result, current_index)

                    validator = self._get_validator()
                    if validator is not None:
                        try:
                            predictions = []
                            max_points = min(horizon, 12)
                            for i in range(max_points):
                                pred_time = median_series.index[i]
                                pred_price = median_series.iloc[i]
                                pred_lower = lower_series.iloc[i] if lower_series is not None else None
                                pred_upper = upper_series.iloc[i] if upper_series is not None else None
                                predictions.append({
                                    'timestamp': pred_time,
                                    'price': pred_price,
                                    'lower': pred_lower,
                                    'upper': pred_upper
                                })
                            validator.record_forecast(symbol, timeframe, predictions, horizon, model_name="ensemble_v24.11")
                        except Exception as e:
                            logger.warning(f"Failed to record forecast: {e}", exc_info=True)
                        try:
                            validator.update_actuals(symbol, timeframe, df)
                        except Exception as e:
                            logger.warning(f"Failed to update actuals: {e}", exc_info=True)

                    if len(df) > horizon:
                        actual_future = df['close'].shift(-horizon).dropna()
                        if len(actual_future) > 0:
                            actual_price = actual_future.iloc[-1]
                            predicted_price = predicted_prices[-1]
                            error = actual_price - predicted_price
                            self._update_bias_history(error)

                    self._check_and_expand_horizon(symbol, timeframe)

                    return result

                except Exception as e:
                    logger.error(f"Unexpected error in forecast: {e}", exc_info=True)
                    return {
                        'status': 'error',
                        'error': str(e),
                        'symbol': symbol,
                        'timeframe': timeframe,
                        'last_price': df['close'].iloc[-1] if df is not None and not df.empty else None
                    }

    def learn_from_realized_price(self, symbol: str, timeframe: str,
                                  current_price: float) -> Dict[str, float]:
        """Сверяет предсказания отдельных моделей с фактом и обновляет BMA.

        Оркестратор раньше не получал обратной связи по моделям: веса
        ансамбля не менялись. Здесь для каждой модели считается ошибка
        направления и величины, после чего BMA пересчитывает веса.
        """
        updated: Dict[str, float] = {}
        pending = getattr(self, "_pending_model_predictions", None)
        # Восстановление из DataStore (спутник-режим: память могла сброситься).
        if not pending:
            try:
                from core.singletons import get_data_store
                store = get_data_store()
                pend_map = store.get("bma_pending_v1") or {}
                pending = pend_map.get(symbol)
                if pending:
                    self._pending_model_predictions = pending
            except Exception:
                pass
        if not pending or current_price <= 0:
            return updated
        if pending.get("symbol") != symbol or pending.get("timeframe") != timeframe:
            return updated
        age = time.time() - float(pending.get("created_at", 0))
        if age < 900:  # ждём 15 минут, чтобы цена успела сдвинуться
            return updated

        anchor = float(pending.get("anchor") or 0)
        if anchor <= 0:
            return updated
        # ── СОГЛАСОВАНО (08.12.2026): realised = ЛОГ-доходность ──
        # Модели обучаются и возвращают лог-доходности
        # (sum(pred) ≈ ln(P_t/P_0)). Раньше сверка использовала
        # ПРОСТУЮ доходность (current/anchor - 1) — при больших
        # движениях систематически искажала величину (компонент
        # accuracy 70%).
        import math as _m_cons
        _ratio = float(current_price) / anchor
        realized = _m_cons.log(_ratio) if _ratio > 0 else 0.0

        with self._engine_lock:
            for model_name, predicted in (pending.get("per_model") or {}).items():
                try:
                    error = abs(float(predicted) - realized)
                    self.bma.update(model_name, error)
                    updated[model_name] = error
                    # Учёт попадания направления: модель с низким hit-rate
                    # теряет вес, с высоким — усиливается.
                    self._register_model_outcome(
                        model_name, float(predicted), realized, error
                    )
                except Exception:
                    continue

            # Калибровка ширины 95% коридора по фактическому покрытию.
            # ФИКС v24.13: если цена вышла за коридор — это признак ухудшения
            # качества прогноза: снижаем hit-rate моделей (ответственность),
            # а не только механически расширяем интервал.
            try:
                predicted_interval = pending.get("interval_width")
                anchor_low = pending.get("lower_at_anchor")
                anchor_high = pending.get("upper_at_anchor")
                if anchor is not None and anchor_low and anchor_high:
                    covered = anchor_low <= current_price <= anchor_high
                    self._update_interval_scale(covered)
                    if not covered:
                        # Регистрируем «выход за коридор» как miss для всех
                        # участвовавших моделей -> опыт корректируется.
                        self._register_interval_breach()
            except Exception:
                pass
            except Exception:
                pass

            # Обновляем и общий фильтр Калмана
            try:
                self.kalman.update(realized)
                self._residuals_history.append(realized)
                if len(self._residuals_history) > 1000:
                    self._residuals_history = self._residuals_history[-1000:]
            except Exception:
                pass
            self._pending_model_predictions = None
            # ФИКС v24.24: после сверки запускаем конкуренцию моделей
            # (краткосрочный + долгосрочный рейтинг -> новые веса BMA).
            try:
                self._competitive_reweight(symbol)
            except Exception as _ce:
                logger.debug("competitive after realized: %s", _ce)
            # Удаляем использованный снапшот из DataStore.
            try:
                from core.singletons import get_data_store
                store = get_data_store()
                pend_map = store.get("bma_pending_v1") or {}
                if symbol in pend_map:
                    del pend_map[symbol]
                    store.set("bma_pending_v1", pend_map, autosave=True)
            except Exception:
                pass

        if updated:
            logger.info("Оркестратор: обновлены веса BMA по факту %s: %s",
                        symbol, {k: round(v, 5) for k, v in updated.items()})
        return updated

    # ── Метрики моделей, калибровка интервала, отключение моделей ──────
    MODEL_HIT_WINDOW = 40          # окно истории попаданий
    MODEL_DISABLE_HIT_RATE = 0.38  # ниже этого — модель отключается
    MODEL_REENABLE_HIT_RATE = 0.52 # выше этого — включается обратно
    MODEL_PROBE_EVERY = 5          # каждая 5-я проверка — пробное включение
    MODEL_PROBE_WEIGHT = 0.08      # теневой вес отключённой модели (борьба за трон)
    MODEL_LEADER_BONUS = 0.65      # hit-rate выше этого — премия лидеру
    MODEL_HIT_EPSILON = 1e-4       # минимальный |return|, ниже — флетовая точка (не считаем)

    def _correction_gain(self, key: str) -> float:
        """Адаптивный коэффициент коррекции по накопленной пользе.

        ИЗМЕРЕНО В ПЕСОЧНИЦЕ (08.12.2026): механизм «средний прирост
        gain» дёргался (clip 1.5/0) и в среднем гасил коррекцию.
        Правильный: gain = ДОЛЯ случаев, где коррекция улучшила
        |error| (0..1). Масштаб: clip(0.6 + gain*2.0, 0.0, 1.5).
        """
        try:
            from core.singletons import get_data_store
            st = get_data_store().get("orch_correction_stats_v1") or {}
            rec = st.get(key) or {}
            n = int(rec.get("n") or 0)
            if n < 50:
                return 0.60          # мало данных — умеренно
            gain = float(rec.get("gain") or 0.5)  # ДОЛЯ улучшений 0..1
            return max(0.0, min(1.5, 0.6 + gain * 2.0))
        except Exception:
            return 0.60

    def _register_correction(self, key: str, helped: bool) -> None:
        """Запоминает ДОЛЮ улучшений (0..1) — механизм из песочницы."""
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            st = ds.get("orch_correction_stats_v1") or {}
            rec = st.setdefault(key, {"n": 0, "gain": 0.5})
            n = int(rec.get("n") or 0)
            rec["n"] = n + 1
            # среднее по доле улучшений (0/1)
            rec["gain"] = (float(rec.get("gain") or 0.5) * n +
                           (1.0 if helped else 0.0)) / (n + 1)
            ds.set("orch_correction_stats_v1", st, autosave=False)
        except Exception:
            pass

    def _register_model_outcome(self, model_name: str, predicted: float,
                                realized: float, abs_error: float) -> None:
        """Обновляет статистику попаданий и решает, включать ли модель."""
        stats = self._model_stats.setdefault(
            model_name, {"hits": [], "errors": [], "probes": 0}
        )
        # ФИКС v24.12: значимое движение направления. Флетовые точки
        # исключаем, чтобы не зашумлять hit-rate (иначе 50% — мусор).
        if abs(realized) < self.MODEL_HIT_EPSILON:
            return
        # ТОЧНОСТЬ ОТНОСИТЕЛЬНО БАЗОВОЙ ЛИНИИ ЦЕНЫ (0..1).
        # Базовая линия — фактическое движение цены на графике.
        # accuracy = 30% направление + 70% близость величины.
        accuracy = 0.0
        try:
            pred_ret = float(predicted)
            real_ret = float(realized)
            dir_ok = 1.0 if (pred_ret > 0) == (real_ret > 0) else 0.0
            scale = max(abs(real_ret), 5e-4)
            rel_err = abs(pred_ret - real_ret) / scale
            magnitude = 1.0 / (1.0 + rel_err)
            accuracy = 0.30 * dir_ok + 0.70 * magnitude
            accuracy = max(0.0, min(1.0, accuracy))
            # hit — производная: попадание при точности >= 60%
            hit = 1 if accuracy >= 0.60 else 0
        except Exception:
            hit = 0
            accuracy = 0.0
        stats["hits"].append(hit)
        stats["errors"].append(float(abs_error))
        # накапливаем непрерывную точность — для weight_opt
        stats.setdefault("accuracies", []).append(float(accuracy))
        if len(stats["hits"]) > self.MODEL_HIT_WINDOW:
            stats["hits"] = stats["hits"][-self.MODEL_HIT_WINDOW:]
            stats["errors"] = stats["errors"][-self.MODEL_HIT_WINDOW:]
            if "accuracies" in stats:
                stats["accuracies"] = stats["accuracies"][-self.MODEL_HIT_WINDOW:]

        # ФИКС v24.23: персистентность опыта моделей (переживает рестарт).
        try:
            from core.singletons import get_data_store
            get_data_store().set("model_stats_v1", self._model_stats, autosave=False)
        except Exception:
            pass

        if len(stats["hits"]) < 8:
            return
        hit_rate = sum(stats["hits"]) / len(stats["hits"])

        # Автоматическое отключение модели с устойчиво низким качеством.
        if hit_rate < self.MODEL_DISABLE_HIT_RATE:
            if model_name not in self._disabled_models:
                self._disabled_models[model_name] = {
                    "since": time.time(),
                    "hit_rate": round(hit_rate, 3),
                    "reason": "low_hit_rate",
                }
                logger.warning(
                    "Оркестратор: модель '%s' отключена (hit-rate %.2f < %.2f)",
                    model_name, hit_rate, self.MODEL_DISABLE_HIT_RATE,
                )
            return

        # ФИКС v24.25 «борьба за трон»: отключённая модель не спит, а
        # доказывает себя в теневом режиме. Возврат — как только её СВЕЖИЙ
        # hit-rate превысил порог (не дожидаясь 5-й проверки).
        if model_name in self._disabled_models:
            stats["probes"] = int(stats.get("probes", 0)) + 1
            _recent = stats["hits"][-12:]
            _recent_hr = (sum(_recent) / len(_recent)) if _recent else hit_rate
            if (hit_rate >= self.MODEL_REENABLE_HIT_RATE
                    or _recent_hr >= self.MODEL_REENABLE_HIT_RATE):
                # досрочная реабилитация: свежая форма подтверждена
                self._disabled_models.pop(model_name, None)
                stats["probes"] = 0
                logger.info(
                    "Оркестратор: модель '%s' ВЕРНУЛА ТРОН (hit-rate %.2f, свежий %.2f)",
                    model_name, hit_rate, _recent_hr,
                )
            elif stats["probes"] % self.MODEL_PROBE_EVERY == 0:
                # пробное включение: модель получает шанс проявить себя
                self._disabled_models.pop(model_name, None)
                stats["probes"] = 0
                logger.info(
                    "Оркестратор: модель '%s' пробно включена (hit-rate %.2f)",
                    model_name, hit_rate,
                )

    def register_breakout_outcome(self, direction_correct: bool, magnitude_acc: float = 0.0) -> None:
        """Принимает результат обучения breakout-модуля как исход для оркестратора.

        Это связывает выход из флэта с накопленной статистикой моделей:
        верный breakout-исход усиливает доверие, неверный — снижает точность
        (опыт корректируется, а не просто пересчитывается).
        """
        try:
            self._breakout_stats = getattr(self, "_breakout_stats",
                                           {"hits": [], "magnitude": []})
            self._breakout_stats["hits"].append(1 if direction_correct else 0)
            if self._breakout_stats["hits"]:
                self._breakout_stats["hits"] = self._breakout_stats["hits"][-self.MODEL_HIT_WINDOW:]
            self._breakout_stats["magnitude"].append(float(magnitude_acc))
            self._breakout_stats["magnitude"] = self._breakout_stats["magnitude"][-self.MODEL_HIT_WINDOW:]
            if not direction_correct:
                # неверное направление breakout — понижаем hit-rate всех моделей
                for name, stats in self._model_stats.items():
                    hits = stats.get("hits") or []
                    if hits:
                        hits.append(0)
                        if len(hits) > self.MODEL_HIT_WINDOW:
                            stats["hits"] = hits[-self.MODEL_HIT_WINDOW:]
            logger.info(
                "Оркестратор: breakout-исход %s (magnitude_acc=%.2f), "
                "breakout hit-rate=%.2f",
                "верно" if direction_correct else "ошибка",
                magnitude_acc,
                (sum(self._breakout_stats["hits"]) / len(self._breakout_stats["hits"]))
                if self._breakout_stats["hits"] else 0.0,
            )
        except Exception as exc:
            logger.debug("register_breakout_outcome: %s", exc)

    def active_models(self) -> Dict[str, bool]:
        """Какие модели сейчас участвуют в ансамбле (для админ-аналитики)."""
        out = {}
        for name in self.models.keys():
            out[name] = name not in self._disabled_models
        return out

    def model_health(self) -> Dict[str, Dict]:
        """Статистика по моделям: точность, hit-rate, ошибки, статус."""
        result = {}
        for name, stats in self._model_stats.items():
            hits = stats.get("hits") or []
            errs = stats.get("errors") or []
            accs = stats.get("accuracies") or []
            # ТОЧНОСТЬ относительно базовой линии цены (0..1)
            accuracy = (round(sum(accs) / len(accs), 4) if accs else None)
            # RMSE из errors (абсолютные ошибки в долях цены)
            rmse = None
            if errs:
                try:
                    rmse = round(float(np.sqrt(np.mean(np.square(errs)))), 6)
                except Exception:
                    rmse = None
            result[name] = {
                "accuracy": accuracy,
                "hit_rate": round(sum(hits) / len(hits), 4) if hits else None,
                "mae": round(float(np.mean(errs)), 6) if errs else None,
                "rmse": rmse,
                "samples": len(hits),
                "disabled": name in self._disabled_models,
                "reason": (self._disabled_models.get(name) or {}).get("reason"),
            }
        return result

    def _register_interval_breach(self) -> None:
        """Фиксирует выход цены за 95% коридор.

        ВАЖНО (v24.14): попадание в коридор и верность направления — РАЗНЫЕ
        метрики. Выход за интервал НЕ понижает hit-rate моделей (они могут
        верно угадать направление, но ошибиться в амплитуде). Он влияет
        только на калибровку ШИРИНЫ коридора (_update_interval_scale).
        Ответственность моделей за направление считается отдельно в
        _register_model_outcome по фактическому знаку движения.
        """
        self._interval_breaches = int(getattr(self, "_interval_breaches", 0)) + 1
        logger.debug(
            "Коридор: выход цены за 95%% интервал (#%d). Ширина калибруется "
            "отдельно, hit-rate моделей не штрафуется.", self._interval_breaches,
        )

    # ─────────────────────────────────────────────────────────────
    #  БАЙЕСОВСКИЙ КВОРУМ: оптимизация весов моделей
    # ─────────────────────────────────────────────────────────────
    #  Идея: у оркестратора неограниченный доступ к данным —
    #  история model_metrics, прогнозы каждой модели, фактическое
    #  движение. Мы оптимизируем ВЕСА моделей в ансамбле так, чтобы
    #  направление угадывалось максимально часто, а промах по величине
    #  был минимальным.
    #
    #  Используется уже имеющийся GRETAHybridOptimizer (QPSO → байесовская
    #  GP-оптимизация → генетический алгоритм), поэтому метод не новый,
    #  а тот же, что подбирает гиперпараметры моделей.
    #
    #  Кворум: вес каждой модели = доля её «голосов» при условии
    #  достаточного числа проверок (≥ MIN_QUORUM_SAMPLES). Модели с
    #  малым опытом получают штраф — это и есть «постоянное желание
    #  дать честный результат», а не максимизация одного процента.
    # ─────────────────────────────────────────────────────────────

    QUORUM_MIN_SAMPLES = 24      # минимум проверок для права голоса
    QUORUM_MAX_WEIGHT = 0.45     # ни одна модель не даёт > 45% ансамбля
    QUORUM_OPT_EVALS = 24        # итераций байесовской оптимизации

    def bayesian_quorum_weights(self, symbol: str) -> Dict[str, float]:
        """Байесовский кворум: веса моделей из их реальной статистики.

        Метод — байесовское усреднение моделей (BMA) на исторических
        проверках. Это тот же принцип, что в классе
        BayesianModelAveraging, но применённый к ансамблю оркестратора:

        for каждой модели i:
            likelihood_i = Beta(hits+1, misses+1) — апостериорная
                          вероятность верного направления (Лаплас)
            precision_i  = 1 / (1 + MAE_i / медианный_MAE)
            weight_i     = likelihood_i^2 × precision_i × log(1+n_i)

        Затем нормализация. Квадрат likelihood нужен, чтобы модель
        с точностью 70% весила заметно больше, чем с 55%: ансамбль
        должен опираться на тех, кто реально угадывает.

        Ограничения (кворум):
          • только модели с n ≥ QUORUM_MIN_SAMPLES;
          • выбросы по MAE (> 3× медианы) исключаются — иначе
            «Пробой» (MAE 0.63 против 0.018) обнулял весь ансамбль;
          • ни одна модель не получает больше QUORUM_MAX_WEIGHT.

        Возвращает нормированные веса или {} если данных мало.
        """
        try:
            from core.metrics_agg import read as _agg_read
            rows = list(_agg_read(symbol, "all"))
        except Exception as exc:
            logger.debug("quorum: метрики недоступны: %s", exc)
            return {}

        raw = {}
        for r in rows:
            m = r.get("model")
            n = int(r.get("n") or 0)
            if not m or n < self.QUORUM_MIN_SAMPLES:
                continue
            hits = float(r.get("hits") or 0)
            mae = float(r.get("mae") or 0)
            raw[m] = {"n": n, "hit": hits / n, "mae": mae}
        if len(raw) < 2:
            logger.debug("quorum %s: мало моделей с опытом (%d)", symbol, len(raw))
            return {}

        #Фильтр выбросов по MAE
        maes = sorted(v["mae"] for v in raw.values() if v["mae"] > 0)
        med = maes[len(maes) // 2] if maes else 0.0
        data = {}
        for m, v in raw.items():
            if med > 0 and v["mae"] > med * 3.0:
                logger.debug("quorum %s: %s исключён (mae %.4f > 3×%.4f)",
                             symbol, m, v["mae"], med)
                continue
            data[m] = v
        if len(data) < 2:
            return {}

        # Байесовские веса
        raw_w = {}
        for m, v in data.items():
            n = v["n"]
            p = v["hit"]
            # Апостериорная вероятность Beta(hits+1, misses+1)
            hits = p * n
            misses = n - hits
            lik = (hits + 1.0) / (n + 2.0)
            # Точность (инверсия MAE относительно медианы)
            prec = 1.0 / (1.0 + (v["mae"] / med if med > 0 else 1.0))
            # Доверие к выборке — лог-шкала, чтобы 10 000 проверок
            # не подавляли 100 (обе уже прошли MIN_SAMPLES).
            trust = math.log1p(n)
            raw_w[m] = (lik ** 2) * prec * trust

        total = sum(raw_w.values()) or 1.0
        weights = {m: w / total for m, w in raw_w.items()}

        # Ограничение максимального веса (кворум: без диктатуры)
        for _ in range(8):
            over = {m: w for m, w in weights.items()
                    if w > self.QUORUM_MAX_WEIGHT}
            if not over:
                break
            excess = sum(w - self.QUORUM_MAX_WEIGHT for w in over.values())
            for m in over:
                weights[m] = self.QUORUM_MAX_WEIGHT
            rest = {m: w for m, w in weights.items()
                    if m not in over and w > 0}
            rest_total = sum(rest.values()) or 1.0
            for m in rest:
                weights[m] += excess * (rest[m] / rest_total)

        total = sum(weights.values()) or 1.0
        weights = {m: w / total for m, w in weights.items()}
        logger.info("Кворум %s (BMA): %s", symbol,
                    {k: round(v, 3) for k, v in weights.items()})
        return weights

    def _competitive_reweight(self, symbol: str) -> Dict[str, float]:
        """Искусственная конкуренция моделей: объединяет ДОЛГОСРОЧНЫЙ рейтинг
        (БД model_metrics: hit_rate + MAE за всю историю) и КРАТКОСРОЧНЫЙ
        (._model_stats: последние ~40 исходов). Побеждают модели, точные и
        стабильно, и в текущем режиме. Лидеры доминируют (усиление разницы).

        Это ядро «желания доминировать»: слабые модели теряют вес, сильные
        получают больше влияния на итоговый прогноз.
        """
        updated: Dict[str, float] = {}
        long_scores: Dict[str, float] = {}
        short_scores: Dict[str, float] = {}

        # ── A. Долгосрочный рейтинг из БД model_metrics ──
        try:
            # Материализованные агрегаты — без GROUP BY по всей таблице
            from core.metrics_agg import read as _agg_read
            rows = [{"model": r["model"], "n": r["n"],
                     "hits": r["hits"], "mae": r["mae"]}
                    for r in _agg_read(symbol, "all")]
            tmp = {}
            for r in rows:
                m = r["model"]
                n = int(r["n"] or 0)
                hits = float(r["hits"] or 0)
                mae = float(r["mae"] or 0)
                if n < 20:
                    continue
                hr = hits / n
                # доверительный вес по размеру выборки (Лаплас-сглаживание)
                alpha = (hr * n + 1.0) / (n + 2.0)
                tmp[m] = (alpha, n, mae)
            if tmp:
                max_mae = max((v[2] for v in tmp.values()), default=1e-9) or 1e-9
                for m, (alpha, n, mae) in tmp.items():
                    # точность направления × дисконт за ошибку величины
                    long_scores[m] = alpha * math.exp(-(mae / max_mae))
        except Exception as exc:
            logger.debug("competitive long rating: %s", exc)

        # ── B. Краткосрочный рейтинг из _model_stats ──
        for m, st in self._model_stats.items():
            hits = st.get("hits") or []
            if not hits:
                continue
            hr = sum(hits) / len(hits)
            errs = st.get("errors") or []
            mean_err = (sum(errs) / len(errs)) if errs else 0.0
            short_scores[m] = hr * (1.0 / (1.0 + mean_err))

        # ── C. Комбинация: 60% долгосрочный + 40% краткосрочный ──
        names = set(self.models.keys()) | set(long_scores) | set(short_scores)
        combined: Dict[str, float] = {}
        for m in names:
            ls = long_scores.get(m, 0.0)
            ss = short_scores.get(m, 0.0)
            if ss > 0:
                combined[m] = 0.6 * ls + 0.4 * ss
            elif ls > 0:
                combined[m] = ls
            else:
                combined[m] = 0.25  # нет данных — минимальный стартовый шанс
        # Усиление разницы (конкуренция): x^2, чтобы лидеры доминировали.
        powered = {m: max(1e-6, v) ** 2 for m, v in combined.items()}
        total = sum(powered.values()) or 1.0
        for m in self.models.keys():
            if m in powered:
                self.bma.weights[m] = powered[m] / total
                updated[m] = round(self.bma.weights[m], 4)

        if updated:
            try:
                from core.singletons import get_data_store
                store = get_data_store()
                bma_map = store.get("bma_weights_v1") or {}
                bma_map[symbol] = dict(self.bma.weights)
                store.set("bma_weights_v1", bma_map, autosave=True)
                store.set("model_competition_v1",
                          {"symbol": symbol, "long": long_scores,
                           "short": short_scores, "weights": updated,
                           "at": time.time()}, autosave=False)
            except Exception:
                pass
            logger.info("Конкуренция моделей %s -> веса: %s", symbol, updated)
            # ФИКС v24.26: публикуем конкуренцию в БД для админ-аналитики.
            try:
                from core.usage import _db_conn
                import time as _t
                conn = _db_conn()
                try:
                    conn.execute(
                        "CREATE TABLE IF NOT EXISTS model_competition ("
                        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        "symbol TEXT NOT NULL, model TEXT NOT NULL, "
                        "weight REAL, hit_rate REAL, mae REAL, updated_at BIGINT)"
                    )
                    now = int(_t.time())
                    for m, w in updated.items():
                        lr = float(long_scores.get(m, 0.0))
                        sr = float(short_scores.get(m, 0.0))
                        hr = lr if lr > 0 else sr
                        conn.execute(
                            "SELECT id FROM model_competition WHERE symbol=? AND model=? LIMIT 1",
                            (symbol, m),
                        ).fetchone()
                        conn.execute(
                            "DELETE FROM model_competition WHERE symbol=? AND model=?",
                            (symbol, m),
                        )
                        conn.execute(
                            "INSERT INTO model_competition "
                            "(symbol, model, weight, hit_rate, mae, updated_at) "
                            "VALUES (?, ?, ?, ?, ?, ?)",
                            (symbol, m, float(w), float(hr), 0.0, now),
                        )
                    conn.commit()
                finally:
                    conn.close()
            except Exception as _pe:
                logger.debug("competition publish: %s", _pe)
        return updated

    def _bma_reweight_by_hit_rate(self) -> None:
        """Пересчитывает веса BMA по накопленному hit-rate (self-improvement)."""
        try:
            names = list(self.bma.weights.keys())
            scores = {}
            for n in names:
                stats = self._model_stats.get(n) or {}
                hits = stats.get("hits") or []
                hr = (sum(hits) / len(hits)) if hits else 0.5
                scores[n] = max(0.05, hr) ** 2  # квадратично усиливаем разницу
            total = sum(scores.values()) or 1.0
            for n in names:
                self.bma.weights[n] = scores[n] / total
            logger.info("Оркестратор: веса BMA пересчитаны по hit-rate: %s",
                        {k: round(v, 3) for k, v in self.bma.weights.items()})
        except Exception as exc:
            logger.debug("bma reweight: %s", exc)

    def _update_interval_scale(self, covered: bool) -> None:
        """Калибрует ширину 95% коридора по фактическому покрытию.

        Если фактическая цена чаще выходит за коридор — расширяем интервал;
        если коридор слишком широкий — сужаем. Скорость адаптации мала,
        чтобы избежать скачков (экспоненциальное сглаживание).
        """
        target = 0.95
        self._calibration_total = int(getattr(self, "_calibration_total", 0)) + 1
        self._calibration_hits = int(getattr(self, "_calibration_hits", 0)) + (1 if covered else 0)
        if self._calibration_total < 20:
            return
        coverage = self._calibration_hits / self._calibration_total
        # Чем хуже покрытие, тем сильнее расширяем (ограничено 0.5…2.5).
        adjustment = 1.0 + 0.12 * (target - coverage) * 10.0
        self._interval_scale = float(
            min(self._interval_scale_max, max(0.5, 0.85 * self._interval_scale + 0.15 * adjustment))
        )
        logger.info(
            "Оркестратор: калибровка интервала — покрытие %.2f, множитель ширины %.2f",
            coverage, self._interval_scale,
        )

    def _model_token_cost(self, model_name: str, df, horizon: int) -> int:
        """Стоимость вызова модели в токенах (условные единицы вычислений).

        Единая формула для всех моделей проекта — по ней в будущем можно
        продавать доступ к GRETA по количеству токенов.
        """
        try:
            n = min(len(df), 3000) if df is not None else 0
        except Exception:
            n = 0
        cost = {
            "lightgbm": 45 * n // 100,          # признаки × свечи
            "prophet": horizon * 20,            # итерации по горизонту
            "statistical": n // 4,              # скользящие средние
            "residual_net": n * 32 // 200,      # нейросетевые проходы
            "var": n * 12 // 100,               # векторная авторегрессия
            "ensemble": horizon * 6,            # сборка ансамбля
            "orchestrator": horizon * 3,        # решения оркестратора
        }.get(model_name, max(1, horizon))
        return max(1, int(cost))

    def learn_from_model_metrics(self, symbol: str) -> Dict[str, float]:
        """Обновляет BMA по накопленным фактическим ошибкам моделей.

        Профессиональный байесовский апдейт: после того как предсказания
        отдельных моделей сверены с фактом (таблица model_metrics), пересчитываем
        веса ансамбля по экспоненциальной оценке точности каждой модели.

        Это заменяет volatile pending-механизм (который терялся при рестарте)
        на персистентный: данные живут в БД и переживают перезапуски.
        """
        updated: Dict[str, float] = {}
        try:
            from core.metrics_agg import read as _agg_read
            rows = [{"model": r["model"], "n": r["n"],
                     "hits": r["hits"], "err_sum": r["err_sum"]}
                    for r in _agg_read(symbol, "all")]
        except Exception as exc:
            logger.warning("learn_from_model_metrics: %s", exc)
            return updated

        stats = {}
        total_n = 0
        for model, n, hits, err_sum in rows:
            n = int(n)
            hits = float(hits or 0)
            err_sum = float(err_sum or 0)
            total_n += n
            if n > 0:
                stats[model] = {"hit_rate": hits / n, "mae": err_sum / n, "n": n}

        if len(stats) < 2:
            return updated

        # Байесовская оценка точности: сглаживание Лапласа (априор 0.5).
        # weight ∝ exp(-mae / temperature), плюс обратная связь по hit-rate.
        max_mae = max((s["mae"] for s in stats.values()), default=1e-6)
        scored = {}
        for model, s in stats.items():
            # Регуляризованная точность направления.
            alpha = (s["hit_rate"] * s["n"] + 0.5 * 2.0) / (s["n"] + 2.0)
            # Ошибка величины, нормализованная к худшей.
            norm_err = s["mae"] / max_mae
            # Совокупный счёт: точность направления важнее ошибки величины.
            scored[model] = alpha * math.exp(-norm_err)

        total_score = sum(scored.values()) or 1.0
        for model in self.models.keys():
            if model in scored:
                self.bma.weights[model] = scored[model] / total_score
                updated[model] = round(self.bma.weights[model], 4)

        # ФИКС v24.24: дополнительно применяем конкурентный рейтинг
        # (объединяет долгосрочную статистику БД и краткосрочный опыт).
        try:
            comp = self._competitive_reweight(symbol)
            if comp:
                updated = comp
        except Exception as _ce:
            logger.debug("competitive long: %s", _ce)

        if updated:
            # Персистентность: веса BMA переживают рестарт (спутник-режим).
            # Двойная запись: DataStore (быстрый доступ) + БД Lavina
            # (кибербезопасность и синхронизация между серверами).
            try:
                from core.singletons import get_data_store
                store = get_data_store()
                bma_map = store.get("bma_weights_v1") or {}
                bma_map[symbol] = dict(self.bma.weights)
                store.set("bma_weights_v1", bma_map, autosave=True)
            except Exception:
                pass
            try:
                from core.experience_store import save_experience
                from core.singletons import get_data_store as _gds
                _gds = _gds()
                _all = _gds.get("bma_weights_v1") or {}
                save_experience("bma_weights_v1", _all)
            except Exception:
                pass
            logger.info("BMA обновлён по фактам %s: %s", symbol, updated)
        return updated

    def current_model_weights(self, symbol: Optional[str] = None) -> Dict[str, float]:
        """Текущие веса ансамбля (для аналитики и отладки).

        Приоритет: symbol_weights[актив] → bma (обученные) → дефолт.
        Возвращает нормализованные доли (сумма = 1).
        """
        try:
            base = dict(self.weights)
            if symbol and symbol in self.symbol_weights:
                base = dict(self.symbol_weights[symbol])
            elif self.symbol_weights:
                # Без символа — усредняем по активам.
                keys = set()
                for w in self.symbol_weights.values():
                    keys.update(w.keys())
                base = {}
                for k in keys:
                    vals = [w.get(k, 0.0) for w in self.symbol_weights.values() if k in w]
                    base[k] = sum(vals) / len(vals) if vals else 0.0
            # Смешиваем с BMA (70/30), как в predict.
            bma_w = self.bma.get_weights() or {}
            for name in base:
                if name in bma_w:
                    base[name] = bma_w[name] * 0.3 + base[name] * 0.7
            total = sum(base.values()) or 1.0
            return {k: round(v / total, 4) for k, v in base.items()}
        except Exception:
            return {}

    def update_with_actual(self, symbol: str, timeframe: str,
                           actual_price: float, predicted_price: float) -> None:
        with self._engine_lock:
            if actual_price <= 0 or predicted_price <= 0:
                return

            log_error = np.log(actual_price / predicted_price)
            self.bma.update('ensemble', abs(log_error))
            self.kalman.update(log_error)
            self._residuals_history.append(log_error)
            if len(self._residuals_history) > 1000:
                self._residuals_history = self._residuals_history[-1000:]

            error = actual_price - predicted_price
            self._update_bias_history(error)

    def get_quality_report(self, symbol: str, timeframe: str) -> str:
        with self._engine_lock:
            if len(self._residuals_history) > 10:
                recent = self._residuals_history[-30:]
                mae = np.mean(np.abs(recent))
                rmse = np.sqrt(np.mean(np.array(recent) ** 2))
                return (f"📊 **Качество прогнозов ({symbol} {timeframe})**\n"
                        f"Средняя абсолютная лог-ошибка (MAE): {mae:.4f}\n"
                        f"Корень из среднеквадратичной лог-ошибки (RMSE): {rmse:.4f}\n"
                        f"Проанализировано прогнозов: {len(recent)}")
            else:
                return f"📊 Недостаточно данных для оценки точности прогнозов {symbol} {timeframe}."

    def retrain(self, symbol: str, timeframe: str) -> None:
        with self._engine_lock:
            try:
                from services.market_service import get_market_service
                market_service = get_market_service()
                df = market_service.get_historical_data(symbol=symbol)
                if df is None or df.empty:
                    df = market_service.refresh_market_data(symbol, timeframe)
                    if df is not None:
                        df = market_service.get_historical_data(symbol=symbol)

                if df is not None and not df.empty and len(df) >= 500:
                    df = self._ensure_utc_index(df)
                    df = df[~df.index.duplicated(keep='last')]
                    df = df.sort_index()
                    self._train_models(df, symbol, timeframe)
                    logger.info(f"Models retrained for {symbol} {timeframe}")
                else:
                    logger.warning(f"Cannot fetch data for retrain: {symbol} {timeframe}")
            except Exception as e:
                logger.error(f"Retrain failed for {symbol} {timeframe}: {e}", exc_info=True)

    def apply_optimized_params(self, params: Dict[str, Any]) -> None:
        with self._engine_lock:
            self.applied_params = params.copy()
            logger.info(f"Applied optimized params: {params}")

            if all(k in params for k in ['weight_lightgbm', 'weight_prophet', 'weight_statistical', 'weight_resnet']):
                weights = {
                    'lightgbm': params['weight_lightgbm'],
                    'prophet': params['weight_prophet'],
                    'statistical': params['weight_statistical'],
                    'residual_net': params['weight_resnet'],
                }
                total = sum(weights.values())
                if total > 0:
                    weights = {k: v / total for k, v in weights.items()}
                for sym in self.symbol_weights:
                    self.symbol_weights[sym] = weights.copy()
                logger.info(f"Updated ensemble weights: {weights}")

            if 'kalman_process_noise' in params:
                self.kalman.Q = params['kalman_process_noise']
            if 'kalman_measurement_noise' in params:
                self.kalman.R = params['kalman_measurement_noise']

            if 'macro_impact_max' in params:
                self.macro_impact_max = params['macro_impact_max']
            else:
                self.macro_impact_max = MACRO_IMPACT_MAX_DEFAULT

            if 'sentiment_impact_max' in params:
                self.sentiment_impact_max = params['sentiment_impact_max']
            else:
                self.sentiment_impact_max = SENTIMENT_IMPACT_MAX_DEFAULT

            if self._last_df is not None and not self._last_df.empty and len(self._last_df) >= 500:
                timeframe = '1h'
                self._train_models(self._last_df, 'XAUUSDT', timeframe)
                logger.info("Models retrained with optimized parameters")
            else:
                logger.warning("No data available to retrain models with optimized parameters")

    def reset(self) -> None:
        with self._engine_lock:
            self._residuals_history = []
            self._bias_history = []
            self._last_train_time_by_timeframe.clear()
            self._cache.clear()
            self.applied_params = {}
            self._var_rmse_history = []
            self.var_weight = VAR_WEIGHT
            self.current_horizon = self.initial_horizon
            self._save_current_horizon()
            self._horizon_expansion_history = []
            self._last_horizon_check = time.time()
            self._last_symbol = None

            if self._db_pool is not None:
                try:
                    with self._db_pool.using_connection() as conn:
                        conn.execute("DELETE FROM forecast_cache")
                        conn.commit()
                        logger.info("Forecast cache in SQLite cleared")
                except Exception as e:
                    logger.warning(f"Failed to clear forecast cache in SQLite: {e}")
            logger.info("ForecastEngine reset")

    def clear_cache(self) -> None:
        with self._engine_lock:
            self._cache.clear()
            if self._db_pool is not None:
                try:
                    with self._db_pool.using_connection() as conn:
                        conn.execute("DELETE FROM forecast_cache")
                        conn.commit()
                        logger.info("Forecast cache in SQLite cleared")
                except Exception as e:
                    logger.warning(f"Failed to clear forecast cache in SQLite: {e}")
            if self._cache_manager is not None:
                try:
                    self._cache_manager.clear()
                except Exception as e:
                    logger.warning(f"Failed to clear cache manager: {e}")
            logger.info("Forecast cache cleared")

    def get_horizon_expansion_history(self) -> List[Dict]:
        with self._engine_lock:
            return self._horizon_expansion_history.copy()


# ============================================================================
# 4. МНОГОМЕРНЫЙ ПРОГНОЗ (VAR) – УДАЛЕНЫ BRENT И ГАЗ
# ============================================================================

class MultivariateForecastEngine:
    """
    Многомерный прогноз на основе VAR (Vector AutoRegression).
    Обучается на всех активах одновременно, выдаёт прогноз для каждого.
    Сохраняет прогнозы под ключом multivariate_forecast_{symbol}, чтобы не затирать ансамбль.
    ИСПРАВЛЕНИЕ v24.9: добавлены проверки на наличие обученной модели и коэффициентов.
    """
    _instance = None
    _lock = threading.Lock()

    SYMBOLS = ['XAUUSDT', 'BTCUSDT']

    def __new__(cls):
        if cls._instance is None:
            with cls._lock:
                if cls._instance is None:
                    cls._instance = super().__new__(cls)
                    cls._instance._initialized = False
        return cls._instance

    def __init__(self):
        if self._initialized:
            return
        self._initialized = True
        self.model = None
        self.horizon = 24
        self.max_lags = 10
        self._cache_manager = None
        try:
            from core.singletons import get_cache_manager
            self._cache_manager = get_cache_manager()
        except:
            pass
        self._last_train_time = 0
        self._train_interval = 3600
        self._validator = None
        self._calendar_sentiments: Dict[str, float] = {}

        logger.info("MultivariateForecastEngine инициализирован (VAR, только XAUUSDT и BTCUSDT)")

    def _get_history_for_symbol(self, symbol: str) -> pd.Series:
        try:
            from services.market_service import MarketService
            market_service = MarketService()
            df = market_service.get_historical_data(symbol=symbol, timeframe='1h', limit=5000)
            if df is not None and not df.empty:
                return df['close']
        except Exception as e:
            logger.warning(f"Ошибка загрузки данных для {symbol} через MarketService: {e}")

        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            if symbol == 'XAUUSDT':
                df = ds.get_market_data()
                if df is not None and not df.empty:
                    df = ensure_utc_index(df)
                    return df['close']
            elif symbol == 'BTCUSDT':
                history = ds.get_btc_history()
                if history:
                    hist_df = safe_parse_dates(history)
                    if not hist_df.empty:
                        return hist_df.set_index('timestamp')['price']
        except Exception as e:
            logger.warning(f"Fallback загрузка для {symbol} не удалась: {e}")

        return pd.Series(dtype=float)

    def load_and_align_data(self) -> pd.DataFrame:
        series_dict = {}
        for sym in self.SYMBOLS:
            s = self._get_history_for_symbol(sym)
            if not s.empty:
                s = s.resample('1h').last().ffill()
                series_dict[sym] = s

        if len(series_dict) < 2:
            return None
        combined = pd.concat(series_dict, axis=1).ffill().dropna()
        return combined

    def train(self, data: pd.DataFrame):
        if not STATSMODELS_AVAILABLE:
            logger.warning("Statsmodels not available, VAR training skipped.")
            return
        returns = np.log(data / data.shift(1)).dropna()
        if len(returns) < 50:
            logger.warning("Недостаточно данных для VAR")
            return
        try:
            model = VAR(returns)
            self.model = model.fit(maxlags=self.max_lags, ic='aic')
            self._last_train_time = time.time()
            logger.info(f"VAR обучена, лаги={self.model.k_ar}")
        except Exception as e:
            logger.error(f"Ошибка обучения VAR: {e}")

    def predict(self) -> Dict[str, pd.Series]:
        if self.model is None:
            logger.warning("VAR model not trained, cannot predict")
            return None
        if not hasattr(self.model, 'coefs') or len(self.model.coefs) == 0:
            logger.warning("VAR model coefficients empty, cannot predict")
            return None

        try:
            last_obs = self.model.endog[-self.model.k_ar:]
        except AttributeError:
            try:
                last_obs = self.model.data.endog[-self.model.k_ar:]
            except AttributeError:
                logger.error("Не удалось получить эндогенные переменные из модели VAR")
                return None

        forecast = self.model.forecast(y=last_obs, steps=self.horizon)
        result = {}
        for i, sym in enumerate(self.SYMBOLS):
            last_price = self._get_history_for_symbol(sym).iloc[-1]
            cum_returns = np.cumsum(forecast[:, i])
            predicted_prices = last_price * np.exp(cum_returns)
            result[sym] = pd.Series(predicted_prices)
        return result

    def _save_forecasts_to_db(self, forecasts: Dict[str, pd.Series]) -> None:
        try:
            from core.singletons import get_data_store
            ds = get_data_store()
            now = datetime.now(timezone.utc).isoformat()
            for symbol, series in forecasts.items():
                forecast_dict = {
                    'median': series,
                    'lower': None,
                    'upper': None,
                    'symbol': symbol,
                    'horizon': self.horizon,
                    'timestamp': now,
                    'status': 'success',
                    'source': 'multivariate_var'
                }
                key = f"multivariate_forecast_{symbol.lower()}"
                ds.set(key, forecast_dict)
                logger.debug(f"Multivariate forecast saved to {key}")

            try:
                from core.forecast_validator import get_forecast_validator
                if self._validator is None:
                    self._validator = get_forecast_validator()
            except Exception as e:
                logger.error(f"ForecastValidator не доступен: {e}")
                return

            for symbol, series in forecasts.items():
                predictions = []
                for dt, price in series.items():
                    predictions.append({
                        'timestamp': dt,
                        'price': price,
                        'lower': None,
                        'upper': None
                    })
                if predictions:
                    try:
                        self._validator.record_forecast(
                            symbol=symbol,
                            timeframe='1h',
                            predictions=predictions,
                            horizon=self.horizon,
                            model_name='multivariate_var'
                        )
                        logger.debug(f"Многомерный прогноз для {symbol} сохранён в БД валидатора")
                    except Exception as e:
                        logger.error(f"Ошибка сохранения многомерного прогноза для {symbol}: {e}")

        except Exception as e:
            logger.error(f"Ошибка сохранения многомерных прогнозов: {e}")

    def _update_actuals_for_symbols(self, data: pd.DataFrame) -> None:
        try:
            from core.forecast_validator import get_forecast_validator
            if self._validator is None:
                self._validator = get_forecast_validator()
        except Exception:
            return

        for symbol in self.SYMBOLS:
            if symbol in data.columns:
                df = pd.DataFrame({
                    'close': data[symbol]
                })
                try:
                    self._validator.update_actuals(symbol, '1h', df)
                except Exception as e:
                    logger.debug(f"Не удалось обновить actuals для {symbol}: {e}")

    def refresh(self):
        if self.model is None:
            logger.warning("VAR model not trained, cannot refresh")
            return
        if not hasattr(self.model, 'coefs') or len(self.model.coefs) == 0:
            logger.warning("VAR model coefficients empty, cannot refresh")
            return

        data = self.load_and_align_data()
        if data is None or len(data) < 100:
            logger.warning("Недостаточно данных для многомерного прогноза")
            return
        self.train(data)
        forecasts = self.predict()
        if forecasts:
            self._save_forecasts_to_db(forecasts)
            self._update_actuals_for_symbols(data)
            logger.info("Многомерный прогноз обновлён и сохранён отдельно")

    def get_forecast(self, symbol: str) -> Optional[Dict]:
        from core.singletons import get_data_store
        ds = get_data_store()
        key = f"multivariate_forecast_{symbol.lower()}"
        return ds.get(key)


# ============================================================================
# СИНГЛТОН
# ============================================================================

_forecast_engine: Optional[ForecastEngine] = None
_forecast_engine_lock: threading.Lock = threading.Lock()

def get_forecast_engine() -> ForecastEngine:
    global _forecast_engine
    if _forecast_engine is None:
        with _forecast_engine_lock:
            if _forecast_engine is None:
                _forecast_engine = ForecastEngine()
    return _forecast_engine


# ============================================================================
# ЭКСПОРТ
# ============================================================================

__all__ = [
    'ForecastEngine',
    'get_forecast_engine',
    'MultivariateForecastEngine',
    'ensure_utc',
    'ensure_utc_index',
    'safe_infer_freq',
    'format_price',
    'safe_parse_dates',
    'add_macro_features',
    'add_external_features',
    'calculate_technical_features',
    'log_execution_time',
    'VAR_WEIGHT',
    'VAR_WEIGHT_ADAPTIVE',
]


# ============================================================================
# ТЕСТ (при прямом запуске)
# ============================================================================

if __name__ == "__main__":
    import logging
    logging.basicConfig(level=logging.INFO, format='%(asctime)s - %(levelname)s - %(message)s')
    print("=" * 70)
    print(" GRETA Forecast Engine v24.11 - Гарантированное добавление колонок ".center(70, "="))
    print("=" * 70)

    engine = get_forecast_engine()
    print(f"✅ Ансамбль готов, фиксированных признаков: {len(engine.features)}")
    print(f"   VAR_WEIGHT_ADAPTIVE: {engine.var_weight_adaptive}, текущий вес: {engine.var_weight:.3f}")
    print(f"   SQLite cache TTL: {engine._forecast_cache_ttl}")
    print(f"   Начальный горизонт: {engine.initial_horizon}, макс. свечей: {engine.max_horizon_candles}")
    print(f"   Текущий горизонт: {engine.current_horizon}")
    print(f"   Лимит истории прогнозов: {engine.history_limit} свечей")

    if STATSMODELS_AVAILABLE:
        multi = MultivariateForecastEngine()
        print("✅ Многомерный движок (VAR) готов")
        if multi.model is not None and hasattr(multi.model, 'coefs') and len(multi.model.coefs) > 0:
            print("   VAR модель уже обучена, можно обновлять")
        else:
            print("   VAR модель не обучена, будет выполнена попытка обучения при первом refresh")
        multi.refresh()
       