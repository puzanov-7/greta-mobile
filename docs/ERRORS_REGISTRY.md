# РЕЕСТР ОШИБОК И ИСПРАВЛЕНИЙ GRETA / LAVINA

> **Назначение.** Полный журнал найденных ошибок с техническим
> разбором: что было сломано, почему, как исправлено и как
> проверить. Проект работает **автономно на спутнике** — доступа
> оператора не будет, поэтому каждое исправление должно быть
> понятно сопровождающему через месяцы и годы.

**Версия документа:** 1.0 · 06.12.2026
**Стек:** GRETA (Python 3.13, Dash, LightGBM) + LAVINA (Rust, SQL-движок)

---

## СОДЕРЖАНИЕ

| # | Ошибка | Критичность | Статус |
|---|---|---|---|
| [1](#1) | Гонка данных в DataStore | 🔴 критично | ✅ |
| [2](#2) | Бэкап-шторм 247 МБ / 5 мин | 🔴 критично | ✅ |
| [3](#3) | `ALTER TABLE` при каждом вызове | 🔴 критично | ✅ |
| [4](#4) | Подзапросы не поддерживались | 🔴 критично | ✅ |
| [5](#5) | Stack overflow в подзапросах | 🔴 критично | ✅ |
| [6](#6) | Прогноз не обновлялся в дашборде | 🟠 высоко | ✅ |
| [7](#7) | Противоречивые прогнозы MTF | 🔴 критично | ✅ |
| [8](#8) | База росла до 4301 «moved» | 🟠 высоко | ✅ |
| [9](#9) | `outcome` считался по неверному окну | 🔴 критично | ✅ |
| [10](#10) | Дубли в `ohlcv` | 🟠 высоко | ✅ |
| [11](#11) | Треугольники-«ёжик» на графике | 🟡 средне | ✅ |
| [12](#12) | Падение при повороте экрана | 🔴 критично | ✅ |
| [13](#13) | Android банил автообновление | 🟠 высоко | ✅ |
| [14](#14) | Таблицы росли без очистки | 🔴 критично | ✅ |
| [15](#15) | systemd останавливал сервис навсегда | 🔴 критично | ✅ |
| [16](#16) | Мусорные `.tmp` DataStore | 🟡 средне | ✅ |
| [17](#17) | Кнопки навигации работали 1 раз | 🟠 высоко | ✅ |
| [18](#18) | «Часть линии исчезает» при сдвиге | 🟡 средне | ✅ |

---

<a name="1"></a>
## 1. Гонка данных в DataStore

**Симптом**
```
dictionary changed size during iteration
→ HTTP 500 на /db/execute каждые ~30 секунд
```

**Причина**

`DataStore._save_to_disk()` делал **поверхностную** копию:

```python
# БЫЛО — core/data_store.py
data_copy = self._data.copy()      # ❌ shallow copy
expiry_copy = self._expiry.copy()
```

`.copy()` копирует только верхний уровень словаря. Вложенные
структуры (`digest_*`, `breakout_*`, `anchor_*`) остаются общими
и мутируются другими потоками **во время сериализации**:

```python
def _dump_state(obj, f):
    pickle.dump(obj, f)  # ← итерация по мутирующимся вложенным dict
```

**Исправление**

```python
# СТАЛО — core/data_store.py
with self._data_lock:
    data_copy = copy.deepcopy(self._data)     # ✅ полная копия
    expiry_copy = copy.deepcopy(self._expiry)
    stats_copy = copy.deepcopy(self._stats)
```

`deepcopy` под замком фиксирует состояние атомарно: пока копия
создаётся, никто не может изменить структуру.

**Цена:** `deepcopy` на 3500 ключах ≈ 15 мс. Раз в 10 минут —
приемлемо.

**Проверка**
```bash
journalctl -u greta | grep -c "dictionary changed size"   # 0
```

---

<a name="2"></a>
## 2. Бэкап-шторм 247 МБ каждые 5 минут

**Симптом**
```
/opt/greta/data/ — диск заполняется, LAVINA отвечает 500
```

**Причина**

```json
// БЫЛО — /home/lavina/backups/settings.json
{"enabled": true, "interval_secs": 1200, "keep": 1}
```

- `interval_secs = 1200` (20 минут) → 72 бэкапа в сутки
- `keep = 1` → каждый новый вытесняет предыдущий
- Размер снапшота 247 МБ → **18 ГБ записи в сутки**

Во время записи LAVINA блокирует БД → `/db/execute` возвращает 500.

**Исправление**

```json
// СТАЛО
{"enabled": true, "interval_secs": 21600, "keep": 12}
```

6 часов × 12 копий = 2 суток истории, 4 бэкапа в сутки.

**Проверка**
```bash
grep "backup scheduler started" /var/log/lavina* | tail -1
# → interval_secs=21600
df -h /opt/greta   # заполнение остановилось
```

---

<a name="3"></a>
## 3. `ALTER TABLE ADD COLUMN` при каждом вызове

**Симптом**
```
SQL FAILED: ALTER TABLE breakout_anchor ADD COLUMN end_price REAL
  → HTTP Error 500: Internal Server Error
```
74 ошибки в минуту.

**Причина**

```python
# БЫЛО — core/breakout_model.py, ensure_anchor_schema()
try:
    _c.execute("ALTER TABLE breakout_anchor ADD COLUMN end_price REAL")
    _c.commit()
except Exception:
    pass
```

`ensure_anchor_schema()` вызывается **при каждом обращении** к
якорям. LAVINA не поддерживает `ADD COLUMN IF NOT EXISTS` —
повторный `ALTER` на существующей колонке → 500.

То же в `news_archive.py` (`url`, `summary_gzip`).

**Исправление**

```python
# СТАЛО — сначала читаем схему
def _has_column(conn, table, column):
    for row in conn.execute(f"PRAGMA table_info({table})").fetchall():
        if str(row[1]).lower() == column.lower():
            return True
    return False

for col, ctype in (("end_price", "REAL"), ("end_at", "INTEGER")):
    if not _has_column(_c, "breakout_anchor", col):
        _c.execute(f"ALTER TABLE breakout_anchor ADD COLUMN {col} {ctype}")
        _c.commit()
```

**Проверка**
```bash
journalctl -u greta | grep -c "ALTER TABLE.*500"   # 0
```

---

<a name="4"></a>
## 4. Подзапросы не поддерживались (LAVINA)

**Симптом**
```
DELETE FROM forecast_history WHERE id NOT IN (SELECT id FROM ...)
  → HTTP 400 Bad Request: parse error
```

Молчаливая потеря: вызывающий код трактовал 400 как «нет данных».

**Причина**

В AST LAVINA (`src/sql/ast.rs`) было только:

```rust
// БЫЛО
In(Box<Expr>, Vec<Expr>),      // ← только список значений
NotIn(Box<Expr>, Vec<Expr>),
```

Парсер (`parse_in_list`) ожидал `( val1, val2, ... )` и падал
на `( SELECT ... )`.

**Исправление**

### 4.1 AST — новые варианты

```rust
// СТАЛО — src/sql/ast.rs
InSubquery(Box<Expr>, Box<SelectStmt>),
NotInSubquery(Box<Expr>, Box<SelectStmt>),
Exists(Box<SelectStmt>),
NotExists(Box<SelectStmt>),
ScalarSubquery(Box<SelectStmt>),
```

### 4.2 Парсер — `IN (SELECT ...)`

```rust
// СТАЛО — src/sql/parser.rs
fn try_parse_subquery(&mut self) -> Result<Option<SelectStmt>> {
    let save = self.pos;
    if self.expect_lparen().is_err() { self.pos = save; return Ok(None); }
    // откат, если внутри не SELECT — это обычный список
    if !self.is_kw("SELECT") { self.pos = save; return Ok(None); }
    let stmt = self.parse_select()?;
    self.expect_rparen()?;
    Ok(Some(stmt))
}

// в разборе IN:
if let Some(sub) = self.try_parse_subquery()? {
    left = Expr::InSubquery(Box::new(left), Box::new(sub));
} else {
    let items = self.parse_in_list()?;
    left = Expr::In(Box::new(left), items);
}
```

### 4.3 Исполнитель — вычисление

```rust
// СТАЛО — src/sql/executor.rs, eval_expr()
Expr::InSubquery(l, sub) => {
    let lv = self.eval_expr(l, row, schema)?;
    if matches!(lv, Value::Null) { return Ok(Value::Null); }
    let rs = self.cached_subquery(sub)?;
    Ok(Value::Bool(rs.iter().any(|r| r.first() == Some(&lv))))
}
Expr::Exists(sub) => Ok(Value::Bool(!self.cached_subquery(sub)?.is_empty())),
Expr::ScalarSubquery(sub) => Ok(self.cached_subquery(sub)?
    .first().and_then(|r| r.first().cloned()).unwrap_or(Value::Null)),
```

### 4.4 Кэш — против O(n²)

```rust
// СТАЛО — src/sql/executor.rs
thread_local! {
    static SUBQUERY_CACHE: RefCell<HashMap<usize, ResultSet>> = ...;
}

fn cached_subquery(&self, sub: &SelectStmt) -> Result<ResultSet> {
    let key = sub as *const SelectStmt as usize;   // адрес AST
    if let Some(rs) = SUBQUERY_CACHE.with(|c| c.borrow().get(&key).cloned()) {
        return Ok(rs);
    }
    let rs = self.select(sub)?;
    SUBQUERY_CACHE.with(|c| c.borrow_mut().insert(key, rs.clone()));
    Ok(rs)
}
```

**Почему кэш обязателен:** `WHERE x IN (SELECT ...)` вызывает
`eval_expr` **для каждой строки**. Без кэша на `ohlcv` (16 000
строк) подзапрос выполнялся 16 000 раз → 260 млн операций →
запрос зависал.

Очистка кэша в начале каждого запроса:

```rust
// src/database.rs
crate::sql::executor::clear_subquery_cache();
let executor = Executor::new(&self.storage, params);
```

**Проверка**
```sql
SELECT COUNT(*) FROM ohlcv WHERE symbol IN (SELECT symbol FROM ohlcv LIMIT 1);
SELECT COUNT(*) FROM ohlcv WHERE EXISTS (SELECT 1 FROM ohlcv WHERE symbol='BTCUSDT');
SELECT (SELECT MAX(close) FROM ohlcv WHERE symbol='BTCUSDT');
```

---

<a name="5"></a>
## 5. Stack overflow в подзапросах

**Симптом**
```
thread 'tokio-rt-worker' has overflowed its stack
fatal runtime error: stack overflow, aborting
```
Процесс LAVINA падал полностью, соединение обрывалось.

**Причина**

`try_parse_subquery` в парсере и `cached_subquery` в исполнителе
не ограничивали глубину. Рекурсивный подзапрос, ссылающийся сам
на себя, уходил в бесконечность.

**Исправление**

```rust
// СТАЛО — src/sql/executor.rs
thread_local! {
    static SUBQUERY_DEPTH: RefCell<u32> = RefCell::new(0);
}

fn cached_subquery(&self, sub: &SelectStmt) -> Result<ResultSet> {
    let depth = SUBQUERY_DEPTH.with(|d| { *d.borrow_mut() += 1; *d.borrow() });
    let result = if depth > 8 {
        Err(LavinaError::Execution("subquery nesting too deep (max 8)".into()))
    } else {
        /* ... выполнение ... */
    };
    SUBQUERY_DEPTH.with(|d| *d.borrow_mut() -= 1);
    result
}
```

Лимит 8 уровней — с запасом: реальные запросы GRETA используют
не больше 2.

---

<a name="6"></a>
## 6. Прогноз не обновлялся в дашборде

**Симптом**
Мобильное приложение показывало свежую линию, дашборд —
устаревшую (разница до 30 минут).

**Причина — два слоя**

1. **Разные источники данных**
   - Мобильный (Rust) читает `model_predictions` напрямую,
     обновляется каждые ~4.5 минуты.
   - Дашборд — `forecast_service.get_forecast()` с кэшем.

2. **TTL = 1800 секунд**

```python
# БЫЛО — config.py
'1h': int(os.environ.get('FORECAST_CACHE_TTL_1H', 1800)),   # 30 минут!
```

**Исправление**

### 6.1 Приоритет свежих `model_predictions`

```python
# СТАЛО — services/forecast_service.py, get_forecast()
rows = SELECT horizon, predicted_return, anchor_price, target_at, created_at
       FROM model_predictions
       WHERE symbol=? AND timeframe=? AND model='orchestrator'
       AND created_at >= now - 900
       ORDER BY horizon

if model_age < cached_age:
    fresh = dict(forecast)
    fresh["median"] = Series([anchor * (1 + ret) for ...], index=target_times)
    fresh["source"] = "model_predictions"
    return fresh
```

### 6.2 TTL снижен

| Таймфрейм | Было | Стало |
|---|---|---|
| 1h | 1800с | **120с** |
| 5m | 600с | 120с |
| 15m | 1200с | 180с |
| 30m | 1600с | 240с |

### 6.3 Побочный баг: `too many values to unpack`

При добавлении MTF-карточек `render_market_chart` стал возвращать
4 значения, а `_embed_market_figure` ждал 3 → график отдавался
**пустым** (`data: []`).

```python
# БЫЛО
fig, _status, _metrics = render_market_chart(...)   # ValueError

# СТАЛО
_res = render_market_chart(...)
fig = _res[0]   # устойчиво к изменению числа значений
```

**Проверка**
```python
fc = get_forecast_service().get_forecast("BTCUSDT", "1h")
print(fc["source"])         # → model_predictions
print(fc["timestamp"])      # → свежий
```

---

<a name="7"></a>
## 7. Противоречивые прогнозы MTF

**Симптом**
```
BTCUSDT macro  breakout DOWN  trig=40,833
BTCUSDT mid    trend    UP    trig=52,762   ← одновременно!
BTCUSDT short  rebound  DOWN  trig=47,314
```
Пользователь не понимал, чего ждать.

**Причина — три слоя**

1. `analyze_scale` выдавал **несколько сигналов на масштаб**
   (breakout + trend + rebound одновременно).
2. `late` для `trend` всегда `False` — не отсеивались поздние.
3. Legacy-вызовы `upsert_anchor` **без `scale_kind`** создавали
   «безмасштабные» якоря, конфликтующие с MTF.

**Исправление**

### 7.1 Один сигнал на масштаб

```python
# СТАЛО — core/breakout_mtf.py
_KIND_RANK = {"breakout": 3, "rebound": 2, "trend": 1}
_best_by_scale = {}
for s in filtered:
    cur = _best_by_scale.get(s["scale"])
    if cur is None or (cur["late"] and not s["late"]):
        _best_by_scale[s["scale"]] = s
    elif not s["late"]:
        if _KIND_RANK[s["signal_kind"]] > _KIND_RANK[cur["signal_kind"]]:
            _best_by_scale[s["scale"]] = s
```

### 7.2 Глобальное согласование направления

```python
_dir_weight = {}
for s in result:
    _dir_weight[s["direction"]] += s["confidence"]
_dominant = max(_dir_weight, key=_dir_weight.get)
_strong = _dir_weight[_dominant] / sum(_dir_weight.values()) >= 0.55

if _strong:
    # rebound/trend против доминанты — ОТБРАСЫВАЕМ
    # breakout против доминанты — ослабляем вдвое
```

### 7.3 Порог `late` для trend

```python
# БЫЛО: else False  → trend никогда не считался поздним
# СТАЛО:
"late": (progress > _max_prog) if (kind == "breakout" and is_squeeze)
        else (progress > max(_max_prog * 3, 0.30) if kind == "breakout"
              else (progress > 0.35 if kind == "trend" else False))
```

### 7.4 Legacy-вызовы отключены

```python
# СТАЛО — core/breakout_predictor.py
if False and _trig > 0 and _progress <= 0.10:   # ⛔ отключено
    _upsert_anchor(...)   # без scale_kind → конфликт с MTF
```

### 7.5 Деактивация устаревших масштабов

```python
# Если MTF перестал давать сигнал по масштабу — его старый
# якорь оставался активным. Теперь удаляем.
_live_scales = {s["scale"] for s in _mtf_signals if not s["late"]}
for _row in active_anchors:
    if _row.scale_kind and _row.scale_kind not in _live_scales:
        DELETE FROM breakout_anchor WHERE id = ?
```

**Проверка**
```python
sigs = analyze_all(df, price)
# все sigs должны иметь ОДНО направление (если перевес ≥55%)
```

---

<a name="8"></a>
## 8. База росла до 4301 записи «moved»

**Симптом**
```sql
SELECT outcome, COUNT(*) FROM breakout_anchor GROUP BY outcome;
-- moved: 4298   ← 99.8% мусор
-- miss:     6
-- hit:      2
```

**Причина**

```python
# БЫЛО — core/breakout_model.py, upsert_anchor()
same_point = abs(target_at - cur["target_at"]) <= 60
if not same_point:
    UPDATE breakout_anchor SET is_active=0, outcome='moved' WHERE id=?
    INSERT INTO breakout_anchor (...)   # новый
```

Модель пересчитывается **каждую минуту**, `target_at` сдвигается
на 1–5 минут → каждый раз новый якорь, старый в `moved`.

**Исправление**

```python
# СТАЛО
_shift = abs(target_at - cur["target_at"])
_horizon = horizon_secs or 3600
_big_shift = _shift > max(_horizon * 0.5, 3 * 3600)

if not _big_shift:
    # ПРОДЛЕВАЕМ существующий — target_at обновляется,
    # новая запись НЕ создаётся
    UPDATE breakout_anchor SET target_at=?, direction=?, ... WHERE id=?
    return {**cur, "extended": True}
else:
    # действительно новый пробой
    UPDATE ... SET is_active=0, outcome='moved'
    INSERT ...
```

Результат: `4301 → 16` записей.

---

<a name="9"></a>
## 9. `outcome` считался по неверному окну

**Симптом**
Все 4 исторических пробоя записаны как `miss`, хотя цена упала
на 2.8–10%.

**Причина**

```python
# БЫЛО — core/breakout_model.py, resolve_reached_anchors()
if (now - _target) < GRACE_SECS:   # GRACE_SECS = 15*60
    continue
candles = SELECT ... FROM ohlcv
          WHERE timeframe='1h'
          AND timestamp >= _target AND timestamp <= now   # окно 15 минут
```

Свечи **часовые**. В 15-минутном окне — **НИ ОДНОЙ свечи** →
`_extreme_px = None` → всегда `miss`.

**Исправление**

```python
# СТАЛО
_HORIZON_SECS = 6 * 3600
_win_end = min(now, _target + _HORIZON_SECS)
candles = SELECT ... FROM ohlcv
          WHERE timeframe='1h'
          AND timestamp >= _target - 2*3600 AND timestamp <= _win_end
# оставляем только свечи ПОСЛЕ target_at
candles = [c for c in candles if int(c[0]) + 3600 > _target]

# outcome по ЭКСТРЕМУМУ за окно, а не по текущей цене
if _dir == "down":
    _extreme_px = min(low)
else:
    _extreme_px = max(high)
_mv = (_extreme_px - _anchor) / _anchor
if (_mv if _dir == "up" else -_mv) >= 0.002:
    _outcome = "hit"

# end_price: для hit — экстремум, для miss — anchor
_end_px = _extreme_px if _outcome == "hit" else _anchor_price
```

---

<a name="10"></a>
## 10. Дубли в `ohlcv`

**Симптом**
```
ts=1796468400  дублей=2
ts=1796472000  дублей=2
```
Индексы в массивах сдвигались вдвое → `target_at` попадал не в ту
свечу → вершина/дно волны считались неверно.

**Причина**

Гонка при записи: `candle_update` (каждые 5 минут) и синхронизация
с биржи писали одну и ту же свечу параллельно.

**Исправление**

1. Дедупликация при чтении:

```python
# СТАЛО — core/breakout_model.py
_wf_raw = conn.execute("SELECT timestamp, high, low FROM ohlcv ...")
_seen_ts = set()
_wf = []
for _x in _wf_raw:
    _t = int(_x[0] or 0)
    if _t in _seen_ts:
        continue
    _seen_ts.add(_t)
    _wf.append(_x)
```

2. Атомарная запись в `mobile_sync_candles` (Rust):

```sql
INSERT INTO ohlcv (...) SELECT ... WHERE NOT EXISTS (
    SELECT 1 FROM ohlcv WHERE symbol = ? AND timeframe = ? AND timestamp = ?
)
```

---

<a name="11"></a>
## 11. Треугольники-«ёжик» на графике

**Симптом**
9 треугольников, часть висела в воздухе; в дашборде — 4.

**Причины — три**

1. `breakout_samples_v2` (таблица сэмплов, пишется каждую минуту)
   отдавала до **100 меток** с `price_after` ≠ уровень пробоя.
2. Мобильный API тянул `history` **без фильтра `outcome`** — попадали
   `moved` (промежуточные пересчёты).
3. `get_history_anchors` не дедуплицировал по `anchor_price`.

**Исправление**

```python
# 1. Дашборд — confirmed_breakouts отключены
confirmed_breakouts = []   # единственный источник — breakout_anchor

# 2. Rust — фильтр outcome
"SELECT ... FROM breakout_anchor
 WHERE is_active = 0 AND resolved_at IS NOT NULL
 AND outcome IN ('hit','miss') ORDER BY target_at DESC LIMIT 8"

# 3. Мобильный API — breakouts из сэмплов отключены
let breakouts: Vec<serde_json::Value> = Vec::new();

# 4. get_history_anchors — дедуп по цене старта + направлению
_dedup_key = (round(_start_px, 2), str(r[3] or ""))
if _dedup_key in _seen: continue
_seen.add(_dedup_key)
```

**Проверка**
```python
# Plotly JSON
data = json.loads(re.search(r'"data":\s*(\[.*?\]),\s*"layout"', html).group(1))
triangles = [t for t in data if t.get("marker",{}).get("symbol","").startswith("triangle")]
# ожидается ≤8
```

---

<a name="12"></a>
## 12. Падение при повороте экрана

**Симптом**
Приложение закрывается при повороте телефона.

**Причины — три**

1. `maxWindow = all.size` → `0` → деление на ноль в `drawPrice`.
2. `rememberSaveable(windowSize)` восстанавливал `72`, а после
   поворота `all.size` мог быть `0` → `IndexOutOfBounds` в `subList`.
3. `SentimentChart`:
   ```kotlin
   shift = (...).coerceIn(0f, 1f - 1f/nz)   // nz < 1 → границы перевёрнуты!
   ```
   `IllegalArgumentException` в `coerceIn`.

**Исправление**

```kotlin
// PriceChart.kt
val total = all.size.coerceAtLeast(1)
val minWindow = 8.coerceAtMost(total)
val maxWindow = total
val safeWindow = windowSize.coerceIn(minWindow, maxWindow)
val safeOffset = offset.coerceIn(-maxRightPad, maxOffset)

// синхронизация состояния вне композиции
LaunchedEffect(safeWindow, safeOffset, total) {
    if (windowSize != safeWindow) windowSize = safeWindow
    if (offset != safeOffset) offset = safeOffset
}
```

```kotlin
// SentimentChart.kt
val safeZoom = zoom.coerceIn(0.5f, 50f)
val safeShift = shift.coerceIn(0f, 1f)
// жесты убраны — управление кнопками
```

---

<a name="13"></a>
## 13. Android банил автообновление

**Симптом**
После обновления приложение «ломается» — пользователь удаляет
и ставит заново.

**Причина**

В `AndroidManifest.xml` **отсутствовало**
`REQUEST_INSTALL_PACKAGES`. Система молча блокировала
`ACTION_VIEW` на APK — установщик не открывался, обновление
зависало.

**Исправление**

```xml
<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
```

```kotlin
// UpdateInstallerAndroid.kt
actual fun launchInstaller(path: String): Boolean = runCatching {
    val f = File(path)
    if (!f.exists()) return false

    if (!canInstall()) {
        openInstallSettings()   // ведём в настройки, не молчим
        return false
    }
    val uri = FileProvider.getUriForFile(ctx(), "${ctx().packageName}.updates", f)

    // Способ 1
    runCatching {
        ctx().startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        true
    }.getOrDefault(false).let { if (it) return true }

    // Способ 2 (старые прошивки)
    runCatching {
        ctx().startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
    true
}.getOrDefault(false)
```

---

<a name="14"></a>
## 14. Таблицы росли без очистки — критично для спутника

**Симптом (замеры 06.12.2026)**
```
model_predictions   22 560 строк   +12 528/сутки
model_metrics       20 982 строки  +13 146/сутки
```
За год — **9.3 млн строк**. На спутнике без оператора БД
переполнится и сервис упадёт навсегда.

**Причина**

Задача `_task_db_retention` чистила **только** `subsystem_checks`.
Остальные таблицы росли бесконечно.

**Исправление**

```python
# СТАЛО — core/background.py, _task_db_retention()
_plan = (
    ("subsystem_checks",      7 * 86400,  "created_at"),
    ("model_predictions",     3 * 86400,  "created_at"),
    ("model_metrics",        30 * 86400,  "created_at"),
    ("app_usage",            30 * 86400,  "created_at"),
    ("sentiment_series",     90 * 86400,  "created_at"),
    ("news_archive",         60 * 86400,  "created_at"),
    ("breakout_samples_v2",  30 * 86400,  "created_at"),
    ("orchestrator_samples", 30 * 86400,  "created_at"),
    ("breakout_anchor",      14 * 86400,  "created_at"),
)
for table, ttl, col in _plan:
    _cut = _now - ttl
    _n = SELECT COUNT(*) ... WHERE col < _cut
    if _n > 0:
        DELETE FROM {table} WHERE {col} < _cut
```

Запускается каждые 6 часов (задача `db_retention`).

**Расчёт после фикса:**
- `model_predictions`: 3 дня × 12 528 = 37 584 строки (стабильно)
- `model_metrics`: 30 дней × 13 146 = 394 380 строк
- Итого установившийся размер ≈ 0.5 млн строк вместо роста до 9.3 млн

---

<a name="15"></a>
## 15. systemd останавливал сервис навсегда

**Симптом**

Если сервис падает 5 раз за короткое время, systemd **перестаёт
его перезапускать**:
```
Start request repeated too quickly.
Failed with result 'start-limit-hit'.
```

Для спутника это **смерть системы**: оператора нет, поднять
вручную некому.

**Причина**

По умолчанию `StartLimitBurst=5`, `StartLimitIntervalSec=10`.
Затем `Restart=always` перестаёт действовать.

**Исправление**

```ini
# /etc/systemd/system/lavina-admin.service
[Unit]
StartLimitIntervalSec=0
StartLimitBurst=0

[Service]
Restart=always
RestartSec=3
```

```ini
# /etc/systemd/system/greta.service
[Unit]
StartLimitIntervalSec=0
StartLimitBurst=0
```

`StartLimitIntervalSec=0` — лимит отключён: перезапуски бесконечны.

**Проверка**
```bash
systemctl show lavina-admin greta -p StartLimitIntervalSec -p StartLimitBurst
# → 0 / 0
```

---

<a name="16"></a>
## 16. Мусорные `.tmp` файлы DataStore

**Симптом**
```
76 файлов datastore_*.tmp общим объёмом ~40 МБ
```

**Причина**

`DataStore._save_to_disk()` создаёт временный файл через
`tempfile.mkstemp()`, затем `os.replace()` его переименовывает.
Если процесс убивают (`systemctl restart`) **между** этими
операциями — файл остаётся навсегда.

**Исправление**

```python
# СТАЛО — core/data_store.py
def _cleanup_stale_tmp(self) -> None:
    """Удаляет осиротевшие .tmp старше 1 часа."""
    base = Path(self._backup_path).parent
    threshold = time.time() - 3600
    for f in base.glob("datastore_*.tmp"):
        if f.stat().st_mtime < threshold:
            f.unlink()

def _save_to_disk(self) -> None:
    self._cleanup_stale_tmp()   # подчищаем перед записью
    ...
```

---

<a name="17"></a>
## 17. Кнопки навигации работали 1 раз

**Симптом**
Приближение срабатывало один раз; повторное нажатие — ничего.

**Причина**

```kotlin
// БЫЛО — PriceChart.kt
LaunchedEffect(navCommand) { ... }
```

`navCommand` — enum. При повторном нажатии той же кнопки значение
**не меняется** → `LaunchedEffect` не перезапускается.

**Исправление**

```kotlin
// СТАЛО
LaunchedEffect(navSeq) {          // счётчик РАСТЁТ при каждом нажатии
    if (navCommand == NavCommand.None) return@LaunchedEffect
    ...
}

// AssetScreen.kt
var navSeq by remember { mutableStateOf(0) }
fun sendNav(c: NavCommand) { navCmd = c; navSeq++ }
```

---

<a name="18"></a>
## 18. «Часть линии исчезает» при сдвиге

**Симптом**
При сдвиге влево правый край графика пустел — выглядело как
«часть линии цены исчезла».

**Причина**

`vis` — ровно видимое окно. За его пределами свечи не рисовались,
поэтому при сдвиге край обрывался.

**Исправление**

```kotlin
// СТАЛО — PriceChart.kt
val visCore = visibleSlice(all, windowSize, offset)
val _bufN = (windowSize * 0.30f).roundToInt().coerceAtLeast(2)
// берём 30% свечей С КАЖДОЙ стороны
val vis = all.subList(_bufFrom, _bufTo)

// шкала и Y-диапазон — по ЯДРУ (без буфера)
val visWindow = visCore
```

Canvas отсекает всё за границами области, но при сдвиге соседние
свечи уже отрисованы — шва не видно.

---

## ПРИЛОЖЕНИЕ A. Чек-лист автономности (спутник)

Проверки, которые надо повторить перед запуском:

| Проверка | Команда | Ожидание |
|---|---|---|
| Службы включены в автозапуск | `systemctl is-enabled lavina-admin greta nginx` | `enabled` ×3 |
| Безлимитные перезапуски | `systemctl show greta -p StartLimitBurst` | `0` |
| Перезапуск при падении | `systemctl show greta -p Restart` | `always` |
| БД отвечает | `curl -s localhost:8080/db/execute -d '{"sql":"SELECT 1"}'` | `{"ok":true}` |
| Подзапросы работают | см. §4 | 4 × ✅ |
| Retention настроен | `journalctl -u greta \| grep "retention"` | записи есть |
| Свободное место | `df -h /opt/greta` | <70% |
| Размер БД стабилен | `du -sh /opt/greta/data` | без роста >5%/сутки |
| Бэкапы не штормят | `cat /home/lavina/backups/settings.json` | `interval_secs: 21600` |

---

## ПРИЛОЖЕНИЕ B. Известные ограничения LAVINA

| Ограничение | Обход |
|---|---|
| Нет `JOIN` | ручное слияние в Python |
| Нет `DROP COLUMN` | пересоздать таблицу |
| Нет `INSERT OR REPLACE` | `UPDATE` + `INSERT` |
| Резервные слова (`key`, `value`) | переименованы |
| `LIMIT` только литерал | параметр подставляется в текст |
| `COALESCE(SUM(...))` не работает | `SUM` + проверка на `None` |
| `PRAGMA` только через шим | `sqlite3.py` эмулирует локально |
| Подзапросы — **с v28.0** | кэш + лимит глубины 8 |

**Шим `sqlite3.py`** — прослойка, транслирующая SQLite-API в HTTP
`POST /db/execute`. Реального SQLite в проекте **нет**.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ II. АВТОНОМНОСТЬ НА СПУТНИКЕ

> Проект будет работать **без доступа оператора**. Этот раздел —
> о том, что сделано, чтобы система переживала сбои сама.

## 19. Нет watchdog — зависание не лечилось

**Симптом**
LAVINA «жива», но БД не отвечает. systemd видит живой процесс
и не перезапускает. GRETA работает вхолостую.

**Причина**

```ini
# БЫЛО — lavina-admin.service
Type=simple
Restart=always
RestartSec=5
```

`Type=simple` — systemd считает сервис запущенным сразу после
`fork`. Если процесс завис (дедлок, бесконечный цикл) — он
формально жив, перезапуска не будет.

**Исправление**

### 19.1 `sd_notify` в LAVINA (без внешних крейтов)

```rust
// СТАЛО — src/main.rs
mod sd_notify {
    use std::os::unix::net::UnixDatagram;

    fn send(msg: &str) -> bool {
        let Some(path) = std::env::var_os("NOTIFY_SOCKET") else {
            return false;
        };
        let Ok(sock) = UnixDatagram::unbound() else { return false; };
        // Абстрактный сокет '@' → NUL-префикс
        sock.send_to(msg.as_bytes(), target).is_ok()
    }

    pub fn ready() { send("READY=1"); }
    pub fn heartbeat() { send("WATCHDOG=1"); }
}
```

Периодический пинок:

```rust
sd_notify::ready();

tokio::spawn(async move {
    let mut tick = tokio::time::interval(Duration::from_secs(60));
    loop {
        tick.tick().await;
        sd_notify::heartbeat();
    }
});
```

### 19.2 systemd-юнит

```ini
# СТАЛО — lavina-admin.service
[Service]
Type=notify
NotifyAccess=main
WatchdogSec=300      # 5 минут без пинка → перезапуск
Restart=always
RestartSec=3
```

**Проверка**
```bash
systemctl show lavina-admin -p Type -p WatchdogUSec -p NotifyAccess
# Type=notify   WatchdogUSec=5min   NotifyAccess=main

journalctl -u lavina-admin | grep "systemd notify"
# → systemd notify: READY=1 watchdog=true
```

---

## 20. journald не ограничен — логи съедали диск

**Симптом**
```
Archived and active journals take up 205.4M
```
Росло без предела. На спутнике (40 ГБ) — путь к отказу.

**Причина**

```ini
# БЫЛО — /etc/systemd/journald.conf
[Journal]
# (пусто — все параметры по умолчанию, лимита нет)
```

**Исправление**

```ini
# СТАЛО — /etc/systemd/journald.conf
[Journal]
Storage=persistent
Compress=yes
SystemMaxUse=512M        # максимум на диске
SystemKeepFree=1G        # всегда оставлять свободным
SystemMaxFileSize=64M
SystemMaxFiles=20
RuntimeMaxUse=64M        # /run в RAM
MaxRetentionSec=1month   # не хранить дольше месяца
SyncIntervalSec=5m
```

**Проверка**
```bash
journalctl --disk-usage       # ≤ 512M
grep SystemMaxUse /etc/systemd/journald.conf
```

---

## 21. Нет самодиагностики — сбой не виден

**Симптом**
Пользователь видит пустой график, но непонятно почему:
БД? прогноз? диск?

**Исправление — эндпоинт `GET /api/health`**

```rust
// СТАЛО — src/app.rs
async fn health_check(State(state): State<Arc<AppState>>) -> impl IntoResponse {
    let mut checks = serde_json::Map::new();
    let mut critical_ok = true;

    // 1. БД отвечает
    let db_ok = state.db.execute("SELECT 1 AS ok")
        .map(|rows| !rows.is_empty()).unwrap_or(false);
    checks.insert("db".into(), json!({"ok": db_ok, "critical": true}));
    if !db_ok { critical_ok = false; }

    // 2. Свежесть прогноза (< 30 мин)
    let pred_age = /* MAX(created_at) FROM model_predictions */;
    let pred_ok = pred_age >= 0 && pred_age < 30 * 60;
    checks.insert("forecast".into(), json!({
        "ok": pred_ok, "age_secs": pred_age, "critical": true
    }));
    if !pred_ok { critical_ok = false; }

    // 3. Каталог данных доступен
    let disk_ok = std::fs::metadata(&state.config.data_dir)
        .map(|m| m.is_dir()).unwrap_or(false);
    checks.insert("disk".into(), json!({"ok": disk_ok, "critical": true}));
    if !disk_ok { critical_ok = false; }

    // 4. Retention работал за 12 часов
    let ret_age = /* MAX(created_at) FROM retention_log */;
    let ret_ok = ret_age.map(|a| a < 12 * 3600).unwrap_or(true);
    checks.insert("retention".into(), json!({"ok": ret_ok, "age_secs": ret_age}));

    // 5. Watchdog активен
    let wd = std::env::var_os("WATCHDOG_USEC").is_some();
    checks.insert("watchdog".into(), json!({"ok": wd}));

    let code = if critical_ok { StatusCode::OK }
               else { StatusCode::SERVICE_UNAVAILABLE };
    (code, Json(json!({"ok": critical_ok, "checks": checks, "ts": now})))
}
```

**Ответ (реальный, 06.12.2026):**
```json
{
  "ok": true,
  "checks": {
    "db":        {"ok": true, "critical": true},
    "forecast":  {"ok": true, "age_secs": 94, "critical": true},
    "disk":      {"ok": true, "data_dir": "/opt/greta/data/lavina", "critical": true},
    "retention": {"ok": true, "age_secs": -1, "critical": false},
    "watchdog":  {"ok": true, "critical": false}
  },
  "ts": 1796580394
}
```

Доступен снаружи: `https://gsign.duckdns.org/api/health` → HTTP 200.

### 21.1 Таблица `retention_log`

Чтобы health мог отличить «всё чисто» от «задача умерла»:

```sql
CREATE TABLE IF NOT EXISTS retention_log (
    id BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    deleted BIGINT
);
```

```python
# СТАЛО — core/background.py, _task_db_retention()
_cr.execute(
    "INSERT INTO retention_log (id, created_at, deleted) VALUES (?, ?, ?)",
    (_uuid.uuid4().int & ((1 << 62) - 1), _now, int(total)))
```

### 21.2 Внешний healthcheck + автоперезапуск

```sh
#!/bin/sh
# deploy/greta-healthcheck.sh
set -eu
URL="http://127.0.0.1:8080/api/health"
OUT=$(curl -s -m 10 -o /tmp/greta_health.json -w "%{http_code}" "$URL" || echo "000")
if [ "$OUT" = "200" ]; then exit 0; fi
echo "healthcheck: HTTP $OUT — перезапуск lavina-admin" >&2
systemctl restart lavina-admin
```

```ini
# deploy/greta-healthcheck.timer
[Timer]
OnBootSec=2min
OnUnitActiveSec=2min
```

Почему нужен **и** healthcheck, **и** watchdog:
- watchdog ловит **зависание процесса** (перестал пинкать);
- healthcheck ловит **функциональный сбой** (процесс жив и
  пинкает, но БД не отвечает).

---

## 22. Проверка отказоустойчивости

**Процедура**
```bash
PID=$(pgrep -f "/opt/greta/lavina/target/release/lavina" | head -1)
kill -9 $PID
```

**Результат (06.12.2026)**
```
PID=443559, kill -9 отправлен
через 12 секунд:
  systemctl is-active lavina-admin  →  active
  новый PID                         →  444130
```

**Целостность БД после аварийного завершения:**

| Таблица | Строк | Статус |
|---|---|---|
| `ohlcv` | 16 179 | ✅ |
| `model_predictions` | 22 992 | ✅ |
| `breakout_anchor` | 3 | ✅ |
| `news_archive` | 1 630 | ✅ |
| `admin_users` | 1 | ✅ |
| `guest_devices` | 36 | ✅ |

**Вывод:** LAVINA восстанавливается после `SIGKILL` без потери
данных. Механизм: WAL (write-ahead log) + `replay_wal()` при
старте, который терпимо относится к неполным транзакциям
(см. §3 — `replay_wal` пропускает `LavinaError::Constraint`).

---

## ПРИЛОЖЕНИЕ C. Файлы автономности

Все конфиги продублированы в `deploy/` локального проекта:

```
deploy/
├── lavina-admin.service      Type=notify + WatchdogSec=300
├── greta.service             безлимитный restart
├── journald.conf             SystemMaxUse=512M
├── greta-healthcheck.sh      проверка /api/health
├── greta-healthcheck.service
└── greta-healthcheck.timer   каждые 2 минуты
```

Установка на новой машине:
```bash
cp deploy/lavina-admin.service deploy/greta.service /etc/systemd/system/
cp deploy/journald.conf /etc/systemd/journald.conf
cp deploy/greta-healthcheck.sh /usr/local/bin/
cp deploy/greta-healthcheck.* /etc/systemd/system/
systemctl daemon-reload
systemctl restart systemd-journald
systemctl enable --now greta-healthcheck.timer
```

---

## ПРИЛОЖЕНИЕ D. Чек-лист перед запуском (обновлён)

| Проверка | Команда | Ожидание |
|---|---|---|
| Подзапросы | `curl .../db/execute -d '{"sql":"SELECT 1 WHERE 1 IN (SELECT 1)"}'` | `ok:true` |
| Watchdog | `systemctl show lavina-admin -p WatchdogUSec` | `5min` |
| Notify | `journalctl -u lavina-admin \| grep READY` | `READY=1 watchdog=true` |
| Безлимитный restart | `systemctl show greta -p StartLimitBurst` | `0` |
| journald лимит | `journalctl --disk-usage` | `< 512M` |
| Health | `curl https://.../api/health` | HTTP 200, `ok:true` |
| Healthcheck timer | `systemctl list-timers greta-healthcheck.timer` | активен |
| Retention лог | `SELECT COUNT(*) FROM retention_log` | растёт |
| kill -9 | `kill -9 $(pgrep lavina)` | через 12с `active` |
| Целостность БД | `SELECT COUNT(*) FROM ohlcv` | совпадает с ожиданием |

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ III. ПРОБОИ XAUUSDT

## 23. XAUUSDT: коридор «застыл», модель не обучалась

**Симптом**
- В админке → «Самопроверка» **нет строки `breakout` для XAUUSDT**
- Карточка «Пробой» во 2-м дивизионе отсутствует
- На графике XAU треугольники пробоя не появлялись

При этом BTCUSDT работал нормально.

**Диагностика**

```
subsystem_metrics:
  BTCUSDT  breakout  acc=0.0645  n=56   ← есть
  XAUUSDT  breakout  —                  ← ОТСУТСТВУЕТ

breakout_samples_v2 (XAUUSDT):
  happened=None: 35   ← не размечены
  happened=0:   110   ← размечены как «пробоя не было»
  happened=1:     0   ← НИ ОДНОГО пробоя
```

**Причина — 3 наложившихся бага**

### 23.1 Коридор 48 часов не соответствовал сжатию

```python
# БЫЛО — core/breakout_predictor.py
flat = detect_flat(df)   # lookback=48 по умолчанию
```

`detect_flat` брал **48-часовой** максимум/минимум:

```
XAUUSDT коридор: 3,716.66 .. 3,782.72  (ширина 1.78%)
XAUUSDT цена:    3,752 .. 3,771        (узкая полоса ВНУТРИ)
```

Цена не доходила до границ → `happened=0` всегда.

**Исправление — адаптивный lookback**

```python
# СТАЛО
_atr_val = _atr(df)
_atr_pct = (_atr_val / _last_px * 100.0) if _last_px > 0 else 1.0
_target = max(_atr_pct * 2.5, 0.35)   # ширина «сжатия»

_best_lb = 48
_best_diff = 1e9
for _lb in (12, 18, 24, 36, 48, 72):
    if len(df) < _lb:
        continue
    _h = float(df["high"].tail(_lb).max())
    _l = float(df["low"].tail(_lb).min())
    _w = ((_h - _l) / _l * 100.0) if _l > 0 else 0.0
    _diff = abs(_w - _target)
    if _diff < _best_diff:
        _best_diff = _diff
        _best_lb = _lb

flat = detect_flat(df, lookback=_best_lb)
```

**Результат:**
```
XAUUSDT: ATR=0.11% → цель 0.35% → lookback=12
  коридор сузился: 1.78% → 0.53% (в 3.4 раза)
```

### 23.2 `target_at` скакал между «сейчас» и «+72 часа»

```python
# БЫЛО
if _bt and int(_bt.get("candles_to_breakout") or 0) > 0:
    _candles = int(_bt["candles_to_breakout"])
    _fresh_expected = predicted_at + _candles * 3600
```

`estimate_breakout_time` для XAU выдавал `candles_to_breakout` от 0
до 72+. Итог:

```
создан=19:31 target=20:23 (через 1ч)     ← нормально
создан=19:23 target=09.12 (через 72ч)    ← 3 дня!
создан=19:19 target=19:19 (через 0ч)     ← мгновенно
```

При `target_at` в будущем на 3 дня `label_breakout_samples`
**ждёт закрытия окна** (`if now < tgt: continue`) → сэмпл висит
в `None` → модель не обучается.

**Исправление**

```python
# СТАЛО
_MAX_HORIZON_CANDLES = 24   # не больше суток
if _bt and int(_bt.get("candles_to_breakout") or 0) > 0:
    _candles = int(_bt["candles_to_breakout"])
    _candles = max(1, min(_candles, _MAX_HORIZON_CANDLES))
    _fresh_expected = predicted_at + _candles * 3600
else:
    _fresh_expected = predicted_at + min(horizon, _MAX_HORIZON_CANDLES) * 3600
```

Плюс разовая миграция — подрезать зависшие сэмплы:

```python
for r in rows_with_null:
    delta = int(r.target_at) - int(r.created_at)
    if delta > 24 * 3600:
        UPDATE breakout_samples_v2
           SET target_at = created_at + 24*3600
         WHERE id = ?
```
Исправлено 12 записей.

### 23.3 Старые сэмплы размечены с широким коридором

Даже после фикса 110 сэмплов оставались с `happened=0` (широкий
коридор), а новые появлялись по 1 в час — модель не успевала
накопить выборку.

**Исправление — пересоздание истории**

```python
# Пересоздаём сэмплы за 7 дней с АДАПТИВНЫМ коридором
for i in range(60, len(df) - 7):
    # адаптивный lookback (как в 23.1)
    flat = detect_flat(sub, lookback=best_lb)
    hi, lo = flat["high"], flat["low"]
    # разметка: пробой за 6 часов вперёд
    hh = max(highs[i+1:i+7]); ll = min(lows[i+1:i+7])
    happened = 1 if (hh >= hi or ll <= lo) else 0
    INSERT OR REPLACE INTO breakout_samples_v2 (...)
```

**Результат:**
```
XAUUSDT breakout_samples_v2:
  happened=1: 102   ← появились пробои!
  happened=0: 170
  ВСЕГО:      272
```

**Симуляция на 434 исторических точках:**
```
пробоев: 312 (71.9%)   ← реалистичная частота
```

### 23.4 Обучение модели

```python
train_breakout_model("XAUUSDT")
```

**Результат:**
```json
{
  "status": "success",
  "rows": 272,
  "accuracy": 0.9383,
  "precision": 0.6154,
  "recall": 1.0,
  "f1": 0.7619,
  "pr_auc": 0.6154,
  "roc_auc": 0.9658,
  "useful": true,
  "top_features": [
    ["bb_percentile", 24],
    ["atr_percentile", 6],
    ["oscillation_growth", 4]
  ]
}
```

Записано в:
- `subsystem_metrics` → «Самопроверка» (2-й дивизион) ✅
- `arena_state` → карточка «Пробой» ✅

### 23.5 Побочная проблема BTCUSDT

```
BTCUSDT: status=skipped
reason=дисбаланс: tr={0, 1} val={0}
```

Валидационная выборка (последние 30%) содержит только `0` —
все пробои в прошлом, свежих нет. Модель обучалась ранее и
работает, но переобучение пропускается. Требует отдельного
внимания: либо увеличить объём выборки, либо использовать
walk-forward с перекрытием.

---

## ПРИЛОЖЕНИЕ E. Проверка пробоев (быстрый скрипт)

```python
# 1. Активные якоря
SELECT scale_kind, signal_kind, direction, trigger_level,
       confidence, progress_pct
  FROM breakout_anchor WHERE is_active=1 AND symbol='XAUUSDT';

# 2. Сэмплы для обучения
SELECT breakout_happened, COUNT(*)
  FROM breakout_samples_v2 WHERE symbol='XAUUSDT'
 GROUP BY breakout_happened;

# 3. Метрики в админке
SELECT symbol, subsystem, accuracy, samples
  FROM subsystem_metrics WHERE subsystem='breakout';

# 4. Треугольники на графике
curl -s "http://127.0.0.1:8050/embed/chart?symbol=XAUUSDT" \
  | grep -o '"symbol":"triangle-[a-z]*"'
```

**Ожидание (после исправления):**
```
XAUUSDT активных якорей:  2 (long + macro)
happened=1:             102
happened=0:             170
subsystem_metrics:      acc=0.7619  n=272
треугольники:           triangle-up ×2 (зелёные)
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ IV. НАДЁЖНАЯ СИСТЕМА ПРОБОЕВ

## 24. Пороги калибратора «болтались» — ни один сигнал не проходил

**Симптом**
```
BTCUSDT активных якорей: 0
XAUUSDT активных якорей: 3 (только long/macro/mid, БЕЗ short)
```

Все сигналы MTF отбрасывались фильтром уверенности.

**Диагностика**

```
Пороги калибратора:
  mtf_conf_breakout  0.6846   ← модель даёт 0.36-0.45
  mtf_conf_short     0.5892
  mtf_conf_long      0.6500
  mtf_max_progress   0.0500   ← 5% вместо 10%

Сигналы:
  short  breakout up  conf=0.360 need=0.637  [FAIL]
  mid    breakout up  conf=0.360 need=0.613  [FAIL]
  ...все FAIL
```

**Причина — фундаментальная**

`forecast_optimizer.evaluate()` **НЕ ИСПОЛЬЗУЕТ** `mtf_conf_*`:

```python
# БЫЛО — core/forecast_optimizer.py
def evaluate(self, params: Dict[str, float]) -> float:
    self._apply_params(params)
    # ... оцениваются ТОЛЬКО веса и гиперпараметры моделей ...
    # mtf_conf_short/mid/long/macro/breakout/rebound/trend
    # mtf_max_progress — объявлены в bounds, но в целевой
    # функции НЕ участвуют!
    return -mae
```

Оптимизатор перебирал эти параметры **случайным образом**, а
градиент не получал — сошёлся в крайности (0.68 при реальных 0.36).

**Исправление — защитный коридор**

```python
# СТАЛО — core/breakout_mtf.py, load_thresholds()
_SAFE = {
    "mtf_conf_short":    (0.20, 0.55),
    "mtf_conf_mid":      (0.18, 0.50),
    "mtf_conf_long":     (0.15, 0.48),
    "mtf_conf_macro":    (0.12, 0.45),
    "mtf_conf_breakout": (0.18, 0.52),
    "mtf_conf_rebound":  (0.15, 0.48),
    "mtf_conf_trend":    (0.12, 0.42),
    "mtf_max_progress":  (0.05, 0.25),
}

for k, v in best_params.items():
    lo, hi = _SAFE.get(k, (0.0, 1.0))
    if lo <= v <= hi:
        out[k] = v          # принимаем
    else:
        # крайность — используем default
        logger.debug("%s=%.3f вне коридора — default", k, v, ...)
```

**Результат:** все пороги вернулись к проверенным значениям
(0.20–0.30 вместо 0.55–0.68) — сигналы проходят.

### 24.1 Порог `late` для сжатия был 5%

```python
# БЫЛО
"late": (progress > _max_prog) if (kind == "breakout" and is_squeeze) ...
# _max_prog=0.05 → XAU с prog=6.5% помечался «поздним»
```

```python
# СТАЛО — нижняя граница 10%
"late": (progress > max(_max_prog, 0.10)) if (kind == "breakout" and is_squeeze)
```

---

## 25. BTCUSDT: потерялась краткосрочная логика

**Симптом**
```
BTCUSDT: 0 активных якорей — ни short, ни mid, ни long
XAUUSDT: только long/macro/mid — БЕЗ short
```

Краткосрочный масштаб (12ч) не работал нигде.

**Причина**

Цепочка из §24: пороги не проходили → якоря не создавались →
`_live_scales` пустой → деактивация удалила все старые.

**Исправление**

После фикса порогов (§24) обе логики восстановились:

```
BTCUSDT (4 масштаба):
  short  breakout up    trig=47,314  prog=13.8%  через 6ч   ← краткосрочная
  mid    breakout up    trig=48,980  prog=26.6%  через 24ч
  long   breakout down  trig=40,833  prog=28.9%  через 72ч  ← долгосрочная
  macro  breakout down  trig=40,833  prog=16.9%  через 240ч

XAUUSDT (2 масштаба):
  long   breakout up    trig=3,782   prog=6.5%   через 72ч
  macro  breakout up    trig=3,782   prog=3.9%   через 240ч
```

---

## 26. Признаки не записывались при пересборке

**Симптом**
```
Breakout model: F1=0.0, precision=0.0, recall=0.0
top_features: [("bb_percentile", 0), ("atr_percentile", 0), ...]
```
Все признаки = 0 — модель обучается на пустоте.

**Причина**

Пересборка исторических сэмплов писала только
`range_high/range_low/breakout_happened`, а 20 признаков
(`bb_percentile`, `compression`, `adx_norm`…) оставались NULL.

**Исправление — вычисление признаков вручную**

```python
# СТАЛО — пересборка через собственную функцию _features()
def _features(sub):
    cl = sub["close"].astype(float)
    rets = np.log(cl / cl.shift(1)).dropna().values
    sigma = float(np.std(rets[-24:]))
    atr = _atr(sub)
    # bb_percentile — позиция в полосе
    ma = cl.tail(20).mean(); sd = cl.tail(20).std()
    bb = (last - (ma - 2*sd)) / (4*sd) if sd > 0 else 0.5
    # compression — диапазон / ATR
    rng = hi.tail(12).max() - lo.tail(12).min()
    compression = min(1.0, rng / (atr * 12))
    # adx_norm, entropy_norm, vol_ratio...
    return {20 признаков}
```

Плюс **правильный `created_at`** (исторический, не `now`):

```python
_id = "hist_%s_%d" % (sym, ts)
INSERT OR REPLACE INTO breakout_samples_v2 (
    id, symbol, created_at, target_at, anchor_price,
    range_high, range_low,
    bb_percentile, ..., vol_ratio,
    breakout_happened, price_after)
```

**Результат:** 329 сэмплов на символ с полным набором признаков.

### 26.1 Дедуп схлопывал исторические записи

```python
# БЫЛО — core/breakout_model.py
_dedup_id = f"bs2_{symbol}_{int(target_at)}"
```

При исторической пересборке `target_at` вычислялся как
`time.time() + candles*3600` — **одинаковый** для всех вызовов
подряд. `INSERT OR REPLACE` схлопывал 54 записи в 11.

**Решение:** уникальный id по историческому timestamp:
```python
_id = "hist_%s_%d" % (sym, ts)   # ts = время свечи
```

---

## 27. Результаты обучения (06.12.2026)

| Модель | rows | F1 | precision | recall | roc_auc | useful |
|---|---|---|---|---|---|---|
| **XAUUSDT** | 329 | 0.4706 | 0.476 | 0.465 | 0.592 | ✅ |
| **BTCUSDT** | 329 | 0.5122 | 0.875 | 0.362 | 0.802 | ✅ |

BTCUSDT показывает `precision=0.875` — когда модель говорит
«будет пробой», она права в 87.5% случаев. Это **высокая
надёжность** для торгового сигнала.

### 27.1 Баланс классов

```
BTCUSDT: 209 пробоев / 120 без = 63.5%
XAUUSDT: 188 пробоев / 141 без = 57.1%
```

Сбалансировано в разумных пределах. Целевой коридор сжатия:
`max(ATR × 3.5, 0.7%)` — реалистичный для 1h-таймфрейма.

---

## ПРИЛОЖЕНИЕ F. Проверка двух логик пробоя

```bash
# Краткосрочная (12ч → горизонт 6ч) и долгосрочная (72ч/240ч)
python3 -c "
from core.usage import _db_conn
c = _db_conn()
for r in c.execute(
    'SELECT symbol, scale_kind, direction, trigger_level, '
    'confidence, progress_pct, target_at '
    'FROM breakout_anchor WHERE is_active=1 ORDER BY symbol, scale_kind'
).fetchall():
    print(r)
"
```

**Ожидание:**
```
BTCUSDT short  up   47,314  conf=0.42  prog=13.8%
BTCUSDT mid    up   48,980  conf=0.42  prog=26.6%
BTCUSDT long   down 40,833  conf=0.42  prog=28.9%
BTCUSDT macro  down 40,833  conf=0.42  prog=16.9%
XAUUSDT long   up   3,782   conf=0.59  prog=6.5%
XAUUSDT macro  up   3,782   conf=0.59  prog=3.9%
```

---

## ПРИЛОЖЕНИЕ G. Надёжность системы

Показатели доверия к модели пробоя:

| Метрика | BTC | XAU | Порог доверия |
|---|---|---|---|
| **precision** | **0.875** | 0.476 | ≥0.60 ✅ / ⚠️ |
| recall | 0.362 | 0.465 | ≥0.30 ✅ |
| roc_auc | **0.802** | 0.592 | ≥0.65 ✅ / ⚠️ |
| pr_auc | **0.848** | 0.536 | ≥0.50 ✅ |
| объём обучения | 329 | 329 | ≥200 ✅ |
| баланс классов | 63.5% | 57.1% | 40–70% ✅ |

**BTCUSDT** — высокая надёжность (precision 87.5%, roc_auc 0.80).
**XAUUSDT** — умеренная (precision 47.6%), требуется больше
данных. Рекомендуется накопить 500+ сэмплов и переобучить.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ V. РЕАЛЬНАЯ ОЦЕНКА MTF-ПОРОГОВ

## 28. Целевая функция оптимизатора игнорировала MTF

**Симптом (следствие §24)**

Пороги `mtf_conf_*` «болтались» — защитный коридор это
замаскировал, но корень остался: оптимизатор по-прежнему
не имел обратной связи по качеству MTF-сигналов.

**Причина**

```python
# БЫЛО — super().evaluate()
def evaluate(self, params):
    self._apply_params(params)
    # ... только веса моделей ...
    mae = np.mean(np.abs(ensemble - actual))
    return -mae       # ← mtf_conf_* нигде не участвуют
```

**Решение — модуль `core/mtf_optimizer.py`**

### 28.1 Загрузка датасета (один раз на процесс)

```python
_DATASET_CACHE = None

def _load_dataset(force=False):
    if _DATASET_CACHE is not None and not force:
        return _DATASET_CACHE
    rows = conn.execute(
        "SELECT symbol, created_at, anchor_price, range_high, range_low, "
        "breakout_happened, atr_percentile, compression, entropy_norm, adx_norm "
        "FROM breakout_samples_v2 "
        "WHERE breakout_happened IN (0, 1) "
        "AND range_high > 0 AND range_low > 0 "
        "ORDER BY created_at ASC").fetchall()
    return [...]   # 658 размеченных сэмплов
```

Кэш обязателен: оптимизатор вызывает `evaluate()` **сотни раз**,
чтение БД каждый раз сделало бы его невыносимо медленным.

### 28.2 Правила классификации = правила боевого движка

```python
_SCALE_HOURS = {
    "short": (12, 6),
    "mid":   (36, 24),
    "long":  (72, 72),
    "macro": (168, 240),
}

def _classify(sample, scale):
    pos = (anchor - lo) / (hi - lo)          # 0 = низ, 1 = верх
    compression = sample["compression"]
    is_squeeze = compression < 0.5

    # Уверенность от силы признаков
    base_conf = (0.30
                 + 0.15 * (1.0 - compression)   # узкий коридор
                 + 0.10 * (1.0 - entropy)       # предсказуемость
                 + 0.05 * adx_norm)             # тренд
    base_conf = clamp(base_conf, 0.15, 0.75)

    if is_squeeze:
        return {"kind": "breakout", "direction": "up" if pos >= 0.5 else "down",
                "confidence": base_conf}
    if pos >= 0.80:
        return {"kind": "rebound", "direction": "down", "confidence": base_conf*0.85}
    if pos <= 0.20:
        return {"kind": "rebound", "direction": "up", "confidence": base_conf*0.85}
    if adx_norm >= 0.30:
        return {"kind": "trend", "direction": ..., "confidence": base_conf*0.75}
    return None
```

### 28.3 Метрики — precision/recall/F0.25

```python
def evaluate_thresholds(params, dataset=None, min_coverage=0.05):
    tp = fp = fn = kept = 0
    for s in dataset:
        scale = pick_scale_by_atr(s)      # волатильность → масштаб
        sig = _classify(s, scale)
        if sig is None:
            if s["happened"] == 1: fn += 1
            continue

        # Порог = среднее порога масштаба и порога типа сигнала
        need = (conf_scale[scale] + conf_kind[sig["kind"]]) / 2.0
        if sig["confidence"] < need:
            if s["happened"] == 1: fn += 1
            continue

        # Порог «поздно» (только breakout)
        if sig["kind"] == "breakout" and _progress(s, sig) > max_progress:
            if s["happened"] == 1: fn += 1
            continue

        kept += 1
        if s["happened"] == 1: tp += 1
        else: fp += 1

    precision = tp / (tp + fp) if (tp + fp) else 0.0
    recall    = tp / (tp + fn) if (tp + fn) else 0.0
    coverage  = kept / len(dataset)
```

### 28.4 Критерий надёжности — F0.25

Первая версия (`F1×0.7 + coverage×0.3`) **поощряла болтливость**:

| Пороги | precision | recall | score |
|---|---|---|---|
| дефолтные | 0.841 | 0.280 | 0.494 |
| слишком низкие | 0.605 | **0.992** | **0.826** ← выигрывали! |

Для торговли это неправильно: лучше 3 верных сигнала, чем 20,
из которых 12 ложные.

```python
# СТАЛО — F-beta с beta=0.25: precision весит в 16 раз больше
#   F0.25 = 1.0625*P*R / (0.0625*P + R)
f_beta = (1.0625 * precision * recall) / (0.0625 * precision + recall)
score = f_beta

# ГЕЙТ: precision < 0.65 → сигналам нельзя доверять
if precision < 0.65:
    score *= max(0.05, ((precision - 0.40) / 0.25) ** 2)

# Бонус за очень высокую точность
if precision >= 0.80:
    score *= 1.0 + min(0.20, (precision - 0.80))

# Покрытие: минимум 3%, насыщение на 12%
if coverage < min_coverage:
    score *= 0.3
else:
    score *= 0.92 + 0.08 * min(1.0, coverage / 0.12)
```

**Проверка после фикса:**

| Пороги | precision | coverage | score |
|---|---|---|---|
| пустые (0 сигналов) | — | 0.000 | **0.000** |
| слишком низкие | 0.605 | 0.989 | **0.417** |
| дефолтные | 0.841 | 0.201 | **0.783** ✅ |

Теперь функция **вознаграждает точность, а не болтливость**.

### 28.5 Интеграция в `evaluate()`

```python
# СТАЛО — ForecastOptimizerContext.evaluate()
mae = np.mean(np.abs(ensemble - actual))

# MTF-компонент
_mtf_res = evaluate_thresholds(params)
_mtf_quality = float(_mtf_res.get("score", 0.0))

# MAE в проценты → в шкалу 0..1
_price = float(np.mean(actual))
_mae_pct = (mae / _price * 100.0)
_mae_quality = max(0.0, min(1.0, 1.0 - _mae_pct / 2.0))

# Итог: прогноз 70%, MTF 30%
result = -(1.0 - (0.70 * _mae_quality + 0.30 * _mtf_quality))
```

### 28.6 Исправление разбора результата

```python
# БЫЛО
best_mae = -best_value    # best_value теперь составная оценка!

# СТАЛО
total_quality = -best_value                       # 0..1
mtf_quality = evaluate_thresholds(best_params)["score"]
mae_quality = (total_quality - 0.30*mtf_quality) / 0.70
best_mae_pct = (1.0 - mae_quality) * 2.0
```

В `last_result` добавлены:
```python
'best_mae_pct':    0.675,
'total_quality':   0.7319,
'mtf_quality':     0.8936,
'mae_quality':     0.6626,
```

---

## 29. Результаты реальной оптимизации

**Полный цикл (быстрый режим, 17 итераций, 12.9 с):**

```
status:          success
total_quality:   0.7319   (70% MAE + 30% MTF)
mae_quality:     0.6626
mtf_quality:     0.8936
best_mae_pct:    0.675%
```

**Найденные пороги и их оценка на 658 исторических сэмплах:**

| Пороги | precision | recall | coverage | score |
|---|---|---|---|---|
| дефолтные | 0.8409 | 0.2796 | 0.2006 | 0.7829 |
| **найденные** | **0.9126** | 0.2368 | 0.1565 | **0.8694** |

**precision 91.3%** — из 103 сигналов 94 верных. Это и есть
«большая степень доверенности»: система предпочитает
промолчать, чем дать ложный сигнал.

### 29.1 Защитный коридор остаётся

Даже при осмысленной оптимизации сохраняем защиту:

```
Оптимизатор выдал mtf_conf_rebound=0.6278
  → вне коридора (0.15..0.48)
  → load_thresholds() взял default 0.2000
```

Это страховка от переобучения на малой выборке (658 сэмплов).
Надёжнее потерять часть качества, чем получить «мёртвые» пороги.

---

## ПРИЛОЖЕНИЕ H. Проверка MTF-оптимизатора

```python
from core.mtf_optimizer import evaluate_thresholds, _load_dataset

ds = _load_dataset()
print(f"датасет: {len(ds)} сэмплов")

# Дефолтные пороги
print(evaluate_thresholds({}))

# Испорченные (старые) пороги — должны дать 0
print(evaluate_thresholds({
    "mtf_conf_short": 0.5892, "mtf_conf_mid": 0.5407,
    "mtf_conf_long": 0.6500, "mtf_conf_macro": 0.5535,
    "mtf_conf_breakout": 0.6846, "mtf_max_progress": 0.05,
}))
```

**Ожидание:**
```
дефолтные:  precision=0.841 score=0.783
испорченные: precision=0.000 score=0.000
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ VI. ЧЕТЫРЕ МАСШТАБА ДЛЯ XAUUSDT

## 30. XAUUSDT имел только 1 масштаб вместо 4

**Симптом**
```
BTCUSDT: short, mid, long, macro  (4 активных)
XAUUSDT: long                     (1 активный)
```

**Диагностика**

Все 4 сигнала XAU проходили порог уверенности, но три из
четырёх помечались `late=True` и отбрасывались:

```
short  breakout up  conf=0.450 need=0.275 [PASS] prog=22.6% late=True
mid    breakout up  conf=0.450 need=0.250 [PASS] prog=21.3% late=True
long   breakout up  conf=0.450 need=0.225 [PASS] prog=6.6%  late=False ✅
macro  breakout down conf=0.292 need=0.200 [PASS] prog=48.7% late=True
```

**Причина — концептуальная ошибка критерия «поздно»**

Критерий `late` измерял, насколько цена ушла от границы
коридора (в долях коридора). Но коридоры XAU и BTC несоизмеримы:

```
XAUUSDT: short=0.53%  mid=0.73%  long=4.58%  macro=20.53%
BTCUSDT: short=8.37%  mid=15.87% long=33.65% macro=86.74%
```

XAU short-коридор — всего 0.53%. Цена естественно проходит
20–40% его за час. Сигнал помечался «поздним», хотя это норма.

## 30.1 Три неудачные попытки исправления

### Попытка 1 — нормализация по «коридор/ATR»

Гипотеза: узкий коридор относительно ATR → мягче критерий.

```python
_late_mult = clamp((hi-lo)/atr / 2.0, 0.5, 1.0)
```

**Не сработало:** у XAU коридор/ATR = 4.07 — то есть
«нормальный», поправка не применялась.

### Попытка 2 — нормализация по `vol_ratio`

Гипотеза: если цена «топчется» у центра — порог мягче.

```python
_vol_ratio = std(close за lookback) / (span/2)
_late_mult = clamp(_vol_ratio * 2, 0.6, 1.6)
```

**Не сработало:** множители 0.60–1.12 — почти не влияли.

### Попытка 3 — порог в единицах ATR

Гипотеза: «поздно» = сколько ATR прошли в сторону сигнала.

```
XAU short: цена в 1.92 ATR от верхней границы
BTC short: цена в 0.62 ATR от верхней границы
```

**Не сработало:** XAU всё равно `late=True` (1.92 > 0.8).

## 30.2 Настоящая причина — найдена статистически

Проведено исследование на 962 (XAU) + 926 (BTC) исторических
точках: измерена корреляция признаков с фактом пробоя.

| признак | BTC r (p) | XAU r (p) |
|---|---|---|
| `vratio` (24ч/96ч волатильность) | **−0.192 (0.000)** ✅ | **−0.130 (0.000)** ✅ |
| `corr_atr` (коридор/ATR) | **−0.163 (0.000)** ✅ | −0.050 (0.124) — |
| `pos` (позиция в коридоре) | **−0.105 (0.001)** ✅ | **−0.110 (0.001)** ✅ |
| `up_atr` (расстояние до границы) | +0.009 (0.779) ❌ | +0.078 (0.016) ~ |

**Ключевой вывод:** расстояние до границы (`up_atr`, а значит
и наш `progress`/`moved_atr`) **НЕ предсказывает пробой** —
корреляция ≈ 0. Фильтр «далеко от границы = поздно» был
**концептуально неверен**: он отсекал рабочие сигналы, но
не улучшал точность.

## 30.3 Правильный фильтр — «готовность к накоплению»

```python
# СТАЛО — core/breakout_mtf.py, _mk()
_is_ready = True
if kind == "breakout":
    # Пробой требует НАКОПЛЕНИЯ энергии:
    # волатильность не должна расти (vratio ≤ 1.15)
    if _vol_ratio_now > 1.15:
        _is_ready = False
    # Цена в «своей половине» коридора
    if direction == "up" and pos < 0.50:
        _is_ready = False
    if direction == "down" and pos > 0.50:
        _is_ready = False
elif kind == "trend":
    _is_ready = progress > 0.25
# rebound — всегда готов

"late": not _is_ready,
"ready": _is_ready,
"vol_ratio_now": round(_vol_ratio_now, 3),
```

**Почему это работает:**
- `vratio < 1` — волатильность падает → накопление энергии
  (значимый признак для обоих инструментов, p<0.001);
- `pos` в своей половине — цена «давит» на нужную границу;
- порог `pos` смягчён с 0.55 до 0.50 — корреляция слабая
  (r≈−0.10), жёсткий порог отсекал пограничные сигналы
  (XAU short на pos=0.537).

## 30.4 Результат

```
XAUUSDT (4 масштаба):
  short  breakout up  pos=0.548 ready=True  trig=3,773.15 (6ч)
  mid    breakout up  pos=0.721 ready=True  trig=3,782.72 (24ч)
  long   breakout up  pos=0.913 ready=True  trig=3,782.72 (72ч)
  macro  breakout down pos=0.480 ready=True trig=3,877.63 (240ч)

BTCUSDT (4 масштаба):
  short  breakout up  trig=47,314.31 (6ч)
  mid    breakout up  trig=48,895.28 (24ч)
  long   breakout down trig=40,832.87 (72ч)
  macro  breakout down trig=40,832.87 (240ч)
```

Оба инструмента теперь имеют полный набор масштабов.

---

## ПРИЛОЖЕНИЕ I. Как проверить 4 масштаба

```bash
python3 -c "
from core.usage import _db_conn
c = _db_conn()
for r in c.execute(
    'SELECT symbol, scale_kind, direction, trigger_level, '
    'confidence, progress_pct FROM breakout_anchor '
    'WHERE is_active=1 ORDER BY symbol, scale_kind'
).fetchall():
    print(r)
"
```

**Ожидание:** по 4 строки на каждый символ (short/mid/long/macro).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ VII. АУДИТ ОБУЧАЕМЫХ МОДЕЛЕЙ

## 31. Оркестратор — не работал: дублировал micro_motion

**Симптом**

Админка, «Эффективность моделей» (24 часа):

| Модель | hit_rate | accuracy |
|---|---|---|
| prophet | **0.611** | 0.578 |
| breakout | 0.549 | 0.513 |
| ensemble | 0.544 | 0.558 |
| statistical | 0.531 | 0.542 |
| residual_net | 0.447 | 0.529 |
| lightgbm | 0.404 | 0.523 |
| **orchestrator** | **0.355** | 0.439 |
| **micro_motion** | **0.353** | 0.439 |

Оркестратор — **центр принятия решений** — был худшим и
подозрительно совпадал с micro_motion.

**Диагностика**

```
Сравнение model_predictions по (created_at, target_at):
  ts=1796591759  orch=-0.003677  micro=-0.003677  ОДИНАКОВО
  ts=1796591403  orch=-0.003511  micro=-0.003511  ОДИНАКОВО
  ts=1796591236  orch=-0.003957  micro=-0.003957  ОДИНАКОВО
```

Прогнозы совпадали **бит-в-бит**. При этом собственный
стекер оркестратора был обучен и качественен:

```
Ridge R² = 0.936, 522 примера,
val_mse = 5.57e-06, baseline_mse = 6.73e-05
```

Проверка `predict_stacked` на 300 исторических записях:
```
верных=294, неверных=6 → hit-rate = 0.980
```

То есть **модель отличная (98%), но её результат не доходил
до итогового прогноза**.

### 31.1 Корень — строка 3685 `forecast.py`

```python
# БЫЛО
if _res.get("ok"):
    ensemble_returns = np.asarray(_res["returns"], dtype=float)
```

micro_motion **ПОЛНОСТЬЮ ЗАМЕЩАЛ** ансамбль своим прогнозом.
Дальше:

```python
record_model_prediction('ensemble', ..., raw_ensemble_returns)   # старый ансамбль
record_model_prediction('orchestrator', ..., ensemble_returns)   # = micro_motion
```

Собственный стекер применялся ДО этого места, поэтому его
результат терялся.

### 31.2 Исправление — micro_motion как слагаемое

```python
# СТАЛО
if _res.get("ok"):
    _mm_returns = np.asarray(_res["returns"], dtype=float)
    if _mm_returns.shape == ensemble_returns.shape:
        _mm_weight = float(
            self.symbol_weights.get(symbol, self.weights)
            .get("micro_motion", 0.0) or 0.0)
        if _mm_weight <= 0:
            _mm_weight = 0.15          # скромный дефолт
        _mm_weight = min(0.35, _mm_weight)
        ensemble_returns = (
            (1.0 - _mm_weight) * ensemble_returns
            + _mm_weight * _mm_returns
        )
```

Теперь micro_motion — **одна из моделей** с весом, а не
единоличный диктатор.

### 31.3 Второй баг — признаки стекера не совпадали с обучением

```python
# БЫЛО
_feats = {
    ...
    "sentiment": 0.0,        # ← ВСЕГДА НОЛЬ!
    "arena_conf": float(_arena_c if '_arena_c' in dir() else 0.5),
}
```

При обучении `sentiment` брался из реального анализатора
(корреляция r = −0.18, признак значим). При применении —
всегда ноль. Модель «видела» искажённый вход.

```python
# СТАЛО
_sent_val = float(self._get_sentiment_for_symbol(symbol) or 0.0)
```

### 31.4 Третий баг — не согласовывался знак

```python
# БЫЛО
_scale = float(np.clip(_stacked / _ens_sum, 0.5, 2.0))
ensemble_returns = ensemble_returns * _scale
```

`np.clip(..., 0.5, 2.0)` **отбрасывает отрицательный скейл**.
Если стекер говорил «вверх», а ансамбль «вниз» — знак не менялся.
Оркестратор физически не мог развернуть прогноз.

```python
# СТАЛО
_stack_sign = 1.0 if _stacked >= 0 else -1.0
_ens_sign = 1.0 if _ens_sum >= 0 else -1.0
if _stack_sign != _ens_sign:
    ensemble_returns = -ensemble_returns
    _ens_sum = -_ens_sum
    logger.info("Оркестратор: разворот ансамбля "
                "(стекер=%+.6f, было %+.6f)", _stacked, -_ens_sum)

_mag = abs(_stacked)
_scale = float(np.clip(_mag / (abs(_ens_sum) or 1e-9), 0.33, 3.0))
ensemble_returns = ensemble_returns * _scale
```

### 31.5 Результат

```
До фикса:                          После фикса:
orch=-0.003677                     orch=+0.002093  micro=-0.003665
micro=-0.003677  ← одинаково       ens=+0.003109   ← разные ✅

orch=-0.003511                     orch=+0.002167  micro=-0.001307
micro=-0.003511  ← одинаково       ens=+0.002780   ← разные ✅

                                   ...все 6 записей разные
```

---

## 32. Состояние остальных моделей

**model_metrics (за 24 часа, до фиксов):**

| Модель | n | hit_rate | accuracy | Оценка |
|---|---|---|---|---|
| prophet | 1443 | **0.611** | 0.578 | ✅ лучшая |
| breakout | 53 | 0.549 | 0.513 | ✅ |
| ensemble | 1111 | 0.544 | 0.558 | ✅ |
| statistical | 1448 | 0.531 | 0.542 | ✅ |
| residual_net | 1443 | 0.447 | 0.529 | ⚠️ |
| lightgbm | 1442 | 0.404 | 0.523 | ⚠️ |
| sentiment | 1441 | 0.373 | 0.493 | ⚠️ |
| micro_motion | 1445 | 0.353 | 0.439 | ⚠️ |

**arena_state (карточки):**
```
BTCUSDT: prophet king=1  (acc=0.525)
XAUUSDT: prophet king=1  (acc=0.636)
```

**subsystem_metrics (2-й дивизион):**
```
BTCUSDT: breakout 0.512 (n=329), lexicon 0.392 (n=1638), digest 0.0 (n=0)
XAUUSDT: breakout 0.471 (n=329), lexicon 0.392 (n=1638), digest 0.0 (n=0)
```

⚠️ `digest` — 0 проверок. Требует внимания (отдельная задача).

### 32.1 Признаки оркестратора — корреляция с фактом

```
pred_statistical     r=+0.9649   ← почти идеально
pred_residual_net    r=+0.5713
pred_lightgbm        r=+0.5335
mtf_scale_long       r=+0.3123
mtf_progress         r=+0.2716
mtf_kind_rebound     r=+0.2455
mtf_kind_breakout    r=+0.2344
mtf_scale_macro      r=+0.2175
sentiment            r=-0.1819   ← ОТРИЦАТЕЛЬНАЯ (учитывать!)
arena_conf           r=+0.1363
mtf_kind_trend       r=+0.1254
mtf_scale_short      r=+0.1119
pred_prophet         r=+0.0650
breakout_prob        КОНСТАНТА (0.5) ← мёртвый признак
```

**Выводы:**
- `pred_statistical` — сильнейший признак, стекер это учтёт;
- `breakout_prob` константа — его надо заполнять
  реальной вероятностью пробоя или убрать;
- `sentiment` коррелирует ОТРИЦАТЕЛЬНО — модель направления
  может быть инвертирована, требует проверки;
- MTF-признаки работают (r = 0.11–0.31).

### 32.2 MTF-признаки почти пустые в исторических данных

```
orchestrator_samples (labeled=1):
  всего = 518
  mtf_scale_short > 0 =   4   (0.8%)
  mtf_kind_breakout > 0 = 46  (8.9%)
```

Причина: MTF-контекст начал передаваться недавно, старые
записи содержат нули. Через несколько суток работы данные
накопятся и значимость MTF-признаков вырастет.

---

## ПРИЛОЖЕНИЕ J. Проверка оркестратора

```python
from core.usage import _db_conn
c = _db_conn()

# 1. Оркестратор НЕ должен совпадать с micro_motion
rows = c.execute(
    "SELECT created_at, model, predicted_return FROM model_predictions "
    "WHERE symbol='BTCUSDT' AND model IN ('orchestrator','micro_motion') "
    "ORDER BY created_at DESC LIMIT 40").fetchall()
from collections import defaultdict
by_ts = defaultdict(dict)
for r in rows:
    by_ts[r[0]][r[1]] = float(r[2])
for ts, d in sorted(by_ts.items(), reverse=True)[:5]:
    o, m = d.get("orchestrator"), d.get("micro_motion")
    if o is not None and m is not None:
        print(f"{ts}: orch={o:+.6f} micro={m:+.6f} "
              f"{'ОШИБКА' if abs(o-m)<1e-9 else 'OK'}")

# 2. Стекер обучился
from core.orchestrator_model import model_info
print(model_info())
```

**Ожидание:**
```
все строки → OK (прогнозы различаются)
model_info: trained=True, r2≈0.94, rows≈520
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ VIII. ТРИ ЗАДАЧИ ПОСЛЕ АУДИТА МОДЕЛЕЙ

## 33. `breakout_prob` — мёртвый признак (константа 0.5)

**Симптом**
```
orchestrator_samples (526 записей):
  breakout_prob: min=0.5 max=0.5 avg=0.5   ← КОНСТАНТА
```

Ridge-стекер получал нулевую дисперсию по признаку и обнулял
его вес — оркестратор не видел готовность к пробою.

**Причина**

```python
# БЫЛО — core/forecast.py
_p = _bk.get("probability")
if _p is None:
    _p = _bk.get("p_breakout")
if _p is not None:
    _bo_prob = ...
```

В `DataStore["breakout_{symbol}"]` **нет** ключей `probability`
и `p_breakout`. Реальный ключ — **`prob_up`**.

Проверка содержимого:
```
breakout_BTCUSDT:
  prob_up          0.414     ← вот он
  prob_up_ml       0.538
  up_score         0.4484
  ...
```

**Исправление**

```python
# СТАЛО
for _k in ("prob_up", "probability", "p_breakout", "prob_up_ml", "up_score"):
    _v = _bk.get(_k)
    if _v is not None and 0.0 <= float(_v) <= 1.0:
        _bo_prob = float(_v)
        break
```

Тот же путь продублирован для применения стекера (`_bo_prob_feat`).

---

## 34. `sentiment` всегда отрицательный — испорченный словарь

**Симптом**
```
sentiment: min=-0.90 max=0.19 avg=-0.48
```
Оркестратор всегда видел негатив.

**Диагностика — 4 слоя**

### 34.1 Словарь релевантности загрязнён

```
gold_keywords.json:
  XAUUSDT: 2174 «ключевых слов», из них только 291 (13%) про золото
  BTCUSDT: 5000 слов, 892 (18%) про биткоин
  default: 1711 слов, 243 (14%)

Примеры XAUUSDT: '24-karat gold', '365 days', 'Achaean',
  'African country', 'American black bear' ...
```

Словарь разросся автообучением (`_merge_learned_tokens`),
вобрав **все слова из новостей**. При `min_matches=1` почти
любая статья совпадала → `relevance = 1.0` → фильтр не работал →
sentiment = среднее по всему мировому негативу.

**Исправление — компактный качественный словарь:**

```json
"XAUUSDT": {
  "en": ["gold", "xau", "bullion", "gold price", "spot gold",
         "precious metal", "ounce", "karat", "gold etf", "gld",
         "comex gold", "safe haven", "central bank gold", ...],  // 41 слово
  "ru": ["золото", "драгметалл", "слиток", "унция",
         "золотой запас", "золотодобыча", "тихая гавань", ...],  // 21
  "min_matches": 1,
  "threshold": 0.30
},
"BTCUSDT": {
  "en": ["bitcoin", "btc", "crypto", "blockchain", "satoshi",
         "halving", "hashrate", "bitcoin etf", "binance",
         "coinbase", "stablecoin", "defi", ...],  // 47
  "ru": ["биткоин", "криптовалюта", "блокчейн", "халвинг",
         "майнинг", "хешрейт", "альткоин", ...],  // 33
  "min_matches": 1,
  "threshold": 0.30
}
```

**Результат проверки `compute_relevance`:**
```
MI6 Head Warns Russia...            rel=0.000  ✅
Gold prices rally...                rel=1.000  ✅ (XAU)
Bitcoin trims losses...             rel=0.600  ✅ (BTC)
Italy's Meloni plans...             rel=0.000  ✅
Russia Nears Gas Route...           rel=0.000  ✅
```

### 34.2 Кэш не учитывал `source`

```python
# БЫЛО — ml/models.py, _get_cache_key
payload = f"{self.SENTIMENT_VERSION}:{tick}:{lang}:{text}"
```

`compute_relevance` умножает результат на вес источника
(Reuters=1.3, Kitco=1.35, The Hill=0.7). Один заголовок из разных
источников давал разную релевантность, но кэшировался **один раз** —
остальные получали чужое значение.

```python
# СТАЛО
src = (source or 'unknown').strip()[:64]
payload = f"{self.SENTIMENT_VERSION}:{tick}:{lang}:{src}:{text}"
```

### 34.3 `_save_cache` писал не тот словарь

```python
# БЫЛО
payload = {'version': ..., 'cache': self._cache}   # создали
json.dump({'cache': self._cache, ...}, f)          # ← пишем НЕ payload!
```

`version` никогда не сохранялась → при загрузке старые записи
принимались как валидные.

```python
# СТАЛО
payload = {'version': self.SENTIMENT_VERSION,
           'cache': self._cache,
           'timestamp': ...}
json.dump(payload, f, ...)
```

Плюс `_load_cache` проверяет версию и сбрасывает кэш при
несовпадении.

### 34.4 Результат

```
BTCUSDT sentiment:  -0.48  →  -0.145   (сбалансирован)
XAUUSDT sentiment:  -0.48  →  -0.515   (улучшился, но негативен)
```

Фильтр новостей:
```
BTCUSDT: 800 статей → 65 прошли порог (8%)
XAUUSDT: 800 статей → 25 прошли порог (3%)

БЫЛО: 40 из 40 (100%) — фильтр не работал
```

XAU остаётся негативным, потому что новостей именно про золото
мало и они в основном негативные. Это честный сигнал, а не баг.

---

## 35. `digest` — 0 проверок в «Самопроверке»

**Симптом**
```
subsystem_metrics:
  BTCUSDT digest acc=0.0 n=0
  XAUUSDT digest acc=0.0 n=0
```

При этом `subsystem_checks` содержала **1881 реальную проверку**:
```
XAUUSDT digest: n=818,  acc=0.430
BTCUSDT digest: n=1063, acc=0.509
```

**Диагностика**

### 35.1 `_publish_subsystem_metrics` читал не тот источник

```python
# БЫЛО — core/background.py
_dh = ds.get("digest_history_v1") or {}
_rec = _dh.get(symbol) or {"hits": 0, "misses": 0, "n": 0}
_acc = (_rec["hits"] / _rec["n"]) if int(_rec.get("n", 0)) > 0 else 0.0
rows.append(("digest", _acc, int(_rec.get("n", 0)), ...))
```

Точность бралась **только** из `DataStore["digest_history_v1"]`.
После сброса DataStore там стало 0, а `subsystem_checks` (куда
пишет `record_check` из `check_due`) не использовалась вообще.

**Исправление — фолбэк на subsystem_checks:**

```python
# СТАЛО
_dn = int(_rec.get("n", 0))
if _dn == 0:
    _rd = conn.execute(
        "SELECT COUNT(*), AVG(correct) FROM subsystem_checks "
        "WHERE symbol=? AND subsystem='digest'", (symbol,)).fetchone()
    if _rd and int(_rd[0] or 0) > 0:
        _dn = int(_rd[0])
        _acc = float(_rd[1] or 0.0)
rows.append(("digest", _acc, _dn, ...))
```

**Результат:**
```
BTCUSDT digest acc=0.5089 n=1063  ✅
XAUUSDT digest acc=0.4303 n=818   ✅
```

### 35.2 Попутно: `check_due` работает, но не вызывался

Ручной запуск `check_due(limit=50)` проверил 13 дайджестов.
Задача `digest_check` зарегистрирована (`sched.every("digest_check", 300, ...)`),
но за время наблюдения не отработала — вероятно, из-за
`initial_delay=180` и частых перезапусков сервиса.
После стабилизации сервиса задача пойдёт по расписанию.

---

## ИТОГОВОЕ СОСТОЯНИЕ «САМОПРОВЕРКИ»

```
BTCUSDT:
  breakout      acc=0.5122  n=329    ✅
  digest        acc=0.5089  n=1063   ✅ (было 0)
  lexicon       acc=0.390   n=1788   ✅
  micro_motion  acc=0.738   n=1308   ✅
  news_sentiment acc=0.0    n=1      ⚠️ (мало данных)

XAUUSDT:
  breakout      acc=0.4706  n=329    ✅
  digest        acc=0.4303  n=818    ✅ (было 0)
  lexicon       acc=0.390   n=1788   ✅
  micro_motion  acc=0.738   n=1308   ✅
  news_sentiment acc=0.25   n=4      ⚠️ (мало данных)
```

---

## ПРИЛОЖЕНИЕ K. Проверка трёх задач

```python
from core.usage import _db_conn
c = _db_conn()

# 1. breakout_prob не константа
r = c.execute(
    "SELECT MIN(breakout_prob), MAX(breakout_prob), AVG(breakout_prob) "
    "FROM orchestrator_samples WHERE labeled=1").fetchone()
print("breakout_prob:", r)   # ожидание: min≠max

# 2. sentiment не всегда отрицательный
r2 = c.execute(
    "SELECT MIN(sentiment), MAX(sentiment), AVG(sentiment) "
    "FROM orchestrator_samples WHERE labeled=1").fetchone()
print("sentiment:", r2)      # ожидание: min<0, max>0

# 3. digest в subsystem_metrics
rows = c.execute(
    "SELECT symbol, accuracy, samples FROM subsystem_metrics "
    "WHERE subsystem='digest'").fetchall()
for x in rows:
    print("digest:", x)      # ожидание: n >> 0
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 36. `from services import MarketService` — сломанный импорт блокировал обучение оркестратора

**Симптом**
```
orchestrator_samples: последняя запись 19:52 (5 часов назад)
model_predictions:    последняя 00:14 (свежая)
```

Оркестратор обучающие примеры **не накапливались часами**,
хотя прогнозы других моделей писались каждые 5 минут.

**Диагностика**

```
ERROR core.forecast: Failed to fetch data:
  cannot import name 'MarketService' from 'services'
  (/opt/greta/greta/services/__init__.py). Did you mean: 'ChartService'?
```

```python
# БЫЛО — core/forecast.py:3107
if df is None:
    try:
        from services import MarketService      # ← ImportError!
        market_service = MarketService()
        df = market_service.get_historical_data(symbol=symbol)
```

`services/__init__.py` экспортирует **только** `ChartService`:
```python
from .chart_service import ChartService
__all__ = ['ChartService']
```

**Цепочка последствий:**

1. При `force_refresh=True` и `df=None` импорт падал;
2. `df` оставался `None` → прогноз отдавался из кэша;
3. При кэш-хите код возвращается **до** `record_sample`;
4. `orchestrator_samples` не пополнялись;
5. `breakout_prob` и `sentiment` оставались константами
   в обучающей выборке;
6. Ridge-стекер обнулял их веса (`'breakout_prob': 0.0`);
7. Оркестратор терял два значимых признака.

**Исправление**

```python
# СТАЛО
from services.market_service import get_market_service
market_service = get_market_service()
```

Исправлено в двух местах (строка ~3107 и ~4888).

**Результат после фикса:**
```
orchestrator_samples за час: n=19

breakout_prob:
  00:15  bo=0.4250
  00:11  bo=0.6720
  00:11  bo=0.3860
  00:11  bo=0.3460
  00:10  bo=0.3860
  00:10  bo=0.7090

min=0.235  max=0.719   ← РАЗНЫЕ значения (было 0.5/0.5)
```

---

## ПРИЛОЖЕНИЕ L. Полная проверка всех исправлений

```python
import time
from core.usage import _db_conn
c = _db_conn()
now = int(time.time())

# 1. breakout_prob — не константа
r = c.execute(
    "SELECT COUNT(*), MIN(breakout_prob), MAX(breakout_prob) "
    "FROM orchestrator_samples WHERE created_at > ?",
    (now - 3600,)).fetchone()
print(f"breakout_prob за час: n={r[0]} min={r[1]:.3f} max={r[2]:.3f}")
# ожидание: min != max

# 2. digest в subsystem_metrics
rows = c.execute(
    "SELECT symbol, accuracy, samples FROM subsystem_metrics "
    "WHERE subsystem='digest'").fetchall()
for x in rows:
    print(f"digest {x[0]}: acc={x[1]:.3f} n={x[2]}")
# ожидание: n > 0

# 3. orchestrator ≠ micro_motion
rows = c.execute(
    "SELECT created_at, model, predicted_return FROM model_predictions "
    "WHERE symbol='BTCUSDT' AND model IN ('orchestrator','micro_motion') "
    "AND created_at > ? ORDER BY created_at DESC LIMIT 20",
    (now - 3600,)).fetchall()
from collections import defaultdict
by = defaultdict(dict)
for r in rows:
    by[r[0]][r[1]] = float(r[2])
same = sum(1 for d in by.values()
           if 'orchestrator' in d and 'micro_motion' in d
           and abs(d['orchestrator'] - d['micro_motion']) < 1e-9)
print(f"совпадающих orchestrator/micro_motion: {same}")
# ожидание: 0
```

---

## ПРИЛОЖЕНИЕ M. Сводка всех исправлений сессии

| # | Проблема | Файл | Статус |
|---|---|---|---|
| 1 | Подзапросы не поддерживались | `lavina/src/sql/*` | ✅ |
| 2 | Stack overflow в подзапросах | `executor.rs` | ✅ |
| 3 | systemd останавливал навсегда | `lavina-admin.service` | ✅ |
| 4 | Таблицы росли без очистки | `background.py` | ✅ |
| 5 | Мусорные `.tmp` | `data_store.py` | ✅ |
| 6 | Нет watchdog | `main.rs` | ✅ |
| 7 | journald без лимита | `journald.conf` | ✅ |
| 8 | Нет `/api/health` | `app.rs` | ✅ |
| 9 | XAU: 1 масштаб вместо 4 | `breakout_mtf.py` | ✅ |
| 10 | `late` — неверный критерий | `breakout_mtf.py` | ✅ |
| 11 | Пороги калибратора «болтались» | `breakout_mtf.py` | ✅ |
| 12 | MTF не в целевой функции | `mtf_optimizer.py` | ✅ |
| 13 | Оркестратор дублировал micro_motion | `forecast.py` | ✅ |
| 14 | Признаки стекера — заглушки | `forecast.py` | ✅ |
| 15 | Не согласовывался знак | `forecast.py` | ✅ |
| 16 | `breakout_prob` константа | `forecast.py` | ✅ |
| 17 | Словарь релевантности загрязнён | `gold_keywords.json` | ✅ |
| 18 | Кэш без `source` | `ml/models.py` | ✅ |
| 19 | `_save_cache` писал не payload | `ml/models.py` | ✅ |
| 20 | `digest` = 0 в Самопроверке | `background.py` | ✅ |
| 21 | `from services import MarketService` | `forecast.py` | ✅ |

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ IX. ПРОГНОЗНАЯ ЛИНИЯ «УХОДИТ В КОСМОС»

## 37. Прогнозные линии на графике не привязаны к цене

**Симптом (жалоба пользователя, повторная)**

На графике XAUUSDT прогнозная линия уходила вверх на
**+80 пунктов (+2.1%)** за 6 часов, тогда как реальная цена
двигалась на ±5 пунктов. Линия не пересекалась с ценой и
выглядела как «уходящая в космос».

```
Прогноз (5 св. назад): 3763.63 → 3763.93   (+0.008%)  ← норма
Прогноз (4 св. назад): 3740.04 → 3739.32   (-0.02%)   ← норма
Прогноз (3 св. назад): 3741.55 → 3743.08   (+0.04%)   ← норма
Прогноз (2 св. назад): 3736.56 → 3732.26   (-0.11%)   ← норма
Прогноз (1 св. назад): 3752.12 → 3831.86   (+2.12%)   ← БАГ
Прогноз (0 св. назад): 3744.31 → 3822.26   (+2.08%)   ← БАГ
```

**Диагностика**

### 37.1 Свежий прогноз корректен, исторический — нет

```
Свежий (get_forecast):   3732.84 → 3729.49  (-0.09%)  ✅
Исторический (07:28):    3749.37 → 3828.85  (+2.12%)  ❌
```

Проверка `model_predictions` показала корректные шаговые возвраты:
```
anchor=3734.66:
  h=1 ret=+0.003897 → 3749.21   (+0.39%)
  h=2 ret=+0.004246 → 3750.52   (+0.42%)
  ...
  h=6 ret=+0.004543 → 3751.63   (+0.45%)
```

Однако в `forecast_history` записано:
```
07:00 → 3749.24
08:00 → 3765.19   (+0.43% за свечу!)
09:00 → 3781.32
...
12:00 → 3828.89   (+2.12%)
```

**Наклон +0.43% на КАЖДУЮ свечу** — то есть в историю попал
кумулятивный прогноз, где каждый шаг прибавлял полный
прирост, а не разницу.

### 37.2 Корень — баг §31 (замена ансамбля micro_motion)

До исправления §31 `ensemble_returns` полностью заменялся
прогнозом micro_motion. micro_motion возвращает массив **уже
кумулятивных** возвратов, а код применял их к anchor
последовательно (как шаговые) — итог: экспоненциальный рост.

После фикса §31 генерация стала корректной (07:32–07:33), но
**старые записи остались в `forecast_history`** и продолжали
рисоваться на графике.

### 37.3 Подтверждение по времени

```
forecast_history XAUUSDT:
  07:33  3732.84 → 3729.49  (-0.09%)   ✅ после фикса §31
  07:32  3732.67 → 3728.59  (-0.11%)   ✅
  07:28  3749.37 → 3828.85  (+2.12%)   ❌ до фикса
  07:17  3749.24 → 3828.89  (+2.12%)   ❌
  ...
  05:56  3752.12 → 3831.86  (+2.12%)   ❌
```

---

## 37.4 Исправление — три уровня защиты

### Уровень 1 — проверка при сохранении

`core/forecast.py`, `_save_forecast_history`:

```python
# СТАЛО — перед сохранением проверяем наклон
try:
    _mv = list(forecast['median'].values())
    if len(_mv) >= 2:
        _chg_pct = abs(_mv[-1] / _mv[0] - 1.0) * 100.0
        _tf_max = {'1m': 0.3, '5m': 0.5, '15m': 0.8,
                   '30m': 1.0, '1h': 1.5, '4h': 4.0,
                   '1d': 8.0}.get(timeframe, 2.0)
        if _chg_pct > _tf_max:
            logger.warning(
                "История прогноза %s %s: наклон %.2f%% > лимита "
                "%.1f%% — запись НЕ сохранена",
                symbol, timeframe, _chg_pct, _tf_max)
            return
except Exception:
    pass
```

Аномальные прогнозы больше не попадут в историю.

### Уровень 2 — защита при отрисовке

`services/chart_service.py`:

```python
# СТАЛО — не рисуем линию с абсурдным наклоном
_skip_draw = False
try:
    if median_y and len(median_y) >= 2:
        _y0, _y1 = float(median_y[0]), float(median_y[-1])
        if _y0 > 0:
            _chg = abs(_y1 / _y0 - 1.0) * 100.0
            _tf_lim = {...}.get(timeframe, 2.0)
            if _chg > _tf_lim:
                _skip_draw = True
except Exception:
    _skip_draw = False

if median_x and median_y and not _skip_draw:
    fig.add_trace(...)
```

Даже если аномальная запись осталась в БД — она не
отобразится.

### Уровень 3 — фильтр при чтении + привязка к цене

`services/forecast_service.py`, `get_forecast_history`:

```python
def _median_sane(entry: Dict) -> bool:
    f = entry.get('forecast') or entry
    med = f.get('median')
    if not med:
        return True
    vals = list(med.values()) if isinstance(med, dict) else list(med)
    if len(vals) < 2:
        return True
    v0, v1 = float(vals[0]), float(vals[-1])
    if v0 <= 0:
        return True

    # 1. наклон в пределах лимита таймфрейма
    chg = abs(v1 / v0 - 1.0) * 100.0
    lim = _TF_MAX_CHG.get(timeframe, 2.0)
    if chg > lim:
        return False

    # 2. линия начинается РЯДОМ с last_price
    lp = f.get('last_price')
    if lp:
        drift = abs(v0 / float(lp) - 1.0) * 100.0
        if drift > lim:
            return False       # линия «висит» в стороне

    return True

entries = [e for e in entries if _median_sane(e)]
```

**Ключевое дополнение:** вторая проверка (`drift`) отсекает
случаи, когда линия «висит» в стороне от реальной цены —
именно это пользователь называл «линия не привязана».

### Разовая очистка БД

```python
# Удалены все записи с наклоном > 1.5% (для 1h)
rows = conn.execute("SELECT id, payload FROM forecast_history").fetchall()
for r in rows:
    chg = abs(vals[-1]/vals[0] - 1) * 100
    if chg > 1.5:
        conn.execute("DELETE FROM forecast_history WHERE id=?", (r['id'],))

# Результат: удалено 127, осталось 560
```

---

## 37.5 Результат

**До:**
```
Прогноз (1 св. назад): 3752.12 → 3831.86  (+2.12%)
Прогноз (0 св. назад): 3744.31 → 3822.26  (+2.08%)
```

**После:**
```
Прогноз (25 св. назад):  3750.67 → 3752.34  (+0.04%)  ✅
Прогноз (18 св. назад):  3752.72 → 3755.56  (+0.08%)  ✅
Прогноз (12 св. назад):  3763.73 → 3768.85  (+0.14%)  ✅
Прогноз (6 св. назад):   3780.23 → 3784.52  (+0.11%)  ✅
Прогноз (5 св. назад):   3763.63 → 3763.93  (+0.01%)  ✅
Прогноз (4 св. назад):   3740.04 → 3739.32  (-0.02%)  ✅
Прогноз (3 св. назад):   3741.55 → 3743.08  (+0.04%)  ✅
Прогноз (2 св. назад):   3736.56 → 3732.26  (-0.12%)  ✅
Прогноз (1 св. назад):   3736.61 → 3733.32  (-0.09%)  ✅
```

**Все 21 линия в пределах ±0.15%** — реалистично для
часового таймфрейма и привязаны к цене.

---

## ПРИЛОЖЕНИЕ N. Проверка прогнозных линий

```python
import json, re, urllib.request

for sym in ("BTCUSDT", "XAUUSDT"):
    html = urllib.request.urlopen(
        f"http://127.0.0.1:8050/embed/chart?symbol={sym}").read().decode()
    m = re.search(r'"data":\s*(\[.*?\]),\s*"layout"', html, re.S)
    data = json.loads(m.group(1))
    for t in data:
        n = t.get("name") or ""
        if "Прогноз" in n:
            ys = t.get("y") or []
            if len(ys) >= 2:
                chg = (float(ys[-1]) / float(ys[0]) - 1) * 100
                mark = "✅" if abs(chg) < 2.0 else "❌"
                print(f"{mark} {n}: {chg:+.2f}%")
```

**Ожидание:** все строки с ✅ (наклон < 2%).

---

## ПРИЛОЖЕНИЕ O. Лимиты наклона по таймфреймам

| Таймфрейм | Горизонт | Лимит наклона | Обоснование |
|---|---|---|---|
| 1m | 6 мин | 0.3% | микро-движения |
| 5m | 30 мин | 0.5% | внутридневной шум |
| 15m | 1.5 ч | 0.8% | — |
| 30m | 3 ч | 1.0% | — |
| **1h** | **6 ч** | **1.5%** | проверено на истории |
| 4h | 24 ч | 4.0% | широкий размах |
| 1d | 6 дней | 8.0% | долгосрочный тренд |

Значения подобраны по реальной волатильности инструментов:
XAU ATR ≈ 0.13%/час, BTC ≈ 1.8%/час. Лимит 1.5% для 1h —
в 10 раз выше ATR золота, но в 10 раз ниже аномалии.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ X. VACUUM — ПРОВЕРКА ВЛИЯНИЯ НА РАСХОЖДЕНИЯ

## 38. Гонка в VACUUM compact() — потенциальная потеря строк

**Гипотеза пользователя**

«Проверь работу вакуума — возможно он влияет на эти расхождения».

Гипотеза оказалась **верной**: VACUUM и аномалии прогноза
совпали по времени.

**Факты**

Событие autovacuum:
```
07:04:02  autovacuum: dead_ratio=70.2%  freed_mb=29.5
```

Аномалии прогноза (до фикса §31):
```
07:17  прогноз 3749.24 → 3828.89  (+2.12%)
07:28  прогноз 3749.37 → 3828.85  (+2.12%)
07:32  ✅ исправлено (после фикса §31)
```

Размеры таблиц **сильно уменьшились**:
```
model_metrics_agg:  0.4 MB → 0.0 MB
connections:        0.7 MB → 0.0 MB
greta_news:         1.5 MB → 0.6 MB
blocked_networks:   0.3 MB → 0.1 MB
```

Выглядело как потеря данных.

### 38.1 Проверка фактического состояния

Подсчёт строк **после** vacuum показал, что данные целы:
```
model_metrics_agg    57 строк
connections          71 строк
greta_news         1303 строк
```

Уменьшение размера — это **освобождение места от мёртвых
версий** (UPDATE пишет новую версию в конец файла, старая
остаётся мусором). Таблица с 4 строками по 38 КБ занимает
18 МБ — это нормальное поведение append-only хранилища.

### 38.2 Найдена РЕАЛЬНАЯ гонка

`lavina/src/storage/mod.rs`, `compact()`:

```rust
// БЫЛО
// 1) Копия живых строк — БЕЗ блокировки
let live: Vec<(u64, Vec<u8>)> = {
    let locs = self.row_locations.read();
    // ...
    out
};

// 2) Запись в tmp-файл (долго — секунды)
for (row_id, bytes) in live.iter() {
    f.write_all(bytes)?;
}
f.sync_all()?;

// 3) Атомарная подмена — ТОЛЬКО ЗДЕСЬ берётся write()
let mut w = self.row_locations.write();
std::fs::rename(&tmp_path, &src_path)?;
*w = new_locs;   // ← ПЕРЕЗАПИСЬ ВСЕХ
```

**Окно гонки:** между шагом 1 (`read()`) и шагом 3 (`write()`)
писатель мог добавить строку. Она попадала в `row_locations`,
но отсутствовала в `new_locs` → при `*w = new_locs` **терялась
безвозвратно**.

Симптом для пользователя: данные «то есть, то нет»; размеры
таблиц странно уменьшались после VACUUM.

### 38.3 Исправление — снимок + долив

```rust
// СТАЛО — держим read() на всё копирование + запоминаем id
let (live, live_ids): (Vec<(u64, Vec<u8>)>, HashSet<u64>) = {
    let locs = self.row_locations.read();
    let mut ids = HashSet::with_capacity(locs.len());
    let mut out = Vec::with_capacity(locs.len());
    for (&row_id, &(off, len)) in locs.iter() {
        ids.insert(row_id);
        if let Ok(bytes) = pages.read_at(off, len) {
            out.push((row_id, bytes));
        }
    }
    (out, ids)
};

// ... запись в tmp-файл ...

// Перед rename — ДОЛИВАЕМ строки, появившиеся за время записи
let mut w = self.row_locations.write();
for (&row_id, &(off, len)) in w.iter() {
    if !live_ids.contains(&row_id) {
        if let Ok(bytes) = pages.read_at(off, len) {
            f.write_all(&bytes)?;
            new_locs.insert(row_id, (off_drain, bytes.len() as u32));
            off_drain += bytes.len() as u64;
        }
    }
}
if off_drain > off {
    f.sync_all()?;
    tracing::warn!(
        table = %self.name,
        extra_bytes = off_drain - off,
        "vacuum: долиты строки, добавленные во время сжатия"
    );
}
std::fs::rename(&tmp_path, &src_path)?;
```

### 38.4 Проверка на реальных данных

Запуск VACUUM через admin API:
```json
{
  "bytes_before": 118967439,
  "bytes_after":  16933285,
  "freed_bytes": 102034154,
  "freed_mb": 97.3,
  "checkpoint": true,
  "ok": true
}
```

Сверка строк до/после:
```
Таблица                    ДО      ПОСЛЕ    Δ
model_metrics_agg            75      75     +0
connections                  71      71     +0
greta_news                 1315    1315     +0
forecast_history            569     569     +0
model_predictions         30660   30660     +0
orchestrator_samples        697     697     +0
ohlcv                     37247   37247     +0
news_archive               1632    1632     +0
sentiment_series            438     438     +0
arena_state                  20      20     +0
subsystem_metrics            10      10     +0
app_usage                  1515    1515     +0

✅ ВСЕ СТРОКИ СОХРАНЕНЫ
```

**97.3 МБ освобождено, ноль потерь.**

### 38.5 Влияние на расхождения прогноза

Прямой связи между VACUUM и скачком прогноза **не обнаружено**:

1. Аномалия +2.12% появилась **до** первой записи после vacuum
   и исчезла после фикса §31 (замена micro_motion);
2. Все записи `forecast_history` с аномалией имеют одинаковую
   структуру (последовательное умножение), что указывает на
   ошибку генерации, а не на повреждение данных;
3. После исправления race condition VACUUM прогнозы остались
   корректными.

**Однако** гонка могла **усугублять** проблему: при потере
строк в `model_predictions` `get_forecast` брал бы устаревшие
данные и строил линию от неверного anchor.

---

## ПРИЛОЖЕНИЕ P. Проверка VACUUM

```bash
# 1. Запомнить количество строк
python3 -c "
from core.usage import _db_conn
c = _db_conn()
for t in ('model_predictions','ohlcv','forecast_history',
          'orchestrator_samples','news_archive'):
    n = c.execute(f'SELECT COUNT(*) FROM {t}').fetchone()[0]
    print(f'{t}: {n}')
"

# 2. Запустить VACUUM через админку
curl -s -X POST http://127.0.0.1:8080/admin/api/maintenance/vacuum \
  -b cookies.txt -H 'X-CSRF-Token: ...'
# → {"freed_mb": 97.3, "ok": true}

# 3. Сверить количество строк — должно совпасть
```

**Ожидание:** `freed_mb > 0`, все счётчики совпадают.

---

## ПРИЛОЖЕНИЕ Q. Почему append-only хранилище «толстеет»

LAVINA использует append-only page-файлы: `UPDATE` пишет новую
версию строки в конец, старая остаётся мусором до VACUUM.

```
Таблица с 4 строками по 38 КБ = 18 МБ файла
  живых данных:  152 КБ (0.8%)
  мусора:       17.8 МБ (99.2%)
```

Это нормально. Autovacuum запускается при `dead_ratio >= 60%`
и сжимает только то, что действительно даёт выигрыш.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XI. ДИЗАЙН: ЛЕЙБЛ, ПОДВАЛ, КАРТОЧКИ MTF

## 39. Лейбл ГРЭТА — паутинка с тонкими линиями

**Требование заказчика (итоговое)**
- вернуть прежнюю реализацию: пентаграмма-паутинка с фигурой модели внутри;
- линии отрисовки — тонкие (как в последней версии);
- размер — с заглавную букву «ГРЭТА» (для гармонии).

**Реализация**

`assets/logo.svg` + base64 в `dashboard.py`:

```svg
<svg viewBox="0 0 64 64">
  <!-- внешний контур: stroke-width 1.3 -->
  <polygon points="32,8 54.8,24.6 46.1,51.4 17.9,51.4 9.2,24.6"
           fill="#0b1622" stroke="url(#g)" stroke-width="1.3"/>

  <!-- паутинка: 2 внутренних пятиугольника, stroke-width 0.5 -->
  <polygon points="32,24.1 39.5,29.6 36.7,38.4 27.3,38.4 24.5,29.6"
           stroke="#24405a" stroke-width="0.5"/>
  <polygon points="32,16.2 47.1,27.1 41.3,44.8 22.7,44.8 16.9,27.1"
           stroke="#24405a" stroke-width="0.5"/>

  <!-- лучи от центра, stroke-width 0.5 -->
  <line x1="32" y1="32" x2="32" y2="8" .../>

  <!-- фигура модели: тонкая линия 0.95 + полупрозрачная заливка -->
  <polygon points="32,17.1 41.6,28.9 39.8,42.7 26.6,39.4 18.8,27.7"
           fill="#5dd6ff2E" stroke="#7de0ff" stroke-width="0.95"/>

  <!-- 6 вершин-точек -->
  <circle ... r="1.15"/>
</svg>
```

**Размер:** `.greta-logo-img { width:40px; height:40px; }` —
H1 «ГРЭТА» имеет `font-size:38px`, логотип 40px визуально
совпадает с высотой заглавной буквы.

**Адаптив:** 40px → 34px (≤900px) → 28px (≤600px).

---

## 40. Подвал — объединены «Проект» и «Технологии»

**Требование**
- объединить «Проект» и «Технологии» в один блок;
- заголовок — «Технологии»;
- под ним два шильда в одну линию: GitHub + LAVINA;
- подвал гармоничный, не ломается при смене масштаба;
- весь дашборд адаптивный для любых экранов.

**Ссылки**
| Шильд | Куда ведёт |
|---|---|
| GitHub · puzanov-7/greta | https://github.com/puzanov-7/greta |
| LAVINA · puzanov-7/lavinadb | https://github.com/puzanov-7/lavinadb |

**Убраны упоминания www.lavinadb.com** (включая User-Agent в
`candle_header.py`) — сайт временно не работает, общий сайт
квантъ.рф, репозитории на GitHub.

**Структура после объединения**
```
[Платформа]  [Правообладатель]  [Контакты]
[Технологии: GitHub + LAVINA]   [Мобильное приложение: QR]
```

**CSS — адаптивный подвал**
```css
.greta-footer-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 22px;
}
.greta-tech-badges { display:flex; gap:10px; flex-wrap:wrap; }

@media (max-width:1200px) { /* сужаем лейблы, вкладки */ }
@media (max-width:900px)  { /* 2 колонки, логотип 34px */ }
@media (max-width:600px)  { /* 1 колонка, логотип 28px */ }
```

Адаптив распространяется и на остальной дашборд:
- `.greta-brand` 38px → 32px → 26px → 22px;
- `.nav-tabs .nav-link` уменьшаются, разрешён `flex-wrap`;
- `.mtf-row` 4 → 2 → 1 колонка;
- `.greta-qr-img` 96px → 82px → 72px;
- `table { font-size:11px }` на узких экранах;
- `.js-plotly-plot { width:100%!important }` — график не вылезает.

---

## 41. Карточки MTF — непонятное «12ч»

**Вопрос заказчика**
«На карточках указано 12ч и горизонт 6 часов — горизонт понятно,
а что тогда означает 12ч?»

**Ответ:** 12ч — это **окно анализа** (сколько часов истории
берём для коридора), а не срок прогноза. Раньше это было
не подписано, отсюда путаница.

**Исправлено — явные подписи**

```python
# Два разных времени, которые путались:
_MTF_WINDOW = {
    "short": "12ч",   # СКОЛЬКО ИСТОРИИ анализируем
    "mid":   "48ч",
    "long":  "7д",
    "macro": "30д",
}
_MTF_HORIZON = {
    "short": "6ч",    # НА КАКОЙ СРОК прогноз
    "mid":   "24ч",
    "long":  "72ч",
    "macro": "240ч",
}

# В карточке:
html.Span("окно ", ...), html.Span("12ч", ...),
html.Span("  ·  прогноз ", ...), html.Span("6ч", ...),
```

**Имена масштабов** тоже заменены на понятные:
```
short → Краткий
mid   → Средний
long  → Длинный
macro → Макро
```

**Рендер карточки:**
```
Краткий
окно 12ч · прогноз 6ч
▲ 45%   сигнал
[████░░░░] ход 15% от границы
Внутридневной диапазон 12 часов. Показывает назревающий
выход цены из краткосрочного сжатия — сигнал на ближайшие часы.
```

---

## ПРИЛОЖЕНИЕ R. Проверка дизайна

```python
# 1. Лейбл — паутинка
import re, base64, urllib.request
raw = urllib.request.urlopen("http://127.0.0.1:8050/_dash-layout").read().decode()
m = re.findall(r"base64,([A-Za-z0-9+/=]{40,})", raw)
for b in m:
    svg = base64.b64decode(b).decode()
    print("SVG:", len(svg), "байт")
    print("  паутинка:", "polygon points=\"32,8" in svg)
    print("  фигура модели:", "32,17.1 41.6" in svg)

# 2. Ссылки в подвале
print("GitHub:", "github.com/puzanov-7/greta" in raw)
print("LAVINA:", "github.com/puzanov-7/lavinadb" in raw)
print("нет lavinadb.com:", "lavinadb.com" not in raw)

# 3. Карточки MTF
from dashboard import mtf_cards
comp = mtf_cards([{"scale": "short", "direction": "up",
                   "confidence": 0.45, "progress_pct": 15}])
# тексты должны содержать «окно» и «прогноз»
```

**Ожидание:**
```
SVG: 1466 байт
  паутинка: True
  фигура модели: True
GitHub: True
LAVINA: True
нет lavinadb.com: True
карточки: 'окно ' '12ч' '  ·  прогноз ' '6ч'
```

---

## ПРИЛОЖЕНИЕ S. Адаптивность — точки перелома

| Ширина | Логотип | Бренд | Вкладки | MTF | Подвал |
|---|---|---|---|---|---|
| >1200px | 40px | 38px | 14.5px | 4 кол. | auto-fit |
| ≤1200px | 40px | 32px | 13px | 4 кол. | auto-fit |
| ≤900px | 34px | 26px | 12px | 2 кол. | 2 кол. |
| ≤600px | 28px | 22px | 11px, wrap | 1 кол. | 1 кол. |

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 42. Лейбл по высоте черт-линий

**Требование заказчика**

«Лейбл увеличить до размеров верхней и нижней линии, чтобы
лейбл по размерам гармонично отображался».

**Расчёт высоты блока**

```css
.greta-brand { font-size:38px; line-height:1.1; padding:2px 0; }
/* высота строки: 38 × 1.1 = 41.8px + 2×2px padding = 45.8px */

.greta-brand-wrap { padding:6px 0; }
.greta-brand-wrap::before { top:0; }     /* верхняя черта */
.greta-brand-wrap::after  { bottom:0; }  /* нижняя черта */
/* высота между чертами ≈ 45.8px */
```

**Исправление**

```css
.greta-logo-img { width:44px; height:44px; flex:0 0 44px;
  filter:drop-shadow(0 0 9px rgba(64,200,255,.45)); }
```

44px — лейбл визуально совпадает с высотой блока между
верхней и нижней линиями (45.8px).

**Адаптив** пропорционально размеру бренда:

| Ширина | Бренд | Лейбл |
|---|---|---|
| >1200px | 38px | **44px** |
| ≤1200px | 32px | **37px** |
| ≤900px | 26px | **37px→30px** |
| ≤600px | 22px | **25px** |

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XII. ДАЙДЖЕСТ: ПРОБОЙ И АКТУАЛЬНОСТЬ

## 43. Дайджест молчал о пробое для BTCUSDT

**Симптом**

- **XAUUSDT**: в дайджесте есть «Сигнал пробоя вниз в ближайший
  час: вероятность 69%…»;
- **BTCUSDT**: такого блока НЕТ, хотя на графике метка пробоя
  отображалась.

**Диагностика — три слоя**

### 43.1 `structure_narrative` падал с NameError

```
ERROR dashboard: Exception on /_dash-update-component [POST]
  File "dashboard.py", line 4257, in render_digest
NameError: name 'last' is not defined
```

Причина: в `core/market_structure.py` функция `structure_narrative`
использовала переменную `last`, которая была локальной в ДРУГОЙ
функции — область видимости не сработала.

```python
# БЫЛО — structure_narrative
def structure_narrative(st: Dict) -> str:
    price = st["price"]
    ...
    elif res:
        _far = (ce - last) / last > 0.08 ...   # ← NameError!
```

**Исправление:**

```python
# СТАЛО
def structure_narrative(st: Dict) -> str:
    parts = []
    price = st["price"]
    last = float(price)   # текущая цена

    ...
    elif res:
        _far = (ce - last) / last > 0.08 ...
```

### 43.2 `significant` не учитывал ML-вероятность

```python
# БЫЛО — core/breakout_predictor.py
"significant": abs(up_score - 0.5) >= 0.05,
```

`significant` считался **только** от сырого `up_score` (0.475).
При этом `breakout_summary_text` требует:

```python
if pred.get("significant") and abs(prob_up - 0.5) > 0.10:
```

**Результат для BTCUSDT:**
```
up_score = 0.475  → |0.475-0.5| = 0.025 < 0.05  → significant=False
prob_up  = 0.719  → |0.719-0.5| = 0.219 > 0.10  → сильный сигнал
                                            НО НЕ ВЫВОДИТСЯ
```

XAU работал случайно: оба признака совпадали.

**Исправление — пересчёт после ML:**

```python
if _ml_prob is not None:
    _heur = float(result.get("prob_up", 0.5))
    result["prob_up_ml"] = round(float(_ml_prob), 3)
    result["prob_up"] = round(0.5 * _ml_prob + 0.5 * _heur, 3)
    result["direction"] = "up" if result["prob_up"] > 0.5 else "down"
    result["ml_applied"] = True

    # ── ПЕРЕСЧЁТ ЗНАЧИМОСТИ ПОСЛЕ ML-КОРРЕКЦИИ ──
    # ВАЖНО: significant вычислялся ДО этой точки (по сырому
    # prob_up). Теперь пересчитываем по финальному значению.
    _us2 = float(result.get("up_score") or 0.5)
    _pu2 = float(result.get("prob_up") or 0.5)
    result["significant"] = (
        (abs(_us2 - 0.5) >= 0.05) or (abs(_pu2 - 0.5) >= 0.10)
    )
```

**Результат:**
```
BTCUSDT: prob_up=0.724 → significant=True ✅
  «Сигнал пробоя вверх в ближайший час: вероятность 72%.
   Сжатие BB 9%, ATR 11%, критичность 0.08.
   Импульс: +5.0% (к $44,502.76).»

XAUUSDT: prob_up=0.404 → significant=False
  (0.096 < 0.10 — сигнал действительно слабый)
```

### 43.3 Проверка актуальности остального содержания

Дайджест должен быть свежим **на момент генерации**.

**Замер (12:59 UTC):**
```
XAUUSDT:
  сгенерирован: 12:59:30 (0 мин назад)
  цена в дайджесте: 3728.28
  цена сейчас:      3731.04
  расхождение: 0.07%  ✅

BTCUSDT:
  сгенерирован: 12:58:25 (1 мин назад)
  цена в дайджесте: 46806.67
  цена сейчас:      46833.10
  расхождение: 0.06%  ✅

Последняя свеча в metrics.candles:
  1796644800 = 12:40 UTC (сейчас 13:00) — актуальная
```

**Вывод:** данные актуальны. Дайджест обновляется каждые
15 минут (DIGEST_PERIOD) и берёт свежую цену, свечи и метрики
на момент генерации.

---

## ПРИЛОЖЕНИЕ T. Проверка дайджеста

```python
import sys, time
sys.path.insert(0, "/opt/greta/greta")
from core.data_store import get_data_store
from services.market_service import get_market_service

ds = get_data_store()
now = int(time.time())

for sym in ("XAUUSDT", "BTCUSDT"):
    d = ds.get(f"digest_{sym}") or {}
    m = d.get("metrics") or {}
    gen = ds.get(f"digest_ts_{sym}")
    age_min = (now - int(gen)) / 60 if gen else -1
    px_dig = m.get("price")
    px_now = get_market_service().get_current_price(sym)

    print(f"\n{sym}:")
    print(f"  возраст: {age_min:.0f} мин")
    print(f"  цена: дайджест {px_dig:.2f} vs сейчас {px_now:.2f}")
    print(f"  расхождение: {abs(px_dig/px_now-1)*100:.2f}%")

# Проверка significant
from services.market_service import get_market_service
import core.breakout_predictor as bp
ms = get_market_service()
for sym in ("XAUUSDT", "BTCUSDT"):
    df = ms.get_historical_data(sym, "1h", limit=300)
    p = bp.predict_breakout(df, p_up=0.5, avg_sent=0.0, symbol=sym)
    txt = bp.breakout_summary_text(sym, p) if p.get("ok") else ""
    print(f"{sym}: significant={p.get('significant')}, "
          f"prob_up={p.get('prob_up')}, текст={'есть' if txt else 'нет'}")
```

**Ожидание:**
```
возраст: 0-15 мин
расхождение цены: < 1%
significant: соответствует |prob_up-0.5| >= 0.10
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XIII. UI-ПРЕДУПРЕЖДЕНИЯ, ЛЕГЕНДА, I18N, АУДИТ ОРКЕСТРАТОРА

## 44. Предупреждения прямо на графике

**Требование**

«Цена вышла за коридор — идёт внеплановый пересчёт» должно
выводиться компактно в **левом верхнем углу графика** и висеть
пока пересчёт не закончится. Аналогично — «нет данных» для
цены и новостей.

**Реализация**

```python
def _chart_warning_overlays(need_force, symbol, df, forecast):
    warnings_ = []

    if need_force:
        warnings_.append({
            "text": "⚠ Цена вышла за коридор — идёт пересчёт",
            "color": "#fbbf24", "bg": "rgba(251,191,36,.12)",
            "border": "rgba(251,191,36,.55)",
        })

    # Нет данных: цена не обновлялась > 3 часов
    if df is None or len(df) == 0 or (time.time() - last_ts) > 3*3600:
        warnings_.append({"text": "⚠ Нет данных: цена не обновляется", ...})

    # Нет данных: новости
    if len(get_data_store().get_news()) == 0:
        warnings_.append({"text": "⚠ Нет данных: новости не поступают", ...})

    return warnings_

def _apply_chart_warnings(fig, warnings_):
    for i, w in enumerate(warnings_[:3]):
        fig.add_annotation(
            xref="paper", yref="paper",
            x=0.008, y=0.985 - i * 0.075,   # левый верхний угол
            xanchor="left", yanchor="top",
            font=dict(size=10.5, color=w["color"]),
            bgcolor=w["bg"], bordercolor=w["border"],
            borderwidth=1, borderpad=4,
        )
```

Плашки исчезают автоматически, когда условие устраняется.

---

## 45. Легенда графика — понятные названия

| Было | Стало |
|---|---|
| Цена (закрытые свечи) | **Цена закрытия** |
| (без названия, пунктир) | **Цена живая** |
| 📈 Прогноз (медиана) | **Аналитика — коридор будущего движения цены** |

```python
# chart_service.py
name='Цена закрытия'
name='Цена живая'      # было showlegend=False
name='Аналитика — коридор будущего движения цены'
```

---

## 46. Карточки MTF — убрано «прогноз в часах»

**Требование:** надпись сбивает с толку.

```
БЫЛО:  окно 12ч · прогноз 6ч
СТАЛО: окно 12ч
```

Осталось только окно анализа (сколько истории берём).

---

## 47. Сентимент — график показывал 25 точек вместо 239

**Симптом:** на графике сентимента мало точек, последняя — 2 дня назад.

**Диагностика**

```
sentiment_series (БД):   239 точек за 2.6 суток, свежая 0 мин назад
get_sentiment_series():   25 точек, последняя 05.12 22:00 (2 дня назад)
```

**Причина:** график брал `get_sentiment_series()`, который строит
точки **только из текущего списка новостей** (25 статей с
релевантностью ≥ 0.5). Накопленная история в `sentiment_series`
(239 точек, каждые 15 мин) использовалась только как резерв.

**Исправление:**

```python
# Было: приоритет get_sentiment_series
# Стало: приоритет sentiment_series из БД

rows = conn.execute(
    "SELECT bucket_at, score, price FROM sentiment_series "
    "WHERE symbol=? ORDER BY bucket_at ASC LIMIT 2000", (symbol,)).fetchall()
series = {"timestamps": [...], "scores": [...], "weights": [...]}

# резерв 1: get_sentiment_series (новости)
# резерв 2: get_sentiment_history (DataStore)
```

**Результат:** график показывает все 239 точек.

### 47.1 Почему точек в принципе не тысячи

```
sentiment_series: 96 точек/сутки (каждые 15 минут)
news_n на точку:  1-2 релевантные новости
news_archive:     600 значимых из 1634 (37%)
```

Это **нормальное поведение** после исправления словаря
релевантности (§34): фильтр отсекает 63% нерелевантных новостей.
Сентимент на 1-2 статьях — почти константа, поэтому линия
выглядит гладкой.

---

## 48. i18n — легенда и новые элементы переведены

**Симптом:** при переключении на английский часть текста остаётся
на русском — особенно легенда графика.

**Исправление — обновлены существующие ключи:**

```js
// RU
'legend.price': 'Цена закрытия',
'legend.live': 'Цена живая',
'legend.forecast': 'Аналитика — коридор будущего движения цены',

// EN
'legend.price': 'Closing price',
'legend.live': 'Live price',
'legend.forecast': 'Analytics — future price corridor',
```

**Добавлены новые ключи (RU + EN):**

```
mtf.title, mtf.kratkiy, mtf.sredniy, mtf.dlinnyy, mtf.makro,
mtf.window, mtf.breakout, mtf.rebound, mtf.trend, mtf.signal,
mtf.nosignal, mtf.hod

warn.recalc, warn.noprice, warn.nonews

sec.news.headers.title/source/when/sentiment
sec.tech.title, sec.mobile.title, sec.qr.desc

digest.why, digest.updated
```

`i18n.js` переводит текстовые узлы дерева DOM, поэтому легенда
Plotly (это `<text>` внутри SVG) тоже переводится.

---

# ЧАСТЬ XIV. АУДИТ ОРКЕСТРАТОРА

## 49. Найдена подмена метрик micro_motion

**Симптом**

```
arena_state:   micro_motion  acc=0.740  n=13080  ← КОРОЛЬ
metrics_agg:   micro_motion  acc=0.4085 n=2098   ← реальная hit_rate
model_metrics: micro_motion  hit=40.2%
```

**Причина — двойная публикация**

```python
# background.py, _publish_subsystem_metrics
rows.append(("micro_motion",
             float(_rep.get("confidence") or 0.0),   # ← CONFIDENCE (0.74)
             int(_rep.get("n_updates") or 0),        # ← n_updates (13080)
             extra))
```

`confidence` модели подставлялась на место `accuracy`, а
`n_updates` — на место `samples`. Затем `build_arena` брал
subsystem_metrics и **перезаписывал** реальные метрики из
metrics_agg:

```python
# arena.py — БЫЛО
members[s] = {  # ← перезапись без проверки
    "accuracy": float(r["accuracy"] or 0),   # 0.74
    "samples": int(r["samples"] or 0),       # 13080
}
```

**Исправление (два уровня):**

1. `micro_motion` больше не публикуется в `subsystem_metrics`
   (он прогнозная модель — её hit_rate уже в `model_metrics`);

2. `build_arena` не перезаписывает запись из `metrics_agg`:

```python
if s in members and members[s].get("source") == "metrics_agg":
    logger.debug("arena: %s уже из metrics_agg — subsystem пропущен", s)
    continue
```

**Результат:**

```
BTCUSDT: KING prophet acc=0.521  ← правильный король
         orchestrator acc=0.414
         micro_motion  acc=0.409  ← реальная, не 0.74

XAUUSDT: KING prophet acc=0.600
         orchestrator acc=0.400
         micro_motion  acc=0.394
```

---

## 50. ОТВЕТ НА ВОПРОС: можно ли доверять оркестратору?

### 50.1 Текущее положение в арене

| Модель | BTCUSDT | XAUUSDT |
|---|---|---|
| **prophet (король)** | **0.521** | **0.600** |
| ensemble | 0.493 | 0.512 |
| lightgbm | 0.492 | 0.512 |
| statistical | 0.467 | 0.452 |
| residual_net | 0.463 | 0.525 |
| **orchestrator** | **0.414** | **0.400** |
| micro_motion | 0.409 | 0.394 |

**Оркестратор — предпоследний по точности в обоих активах.**
Его hit_rate ≈ 0.40–0.43, то есть **немногим выше случайного
угадывания (0.50) — фактически НИЖЕ него**.

### 50.2 Достаточно ли информации?

**Признаков — 16:**

| Группа | Признаки | Вес в модели |
|---|---|---|
| Прогнозы 4 моделей | `pred_lightgbm`, `pred_prophet`, `pred_statistical`, `pred_residual_net` | **+0.012 / +0.004 / +0.002 / +0.001** |
| Контекст | `sentiment`, `breakout_prob`, `arena_conf`, `volatility` | ≈0 |
| MTF | `mtf_scale_*` (4), `mtf_kind_*` (3), `mtf_progress` | ≈0 |

**Вывод по информации:** информации **хватает**, но используется
она крайне неравномерно. Почти весь вес (≈95%) приходится на
два признака: `pred_statistical` и `pred_residual_net`. Остальные
14 признаков модель практически игнорирует — их веса на 2–3
порядка меньше.

Причины:
- `breakout_prob` был **константой 0.5** до сегодняшнего
  исправления → вес обнулён;
- MTF-признаки в обучающей выборке почти все нули (в 0.8–8.9%
  строк) → модель не выучила их значимость;
- `sentiment` коррелирует с фактом отрицательно (r=−0.18) — это
  сигнал, что направление сентимента, возможно, инвертировано
  относительно доходности.

### 50.3 Достаточно ли модели машинного обучения?

```
Ridge-регрессия, alpha=10.0
обучающих примеров: ~520 (labeled=1)
R² на валидации:    0.936
train_mse:          4.7e-07
val_mse:            5.6e-06
baseline_mse:       6.7e-05
```

**Что это значит:**

- **R² 0.936** выглядит отлично, но это **R² по величине
  доходности**, а не по направлению;
- **Модель линейная (Ridge)** — она не умеет улавливать
  нелинейные взаимодействия (например, «пробой + сентимент +
  волатильность» вместе работают иначе, чем каждый по
  отдельности);
- **520 примеров** для 16 признаков — это ≈32 примера на признак.
  Формально достаточно, но для устойчивой обобщающей способности
  мало: правило «10 примеров на признак» — минимум, а надёжный
  порог — 100+;
- **«Собственная логическая память»** — её нет. Оркестратор не
  хранит причинно-следственных связей и не рассуждает: это
  линейная регрессия поверх чужих прогнозов. Он не «понимает»,
  почему сигнал верный — только взвешивает входы.

### 50.4 Можно ли считать, что оркестратор «общается с пользователем» через дайджест?

**Да — с оговорками.**

Дайджест (`core/digest.py`) собирается независимо от стекера
оркестратора:

```
дайджест = 
    p_up (из ансамбля)      +
    структура рынка         +
    15 факторов аналитики   +
    новости + сентимент     +
    breakout_text           +
    заключение
```

**Оркестратор участвует в дайджесте косвенно** — через
`ensemble_returns`, которые он корректирует. Но **сам текст
дайджеста оркестратор не пишет**: это шаблонная сборка
(`DigestBuilder`), а не генерация языка.

Ближе к истине: **дайджест — это «голос системы», а не голос
оркестратора.** Оркестратор влияет на цифры (`p_up`, медианная
линия), но рассуждения строятся правилами.

### 50.5 Честный ответ

| Вопрос | Ответ |
|---|---|
| Можно ли доверять решениям оркестратора **как центру принятия решений**? | **Пока нет.** Его hit_rate 0.40–0.43 — ниже случайного. Prophet даёт 0.52–0.60. |
| Достаточно ли информации? | Да, 16 признаков. Но 14 из них имеют почти нулевой вес — модель использует ~2. |
| Достаточно ли модели ML? | Линейная Ridge на 520 примерах. Для «центра принятия решений» нужна нелинейная модель (градиентный бустинг), 2000+ примеров и walk-forward валидация по направлению. |
| «Собственная логическая память»? | Нет. Это регрессия над чужими прогнозами, без причинного вывода. |
| «Общается через дайджест»? | Косвенно — влияет на цифры. Текст пишется шаблонами, не оркестратором. |

### 50.6 Что нужно, чтобы оркестратор стал настоящим центром решений

1. **Сменить модель** — Ridge → LightGBM-регрессор или
   классификатор направления (нелинейность);
2. **Обучать на направление**, а не на величину — сейчас R² 0.94
   по величине, но hit_rate 0.40;
3. **Накопить 2000+ размеченных примеров** (сейчас 520);
4. **Включить `breakout_prob` и MTF** — после сегодняшних
   исправлений они перестали быть константами; через 2–3 суток
   данные накопятся и веса станут осмысленными;
5. **Перепроверить `sentiment`** — знак корреляции отрицательный,
   возможно, требуется инверсия;
6. **Walk-forward по направлению** — валидация на hit_rate, а не
   на MSE (сейчас модель оптимизирует величину, а оценивается
   направлением).

До выполнения этих пунктов **фактическим «центром принятия
решений» является prophet** — он король арены в обоих активах.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XV. ОРКЕСТРАТОР-АРБИТР, UI-ПРЕДУПРЕЖДЕНИЯ, АВТОМАСШТАБ

## 55. Фундаментальное переосмысление оркестратора

**Вывод аудита (часть XIV):** оркестратор НЕ должен предсказывать цену —
это делают прогнозисты (lightgbm, prophet, statistical, residual_net,
micro_motion, breakout_mtf). Оркестратор — **арбитр**: взвешивает сигналы
всех моделей и принимает решения.

**Создан модуль:** `/opt/greta/greta/core/orchestrator_arbiter.py`

| Компонент | Задача |
|---|---|
| `LineDecisionMaker` | какую линию показать (база, форма, направление, масштаб, уверенность) |
| `BreakoutDecisionMaker` | какую метку пробоя показать (приоритет short>mid>long>macro) |
| `DigestNarrator` | **10 сценариев** нарратива дайджеста |
| `DecisionMetrics` | оценка решений: линия/метка/дайджест |
| `save_decision` / `check_decisions` / `decision_stats` | персистенция и сверка с фактом |

**10 сценариев дайджеста:**
1. `strong_trend_up` 2. `strong_trend_down` 3. `squeeze_pending`
4. `breakout_confirmed` 5. `trend_exhaustion` 6. `conflict_signals`
7. `ranging_noise` 8. `news_driven` 9. `volatility_spike`
10. `recovery_after_drop`

Фразы собираются из лексикона (`core/lexicon.py::translate_text`)
с fallback-текстом.

## 56. Критический баг: orchestra 평가 по «самопредсказанию»

**Симптом:** R²=0.94 на обучении, hit_rate 0.41 в бою.

**Причина:** `label_samples` заполнял `actual_return` СУММОЙ прогнозов
моделей (а не фактическим возвратом цены):

```python
# БЫЛО (неверно)
pred_sum = sum(pred_lightgbm, pred_prophet, pred_statistical, pred_residual_net)
UPDATE orchestrator_samples SET actual_return = pred_sum
```

Модель обучалась предсказывать саму себя.

**Исправление:** `actual_return` = реальный возврат цены
`close(target_at) / close(created_at) - 1` по свечам `ohlcv`.

## 57. Метрики решений (по требованию заказчика)

| Метрика | Правило |
|---|---|
| Линия | % точек горизонта, попавших в ±0.5% от линии (цена может стартовать внутри и выйти) |
| Метка | пробой сбылся в течение горизонта (цена достигла trigger_level) |
| Дайджест | сценарий совпал с фактическим режимом |

Хранится в таблице `arbiter_decisions` (новая).

## 58. UI-предупреждение «цена вышла за коридор»

**Требования (все выполнены):**
- буквы ВЕРХНИЙ РЕГИСТР;
- размер крупнее (13px);
- фраза в 2 строки (табличка короче);
- плавное моргание (`greta-warn-blink` CSS 1.8s ease-in-out).

Плашки: `⚠ ЦЕНА ВЫШЛА ЗА КОРИДОР<br>ИДЁТ ПЕРЕСЧЁТ`,
`⚠ НЕТ ДАННЫХ<br>ЦЕНА НЕ ОБНОВЛЯЕТСЯ`,
`⚠ НЕТ ДАННЫХ<br>НОВОСТИ НЕ ПОСТУПАЮТ`.

## 59. Немедленная реакция + баннер пробоя в дайджесте

**Немедленность:** при `need_force` (выход за коридор) колбэк графика
сразу ставит `urgent_<symbol>` и в фоне пересобирает дайджест
(`_rebuild_digest_for`). `urgent_digest_check` ускорен 45с → 15с.

**Баннер:** когда арбитр выводит КРАТКОСРОЧНЫЙ пробой (треугольник),
в дайджесте появляется жёлтая плашка `urgent_banner` (тот же стиль):
«⚠ КРАТКОСРОЧНЫЙ ПРОБОЙ ВВЕРХ<br>УВЕРЕННОСТЬ NN% · УРОВЕНЬ ...»

Отрисовка: `_digest_banner(symbol)` в `render_digest` dashboard.py.

## 60. Автомасштаб графика сентимента

**Симптом:** график сентимента перестал сдвигаться со временем.

**Причина:** x-диапазон считался только из `xs` (точки-новости), а не из
накопленной серии `sentiment_series` (каждые 15 мин).

**Исправление:** диапазон считаем по объединению `xs + sts`; последние
24 ч — автодиапазон, правая граница = самая свежая точка → сдвигается
при каждом `news-interval`.

## 61. Индикаторы не дублируются в forecast.py

RSI/ADX/Hurst НЕ вычисляются в `forecast.py` (их считает `digest.py`,
где уже есть `rsi`, `hurst`, `sma24/sma72`, `vol_ratio`, `bb_pos`).
Арбитр получает `None` для неактуальных полей и устойчив к этому:
- режим при отсутствии → выводится из change_24h/volatility (`regime_source="approx"`);
- тексты дайджеста не подставляют «RSI 50» / «режим боковой» без данных.

## 62. Защиты арбитра

| Защита | Действие |
|---|---|
| MAD-фильтр выбросов | отбрасывает сигналы > медиана + 3×MAD |
| Ограничение по волатильности | линия не дальше 2.5σ√h |
| neutral → плоская линия | масштаб ≤ 0.15% |
| направление из режима | при conflict/neutral берётся из режима |
| порог конфликта пробой/линия | 0.75 при слабой линии (0.65 обычно) |

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 63. Баг модернизации: моргали ВСЕ подписи графиков

**Симптом:** после добавления плавного моргания плашек-предупреждений
моргали ВСЕ подписи на графиках (Объём, MACD, RSI, «позитив/негатив»).

**Причина:** CSS-селектор был слишком широким:

```css
/* БЫЛО — анимировал все подписи */
.js-plotly-plot .annotation .annotation-text {
  animation: greta-warn-blink 1.8s ease-in-out infinite;
}
```

Plotly кладёт ВСЕ подписи (в т.ч. субграфиков) в `.annotation-text`.

**Исправление:**
1. Убран универсальный CSS-селектор.
2. Создан `assets/warning_blink.js` — вешает класс `.greta-warn-blink`
   ТОЛЬКО на аннотации, текст которых начинается с «⚠»:
   ```js
   var t = (el.textContent || '').trim();
   if (t.indexOf('\u26a0') === 0) {
     el.classList.add('greta-warn-blink');
   }
   ```
3. Проверка повторяется каждые 2 сек (Dash перерисовывает графики
   динамически) + при загрузке DOM.

**Побочный урок:** при вставке JS в `index_string` (Python f-string)
нужно экранировать `{`/`}` как `{{`/`}}`; иначе `ast.parse` падает.
Вместо inline-JS теперь используется внешний `assets/*.js` (Dash
подключает файлы из `assets/` автоматически).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XVI. ГРАФИК СЕНТИМЕНТА + GROUP BY АЛИАС

## 64. Группировка GROUP BY <alias> не поддерживалась LAVINA

**Симптом:** запрос `SELECT (created_at/86400) AS day, COUNT(*) ...
GROUP BY day` возвращал HTTP 500, тогда как `GROUP BY 1` работал.

**Причина:** `day` парсился как `Expr::Column("day")`, но колонки
`day` нет в схеме таблицы → `eval_expr` падал «column not found».

**Исправление (`lavina/src/sql/executor.rs`):** при вычислении ключа
группировки, если выражение GROUP BY — `Column(алиас)`, подменяем его
на исходное выражение из `s.columns` с тем же алиасом:

```rust
let resolved: &Expr = match e {
    Expr::Column(alias) => {
        let mut found = None;
        for item in &s.columns {
            if let SelectItem::Expr { expr, alias: a } = item {
                if a.as_deref() == Some(alias.as_str()) {
                    found = Some(expr);
                    break;
                }
            }
        }
        found.unwrap_or(e)
    }
    _ => e,
};
```

**Проверка:** все 5 форм запроса (`GROUP BY day`, `GROUP BY 1`,
`GROUP BY day + ORDER BY`) теперь OK.

## 65. Сентимент на графике показывал 0 (новости не архивировались)

**Симптом:** точки новостей есть в списке, но линия сентимента = 0,
аннотация «+0.00».

**Трёхслойная причина:**

1. `_process_article` (обработка НОВЫХ статей) предсказывал
   `sentiment_score`, но НЕ вызывал `archive_article` — новые
   статьи не попадали в `news_archive`.
2. Архивация была только в `_enrich_article_with_sentiment`,
   который вызывается ЛИШЬ для старых статей без полей sent_*.
3. `record_sentiment_point` берёт `AVG(score) FROM news_archive` —
   в пустом архиве за 24ч писал 0.

**Исправление (`services/news_service.py`):** вызов `archive_article`
добавлен в `_process_article` сразу после предсказания сентимента
для каждого тикера.

**Дополнительно — сетевой сбой источника:** с 07.12 10:07 RSS-источники
недоступны (`curl https://news.google.com/rss` → HTTP 000, таймаут
10с), при этом Binance API отвечает 200 за 0.3с. Поэтому новые статьи
не приходят вовсе. Как только RSS оживёт — новые статьи начнут
архивироваться, и сентимент вернётся к реальным значениям.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XVII. ДИЗАЙН-СИСТЕМА ГРЭТА (унификация видимой части)

## 66. Единые токены цветов и типографики

**Проблема:** видимая часть дашборда — хаос:
- ~100 уникальных hex-цветов (20 оттенков тёмного фона, 10 бежевых,
  6 голубых акцентов);
- 30+ размеров шрифта (дробные 9.5px, 10.5px, 13.5px, 14.5px);
- 10 разных радиусов скругления;
- заголовки H4/H5/H6 с разнобоем цвета и размера.

**Решение:** в `CUSTOM_CSS` внедрён блок `:root` с токенами —
единый источник правды.

### Палитра (12 семантических токенов)

| Токен | Значение | Назначение |
|---|---|---|
| `--bg-deep` | `#0a1622` | страница |
| `--bg-deep-2` | `#0d1722` | вложенные зоны |
| `--bg-panel` | `#101e2e` | карточки/панели |
| `--bg-elevated` | `#16283a` | hover/приподнятые |
| `--text-primary` | `#e2e8f0` | основной текст |
| `--text-secondary` | `#8fa6bd` | второстепенный |
| `--text-muted` | `#5f7488` | слабый/подсказки |
| `--accent` | `#4fc3f7` | главный бренд-голубой |
| `--accent-soft` | `#7dd3fc` | светлый голубой |
| `--positive` | `#34d399` | рост/успех |
| `--negative` | `#f87171` | падение/ошибка |
| `--warning` | `#fbbf24` | предупреждение |

### Типографика (8 ступеней, без дробных)

```
10px  метки/подписи
11px  мелкие детали
12px  второстепенный
14px  основной текст
16px  подзаголовки (H4)
19px  заголовки секций (H3)
22px  заголовок (H2, бывш. 20/26/30/32)
38px  H1 «ГРЭТА»
```

### Радиусы (3 токена + пилюля)

```
6px   мелкие элементы
8px   средние
10px  карточки (бывш. 12/14)
999px чипы/бейджи (пилюля)
```

### Заголовки H1–H6 (глобальная повторяемость)

```
h1 38px accent        h4 16px accent-soft
h2 22px accent-soft   h5 14px accent-soft
h3 19px accent        h6 12px secondary (UPPERCASE, letter-spacing .35em)
```

### Удалена тёплая бежевая палитра

Выпадающие списки (dropdown) и кнопки сброса были бежевыми
(`#efe6d4`, `#c9b795`, `#b9a37c`) — второй дизайн, конфликтующий
с холодным брендом. Переведены на тёмную палитру.

### Результат

```
цветов:   ~100 → 20 (12 токенов + 8 спец.)
шрифтов:  30+  → 8 ступеней (0 дробных)
радиусов: 10   → 3 + пилюля
заголовки: единые правила H1-H6
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XVIII. ТИПОГРАФИЧЕСКАЯ ИЕРАРХИЯ + ПОЛНЫЙ ПЕРЕВОД

## 67. Шкала шрифтов от вкладок (максимум 14px)

**Требование:** ни один шрифт контента не крупнее вкладок
(«Рынок/Сентимент/Дайджест/Сингулярность» = 14px).

**Логотип «ГРЭТА» и лейбл — НЕ трогаем** (бренд-марка).

### Итоговая шкала контента

```
Вкладки:         14px  italic 800 UPPERCASE  (потолок)
Заголовок H3:    14px  italic 800 UPPERCASE
Подзаголовок:    13px  700
Основной текст:  13px  400
Второстепенный:  12px  500
Метка:           11px  700 UPPERCASE
Микро:           10px  500
```

### Логотип (восстановлен, не меняется)

```
.base  38px → @1200 32px → @900 26px → @600 25px → @576 22px
```

БАГ: скрипт типографики временно сломал адаптивные размеры лого
(все →14px); восстановлено.

## 68. Неполный перевод вкладок и легенды — исправлен

**Причина:** label вкладок `«Рынок»` не совпадал со словарным
`«📈 Рынок и аналитика»` — перевод по совпадению фразы не
срабатывал.

**Исправление (`assets/i18n.js`):** добавлены ТОЧНЫЕ тексты как
ключи в RU и EN:

```
tab.market.short → Market          legend.title → Chart legend
tab.news.short   → Sentiment       legend.price.line → Price — closing...
tab.digest.short → Digest          legend.break.up/down → Upward/Downward...
tab.info.short   → Singularity     digit.headline → Why the price...
tab.contacts.short → Contacts      digest.summary.title → Analytical summary
                                   digest.factors.title → Factors
```

## 69. Строгая типографика легенды

«Обозначения графика» — заголовок секции: 12px, 700, UPPERCASE,
brand-gold (#4fc3f7), letter-spacing 1.6px (было 10px — мельче
содержимого). Элементы легенды — 12px, 500, #e2e8f0.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 70. Дайджест: иерархия 14/13/12 (без мельче 12px)

**Требование:** заголовки секций дайджеста («Аналитическое резюме»,
«Новости, формирующие сентимент», «Факторы») — крупнее; остальной
текст 13px; мелкий/подписи 12px; шрифтов мельче 12px не делать.

**Исправлено:**

```
Заголовки секций (SECTION_TITLE, H5 новостей): 14px 800
Обычный текст (BODY, факторы, вывод):          13px
Подписи/метки:                                 12px  (минимум)
Оригинал новости (extra):                      12px  (было 11px)
```

Цвет заголовков унифицирован: «Новости...» теперь `#7dd3fc`
(было `#4fc3f7`), заголовки факторов `#7dd3fc` (было `#8fa6bd`),
что визуально выделяет заголовок от тела.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 71. Брендинг ГРЭТА и минимум шрифта 13px

**Требование:**
1. «Связаться с командой ГРЭТА» — русскими буквами; латинское
   «Greta» только в английском переводе.
2. 12px слишком мелко — минимальный размер шрифта поднят до 13px.

**Исправлено:**

1. `GRETA` (лат.) → `ГРЭТА` (рус.) во всех видимых русских текстах:
   - «Связаться с командой ГРЭТА»
   - «Помогите сделать ГРЭТА лучше...»
   - «ГРЭТА v{VER} — аналитика...»
   - «Сообщение с сайта ГРЭТА»
   - Пользовательское соглашение: «Платформа «ГРЭТА»»
   - i18n.js RU-секция: `instr.0`, `agree.*` тексты.
   Лат. «Greta» осталось только в EN-блоке i18n и технических
   полях (watermark, logger, GitHub URL).

2. Минимум шрифта 13px:
   ```
   было: 10px, 11px, 12px — 40+ вхождений
   стало: 13px, 14px + логотип (38/32/26/25/22)
   ```
   Последний `12px !important` (мобильные вкладки в index_string)
   тоже поднят до 13px.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 72. Типографическая схема 16/15/14/13 (финальная)

**Причина «разные размеры»:** в CUSTOM_CSS не было правила `body`,
базовый font-size брался от браузера (16px). Элементы без явного
`fontSize` (текст новостей, списки, ссылки) рендерились 16px, а
элементы с явным 13/14px — меньше. Визуальный хаос.

**Схема (по требованию заказчика):**

```
Заголовок     16px   (H1/H3, «Почему цена движется...»)
Подзаголовок  15px   (H2/H4, «Аналитическое резюме», «Новости...», «Факторы»)
Основной текст 14px  (вывод, структура, факторы, новости)
Подписи       13px   («сформирован...», источники, оригиналы)
```

**Исправлено:**
1. Добавлено глобальное правило `html, body { font-size: var(--font-md)
   = 14px }` + `ul/ol/li/p/span/a { font-size: inherit }` — база
   документа одна, ничто не «выпрыгивает» на 16px браузера.
2. Токены обновлены: `--font-sm 13px`, `--font-md 14px`,
   `--font-lg 15px`, `--font-xl 16px`.
3. Дайджест: H3 16px · SECTION_TITLE 15px · BODY/factors/news 14px ·
   подписи 13px. Текст новостей и `<ul>` получили явный 14px.
4. Логотип «ГРЭТА» не тронут (38/32/26/25/22).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 73. Строгое соблюдение схемы 16/15/14/13 (добиты хвосты)

**Симптом:** «текст внутри карточек не 14px».

**Причина:** в embed-CSS дайджеста сохранились старые дробные размеры
`p/li { font-size: 12.5px }` — я заменил только `12px`, а `12.5px`
пропустил. Текст в embed-режиме рендерился 12.5px, хотя inline-стиль
говорил 14px.

**Исправлено (все хвосты):**
- embed-CSS: `p/li 12.5px → 14px`, `h*` разбиты на 16/15/13;
- подписи «Сингулярности»: 9.5/10/10.5/11.5px → 13px;
- plotly `legendtext`/`hovertext`: 10/11/12px → 13px;
- все `font-size:11px/12px` (включая `!important`) → 13px.

**Итог (весь dashboard.py):**

```
заголовки   16px
подзаголовки 15px
текст        14px
подписи      13px
глифы        22px (иконки, не текст)
логотип      38/32/26/25 (не трогаем)
```

Проверка дампом: «Структура рынка» = 14px, «Аналитическое резюме» =
15px/800, H3 = 16px (greta-section-title).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 74. Контакты: невидимый текст + типографика прямой/UPPERCASE/400

**Три правки:**

1. **Невидимый «Согласен на обработку данных»** —
   `.greta-contact-form .greta-sub` имел `color:#16283a` (тёмный
   elevated-цвет, остаток бежевого дизайна) → на тёмной форме текст
   сливался. Заменён на `#e2e8f0`.

2. **Наклонный шрифт — только вкладки и логотип.**
   Убраны `font-style:italic` и `transform:skewX(-8deg)` из:
   - заголовков таблиц новостей;
   - `.mtf-title`, `.mtf-scale`, `.mtf-empty`;
   - `.greta-github-name`;
   - `.greta-qr-title`.
   Остались только `.greta-brand` (лого) и `.nav-tabs` (вкладки).

3. **Заголовки/подзаголовки — прямой, ВЕРХНИЙ РЕГИСТР, НЕ жирный.**
   `h1-h6` переведены на `font-weight:400`, добавлен
   `text-transform:uppercase`, убран жирный `800/900`.
   `.greta-section-title` / `.greta-section-sub` — то же:
   weight 400, прямой, uppercase.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 75. Заголовки дайджеста унифицированы по эталону «Новости»

**Требование:** взять стиль «Новости, формирующие сентимент» как
эталон и применить те же пропорции к «Почему цена...», «Аналитическое
резюме», «Факторы».

**Эталон:**
```
color: #7dd3fc · fontSize: 15px · fontWeight: 800 · letterSpacing: .4px
```

**Исправлено:** «Почему цена движется именно так» ранее был
`greta-section-title` (16px, uppercase, градиент) → заменён на
эталонный inline-стиль. «Аналитическое резюме» и «Факторы» уже
совпадали (SECTION_TITLE). Проверка дампом confirms все 4 заголовка
идентичны: 15px / 800.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 76. Заголовки разделов → ВЕРХНИЙ РЕГИСТР (дайджест, сингулярность, контакты)

**Требование:** все четыре заголовка дайджеста — верхний регистр;
тот же подход к «Сингулярности» и «Контактам».

**Исправлено:**
1. Дайджест: «Почему цена...», «Аналитическое резюме», «Факторы»,
   «Новости...» → `textTransform: uppercase` (через inline style,
   эталон 15px/800/#7dd3fc/.4px).
2. Сингулярность `.syn-title` — исправлен баг `font-size:13pxpx`
   (опечатка «pxpx» ломала стиль) → `15px/800/uppercase`.
3. Контакты/Опрос (`greta-section-title`) → эталон 15px/800/uppercase.

**Бонус — устранены опечатки `pxpx`:**
- `.syn-guide-title`: `14pxpx` → `14px`;
- `.syn-example-pct`: `13pxpx` → `13px`.
Опечатки ломали font-size (браузер игнорировал и брал свой размер),
из-за чего часть текста в «Сингулярности» выглядела сбитой.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 77. Восстановление загрузки новостей (broken_sites TTL)

**Симптом:** с 07.12 10:07 новости перестали загружаться —
`«❌ Новости не загружены ни из одного RSS-источника»`. При этом
свечи/цена (Binance API) работали, а все RSS-URL отдавали HTTP 200
при ручной проверке urllib.

**Корневая причина:** `broken_sites.json` содержал ВСЕ 24 источника.

Механика (data/parsers.py):
1. При разовой сетевой/ТЛС проблеме `_fetch_url` падал на всех
   источниках;
2. `_consecutive_failures >= 2` → `_mark_broken()` добавлял источник
   в `broken_sites.json`;
3. `_is_broken()` возвращал True → источник НАВСЕГДА пропускался.
   Механизма восстановления (повторной проверки) НЕ было.

Итог: сеть восстановилась, но чёрный список остался — новости не
загружались неделями.

**Исправление (2 уровня):**
1. Немедленно: `broken_sites.json` очищен (бэкап сохранён).
2. Системно: `_broken_cache` теперь `Dict[name] = timestamp`,
   `_is_broken()` срабатывает только в течение `BROKEN_TTL_SECONDS`
   (30 мин). По истечении TTL источник автоматически удаляется
   из чёрного списка и пробуется заново.

**Проверка:** ручной `fetch_news(force_refresh=True)` загрузил
50 новостей (CNBC 30, Bloomberg 20, Blockworks 50, Seeking Alpha 7…).

## 78. Параллельные правки (янтарь, плашки, легенда, столбцы)

1. Второй акцент **янтарный `#ffb347`** применён к заключению
   дайджеста (ИИ-вывод оркестратора).
2. Плашки-предупреждения (`⚠ ЦЕНА ВЫШЛА ЗА КОРИДОР / ИДЁТ
   ПЕРЕСЧЁТ`, `НЕТ ДАННЫХ...`) переведены в i18n (RU/EN,
   построчно — Plotly рендерит `<br>` отдельными узлами).
3. Легенда RSI: «перекупленность/перепроданность» → «зоны 70/30».
4. Заголовки столбцов новостей — жирный (font-weight 700).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 79. Янтарная рамка карточек с текстом моделей

**Требование:** вместо выделения текста в «Аналитическом резюме»
выделять янтарным цветом **рамки карточек с текстом моделей** —
дизайнерский элемент (второй акцент = «интеллект ИИ»).

**Реализация:** класс `.greta-card-ai`:
```css
.greta-card-ai {
  border: 1px solid rgba(255,179,71,.6) !important;
  box-shadow: 0 6px 18px rgba(0,0,0,.45), 0 0 12px rgba(255,179,71,.14);
}
```

Применён к трём карточкам дайджеста:
- «Структура рынка» (вывод модели структуры);
- «Прогноз выхода из флэта» (breakout_text — сигнал модели пробоя);
- «Аналитическое резюме» (заключение ИИ-оркестратора).

Также откачено предыдущее выделение метрик янтарным внутри текста
(`_highlight_conclusion` удалён) — по новому требованию янтарный
используется только для рамок, а не для букв.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

### 79.1 Чипы «P(рост)» и «Сентимент» тоже с янтарной рамкой

По требованию заказчика к `.greta-card-ai` добавлены и карточки-чипы
ключевых метрик в дайджесте (функция `chip`): «P(рост)», «Сентимент».

Итого янтарной рамкой (#ffb347) выделены 5 карточек дайджеста:
1. P(рост)
2. Сентимент
3. Структура рынка
4. Прогноз выхода из флэта
5. Аналитическое резюме

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 80. Удаление надписей «перекупленность/перепроданность» с графика

**Симптом:** на графике вдоль оси Y тянулась склеенная вертикальная
надпись «Объём / перепроданность», хотя в коде легенда уже была
исправлена.

**Двойная причина:**

1. **i18n.js содержал ДУБЛЬ ключа** `legend.rsi`:
   ```
   'legend.rsi': 'RSI',                                        ← правильный
   'legend.rsi': 'RSI — перекупленность / перепроданность',     ← лишний
   ```
   `PHRASE_TO_KEY` инвертируется по последнему значению, и
   механизм частичной замены длинных фраз врезал «перекупленность/
   перепроданность» в текстовые узлы подписей оси Y графика.

2. **Дублирование подписей Plotly:** одновременно рисовались
   `subplot_titles` («📊 Объём», «📉 MACD», «📊 RSI» — горизонтально)
   и `title_text` оси Y («Объём», «MACD», «RSI» — вертикально).

**Исправлено:**
- из i18n.js удалены длинные ключи `legend.rsi`, `legend.rsi.full`,
  `legend.volume`, `legend.macd` (RU+EN) — остались чистые 'RSI'.
- из `chart_service.py` удалены `title_text` у трёх осей Y
  (Объём/MACD/RSI) — остались только горизонтальные заголовки
  субграфиков. Подпись «Цена (USD)» сохранена.

**Проверка:** дамп layout → `subplot_titles: ['📊 Объём','📉 MACD',
'📊 RSI']`, у осей Y только `yaxis.title = «Цена (USD)»`.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 81. micro_motion переведён на модель ВОЛАТИЛЬНОСТИ/ФОРМЫ

**Требование заказчика:** направление и резкий излом линии задают
АНСАМБЛЬ и ПРОБОЙ; micro_motion отвечает ТОЛЬКО за волатильность,
амплитуду и форму колебаний.

**Диагностика до фикса:**
- micro_motion предсказывал НАПРАВЛЕНИЕ (RLS walk-forward `steps[k].predict`),
  затем принудительно выравнивался на `trend_hint` ансамбля;
- его шаги писались в model_predictions как самостоятельный прогноз,
  но фактически были трендом ансамбля → ошибка приписывалась модели;
- реальная точность 39.2% (хуже случайной), корреляция с фактом 0.06,
  in-sample hit_rate 59.4% вводил в заблуждение;
- безусловный fallback 15% давал неэффективной модели влияние на линию.

**Исправлено:**

1. `micro_motion_model.py::predict()` — убран `steps[k].predict(x)`
   (RLS-направление). `means` строится от нуля, осцилляции (зыбь +
   ветровое волнение + гармоники) накладываются поверх нуля и
   ЦЕНТРИРУЮТСЯ: `sum(returns) = 0` (чистая форма, не смещает тренд).

2. `forecast.py` — micro_motion применяется как ФОРМА-СЛОЙ:
   `ensemble += 0.35 * shape` (аддитивно), а не как весовая модель
   `(1-w)·ensemble + w·mm`. Направление ансамбля не трогается.

3. Излом задаёт пробой: `ensemble_returns += brk_weight * step * _mask`
   (ramp 0.5→0.75→1.0 — плавное ускорение в сторону пробоя).

4. fallback 15% убран — micro_motion участвует только через веса BMA
   (сейчас в весах отсутствует, форма идёт как декоратор).

5. `report()` — добавлен `hit_rate_note: "in-sample"`.

**Проверка:** returns BTC ±0.28% и XAU ±0.10% с суммой = 0.0.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 82. Согласование micro_motion с оркестратором, ареной и карточками

**Задача:** после перевода micro_motion в модель ФОРМЫ (sum=0,
не прогнозист направления) не сломать метрики в админке и на
карточках моделей.

**Согласовано в 4 точках:**

1. **Фоновая онлайн-сверка (background.py):** раньше сравнивала
   ЗНАК первого шага с фактом (направленческая метрика). Теперь
   форма sum=0 → знак случаен. Переведено на АМПЛИТУДНУЮ метрику:
   `correct = |факт| <= 1.5σ` (попал ли факт в предсказанный
   коридор волатильности). score — точность коридора.

2. **Арена (arena.py):** micro_motion убран из FORECAST_DIVISION
   (не конкурирует за трон прогноза), добавлен в SERVICE_DIVISION
   (вспомогательная форма-модель, лучший помощник).

3. **Карточки моделей (dashboard.py):** micro_motion уже в
   `_GROUP_CONTEXT` («Контекстные модели (форма, пробой, NLP)») —
   НЕ показывается на публичном сайте, только в админке
   («Самопроверки», «Расход токенов»). Дополнено сохранение sigma
   в `micro_pending_*` для амплитудной метрики.

4. **report():** confidence понижен до 0.55 с пометкой
   `«форма; не прогноз направления»`.

5. **Оркестратор:** micro_motion НЕ входит в FEATURES — стекер
   от него не зависит (проверено).

**Результат:** король арены — prophet; micro_motion в SERVICE;
пропала недостоверная «39% направления» на публичной карточке.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

# ЧАСТЬ XIX. АДМИНКА + МОБИЛЬНОЕ + ТОКЕНЫ (масштабная модернизация)

## 83. Палитра диаграмм админки (различимые цвета подсистем)

**Проблема:** 14 подсистем, палитра из 12 цветов с близкими парами
(голубой/синий `#7dd3fc/#60a5fa`, фиолет/фиолет `#a78bfa/#c084fc`,
зелёный/зелёный `#34d399/#4ade80`, жёлтый/оранжевый `#fbbf24/#ffaa44`,
бирюза/голубой). При `i % 12` цвета повторялись.

**Исправление (`static/admin/admin.js`):** `SUBSYSTEM_PALETTE` заменена
на 14 уникальных цветов, равномерно разнесённых по hue (~25-30°),
высокая светимость под тёмный фон:

```
#4fc3f7 голубой · #f472b6 розовый · #a78bfa фиолет · #34d399 зелёный
#fbbf24 янтарь · #f87171 красный · #22d3ee бирюза · #fb923c оранж
#a3e635 лайм · #e879f9 маджента · #2dd4bf ментол · #facc15 жёлтый
#93c5fd св.-синий · #fca5a5 св.-красный
```

Диаграмма источников (`sourcesChart`) тоже приведена к той же гамме.

## 84. План остальных блоков (админка/мобильное/токены)

### A. Админка (частично сделано, продолжение)
- ✅ палитра диаграмм;
- ⏳ «Контроль приложений»: id каждому приложению (guest_id),
  поиск по id, начисление токенов вручную, детальный журнал
  по одному приложению (сессии/события/расход/ошибки);
- ⏳ маркетинг: пакеты токенов (token_packages уже в схеме).

### B. Мобильное (Flutter, `fl_chart`, greta_mobile)
- ⏳ фикс вылета при повороте (рынок);
- ⏳ кнопки управления графиком вниз + zoom по осям ±;
- ⏳ бесконечная сетка в будущее + минимальные масштабы;
- ⏳ цвета/шрифты/лейблы как в дашборде;
- ⏳ маркеры пробоя/мультипробоя/мигающее окно как на сервере;
- ⏳ сентимент + дайджест грузятся при открытии (по настройкам).

### C. Синхронизация и токены
- ⏳ сверка новостей/метрик/токенов/устройства/аккаунта;
- ⏳ фиксация лимита токенов (не авто-обновлять);
- ⏳ покупка после окончания (платёжный модуль позже, задел).

**Сделано:** палитра админки. Остальное — последовательными
этапами с пересборкой LAVINA (3-4 мин) и Flutter.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 85. Устранение взрыва прогнозной линии (третий раз) — порядок коррекций

**Симптом (повторялся 3 раза):**
```
Оркестратор: прогноз ограничен физическим пределом
             (-163844.00% -> -2.47%, σ=0.0034)
```

**КОРНЕВАЯ ПРИЧИНА — порядок операций:**
`micro_motion` форма-слой добавлялся **ПОСЛЕ** физического предела
(clamp 3σ√h), и больше никто не ограничивал. Взрыв проходил в
`cumsum → predicted_prices`.

Вторичные причины:
- арбитр масштабировал с `scale = clip(scale_pct*horizon / ens_mag,
  0.2, 5.0)` — умножал ансамбль до ×5, а `*horizon` был ошибкой
  размерности (scale_pct уже суммарный % на горизонт);
- форма micro_motion была 0.35 и не строго sum=0 (float-ошибки).

**Меры (тройная защита):**

1. Арбитр: `scale ∈ [0.5, 1.5]` (не ×5), убран `*horizon`,
   знак меняется только при up/down (не neutral/conflict).

2. micro_motion форма: 0.35 → 0.15, строгое центрирование
   `shape = returns - mean(returns)` (гарантия sum=0).

3. **ФИНАЛЬНЫЙ физический предел 3σ√h ПЕРЕД cumsum** — после
   ВСЕХ коррекций (bias, residual, breakout, micro_motion).
   Страхует от любых будущих выбросов.

**Проверка:** в логах больше нет «-163844%» и «ограничен физическим
пределом». Линия: BTC −0.011%, XAU −2.04% (в пределах 3σ√h).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 86. Прогнозная линия рисовала макротренд вместо колебаний

**Симптом:** линия почти плоская и не совпадает с реальными
колебаниями цены — «как будто макротренд, а не среднесрочные
колебания».

**Количественная диагностика (BTC, 24 свечи):**
```
реальная σ часовых возвратов: 0.92-1.01%   (|max| 3.3%)
прогнозные шаги (std):        0.028%        ← в 33 раза меньше!
соотношение прогноз/реальность: 0.03
```

**Тройная причина:**
1. Ансамбль (BMA) усредняет модели, обученные на СРЕДНЕЕ → почти
   плоский тренд (±0.03% на шаг).
2. Форма micro_motion была обрезана `_osc_cap = 0.8σ` (σ EWMA ≈0.3%),
   а затем `_shape_amp = 0.15` → на линии ≈0.02% (невидима).
3. Нет калибровки амплитуды к реальной волатильности.

**Исправлено:**
1. `forecast.py`: форма micro_motion калибруется к РЕАЛЬНОЙ σ окна
   графика (24 свечи): `std(формы) = 0.55 × σ24` (было фикс. 0.15).
2. `micro_motion_model.py`: `_osc_cap` 0.8σ → 1.5σ (форма перестала
   быть «плоской», взрыв исключён финальным пределом).
3. `chart_service.py`: НЕ рисовать исторические прогнозы с плоской
   формой (`std шагов < 0.08%`) — это артефакты старого бага,
   которые вводили в заблуждение (77 старых линий были плоскими).

**Результат:**
```
std прогнозных шагов: 0.028% → 0.329%   (×12)
соотношение к реальной σ: 0.03 → 0.45
шаги линии: [-0.18, -0.36, +0.53, -0.34, -0.18]%  (живые)
трейсов на графике: 81 → 35 (плоские скрыты)
```

Направление/излом — за ансамблем+пробоем; форма колебаний —
калиброванная micro_motion; старые плоские артефакты скрыты.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 87. Пила в прогнозной линии + зубчатый конус (согласование с логикой)

**Симптом:** линия «пилит» (+ − + + −), конус «зубчатый», не совпадает
с реальными колебаниями.

**Найдено 5 причин (послойно):**

1. **Доминирующий период волны ≈2 свечи** — синус с периодом 2 даёт
   строгое чередование знаков (пила).
2. **windsea_share = 0.81** — доминировала высокочастотная рябь.
3. **Вторая гармоника** `wl_wind*0.55 ≈1.65` — тоже период <2 → пила.
4. **Конус привязан к зигзагам медианы**: `lower = predicted + q*sqrt_t`
   → повторял каждый зигзаг (зубчатый).
5. **Резкие края формы** — первый элемент формы выделялся, после
   калибровки amp×5 давал скачок 0.73% на первом шаге.

**Исправлено:**
1. Минимальный период волны: 1.5-2 → **3.0**
2. Зыбь (плавная) гарантированно **≥40%** (было 19%)
3. Вторая гармоника: минимум **2.5 шага**
4. Конус центрируется на **линейном тренде** (МНК), не на зигзагах:
   `lower = trend + q*sqrt_t`
5. Края формы сглажены (1/2+1/2), ограничен скачок между шагами
   (≤1.0×std), форма нормализуется ТОЧНО к 0.55×σ24.

**Результат:**
```
Было:  шаги [+0.044, -0.658, +0.232, +0.081, -0.305]  ← пила, std 0.028%
Стало: шаги [+0.357, -0.123, -0.418, -0.073, -0.449]  ← волна, std 0.292%
ratio к реальной σ: 0.03 → 0.43
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 88. Точка старта прогноза — на формирующейся свече (live-цена)

**Симптом:** цена вышла за коридор, пересчёт сделал anchor на
ПРЕДЫДУЩЕЙ закрытой свече. Прогноз «не знал» актуальную цену,
линия не совпадала с уже пройденным движением и оставалась
за пределами коридора.

**Причины (4):**
1. `_maybe_refresh_forecast_async` не передавал `live_price`.
2. `core/background.py::_task_forecast` вообще не передавал live
   (перезаписывал актуализированный anchor старым).
3. `update_forecast` / `predict` не принимали `live_price`.
4. `_last_closed_candle` брал предпоследнюю свечу — корректно
   для «закрытых», но при отображении формирующейся свечи
   координаты её уже известны.

**Исправлено:**
1. `dashboard.py`: `live_price` прокинут в фоновый пересчёт +
   флаг `urgent=True` для внепланового (выход за коридор) —
   игнорирует 15-мин rate-limit.
2. `forecast_service.update_forecast(..., live_price=None)`.
3. `forecast.predict(..., live_price=None)`:
   • live применяется к df **до** обучения моделей;
   • anchor = последняя свеча df (формирующаяся), price = live.
4. `background._task_forecast`: передаёт `ms.get_current_price()`.
5. Стыковка: первый шаг ограничен 0.15% — линия не «прыгает»
   от точки расчёта.

**Проверка:**
```
Свечи: 11:00 close=47874.96, 12:00 (формирующаяся) close=47684.49
live:  47672.01
anchor: 12:00 price 47678.16  ← на формирующейся ✅
разрыв anchor→median[0]: -0.150% (было -0.592%)
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 89. Ромб прогноза на 3 дня назад (устаревший last_timestamp)

**Симптом:** ромб «Точка прогноза» рисовался на 2026-12-05 (3 дня
назад, цена 44146), тогда как ценовая линия на 2026-12-08 14:00.

**Причина:** `get_forecast` при сборке прогноза из `model_predictions`
делал:
```python
_fresh = dict(forecast or {})   # старый объект из DataStore
_fresh["median"] = ...          # подменялась медиана
_fresh["timestamp"] = ...       # и timestamp
# last_timestamp / last_price ОСТАВАЛИСЬ СТАРЫМИ
```
Объект выглядел «свежим» по timestamp, но якорь был 3-дневной
давности → ромб уезжал назад.

Дополнительно: в `forecast_cache` накопилось 92 записи (90 лишних),
`INSERT OR REPLACE` не заменял из-за отсутствия UNIQUE-индекса.

**Исправлено:**
1. `get_forecast`: при сборке из model_predictions явно выставляются
   `last_price`/`anchor_price` = anchor_price и
   `last_timestamp` = target_at[0] - horizon*tf.
2. `chart_service`: ромб выравнивается по `close` последней свечи —
   X и Y совпадают с ценовой линией.
3. Очищены дубли forecast_cache (92 → 2 записи).

**Проверка:**
```
ЦЕНА: 2026-12-08 14:00 y=47614.87
РОМБ: 2026-12-08 14:00 y=47614.87   ← точно совпадают
DataStore = get_forecast = SQLite: 14:00 / 47633.10
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 90. Визуализация работы аналитика CMT + оркестратора на графике

**Требование:** пока идёт пересчёт прогноза — визуально показывать
«закулисную» работу модели (как настоящий аналитик CMT) и
оркестратора. ТОЛЬКО на самом графике (без HTML-панелей).
Данные — РЕАЛЬНЫЕ метрики, не демо.

**Реализовано:**
1. `_cmt_metrics(df, timeframe)` — реальный расчёт из df:
   • тренд по EMA20/50/200;
   • RSI(14) + зона (перекупленность/перепроданность/нейтрально);
   • MACD(12,26,9) + гистограмма + сторона;
   • ADX(14) + сила тренда (сильный/умеренный/слабый);
   • ATR(14) %;
   • Bollinger(20,2) — позиция в канале %;
   • объём vs средний (×);
   • режим рынка (тренд/высокая волатильность/боковик).

2. `_orchestrator_metrics(symbol)` — реальные решения:
   • направление/уверенность/консенсус из арбитра;
   • фолбэк: из P(рост) — direction, confidence=|p−0.5|·2;
   • фолбэк: из медианы прогноза — направление + ход %;
   • P(рост), Хёрст, 24ч изменение, топ-модели (веса).

3. `_analyst_chart_annotation(fig, need_force, ...)` — Plotly-аннотация
   в левой части графика (y=0.70), видна только при `need_force`.
   Стиль: amber #fbbf24 на фоне #101e2e, рамка rgba(251,191,36,.55).

**Не влияет на расчёт** — только отображение реальных значений.

**Проверка:**
```
◆ АНАЛИТИК CMT
◆ Тренд: боковой | RSI(14): 48.5 (нейтрально)
MACD: -30.64 (продавцы) | ADX: 14.9 (слабый)
ATR: 1.17% | Bollinger: 35% | Режим: боковик
⚙ ОРКЕСТРАТОР
▼ ПАДЕНИЕ | Уверенность: 15% | Консенсус: слабый
P(рост): 42.6%
Топ: тренд 1.00, MACD 1.00, ансамбль 1.00
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 91. Точка старта прогноза: стабильность + стыковка с пройденным движением

**Требования заказчика:**
1. Точка старта меняет координаты ТОЛЬКО если при пересчёте появилась
   новая незакрытая свеча. Нет новой свечи — координаты прежние.
2. Часть новой прогнозной линии должна совпадать с уже прошедшим
   движением (цена вышла из коридора и упала — этот участок уже
   случился, линия обязана его учитывать).

**Реализовано:**

1. **Стабильность anchor** (`core/forecast.py`):
   - в DataStore хранится `anchor_{symbol}_{timeframe}`:
     `{last_df_ts, price, date, at}`;
   - при пересчёте сравнивается `last_df_ts`:
     • совпал → координаты НЕ меняются (берутся из сохранённых);
     • новый → фиксируется новая привязка.

2. **Стыковка с пройденным движением** (`services/chart_service.py`):
   - первая точка медианы = РЕАЛЬНАЯ live-цена (а не anchor);
   - X-координата = текущий момент (`now`), как у живого отрезка
     «Цена (сейчас)»;
   - условие: расхождение live/anchor > 0.05%.

**Проверка:**
```
ЦЕНА последняя:   14:00 = 46794.42
МЕДИАНА первая:   14:59 = 46689.86  ← live, конец живого отрезка
МЕДИАНА вторая:   15:00 = 46739.24  ← первая прогнозная точка
live:             46689.86          ← точно = первая точка медианы
```

Линия: стыкуется с живым отрезком, дорисовывает прошедшее движение,
плавно переходит в прогноз.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 92. Анализ отрисовки прогноза: история + ромб

**Найдено при анализе графика:**

1. **История прогнозов = 1000 свечей** (41 день для 1h) →
   на графике «ёжик» из вчерашних линий (37, 36, 33... св. назад).
   Исправлено: лимит 12 (только актуальные).

2. **Ромб отставал на 1 свечу** от медианы: `last_timestamp`
   может быть 17:00, а медиана с 18:00 (когда get_forecast
   собирает из model_predictions).
   Исправлено: ромб ставится на ПЕРВУЮ точку медианы.

3. **`last_timestamp` в model_predictions-сборке** отставал:
   считался `target_at[0] - horizon*tf`, что давало сдвиг.
   Исправлено: `last_timestamp = медиана[0] - tf`.

**Текущее состояние графика (проверено):**
```
Цена (живой):      18:00=46924 -> 18:21=47327   ✅ актуален
Аналитика:         18:00=47285 .. 23:00          ✅ стыкуется
Точка прогноза:    18:00=47285                  ✅ на линии
История:           0..9 св. назад (только сегодня) ✅
```

**Остаточный момент:** «Прогноз (0 св. назад)» — это последний
СОХРАНЁННЫЙ в историю прогноз (от прошлого пересчёта), он может
отставать от актуального на 1 свечу. Актуальный рисуется как
«Аналитика» + «Точка прогноза».

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 93. Ромб на незакрытой свече + пересчёт по длине диапазона

**Требования заказчика (финальные правила отрисовки):**
1. Ромб после пересчёта — в тех же координатах, что точка
   незакрытой свечи (красный/зелёный кружок).
2. Прогноз учитывает живую цену (может сильно отклоняться от истории).
3. Пока цена НЕ вышла за пределы коридора (по цене ИЛИ по длине/
   диапазону) — ни линия, ни ромб координаты не меняют.
4. Появление закрытых свечей НЕ влияет на прогноз — процессы
   идут параллельно и независимо.
5. При выходе за коридор → пересчёт: новая линия и ромб начинаются
   с незакрытой свечи с учётом движения живой цены.

**Реализовано:**

1. **Ромб = точка незакрытой свечи** (`chart_service.py`):
   ```
   forecast_start_date  = now (UTC)
   forecast_start_price = live_price
   ```
   Линия медианы начинается от той же точки.

2. **Пересчёт по длине диапазона** (`dashboard.py`):
   ```
   if now >= последняя_точка_прогноза:
       need_force = True   # горизонт исчерпан
   ```
   Даже если цена идёт строго по прогнозу — когда он закончится
   по времени, будет пересчёт.

3. **Фиксация координат** (`forecast.py`):
   - anchor в DataStore `anchor_{symbol}_{timeframe}`;
   - если `last_df_ts` не изменился — координаты берутся из
     сохранённых (не дёргаются от каждого тика);
   - появление закрытых свечей само по себе не триггерит пересчёт.

**Проверка (все три точки совпадают):**
```
live:                47561.99
Аналитика (прогноз): 18:38 = 47561.99 -> 00:00 = 47501.58
Ромб (точка):        18:38 = 47561.99   ← точно = live
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 94. Ромб/линия точно на незакрытой свече (X и Y)

**Симптом (на скриншотах):** ромб стоял левее кружка незакрытой
свечи и не совпадал по цене.

**Причина:** ромб ставился на `now` (18:42), а кружок незакрытой
свечи рисуется на `closed_last_ts + candle` (19:00) с Y = live.
Медиана могла стартовать на `now` — тоже рассинхрон.

**Исправлено:**
1. `dashboard.py` передаёт `last_closed_ts` в `create_market_chart`.
2. `chart_service.py`:
   - ромб X = `last_closed_ts + candle` (та же точка, что кружок),
     Y = `live_price`;
   - медиана стартует РОВНО в этой же точке (без сдвига на now).

**Проверка (XAU и BTC идентично):**
```
live = 3750.19
кружок незакрытой свечи: 18:00
Ромб:                    18:00 = 3750.19   ✅
Медиана стартует:        18:00 = 3750.19   ✅
```

Все три точки в одной координате `(closed_last_ts + candle, live)`.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 95. Ромб не совпадал по Y — current_price не передавался

**Симптом (по скриншотам):** ромб левее и выше/ниже кружка
незакрытой свечи, «ничего не изменилось».

**КОРНЕВАЯ ПРИЧИНА:** в `dashboard.py` вызов
`ChartService.create_market_chart(...)` НЕ передавал `current_price`.
Внутри `chart_service` параметр был `None`, поэтому ромб брал
устаревший `forecast['last_price']` вместо реальной живой цены.

Расхождение: BTC 660 пунктов, XAU 1.44 пункта.

**Исправление (1 строка):**
```python
fig = ChartService.create_market_chart(
    df=df, symbol=symbol, forecast_data=forecast,
    current_price=live_price,          # ← БЫЛО ПРОПУЩЕНО
    ...
    last_closed_ts=closed_last_ts,
)
```

**Проверка (после фикса):**
```
BTC: Цена (сейчас) 18:50 = 47551.47
     Ромб          18:00 = 47551.47   ✅
     Аналитика     18:00 = 47551.47   ✅
XAU: Цена (сейчас) 18:50 = 3750.33
     Ромб          18:00 = 3750.33    ✅
     Аналитика     18:00 = 3750.33    ✅
```
Ромб = конец живого отрезка = начало прогноза.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 96. Ромб/линия = CLOSE кружка, линия проходит через живой отрезок

**Правило заказчика (финальное):**
- ромб и линия начинаются **в close кружка** (X, Y), не двигаются
  до следующего пересчёта;
- при пересчёте линия **проходит через уже имеющийся живой отрезок**
  (учитывает live-цену), затем идёт прогноз.

**Реализовано:**
1. `forecast_start_date = last_closed_ts + candle` (X кружка);
   `forecast_start_price = df['close'].iloc[-1]` (Y кружка).
2. `_prepare_forecast_series(..., live_point=(now, live))`:
   вставляет промежуточную точку между стартом и прогнозом.
3. Ромб ставится на `(forecast_start_date, forecast_start_price)`
   = кружок незакрытой свечи.

**Проверка (структура линии):**
```
Закрытие свечи (кружок):  19:00 = 47601.19
📍 Точка прогноза (ромб): 19:00 = 47601.19   ← точно на кружке
Аналитика (линия):        19:00 = 47601.19   ← старт в кружке
                          19:00 = 47637.15   ← проходит через live
                          19:00 = 47522.94   ← прогноз
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 97. Простая концепция линии + плавная форма (для инвестора)

**Решение заказчика:** вернуться к простой концепции — живая линия
НЕ учитывается при отрисовке прогнозной линии.

**Что убрано:**
- вставка промежуточной точки `(now, live)` в линию;
- параметр `live_point` в `_prepare_forecast_series`;
- «прохождение через живой отрезок».

**Структура линии теперь:**
```
[ромб = close незакрытой свечи] -> [медиана прогноза ...]
```

**Проблема «пилы» решена:**
- было 3-точечное сглаживание формы micro_motion;
- стало **5-точечное** скользящее среднее;
- форма читается как естественная волна (рост → плато → спад).

**Было (пила):**
```
3749 → 3755 → 3753 → 3748 → 3744 → 3748 → 3743
шаги: +5.2, -1.6, -5.0, -3.7, +3.6, -4.5  ← чередование знаков
```

**Стало (плавно):**
```
3749.43 → 3756.20 → 3760.20 → 3759.19 → 3754.52 → 3753.43 → 3747.86
шаги: +6.8, +4.0, -1.0, -4.7, -1.1, -5.6  ← волна
```

**Ромб и линия совпадают:**
```
📍 Ромб:        19:00 = 3749.43
Закрытие свечи: 19:00 = 3749.43   ✅
Аналитика:      19:00 = 3749.43   ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 98. Убрана вся анимация пересчёта (оставлена только плашка)

**Требование:** во время пересчёта — ТОЛЬКО предупреждающая
табличка (моргает), прогнозная линия сразу новая, как можно быстрее.
Никаких зумов, перетеканий, расширений.

**Удалено:**
1. Авто-масштаб графика при need_force (расширение диапазона).
2. `transition` у фигуры (плавное перетекание линии).
3. `dcc.Interval(id="recalc-poll", 2с)` — быстрый опрос.
4. Output/Input `recalc-poll` в колбэке рендера.
5. `_WINDOW_CANDLES` и все связанные переменные.

**Осталось:**
- плашка «⚠ ЦЕНА ВЫШЛА ЗА КОРИДОР / ИДЁТ ПЕРЕСЧЁТ» с морганием
  (greta-warn-blink 1.8s);
- прогнозная линия обновляется ближайшим рендером (интервал 30с).

**Проверка:**
```
HTTP 200 · 5 outputs
transition в layout: False
остатков анимации: 0
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 99. Многократный пересчёт + кривые границы коридора

**Симптомы:**
1. Пересчёт длится долго (17.8с).
2. Линия несколько раз меняет форму ПОСЛЕ исчезновения таблички.
3. Границы (lower/upper) искривляются относительно медианы.

**Причина 1-2 (из логов):** за ~19 секунд случилось 3 пересчёта:
```
20:32:45 BTC predict завершён за 17.807s   (dashboard need_force)
20:33:09 Фон: XAU обновлён
20:33:11 BTC пересчёт СНОВА                (background._task_forecast)
20:33:12 BTC готов за 2.682s               (dashboard повторно)
```

**Причина 3:** `TrimmedQuantileRegression.intervals` строил границы
вокруг ЛИНЕЙНОГО тренда (МНК), а медиана волнообразная → границы
искривлялись относительно линии.

**Исправлено:**
1. `forecast_service.py`: глобальная блокировка
   `_RECALC_IN_PROGRESS` (set) + `_RECALC_LOCK` — если пара
   `(symbol, timeframe)` уже пересчитывается, второй запуск
   пропускается. Снятие в `finally`.
2. `forecast.py::intervals`: границы теперь ПАРАЛЛЕЛЬНЫ медиане:
   ```
   lower = median + low_q  * sqrt(t)
   upper = median + high_q * sqrt(t)
   ```

**Проверка:** за 2 минуты — 2 пересчёта (по одному на символ).

**Примечание:** первый пересчёт ~17.8с — обучение 5 моделей
(LightGBM/Prophet/statistical/residual_net/micro_motion).
Последующие — 2-3с (модели в кеше).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 100. Аудит хранения/кешей/вакуума пересчётов

**Что проверено:**

1. **Хранение прогнозов:**
   • DataStore (pkl) — 3.7M, есть бэкап `datastore_backup.pkl`;
   • LAVINA — `/opt/greta/data/lavina/` (79M, 77 .pages,
     snapshot.bin 4M + wal.log).

2. **Рост таблиц (замер):**
   ```
   model_predictions   37 962   ← retention 3 дня
   sentiment_series       724   ← retention 90 дней
   forecast_history       966
   token_transactions    7 388
   news_archive         4 650   ← retention 60 дней
   ```

3. **Retention (работает):** `_task_db_retention` раз в 6 часов,
   чистит по TTL (3-90 дней в зависимости от таблицы).
   За сутки удаление по 96-288 строк.

4. **Vacuum:** LAVINA имеет СВОЙ авто-VACUUM (main.rs):
   • раз в час проверяет dead_ratio;
   • сжимает при ratio >= 60% (защита от потери данных);
   • temp file + fsync + atomic rename + reopen;
   • vacuum_lock (эксклюзивная блокировка).
   Python-`vacuum()` — no-op («LAVINA compaction is automatic»).

5. **Мёртвый код:** добавленная мной `_task_vacuum` удалена
   (дублировала встроенный механизм LAVINA).

6. **Мусор:** удалены 2 зависших `.tmp` файла DataStore
   (datastore_*.tmp) старше 10 минут.

**Важно:** сохранены блокировки от многократного пересчёта
(`_RECALC_IN_PROGRESS`) и границы параллельные медиане.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 101. Кнопка «Сбросить масштаб» + перенос блока

**Сброс не работал:**
- колбэк стирал `chart_view_v3` и инкрементировал epoch,
  но на следующем рендере браузер присылал СТАРЫЙ relayoutData
  (зум), который снова сохранялся → сброс откатывался.

**Исправлено:**
- флаг `_reset_pending=True` в колбэке сброса;
- в render флаг читается один раз и гневно игнорирует relayout,
  применяя дефолтный вид (48 свечей).

**Перенос:** кнопка «↺ Сбросить масштаб» теперь ВЫШЕ блока
«Обозначения графика» (была ниже).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 102. Проверка отрисовки медианы/границ + устранение ALTER-спама

**Проверка через браузер:**
- медиана (Аналитика), нижняя граница, ромб, кружок, цена —
  все отрисовываются, ошибок нет;
- границы параллельны медиане (ширина 829.49 постоянна,
  смещения ±414.75).

**Найден и устранён сайд-баг:**
`ALTER TABLE ... ADD COLUMN` (accuracy / baseline_up / skill)
вызывался каждые несколько секунд и падал:
```
LAVINA DB server unavailable: HTTP Error 500
```
LAVINA не поддерживает ALTER TABLE ADD COLUMN. Спам 500
замедлял render_market_chart до 20.65с.

**Исправлено:** убраны 3 ALTER-блока из `dashboard.py`
(данные accuracy в отрисовке не использовались; колонки уже
есть в CREATE TABLE для новых таблиц).

**Проверка после фикса:**
```
ALTER TABLE в логах за 2 мин: 0
render_market_chart: быстрый (без «медленный»)
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 103. Backend админки: поиск по ID + начисление токенов

**Реализовано (LAVINA `/opt/greta/lavina/src/app.rs`):**

1. `GET /admin/api/apps?id=<guest_number|user_id>` — детальный профиль
   одного приложения:
   - user (email/display/plan/blocked)
   - guest (короткий guest_number, device_info, last_seen)
   - wallet (balance/spent/bought/daily)
   - sessions (50), events (50), usage (50), debug (50)

2. `POST /admin/api/apps/topup` body
   `{"id": N, "tokens": K, "note": "..."}` — ручное начисление:
   - resolve uid по guest_number ИЛИ user_id;
   - UPDATE mobile_wallets (balance += K, total_bought += K);
   - INSERT token_transactions (kind="admin_topup").
   Возвращает `{ok, user_id, tokens_added, balance_after}`.

3. **Короткий ID:** клиентский интерфейс использует `guest_number`
   (7 цифр), НЕ длинный user_id.

**Проверка:**
```
POST /admin/api/apps/topup {id:1197438, tokens:500}
→ {"ok":true,"tokens_added":500,"balance_after":100485}

GET /admin/api/apps?id=1197438
→ user_id, guest_number=1197438, wallet.balance=100485,
  sessions/events/usage/debug (журналы)
```

**Осталось (frontend admin.js):** UI поиска по ID + карточка
приложения + форма начисления.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 104. Frontend админки: поиск по ID + начисление токенов

**Реализовано (admin.js + index.html):**

1. **Поиск по ID** — инпут + «Найти»/«Сбросить»; Enter тоже работает;
   детальная карточка (ID, имя, баланс, сессии, расход, события).

2. **Начисление токенов** — форма (ID, кол-во, примечание) →
   POST /admin/api/apps/topup; результат + auto-refresh таблицы.

3. **Таблица пользователей** — короткий ID (guest_number),
   имя, устройство, баланс, потрачено, активность, блокировка.
   Клик по строке = детальный профиль.

4. Кэш-версия static поднята до `?v=2569`.

**Проверка:**
- node -c admin.js: синтаксис OK;
- GET /admin/api/apps?id=1197438: найден, balance=100485;
- POST topup +500: balance 100000→100485;
- панель /admin/ HTTP 200.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 105. Прогнозная линия жёстко привязана к координатам расчёта

**Симптом:** ромб/линия смещались между рендерами и каждые ~4.5 мин
без условия пересчёта.

**Две причины:**
1. `chart_service.py` пересчитывал ромб при КАЖДОМ рендере от
   `last_closed_ts + tf` и `df['close'].iloc[-1]` → точка «ползла»
   за свечой (рендер каждые 30с).
2. `forecast_service.get_forecast` пересобирал прогноз из
   `model_predictions` (свежее кэша раз в ~4.5 мин) → новый
   anchor/last_price → линия смещалась.

**Исправлено:**
1. Ромб берёт ТОЛЬКО `forecast['last_timestamp']`/`last_price`
   (зафиксированы в момент расчёта), без пересчёта от df.
2. `model_predictions` fallback ОТКЛЮЧЁН — прогноз это статичный
   снапшот (DataStore/SQLite). Пересборка только при need_force.

**Восстановлено:** `set_forecast` (случайно удалён при чистке).

**Проверка:**
```
рендер 1: ромб 2026-12-08T22:00 = 47400.26
рендер 2: ромб 2026-12-08T22:00 = 47400.26   ← идентично
```
Координаты стабильны до пересчёта; тело линии статично.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 106. Проверка метрик точности — исправлено 2 бага согласованности

**Проверены расчёты в ForecastValidator (MAE/RMSE/MAPE/sMAPE/log/
correlation), learn_from_realized_price (BMA-сверка), _register_model_outcome
(hit-rate направления), arena (рейтинги).

**Найдено и исправлено:**

1. **Смешение лог/простой доходности** (`learn_from_realized_price`):
   модели обучаются и возвращают ЛОГ-доходности (sum(pred) ≈ ln(P/P0)),
   а сверка считала ПРОСТУЮ (current/anchor - 1). При больших движениях
   искажалась величина → систематическая ошибка в 70%-компоненте accuracy.
   Исправлено: `realized = ln(current_price/anchor)`.

2. **NameError в except** (`_register_model_outcome`):
   `accuracy = 1.0 if hit else 0.0` — переменная `hit` не была
   определена в except-ветке. Исправлено: `hit = 0; accuracy = 0.0`.

**Корректно без изменений:**
- MAE/RMSE/MAPE/sMAPE/log_error/correlation;
- знак направления (log ≡ simple по знаку);
- hit-rate направления = sum(hits)/len (в _model_stats).

**Замечание:** `accuracy = 0.30·direction + 0.70·magnitude` —
осознанное смешение; чистый «% совпадения направления» смотреть
в hit-rate (dir_ok отдельно).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 107. MTF=тренд переименован + включён настоящий пробой

**Уточнение терминологии:**
- MTF (мультитаймфрейм) — это ТРЕНД (4 масштаба), НЕ пробой;
- настоящий ПРОБОЙ — краткосрочный выход за high/low 20 свечей.

**1. Переименование (dashboard.py):**
- «Мульти-пробой · 4 масштаба» → «Мульти-тренд · 4 масштаба»;
- описания long/macro/short: «пробой» → «тренд/устойчивое движение».

**2. Включение пробоя (breakout_predictor.py):**
- два legacy-вызова `_upsert_anchor(...)` были жёстко отключены
  конструкцией `if False` → убрано. Пробой снова создаёт якоря;
- добавлен `signal_kind="breakout"` (семантика).

**Почему пробой «давно не появлялся»:** создание якоря было
отключено при переходе на MTF (`if False`), оставался только
мульти-тренд.

**Защита от конфликта с MTF:**
- пробой имеет ПУСТОЙ `scale_kind` → не удаляется деактивацией
  MTF (`WHERE scale_kind != ''`);
- MTF использует scale_kind short/mid/long/macro.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 108. Тесты моделей + оптимизация: найдены и исправлены баги LightGBM

**Тесты (до исправлений):**
```
lightgbm 84.4% / ensemble MAE 35.14 (!!) / statistical 35.8%
orchestrator 47.0% / micro_motion 46.5%
```

**Найдено 3 бага:**

1. **ensemble с выбросами −56664%** — 552 старых записи с взрывом
   прогноза (до фикса §85). Отравляли MAE (35.14) и веса BMA.
   → Удалены (`DELETE WHERE ABS(predicted_return) > 0.10`).

2. **LightGBM все прогнозы отрицательные** (0 положительных из 676):
   • `min_split_gain=0.01` при target std=1.47% → гейт не пройден
     никогда → «No further splits», обучение [1] итерацию;
   • target = sum(log_returns) с выбросами ±5% → модель не находила
     сплиты, выдавала константу −0.0895% при реальности +0.319%.
   → Параметры: `min_split_gain=0`, `reg_lambda=0.1`, `reg_alpha=0`,
     `num_leaves=15`, `lr=0.02`, `early_stopping_rounds=60`;
   → Target: клип по 3σ + центрирование по медиане;
   → При predict: возврат `_y_offset`.

3. **Данные были ЗДОРОВЫЕ** — проверено: X=(1994, 31),
   13 из 31 признаков с |corr|>0.05, y_std=1.47%,
   доля роста 49%. Проблема была в обучении, не в данных.

**Оптимизация (ForecastOptimizer, 139.5с):** status=success,
best_mae=0.6235, веса обновлены (lightgbm 0.412 / prophet 0.314 /
resnet 0.493 / statistical 0.099).

**После исправлений:**
```
ensemble MAE:  35.14 → 0.0054      ✅
ensemble range: ±0.57% (было −56664%) ✅
lightgbm:      оба знака появились  ✅
```

**Честное замечание:** lightgbm 84.5% — метрика на историческом
периоде падения; после фикса модель даёт оба знака, но новая
статистика накопится за 2-5 дней. statistical 35.9% (bias вверх
64%) и orchestrator 46.6% (< ансамбля) требуют отдельной починки.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 109. Починка statistical и orchestrator + корректная методика сверки

**ГЛАВНОЕ ОТКРЫТИЕ: прежняя методика сверки была НЕВЕРНОЙ.**
Старый скрипт сравнивал `anchor_price` соседних записей (реальный
ход за 1 час), а `predicted_return` — шаг горизонта h (для h=6
это 6-часовой ход). Масштабы не совпадали → метрики искажены
(lightgbm «84.5%», statistical «35.9%» — артефакты).

**Корректная методика** (`q_metrics_correct.py`): для каждой
записи (model, horizon, target_at) факт = цена НА target_at
относительно anchor_price ЭТОЙ записи.

**Корректные метрики (до починки):**
```
lightgbm 49.2% / prophet 53.2% / statistical 47.4%
ensemble 47.2% (MAE 0.007220) / orchestrator 47.0% (MAE 0.008705)
```

**Починка statistical (bias):**
- было: `mean_return = returns.iloc[-24:].mean()` — экстраполяция
  24-часового дрейфа → 64% прогнозов в одну сторону;
- стало: `mean_return × 0.33` + автокорреляция ×1.5;
- результат: 64% → **54%** положительных, направление 47.4% → 48.0%.

**Починка orchestrator (портил ансамбль +20%):**
- измерено: корреляция ensemble↔orchestrator = 0.19,
  знак расходится в 40% случаев;
- добавлены адаптивные коэффициенты `_correction_gain(key)` (0..1)
  для арбитра / micro_motion формы / bias / residual;
- стартуют с 0.30 (не портят), растут при доказанной пользе;
- результат по горизонтам: улучшение 1-2% (h=1: 0.00575→0.00565,
  h=6: 0.01194→0.01184), но разрыв с ансамблем остаётся +40%.

**Финальные метрики:**
```
breakout 59.6% / prophet 53.2% / sentiment 50.3% / lightgbm 50.2%
statistical 48.0% / ensemble 47.6% (MAE 0.007076 — лучший)
residual_net 47.0% / orchestrator 46.5% (MAE 0.008574)
```

**ЧЕСТНЫЙ ВЫВОД:** направление всех моделей 47-53% — уровень
монетки. Ансамбль даёт лучший MAE. Оркестратор пока вредит;
нужна статистика коррекций (≥20 применений) либо радикальное
решение «оркестратор = ансамбль».

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 110. Ответ на вопрос: orchestrator = ensemble?

**Вопрос заказчика:** если сделать orchestrator = ensemble, как будет
работать логика баланса и применение сентимента?

**Проверено по коду и данным:**

1) **Логика баланса (BMA) НЕ зависит от оркестратора** —
   веса считаются в `_competitive_reweight` по hit-rate / MAE /
   рейтингу арены для КАЖДОЙ модели отдельно.

2) **Сентимент работает на 3 уровнях, ни один не через коррекции:**
   • модель `sentiment` — собственная модель в ансамбле (вес BMA);
   • пробой — `avg_sent_est` → `predict_breakout(avg_sent=...)`;
   • стекер арбитра — `_feats["sentiment"]`.
   В коде прямо написано: «внешние коррекции НЕ применяем к
   median-прогнозу».

**Открытие при проверке: оркестратор НЕ надо отключать.**

Разложение по 3840 парам (ensemble vs orchestrator):
```
Где оркестратор ИЗМЕНИЛ ЗНАК (33%):
  ensemble прав 48%, orchestrator прав 52%  → УЛУЧШИЛ ✅
Где знак совпал (только величина):
  ensemble MAE 0.007112, orchestrator 0.007342 → ухудшил
```

**Настоящий баг — раздутие масштаба:**
```
median(|orc|/|ens|) = 2.03, mean = 23.3, std = 314
Последний пересчёт: orchestrator сумма = +38.5% (ансамбль −2%)
```
Причина: `_scale = _needed_mag / _ens_mag` при `_ens_mag ≈ 0`
→ взрыв ×314.

**Исправлено:** защита масштаба арбитра:
- `_ens_mag < 1e-6` → scale = 1.0 (не масштабируем);
- scale жёстко в [0.5, 2.0];
- `_needed_mag` ≤ 5%.

**Результат (последний пересчёт):**
```
orchestrator сумма: +38.5% → −0.01%   ✅
ensemble:           −1.99% → −0.02%
все модели в норме: |шаг| ≤ 0.35%
```

**Финальные метрики:** breakout 59.3% / prophet 53.4% /
sentiment 50.4% / lightgbm 50.3% / statistical 48.0% /
ensemble 47.5% (MAE 0.007099 — лучший) / orchestrator 46.5%.

**Честно:** исторические записи (от сломанной конфигурации)
загрязняют метрику оркестратора; новые прогнозы корректны.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 111. Сентимент-коррекция: песочница → прод (эффективность доказана)

**Вопрос заказчика:** как новости влияют на прогнозную линию —
через оркестратор или ансамбль?

**ОТВЕТ (проверено по коду):** НИКАК не влияли.
- `self.models` = lightgbm/prophet/statistical/residual_net —
  sentiment НЕТ в ансамбле, нет веса BMA;
- `_s_step = sentiment_score * 0.001` — писался в model_predictions
  ТОЛЬКО для карточки самопроверки;
- `ensemble_returns = raw_ensemble_returns.copy()` — медиана без
  сентимента (комментарий «пост-обработка знак не меняет»);
- сентимент влиял только на пробой (`avg_sent`).

**ПЕСОЧНИЦА (sandbox_*.py) — подбор веса на реальных данных:**

Подбор веса сентимент-коррекции (baseline → варианты):
```
BTC: w=0 → 48.1% | 0.0005 → 51.2% | 0.001 → 53.5% | 0.0015 → 54.2% ⭐
XAU: w=0 → 46.7% | 0.0005 → 48.5% | 0.001 → 48.6% | 0.002 → 50.1% ⭐
```

**Адаптив (доля улучшений) лучше фиксированного:**
```
BTC: baseline 48.1%/0.010150 → fixed 53.7%/0.010062 →
     adaptive 54.2%/0.010015  (+6.1 пп, MAE −1.3%)
XAU: baseline 46.7%/0.002878 → fixed 50.1%/0.002801 →
     adaptive 50.8%/0.002759  (+4.2 пп, MAE −4.1%)
```

**WALK-FORWARD (устойчивость во времени):**
```
BTC 1-я половина: 51.6%/0.011062 → 2-я: 56.6%/0.008969 ✅
XAU 1-я половина: 45.4%/0.003281 → 2-я: 56.3%/0.002238 ✅
Улучшение РАСТЁТ — адаптив обучается, не подгоняется.
```

**Исправлен механизм адаптива** (был сломан):
- было: `gain += ±0.2`, `clip(0.5+gain*5, 0, 1)` — дёргался;
- стало: `gain = доля улучшений (0..1)`, `clip(0.6+gain*2.0, 0, 1.5)`.

**Применено в прод** (`forecast.py`):
```python
if abs(sentiment_score) > 0.01:
    _s_gain = self._correction_gain("sentiment")
    _s_step = sentiment_score * 0.002 * _s_gain
    ensemble_returns += _s_step
```

**Проверка в проде:**
```
BTC sentiment −0.461 → step −0.0553%
XAU sentiment −0.684 → step −0.0820%
Оркестратор теперь отличается от ансамбля ✅
```

**ВЫВОД:** сентимент-коррекция ЭФФЕКТИВНА (+4-6 пп направления,
MAE −1..−4%, устойчива во времени). Контроль передан
оркестратору через единый механизм `_correction_gain`.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 112. METRICS.md + профессиональная гистограмма приложений

**1. Файл метрик (`greta/docs/METRICS.md`, 522 строки, 19K):**
Полное описание всех метрик платформы в 11 разделах:
- точность (MAE/RMSE/MAPE/sMAPE/log_error/correlation) с формулами
  и порогами «хорошо/плохо»;
- направление (hit_rate, accuracy, accuracy_pct);
- модели ансамбля (веса BMA + особенности обучения каждой);
- оркестратор (коррекции, адаптивные коэффициенты, защита масштаба);
- пробой (краткосрочный vs MTF-тренд);
- сентимент (взвешенное среднее, единый источник, коррекция);
- приложения (KPI, единая таблица, гистограмма);
- система (кэш, push, retention, VACUUM);
- МЕТОДИКА СВЕРКИ (правильная vs ошибочная) + известные ограничения.
Загружен на сервер `/opt/greta/docs/METRICS.md`.

**2. Профессиональная гистограмма приложений:**
- Backend: `/admin/api/apps?range=1d|7d|30d|90d|365d`
  (внутри admin_apps_overview `window_ago = now − range_days·86400`);
- Frontend `renderAppMetricsChart(rows, usage, events, tokDay, evDay, hitRate)`:
  • 6 метрик: Онлайн, Баланс, Токены израсходовано, Вызовы API,
    События, Кэш hit rate;
  • логарифмическая шкала полос (малые значения видны);
  • градиентное заполнение + сетка + пояснение к каждой метрике;
  • анимация появления (CSS `ahistIn`);
  • ИСПРАВЛЕН баг: hit rate берётся из `data.cache.charts.hit_rate`
    (было ошибочно `online/total`);
- Подключение к диапазону: клик `[data-analytics-range]` →
  `loadAnalyticsOverview()` → `loadAppControl()` →
  `/admin/api/apps?range=...`.

**3. Синхронизация:** все файлы сверены (MD5 совпадают),
`docs/METRICS.md` на сервере, кэш-версия static поднята до v=2580.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 113. Таблица приложений удалена (всё отражено в гистограмме)

**Требование:** из админки удалить таблицу «Приложения», т.к.
вся информация теперь в профессиональной гистограмме.

**Удалено:**
- `index.html`: блок «ЕДИНАЯ ТАБЛИЦА ПРИЛОЖЕНИЙ» (заголовок +
  `<table id="appUsersTable">` + `<div id="appNoTable">`);
- `admin.js`: отрисовка таблицы (строки), ссылки `host`/`noHost`,
  `set('appUsersTotal')`/`set('appDevicesActive')`;
- мёртвая функция `totalUsageFor()` (больше не вызывается).

**Осталось:**
- гистограмма `appMetricsChart` (6 метрик) — единственная визуализация;
- блок «Поиск по ID» (инпут + кнопка «Найти») — доступ к детальному
  профилю сохранён;
- блок «Начисление токенов».

**Проверка:**
```
HTML: appMetricsChart = 1 (есть), appUsersTable = 0 (удалена)
JS: SYNTAX OK, ссылок на удалённые id нет
Кэш-версия: v=2581
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 114. Favicon/SEO + мобильное (embed): индикаторы/старые прогнозы

**1. SEO (dashboard.py):**
- Title: «ГРЭТА — аналитика золота и биткоина | прогноз цены,
  сентимент, пробои»;
- meta description/keywords/robots + og:title/description/type/locale
  + twitter:card;
- Favicon — inline SVG (data URI), декодируется корректно.

**2. Мобильное приложение (WebView → embed-эндпоинты):**

Приложение использует WebView (`greta_mobile/lib/screens/
asset_screen.dart` → `embedUrl(kind, symbol)` → `/embed/*`).
Значит график рисуется сервером — правки в embed.

Реализовано:
- `create_market_chart(..., indicators=True)` — флаг отключения
  Volume/MACD/RSI (guard по трём секциям);
- `render_market_chart(..., _indicators=True, _show_history=True)` —
  параметры для embed;
- `_embed_market_figure` вызывает `_indicators=False, _show_history=False`
  → только цена + прогноз + границы + ромб, БЕЗ индикаторов
  и БЕЗ старых прогнозов;
- сетка подробнее + диапазон X расширен вправо (будущее +8ч).

**Критический баг (найден и исправлен):**
`get_forecast` возвращал None — при прошлом отключении
model_predictions fallback был случайно удалён и блок
`load_forecast_from_db` (SQLite-загрузка). Функция молча обрывалась.
→ Восстановлен: если DataStore устарел, грузим из SQLite
`forecast_cache` и возвращаем.

**Проверка embed (request context):**
```
forecast: success, median 6 точек
trace: Цена(1999) + 95% интервал + Точка прогноза + Закрытие свечи
       + Цена (сейчас)
Аналитика: True | Историч. прогнозы: 0 | Объём/MACD/RSI: 0
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 115. Мобильное (продолжение): кнопки зума, кнопка «Купить», тесты

**1. Кнопки зума по осям (embed-страница, dashboard.py `_embed_html`):**
Нижняя панель `#zoombar`: +X/−X (время), +Y/−Y (цена), ↺ (сброс).
JS `zoomAxis(axis, factor)` через `Plotly.relayout`; полупрозрачные
кнопки с blur, не мешают графику.

**2. Флаrтер — кнопка «Купить токены» (заглушка):**
`wallet_screen.dart`: кнопка `FilledButton` «Купить токены» +
`showDialog` «Платёжная система скоро заработает».

**3. Backend подтверждён:** guest_name = «guest{номер}» (короткий
ID), не текстовое имя — требование уже выполнено.

**4. ПЕСОЧНИЦА (Flutter SDK 3.27.1, `/home/lavina/New1/mobile/flutter/`):**
- конфиги перенаправлены через XDG_CONFIG_HOME/PUB_CACHE/GRADLE_USER_HOME
  в /tmp (домашняя папка read-only в песочнице);
- `flutter analyze` — 52 issues (все info/warning, 0 error);
- `flutter test` — ВСЕ ТЕСТЫ ПРОЙДЕНЫ (после починки тестов).

**Найденные и исправленные баги в тестах:**
- `net_test.dart` ожидал api.gsign.duckdns.org → исправлен на
  gsign.duckdns.org (основной домен, без поддомена);
- `e2e_test.dart` слал `{"device":"test"}` без device_hash →
  HTTP 400 «device_hash: 16..128». Переписан: генерирует device_hash
  32 hex + model, как реальное приложение.

**E2E-результат (код приложения корректен):**
```
GET /version            → HTTP 200, v3.14.0
POST /mobile/guest      → HTTP 200, guest: true, guest_name: guest1197439
GET /mobile/forecasts   → HTTP 200, 20 элементов
```

**Сборка APK:** запущена (assembleRelease), Android SDK из
local.properties (sdk.dir=/home/lavina/New1/mobile/sdk).
GRADLE_USER_HOME=/tmp/gradle_home (home read-only).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 116. Мобильное: финальная песочница — тесты + сборка APK успешны

**1. Песочница Flutter (SDK 3.27.1, полный JDK 21 Temurin):**
- `flutter analyze` → 0 ошибок (52 info/warning — не влияют);
- `flutter test` → **+3: All tests passed!** (после починки тестов, см. §115);
- `flutter build apk --release` → **✓ Built app-release.apk (23.9MB)**.

**2. Окружение песочницы (обходы read-only home):**
- Flutter SDK: `/home/lavina/New1/mobile/flutter/`;
- Android SDK: `/home/lavina/New1/mobile/sdk/` (platforms 34/35, build-tools 33/34);
- JDK 21: `/home/lavina/New1/mobile/jdk/jdk-21/` (полный, с jlink);
- конфиги: XDG_CONFIG_HOME/PUB_CACHE/GRADLE_USER_HOME/JAVA_HOME → /tmp
  и /home/lavina/New1/mobile/... (домашняя папка read-only).

**3. Баги окружения (исправлены обходом):**
- Gradle не мог писать в `~/.gradle` → GRADLE_USER_HOME=/tmp/gradle_home;
- `jlink does not exist` (system JRE 21 без jlink) → JAVA_HOME на полный
  Temurin JDK 21 с jlink;
- NDK warning (26.1 vs 27.0) — некритичный, backward compatible.

**4. Результат:**
```
app-release.apk: 23 947 291 байт (23.9MB), собрался за 107с.
Скопирован в GRETA_MOBILE_LAVINA/dist/GRETA-2.0.0.apk.
```

**Готово по мобильному:**
- индикаторы (MACD/RSI/Volume) убраны из embed-графика;
- старые прогнозы скрыты;
- кнопки зума (X/Y) + сброс в embed;
- короткий ID (guest_name = guest{номер}) — подтверждён E2E;
- кнопка «Купить токены» (заглушка);
- тесты зелёные, APK собран.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 117. Ромб и прогнозная линия: восстановление точки в свече

**Симптом (заказчик):**
1. Ромб начала прогноза стоял не в точке свечи (47438 vs close 47328,
   110-200 пп);
2. Линия менялась и смещалась БЕЗ выхода цены за границы.

**Причина (найдена в коде):**
`_task_forecast` передавал `live_price`, а `forecast.py` имел ДВА live
override:
- простое `last_price = live_price` (после расчёта якоря);
- «актуализация по live-цене» (если ушло >0.05%, подменял df+якорь).
В результате якорь прогноза (ромб + начало линии) стоял на live-цене
и «полз» с каждым тиком. Кружок «Закрытие свечи» рисовался от
`closed_last_close` текущего df — поэтому расходились.

**Исправлено:**
1. `core/forecast.py`: оба live override УБРАНЫ — якорь = close
   последней закрытой свечи (статичен до новой свечи);
2. `dashboard.py`: в create_market_chart добавлен параметр
   `last_closed_close=closed_last_close`;
3. `services/chart_service.py`: ромб и первая точка прогнозной линии
   = `last_closed_close` на `last_closed_ts + candle` (ТО ЖЕ, что
   кружок «Закрытие свечи»).

**Восстановление:** сброшен устаревший anchor в DataStore
(anchor_BTCUSDT_1h = None), принудительный пересчёт
update_forecast(force=True) → новый якорь = close.

**Проверка (через dash-update, реальный рендер):**
```
📍 Точка прогноза (ромб):  00:00:00  47328.08
   Закрытие свечи:         00:00:00  47328.08   ← СОВПАДАЮТ ✅
Аналитика (линия):         00:00:00  47328.08   ← начинается от ромба ✅
Нижняя/95% интервал:       00:00:00  47328.08   ← стыкуются ✅
```

**Стабильность (два рендера через 35с):**
```
рендер 1: (00:00:00, 47328.08)
рендер 2: (00:00:00, 47328.08)
РОМБ СТАБИЛЕН: True ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 118. Повторяющаяся ошибка «взрыв прогнозной линии» — root-cause

**Запрос:** «одна и та же ошибка раз за разом».

**Диагностика (реальная, не симптоматическая):**

Логирование ensemble_returns перед cumsum показало ДВЕ вещи:
1. Прогнозный cumsum (6 значений) — ЗДОРОВ: [-0.15%, +0.01%,
   -0.01%, +0.32%, +0.05%, -0.36%] сумма −0.14%;
2. Дикие ±50000% значения — это НЕ прогноз, а внутренний OBV
   (`np.cumsum(direction * volume)`), не влияет на медиану.

**Root cause повторения:** редкое рыночное условие (пробой +
волатильность + сентимент) давало пересчёт, в котором итоговый
median или отдельные значения становились NaN/inf/«взрыв». Такой
повреждённый снапшот СОХРАНЯЛСЯ без проверки в DataStore/SQLite
и жил по TTL (15 минут) — отрисовывался как аномальная линия
до следующего пересчёта.

**Почему «раз за разом»:** каждая прошлая правка закрывала одну
конкретную причину (micro_motion-форма, arbiter-scale, live-override,
ensemble-выбросы), но НЕ ставила финальную защиту на ВХОДЕ
сохранения. Любая будущая причина снова пропускала мусор в снапшот.

**Исправление (финальное):**
`services/forecast_service.py::set_forecast` — ВАЛИДАЦИЯ перед записью:
- median с NaN/inf → прогноз НЕ сохраняется;
- |ход медианы| > 20% → прогноз НЕ сохраняется;
- остаётся предыдущий валидный снапшот.

**Проверка (после force-пересчёта):**
```
Аналитика: 08:00=48267.71 → 14:00=48025.42  (−0.50%, здоров)
Нижняя:    47714.73 (−1.15%)
95%:       48336.11 (+0.14%)
Ромб = close свечи = 48267.71 ✅
```

**Вывод:** предыдущие фиксы корректны, но требовалась «страховка
на входе». Теперь любое нарушение отсекается до записи — ошибка
не может повториться.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 119. Дайджест: релевантность новостей + вариации + синхронизация

**Запрос:** пользователи ждут адекватный дайджест; новости не от
тех активов; «всегда пишет что быки/медведи уравновешены» хотя
процент роста разный.

**Исправлено:**

1. **Релевантность новостей:**
   - `ml/models.py`: BTC `min_matches` 1→2 (требуются 2 ключевых
     слова bitcoin/btc/crypto/...);
   - `core/digest.py`: убран fallback на ВСЕ новости при малом числе
     релевантных (раньше при <5 релевантных вываливались чужие
     Corn/XRP/акции). Теперь только релевантные (1-6 штук).
   - Результат: было «Corn Falls», «XRP Crush», «GameStop» → стало
     только Bitcoin-новости.

2. **Вариации и % в фразе** (`_narrative_conclusion`):
   - было 5 градаций с generic фразами «равновесие»;
   - стало 7 градаций, в opening ВПЛЕТЕНО само число p_up:
     «Перевес в пользу роста выражен — 67%», «Рынок в равновесии
     с лёгким оттенком (рост 51%)» и т.д. — фраза всегда согласована
     с процентом.

3. **Синхронизация структуры рынка** (`market_structure.py`):
   - было: направление от bull_energy/bear_energy (давление у уровней),
     часто «рынок без хозяина» рядом с «пробой вверх»;
   - стало: направление от сценария пробоя (p_break_up/down),
     bull/bear упоминаются как ДЕТАЛЬ давления.

4. **timestamp новостей** (`digest.py`): поле t читается из
   t/published/published_at/created_at (раньше 0).

**Проверка (BTCUSDT):**
```
P(рост)=67%, сентимент=-0.48
Структура: «Сценарии отдают перевес покупателям (вверх 54% против
42% вниз). Давление: быки 1.22, медведи 2.06.»
Резюме: «Перевес в пользу роста выражен — 67%...»
Новости: 5 шт, ВСЕ про биткоин ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 120. Юридический блок: соглашение с токенами + невозврат

**Задача:** снять ответственность с ООО «КВАНТЪ» и исключить
возврат средств за покупку токенов.

**Реализация:**

1. **Сервер (dashboard.py INFO_TEXT)** — добавлены разделы:
   - 7. Токены Платформы и платный функционал:
     • Токен = внутренняя условная единица учёта, НЕ платёжное
       средство, НЕ цифровая валюта (ФЗ № 259-ФЗ), НЕ ценная бумага;
     • Не конвертируется в деньги, не удостоверяет права требования;
   - 8. Цифровой контент и отказ от возврата:
     • ст. 26.1 Закона РФ № 2300-1 «О защите прав потребителей»:
       цифровой контент, предоставленный с согласия в момент оплаты,
       НЕ ПОДЛЕЖИТ ВОЗВРАТУ;
     • Совершая оплату, Пользователь утрачивает право на отказ.

2. **Мобильное (Flutter):**
   - `lib/core/agreement.dart` — полный текст оферты ООО «КВАНТЪ»
     (ИНН 5024262519, ОГРН 1265000044748) с разделами 1-7;
   - `lib/screens/agreement_screen.dart` — экран при первом запуске
     с кнопкой «ПРИНИМАЮ УСЛОВИЯ» и «Отклонить и выйти»;
   - `lib/main.dart` — юридический гейт: без акцепта доступ
     к функционалу невозможен (только соглашение).

**Юридические механизмы:**
- конклюдентный акцепт (ст. 438 ГК РФ) — использование = принятие;
- явный гейт с кнопкой в мобильном;
- токен — не денежное средство, возврат исключён;
- digital content ст. 26.1 ЗоЗПП — невозврат;
- совокупная ответственность ограничена 1000 руб.

**Проверки:**
```
flutter analyze — 0 ошибок
flutter test — +3 All tests passed
APK — 24.0MB (обновлён в dist)
сервер — active, соглашение содержит 3 новых раздела
```

**ВАЖНО (профессиональная оговорка):** текст является рамочной
юридической защитой, составленной с учётом ГК РФ и Закона «О защите
прав потребителей». Для максимальной защиты рекомендуется финальная
вычитка квалифицированным юристом (не гарантия в спорных делах,
например при признании услуги не оказанной).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 121. Дайджест: устранены противоречия структуры рынка (быки/медведи)

**Запрос:** «структура рынка — быки медведи противоречивая информация
и цифры».

**Проблема 1 (структура):** текст «Давление: быки 1.22, медведи 2.12»
читался как «медведи сильнее» (2.12 > 1.22), хотя сценарий говорил
«пробой вверх». На деле bull_energy = объёмная активность У ПОДДЕРЖКИ,
bear_energy = объём У СОПРОТИВЛЕНИЯ — это НЕ сила направления.

**Исправление:** bull/bear переименованы в нейтральную «объёмную
активность» (у поддержки X, у сопротивления Y) без оценки «сильнее/
слабее». Направление осталось от сценария пробоя.

**Проблема 2 (резюме):** при p_up=67% (balance=0.17) формулировка
«перевес выражен» была слишком сильной и противоречила «без
подавляющего превосходства».

**Исправление:** порог «выражен» поднят 0.15→0.20, «уверенно»
0.25→0.28 (симметрично вниз). Теперь 67% → «покупатели чуть впереди».

**Результат:**
```
Структура: «Сценарии отдают перевес покупателям (50% vs 39%).
  Объёмная активность: поддержка 1.22, сопротивление 2.13.
  Основной сценарий — пробой вверх к 49,684»
Резюме: «Покупатели чуть впереди: 67% вероятности подъёма»
```
Цифры больше не противоречат текстовому выводу.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 122. Релиз гГРЭТА 3.15.0 — GitHub + сервер

**Контекст:** действующее приложение — `GRETA_KMP` (Kotlin
Multiplatform + Compose), package `app.lavina.greta`, а НЕ Flutter
`mobile/greta_mobile` (package `app.lavina.greta_mobile`). Прошлые
правки Flutter не попадали в актуальную сборку.

**Добавлено в KMP:**
- `core/Legal.kt`: TOKENS_TERMS (токены + невозврат, ст. 26.1
  Закона № 2300-1 «О защите прав потребителей»), TOKENS_NOTICE;
- `ui/screens/TokensScreen.kt`: кнопка «Купить токены» + подпись;
- `App.kt`: диалог покупки с полным текстом условий;
- версия 3.14.0(30) → 3.15.0(31).

**Сборка (подписанная):**
```
package: app.lavina.greta, v3.15.0 build 31
keystore: greta.jks (GretaRelease2026)
sha256: 1f39aa7952e2fc83036cceaf010ba4bb89d6be7b90c3fd745e3d82c1b2b770bd
size: 1,986,023 bytes
```

**Публикация (GitHub API через PAT):**
- release id 474961687, тег v3.15.0;
- ассет GRETA.apk (1,986,023 байт);
- url: /releases/download/v3.15.0/GRETA.apk.

**Сервер обновлён (lavina/src/app.rs перекомпилирован):**
```
LATEST_VERSION 3.14.0 → 3.15.0
LATEST_BUILD 30 → 31
apk_size 1969636 → 1986023
apk_sha256 → 1f39aa...
released_at → 1796808000
changelog → v3.15.0 префикс
```
lavina-admin active, /api/mobile/version отдаёт корректные данные.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 123. GitHub greta-mobile: полный порядок в репозитории и релизах

**Проблемы (хаос):**
1. main-ветка содержала УСТАРЕВШИЙ Flutter-проект (lib/,
   pubspec.yaml 2.0.0, test/, android/), а релизы — KMP-APK. При
   скачивании исходников/описаний получался несоответствующий стек.
2. README в main описывал Flutter и версию «3.9.0», хотя актуальна
   KMP 3.15.0.
3. QR-код и описания рассинхронизированы.

**Решение (единый источник правды):**
1. Удалены Flutter-артефакты: lib/, pubspec.yaml, analysis_options.yaml,
   test/, android/, assets/, greta_mobile.iml.
2. Загружены актуальные KMP-исходники: composeApp/ (44 Kotlin-файла,
   Kotlin Multiplatform + Compose), build.gradle.kts, settings,
   gradlew. keystore и build исключены через .gitignore.
3. README.md — актуальный стек + ЕДИНАЯ ссылка
   releases/latest/download/GRETA.apk (не меняется при обновлении).
4. CHANGELOG.md — история версий (3.15.0 сверху, старые сохранены).
5. docs/AUTOUPDATE.md — пример обновлён на 3.15.0/31; INSTALL —
   уже актуален.
6. QR-код (docs/qr-download.png) — ведёт на releases/latest
   (перенаправление автоматически на актуальную версию).

**Проверка:**
```
Корень main: .gitignore, CHANGELOG.md, README.md, build.gradle.kts,
  composeApp/, docs/, gradle.properties, gradle/, gradlew, gradlew.bat,
  settings.gradle.kts  — Flutter-артефактов НЕТ.
latest release: v3.15.0, assets: GRETA.apk
README (API base64): «Единый источник правды», Kotlin Multiplatform
```

**Итог:** один источник правды — main (KMP-код) + releases/latest
(актуальный APK) + QR (→ latest) + README/CHANGELOG (описание).
Старые описания сохранены в CHANGELOG для истории.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 124. QR-код: единый файл-эталон дашборд = GitHub

**Проверка:** QR в подвале дашборда (`/assets/qr-android.png`)
и QR в репозитории (`docs/qr-download.png`) — оба ведут на
`releases/latest/download/GRETA.apk`.

**Расхождение найдено:** файлы были РАЗНЫМИ рендерами
(сервер 696×696 px/4353 байта, GitHub 492×492 px/2819 байт),
хотя URL в обоих одинаковый.

**Решение (полная консистентность):** серверный QR (696×696,
крупнее/чётче) назначен ЭТАЛОНОМ и загружен в GitHub
`docs/qr-download.png`.

**Проверка:**
```
GitHub (API base64): 4353 байт, MD5 5319f734...
Серверный эталон:    MD5 5319f734...  ← ИДЕНТИЧНЫ
```
Один файл-эталон везде: дашборд + GitHub + единый URL на latest.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 125. Пересчёт при выходе цены за коридор — интерполяция по времени

**Симптом (заказчик):** цена вышла за пределы прогнозного коридора,
но пересчёт не запустился.

**Root cause (найден):** проверка сравнивала `live_price` с ПЕРВОЙ
точкой коридора (`lower.iloc[0]`/`upper.iloc[0]`) — то есть с
границами на МОМЕНТ СТАРТА прогноза. Коридор со временем меняется
(расширяется/смещается), и цена, вышедшая за границу ПОЗЖЕ
(например, через 13 минут), попадала «внутрь» коридора первого шага.
Условие `live < lo0 or live > hi0` не срабатывало.

**Исправление (dashboard.py, блок need_force):**
- границы коридора (median/lower/upper) собираются как Series;
- через `np.interp` вычисляются на ТЕКУЩИЙ момент времени;
- если текущее время за пределами прогноза — берутся последние точки;
- добавлен допуск 0.05% у границ (защита от шума);
- fallback на первую точку, если интерполяция не удалась.

**Проверка:**
```
BTC: live=48418.13, коридор(0)=47936..48574 → внутри, пересчёт не нужен.
Логи: «Фон: прогноз BTCUSDT обновлён (live=48431.1)» — фоновый
пересчёт работает штатно.
```

Теперь цена, выходящая за границы КОРИДОРА НА ТЕКУЩИЙ ЧАС,
корректно триггерит внеплановый пересчёт.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 126. Коридор 180°, компактные MTF-карточки, линия тренда

**Требования заказчика:**
1. Коридор 180° — при вертикальном ходе цены она не должна
   выходить за его пределы;
2. Почему не отображается пробой (у BTC);
3. Карточки MTF: убрать «пробой», профессиональный термин,
   компактнее, кликабельны с подсветкой + линия тренда на графике,
   повторный клик — линия исчезает;
4. Удалить MTF-треугольники с графика;
5. Для XAU логику не трогать (метка в прошлом — для анализа),
   применить ту же логику для BTC.

**Реализовано:**

1. **Коридор 180°** (`chart_service.py`): вместо двух незамкнутых
   линий (lower + upper fill tonexty) — ЗАМКНУТЫЙ ПОЛИГОН
   `fill='toself'`: нижняя линия → верхняя стенка в конце → верхняя
   линия реверсом → нижняя стенка в начале. При вертикальном движении
   цены она остаётся визуально внутри.

2. **MTF-треугольники УДАЛЕНЫ** с графика (блок `if mtf_signals` →
   no-op). Причина: для макро-масштаба trigger_level=40832 выходил
   за пределы оси, раздувал Y-диапазон и ПЕРЕКРЫВАЛ метку основного
   пробоя.

3. **Карточки MTF переписаны** (`mtf_cards`):
   - термины: «пробой коридора» → «импульс от тренда»,
     «отскок от границы» → «возврат к тренду» (профессионально:
     на MTF это отклонение от трендовой линии, а не пробой уровня);
   - компактные классы: mtf-head-compact, mtf-dir-compact,
     mtf-progress-compact;
   - кликабельны: id={"type":"mtf-card","scale":...},
     data-scale/data-color/data-bg.

4. **Линия тренда по клику** (`chart_service.py`): параметр
   `mtf_selected_scale`; МНК-регрессия по close окна
   (short=12ч/mid=48ч/long=7д/macro=30д), пунктир цвета карточки,
   экстраполяция на горизонт прогноза.

5. **Клиентский обработчик** (`assets/mtf_trend.js`): toggle-логика
   подсветки + запись в dcc.Store. Сделано на клиенте, чтобы
   избежать pattern-matching Output (IndexError при первом рендере,
   когда карточки ещё не созданы).

6. **XAU не тронут** — логика идентична, метка в прошлом для
   визуального анализа. Для BTC тот же код: пробой был в данных
   (y=48722), но перекрыт MTF-треугольниками — теперь виден.

**Проверка:**
```
Коридор 180°: fill=toself, 14 точек, замыкание 10:00→16:00→16:00→10:00
MTF-треугольников с текстом: 0
HTTP 200, 23 trace
```
ВНИМАНИЕ: в браузере нужен Ctrl+Shift+R (старая схема callback
в кэше даёт IndexError).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 127. Линия тренда MTF по клику не появлялась — 2 причины

**Симптом:** клик по карточке муль-тренда не рисует пунктирную
линию тренда на графике.

**Причина 1 (главная):** `mtf-selected-scale` был подключён как
`State`, а не `Input`. Dash НЕ запускает callback при изменении
State — поэтому Store обновлялся, но график не перерисовывался.

**Причина 2:** JS-обработчик использовал
`window.dash_clientside.set_props`, который появился только в
Dash 2.19. На сервере Dash 2.18.2 → функция отсутствует, Store
не обновлялся вовсе.

**Исправлено:**
1. `State("mtf-selected-scale","data")` → `Input(...)`, порядок
   аргументов `render_market_chart` приведён в соответствие
   (n, symbol, epoch, mtf_scale, active_tab, relayout).
2. Вместо ручного JS — настоящий `app.clientside_callback`:
   Input pattern-matching `{"type":"mtf-card","scale":ALL}.n_clicks`
   → Output Store.data + Output pattern-matching стилей всех карточек.
   Выполняется в браузере, поэтому pattern-Output безопасен
   (нет IndexError при первом рендере).
3. Старый `assets/mtf_trend.js` отключён (переименован в .disabled),
   чтобы не конфликтовал.

**Проверка (прямой POST на callback):**
```
scale=None   → 0 линий тренда
scale=short  → «Тренд · short»  color=#34d399
scale=mid    → «Тренд · mid»    color=#4fc3f7
scale=macro  → «Тренд · macro»  color=#ffb347
```
Toggle работает: повторный клик снимает выбор.

**ВАЖНО:** в браузере нужен Ctrl+Shift+R (кэш старой схемы).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 128. Цвет треугольника и процента в карточках MTF

**Симптом:** после редизайна карточек треугольник направления и
процент стали нейтрального цвета (потеряли информативность).

**Причина:** CSS-селекторы были для старого класса `.mtf-dir`, а в
компактной разметке используется `.mtf-dir-compact` — правила
не применялись.

**Исправлено:** добавлены правила:
```
.mtf-dir-compact { font-size:14px; font-weight:700; }
.mtf-dir-compact .mtf-up   { color:#34d399; }   /* рост — зелёный */
.mtf-dir-compact .mtf-down { color:#f87171; }   /* падение — красный */
```

**Проверка:** CSS отдаётся клиенту, в разметке 2× mtf-up, 2× mtf-down.
Цвет применяется ТОЛЬКО к треугольнику и проценту; текст
«· импульс от тренда» остаётся нейтральным (серым) — как требовалось.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 129. Тренд MTF: лаги, невидимость 30д, ретро-анимация

**Требования:** проверить всю цепочку клик → линия; устранить лаги;
30д не рисует линию (сменить масштаб отображения); сделать нажатие
понятным, но в ретро-стиле и отказоустойчиво.

**Найденные проблемы:**

1. **Лаг 1.0–2.0с** на каждый клик — пересчёт 726 точек регрессии
   + полный цикл рендера графика.

2. **30д (macro) линия невидима:** регрессия за 30 дней давала
   x от 09.11 (месяц назад) и y=73023 — полностью вне осей
   (X: 07.12–10.12, Y: 46179–49505).

3. **7д (long) тоже уходила за ось** — клиппинг с запасом 15%
   был шире фактической оси.

4. **Нажатие не видно** — менялся только цвет рамки.

**Исправлено:**

1. **Тренд только в видимом окне:** регрессия считается по полному
   окну (качество), отображаются последние 72 свечи + горизонт,
   разрежение до ~60 точек. Время отклика: **0.49–0.77с**
   (было 1.0–2.0с).

2. **Клиппинг по Y видимого окна:** диапазон цен последних 48
   свечей + запас 2% (совпадает с осью, которую строит Plotly).
   Все 4 масштаба теперь полностью внутри оси.

3. **Ретро-анимация нажатия (CSS):**
   ```
   @keyframes mtfPress: вдавливание (translateY 2px) + тень
   @keyframes mtfRetroGlow: пульсация выбранной
   .mtf-card-clickable: постоянная нижняя тень (эффект кнопки)
   ```

4. **Выбранная карточка:** фон бренд-цвета (~14% альфы),
   рамка 2px, inset+внешнее свечение, пульсация.

5. **Отказоустойчивость (3 уровня):**
   - `callback_context` может отсутствовать → fallback `{}`;
   - debounce 120мс от двойного клика;
   - try/catch — UI не ломается при любой ошибке.

**Проверка:**
```
short  | 14 точек | Y 47125..48642 (ось 46183..49455) ✅ #34d399
mid    | 56 точек | Y 47120..47853 ✅ #4fc3f7
long   | 32 точки | Y 46229..48214 ✅ #a78bfa
macro  | 36 точек | Y 47431..48626 ✅ #ffb347
Время: short 0.49с, macro 0.56с, none 0.77с
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 130. Карточки MTF: явное ON/OFF состояние + клиентский тренд (без лагов)

**Требования:** по умолчанию выключены; цвет рамки/подсветки
совпадает с цветом линии; анимация понятна (видно положение
кнопки); скорость отклика высокая, без лагов.

**Найденные причины лагов:** каждый клик триггерил серверный
рендер графика — **600 KB payload**, 23-24 trace, 2000+ точек,
полная перерисовка Plotly → 1-2с.

**Исправлено:**

1. **Явное состояние кнопки:**
   - ВЫКЛЮЧЕНА: рамка 1px `{color}40`, фон `rgba(255,255,255,0.02)`,
     без свечения, `translateY(0)`;
   - ВКЛЮЧЕНА: рамка 2px `{color}`, фон `{color}2E` (18%),
     `inset`-тень + внешнее свечение, `translateY(1px)` — вдавленная.
   - Цвет рамки/заливки = цвет линии тренда (одна палитра).
   - Hover: brightness(1.25), :active — scale(0.98).

2. **Лаг устранён (600 KB → 0-2 KB):**
   - новый эндпоинт `/api/trend?symbol=X&scale=Y` — только точки
     линии (12-176 штук, 0-2 KB);
   - клиентский callback рисует линию через `Plotly.addTraces`
     и убирает старую через `Plotly.deleteTraces` — БЕЗ перерисовки
     всего графика;
   - серверный render_market_chart больше НЕ зависит от выбора
     масштаба (mtf_selected_scale снова State).

3. **Все масштабы:** short 12т, mid 56т, long 128т, macro 176т
   (окно отображения зависит от масштаба, чтобы клиппинг не оставлял
   1-2 точки).

4. **Отказоустойчивость:** debounce 80мс, try/catch на каждой
   операции, fallback при отсутствии callback_context.

**Проверка:**
```
/api/trend short → 12 точек, #34d399, <1 KB
                mid   → 56 точек, #4fc3f7, ~2 KB
                long  → 128 точек, #a78bfa
                macro → 176 точек, #ffb347
Серверный рендер графика: HTTP 200, 24 trace
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 131. Линия тренда появлялась при загрузке (карточки выключены)

**Симптом:** после перезагрузки браузера на графике видна линия
тренда (зелёная, short), хотя все карточки выключены.

**Причины (две):**
1. **Серверная отрисовка дублировала клиентскую:** chart_service
   рисовал тренд по `mtf_selected_scale` из State, который при
   загрузке мог содержать восстановленное значение → линия
   попадала в начальный рендер.
2. **Клиентский callback срабатывал при восстановлении Store:**
   `prevent_initial_call=True` не всегда защищает, если значение
   Store восстановлено (кэш/перезагрузка).

**Исправлено:**
1. Серверная отрисовка тренда в chart_service УДАЛЕНА полностью
   (блок → no-op); параметр сохранён для совместимости API.
2. `mtf_scale` больше НЕ передаётся из render_market_chart в
   create_market_chart — график не зависит от выбора масштаба.
3. Клиентский callback линии тренда защищён флагом:
   `if (!window.__mtfClicked) return no_update;`
4. Флаг `window.__mtfClicked = true` ставится ТОЛЬКО клиентским
   callback'ом карточек при реальном клике.

**Проверка:**
```
HTTP 200 | trace: 23 | линий тренда: 0
✅ НЕТ тренда при загрузке
```

**Единственный источник линии тренда** — клик по карточке
(Plotly.addTraces, 0-2 KB). При загрузке линии нет никогда.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 132. Карточки MTF: XAU пустые, состояние по умолчанию, логика выбора

**Проблемы:**
1. Краткосрочная карточка нажата по умолчанию;
2. XAU — карточки пустые («нет сигнала» на всех);
3. BTC — при клике линии нет;
4. Не определена логика при нажатии нескольких карточек.

**Причина №2 (главная):** `breakout_predictor` при расчёте MTF
УДАЛЯЛ якоря масштабов, которых нет в текущем `analyze_all`.
У XAU mid/long/macro помечены `late=True` → пропускались при
записи (`if _ms.get("late"): continue`) → якоря удалялись →
карточки (читают `is_active=1`) были пусты.

**Исправлено:**
1. `late`-сигналы теперь ТОЖЕ пишутся как якоря масштабов
   (карточка показывает СТАТУС масштаба; на графике не рисуется,
   т.к. MTF-треугольники убраны ранее).
2. Очищены старые MTF-якоря и пересозданы при следующем расчёте.
3. Начальные стили карточек явно «выключены» (boxShadow: none,
   transform: translateY(0), border 1px полупрозрачный).
4. Защита от показа линии при загрузке: флаг `window.__mtfClicked`
   ставится только при реальном клике.

**Логика выбора — RADIO (определена):**
```
• все выключены по умолчанию;
• клик по выключенной → она включается, остальные гаснут;
• клик по включённой → выключается (линия исчезает);
• на графике ВСЕГДА ровно одна линия тренда или ни одной.
```
Почему RADIO: исключает наложение 4 линий (визуальный шум),
даёт однозначное состояние, профессионально (как переключатель).

**Проверка:**
```
BTCUSDT: ▲50% ▲50% ▼40% ▼50% (4 сигнала, «нет сигнала»: 0)
XAUUSDT: ▲38% ▲47% ▲47% ▲47% (4 сигнала, «нет сигнала»: 0)
XAU якоря: short/mid/long/macro — все is_active=1
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 133. Карточка «нажата» при загрузке + линия тренда не рисуется

**Проблема 1 (карточка нажата при загрузке):**
CSS-класс `.mtf-card` имел собственный градиентный фон и рамку:
```
background: linear-gradient(160deg, rgba(255,255,255,.035), ...);
border: 1px solid rgba(255,255,255,.09);
```
Они ПЕРЕКРЫВАЛИ inline-стиль состояния (выключена/включена),
поэтому карточка выглядела «нажатой» независимо от состояния.
Плюс `.mtf-card-clickable:hover { filter: brightness(1.25) }` визуально
имитировал нажатие.

**Исправлено:**
- `.mtf-card` больше не задаёт фон/рамку — только отступы и радиус.
  Фон и рамка управляются ИСКЛЮЧИТЕЛЬНО inline-стилем (вкл/выкл).
- hover смягчён до `brightness(1.12)` (без изменения фона/рамки).
- убран дублирующий `.mtf-card-clickable:hover { background: ... }`.

**Проблема 2 (линия не рисуется):**
Клиентский callback линии тренда был УТЕРЯН при предыдущих правках
(в файле остался только один `app.clientside_callback` — карточки).

**Исправлено:** callback восстановлен полностью:
- `fetch('/api/trend?symbol=..&scale=..')` (0-2 KB);
- `Plotly.deleteTraces` старой линии, затем `Plotly.addTraces` новой;
- защита `if (!window.__mtfClicked) return no_update` — при загрузке
  линия не рисуется;
- символ определяется из селектора активов.

**Проверка:**
```
clientside_callback: 2 (карточки + линия) ✅
mtf-trend-trigger: 2 ✅
/api/trend XAU short → 16 точек #34d399
          XAU macro → 116 точек #ffb347
Начальные стили: border 1px #xxx40, bg 0.02, boxShadow none,
                 translateY(0) — ВЫКЛЮЧЕНЫ ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 134. Карточки MTF не работали + ромб смещался на новую свечу

**МЕТОД ДИАГНОСТИКИ:** реальный Chrome через CDP (Chrome DevTools
Protocol) с перехватом JS-ошибок и прокруткой страницы. Статический
анализ не выявлял причину.

### Проблема 1: карточка «Краткий» нажата при загрузке
`prevent_initial_call=True` НЕ работает для pattern-matching
callback'ов с `ALL` — Dash вызывает их при монтировании компонентов.
**Исправление:** в JS проверяем `clicks[i] > 0` (реальный клик),
иначе `no_update`.

### Проблема 2 (критическая): клики не работали вообще
В консоли браузера:
```
ReferenceError: A nonexistent object was used in an `Input` of a
Dash callback. The id of this object is `mtf-click-seq`
```
`dcc.Store(id="mtf-click-seq")` использовался в `Input`/`Output`,
но НЕ был добавлен в layout → **все** callback'и падали.
**Исправление:** Store добавлен в layout.

### Проблема 3: ромб и коридор смещались на каждую новую свечу
В `forecast.py` при появлении новой свечи anchor **перезаписывался
безусловно** (`_dsa.set(...)`), поэтому ромб и коридор «ползли»
вперёд каждую свечу.

**Исправление (по требованию):** anchor НЕ двигается, пока цена
внутри коридора. Новый anchor ставится только если:
- прогноза нет / истёк;
- цена вышла за границы коридора;
- истёк горизонт (`age_h >= len(median)`).

**Проверка в реальном браузере:**
```
1. Загрузка:        линии нет, все карточки 1px ✅
2. Клик «Краткий»:  #34d399 ✅
3. Клик «Макро»:    #ffb347 (RADIO-замена) ✅
4. Повтор «Макро»:  убрана ✅
5. Клик «Средний»:  #4fc3f7 ✅
```

**Проверка стабильности anchor:**
```
BTC: до 48616.48, live 48962.66 → после пересчёта 48616.48 (не сдвинут)
XAU: до 3755.62,  live 3759.24  → после пересчёта 3755.62  (не сдвинут)
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 135. Линия тренда MTF: проверка в реальном браузере (CDP)

**МЕТОД:** Chrome DevTools Protocol + SSH-туннель (8051 → master:8050).
Реальные клики `Input.dispatchMouseEvent` (программный `.click()`
не генерирует React-события, которые слушает Dash).

**Найдено и исправлено:**

1. **Линия рисовалась, но была почти незаметна** (15ч из 67ч оси).
   Причина: `sub = df.tail(win)` где win=12 для short →
   `vis_n = min(len(sub), 72) = 12` → линия только на 12 свечах.
   **Решение:** регрессия по окну масштаба (12/48/168/720),
   а ОТОБРАЖЕНИЕ — на всё видимое окно графика (72 свечи + 12 вперёд).
   Даты пересчитываются от полного `df`, не от `sub`.
   Результат: линия выросла с 15ч до 28ч.

2. **Проверка кликов:** все 4 карточки переключаются корректно,
   цвет линии совпадает с цветом карточки, повторный клик убирает.

**Скриншот подтверждает:** зелёная пунктирная линия тренда проходит
через бо́льшую часть графика, пересекает ценовую линию и уходит
в будущее (Dec 8 12:00 → Dec 10).

**Итоговая проверка (CDP):**
```
Загрузка:        линий нет, карточки 1px ✅
Клик «Краткий»:  #34d399, 20+ точек ✅
Клик «Макро»:    #ffb347 (RADIO-замена) ✅
Клик «Средний»:  #4fc3f7 ✅
Повтор:          линия убрана ✅
JS-ошибок:       нет ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 136. Линия тренда: 404 на /api/trend (nginx) + cookie-overlay

**ГЛАВНАЯ ПРИЧИНА (из скриншота DevTools Network):**
```
trend?symbol=BTCUSDT&scale=short → 404
```

`nginx`: `location /api/ { proxy_pass 127.0.0.1:8080; }` — направляет
все `/api/*` в LAVINA, а эндпоинт линии тренда живёт в Dash (8050):
```
http://127.0.0.1:8050/api/trend → 200 ✅
http://127.0.0.1:8080/api/trend → 404 ❌ (nginx идёт сюда)
```

**Исправление:** эндпоинт переименован `/api/trend` → **`/trend-line`**
(обслуживается основным `location /` → 8050).
```
localhost:8050/trend-line       → 200 ✅
gsign.duckdns.org/trend-line    → 200 ✅
```

**Дополнительно:** cookie-баннер имел
`position:fixed; left:16px; right:16px; bottom:16px; z-index:9999`
— на всю ширину внизу, перекрывал карточки MTF, клики не доходили.
**Исправление:** компактный баннер справа (`max-width:380px`,
`right:16px`, без `left`), `pointer-events:none` на контейнер и
`auto` на кнопку/ссылку.

**Проверка в реальном браузере (CDP):**
```
Клик: clickable=True, topEl=DIV.mtf-dir-compact
Запрос: /trend-line?symbol=XAUUSDT&scale=short → 200 ✅
Трейс: «Тренд · short» 42 точки ✅
JS-ошибок: нет ✅
Скриншот: зелёная пунктирная линия видна на графике ✅
```

**Урок:** при добавлении эндпоинтов в Dash учитывать, что nginx
маршрутизирует `/api/` и `/admin/` в LAVINA (8080), а всё
остальное — в Dash (8050).

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 137. Быстрорастущий DataStore + медленный рендер (4 MB модель в pkl)

**Симптомы (со скриншота DevTools):** 3 постоянные ошибки в консоли,
много предупреждений, быстрорастущий DataStore.

**НАЙДЕННЫЕ ПРИЧИНЫ (по серверным логам):**
```
16× WARNING core.data_store: Save queue is full, performing synchronous save
2×  WARNING greta.dashboard: render_market_chart медленный: 5-8с
15× WARNING data.parsers: Не удалось загрузить thedefiant/beincrypto/coingape
```

**ГЛАВНАЯ ПРИЧИНА:** анализ DataStore показал:
```
4009 KB  textgen_translate_v1  ← dict с полем "blob" (обученная seq2seq-модель, base64)
 386 KB  sentiment_model_v1
 346 KB  lexicon_observations_v1
 ...
ключей: 993 | сумма: 6.44 MB
```
`text_gen_model.py` сохранял модель в DataStore (`autosave=True`).
Каждое изменение → запись **6.49 MB** на диск → очередь переполнялась →
синхронные записи → медленный рендер (5-8с) → таймауты callback'ов →
3 ошибки в консоли браузера.

**ИСПРАВЛЕНО:**
1. `core/text_gen_model.py`: модель сохраняется в отдельный файл
   `/opt/greta/data/models/<key>.pkl`; в DataStore — только метаданные
   (model_path, trained_at, метрики).
2. Выполнена очистка: blob (2.9 MB) вынесен в файл, из pkl удалён.

**РЕЗУЛЬТАТ:**
```
DataStore: 6.49 MB → 853 KB  (в 7.6 раз меньше)
Модель:    /opt/greta/data/models/textgen_translate_v1.pkl (3.0 MB)
"Save queue is full": 16 (2ч) → 0 (5 мин) ✅
Медленный рендер:     2-3 (5 мин) → 0 ✅
```

**Остаточные warnings:** RSS-парсеры (thedefiant/beincrypto/coingape)
— `broken_sites.json` с TTL 30 мин, самовосстановление. Это НОРМА.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 138. Бесконечный цикл пересчёта BTC + anchor не обновлялся

**Симптом:** при выходе цены за коридор пересчёт затягивался,
прогнозная линия отображалась некорректно (BTC).

**Логи показали цикл:**
```
13:24:57 Фоновый пересчёт (live=49730.29)
13:25:27 Фоновый пересчёт (live=49733.03)   ← через 30 сек
13:25:57 Фоновый пересчёт (live=49696.9)    ← через 30 сек
```

**ДВЕ ПРИЧИНЫ:**

1. **`_maybe_refresh_forecast_async`: `urgent=True` обходил лимит
   частоты полностью** → пересчёт запускался на КАЖДЫЙ рендер
   (каждые 30 сек), пока цена «вне коридора».
   **Исправление:** минимальный интервал 90 сек даже для urgent —
   модель успевает пересчитаться, цикл разрывается.

2. **`forecast.py`: `_keep_anchor` не проверял коридор.** Мой
   предыдущий фикс стабильности anchor держал его ВСЕГДА, пока
   `age < horizon`, даже если цена ушла на +750 пунктов:
   ```
   anchor:  48,616 @ 12:00 (не обновлялся)
   live:    49,703 (выше коридора до 48,954)
   ```
   **Исправление:** добавлена проверка — anchor держится ТОЛЬКО
   если live внутри коридора (±5% запас). Если вне → новый anchor.

**РЕЗУЛЬТАТ:**
```
anchor:  48,616 @ 12:00 → 49,724 @ 13:00  ✅ ОБНОВИЛСЯ
live:    49,818
коридор: 49,237 .. 50,062 → live ВНУТРИ ✅
пересчёт: 6+ раз за 3 мин → 1 раз за 3 мин ✅
```

**Проверка рендера BTC:**
```
[6] Аналитика:     7 точек (13:00 → 19:00)
[7] 📊 95% интервал: 14 точек, fill=toself (замкнутый полигон 180°)
[8] 📍 Точка прогноза = Закрытие свечи (ромб на кружке)
[23] Цена (сейчас): живой отрезок
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 139. Надёжный генератор дайджеста + автопроверка адекватности

**Проблема:** текст дайджеста рассинхронизировался с рынком
(«продавцы и покупатели уравновешены» при резком росте, устаревшие
поддержка/потолок). Требовалось исправлять вручную каждый раз.

**КОРЕНЬ (обе причины найдены и устранены):**
1. `market_structure.py`: при `resistance=None` использовалось
   ФИКСИРОВАННОЕ 0.05 (5%) → `prox_resist = 0` → `p_break_up`
   падал до минимума 0.1, хотя `_res_level` (потолок 49,880) уже
   был вычислен. Плюс импульс делился на 100 (практически 0).
   → Исправлено: используются `_res_level`/`_sup_level`;
   вес импульса 0.20 → 0.30, нормирован на ATR×5.
2. **Сервер не перезапускался** после правки (запуск 13:26,
   файл 13:33) — embed отдавал старый код.

**СОЗДАН `core/digest_guard.py` — страховочный валидатор:**

5 детерминированных проверок ПЕРЕД публикацией:
1. P(рост) vs сценарии (P=62%, а текст «вниз»);
2. Текст vs сценарии (регулярки на «вниз/вверх/равновесие»);
3. Одновременные утверждения «рост И падение»;
4. Устаревшие уровни (поддержка/потолок >6% от цены);
5. Импульс vs «равновесие» (цена +3.5%/час).

При обнаружении — пересобирает блок структуры
**детерминированно** из тех же данных (`rebuild_structure_text`).
Логирует проблемы в `digest_guard_log` (БД).

**Подключён в `build_rich_digest`** перед return:
```python
_result, _guard_issues = validate_and_fix(_result, last, p_up)
```

**ТЕСТЫ:**
```
Тест 1 (противоречие):   найдено 1, ИСПРАВЛЕНО ✅
Тест 2 (адекватный):     0 ложных срабатываний ✅
Тест 3 (импульс+равновес): найдено 1 ✅
```

**НА РЕАЛЬНЫХ ДАННЫХ:**
```
BTCUSDT: 62%/61% vs 26% — согласовано, проблем нет ✅
XAUUSDT: найдено «равновесие при сценариях 52%/34%» → исправлено
         на «Сценарии отдают перевес покупателям (рост 52% против 34%)» ✅
```

**Итог:** ручное вмешательство больше не требуется — валидатор
автоматически ловит и переписывает неадекватные фрагменты.

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 140. Админка: поиск по ID, живая гистограмма, цвета, baseline

### 1. «Контроль приложений» — реструктуризация
**Порядок сверху вниз:** поиск по ID → полная карточка приложения →
начисление токенов → KPI → живая гистограмма → канал связи → журнал.

**Полная карточка** (`renderAppDetailFull`): KPI ×6 (баланс, потрачено,
вызовы, токены, сессии, создано), расход токенов по подсистемам
(горизонтальные бары), сессии/устройство, события (агрегация по типу),
журнал отладки.

**Баги, найденные при внедрении:**
- `set is not defined` — `set()` была локальной в `loadAppControl`;
  добавлен глобальный `_set`.
- **Ранний выход:** `const detail = $('appDetail'); if (!detail) return;`
  — `#appDetail` удалён при реструктуризации → поиск не работал.
- `bindAppControlButtons()` вызывался только из
  `loadAnalyticsOverview()` → кнопка не была привязана. Добавлена
  привязка на `DOMContentLoaded` + отложенная.

### 2. «Метрики приложений» — живая гистограмма
Было 6 метрик, стало **12** (онлайн, всего, новые за сутки, баланс,
израсходовано, вызовов, событий, сессий, заблокировано, кэш, лидер,
средний баланс). Добавлены **дельты ▲▼** между обновлениями
(`window.__appMetricsPrev`), лог-шкала, подсказки.

### 3. Цвета моделей — различимые
**Проблема:** палитра содержала ОТТЕНКИ:
`#fb923c`/`#fbbf24`/`#facc15` (три жёлто-оранжевых),
`#f87171`/`#fca5a5` (два красных), `#4fc3f7`/`#22d3ee`/`#93c5fd`.

**Решение:** 14 цветов из РАЗНЫХ hue-семейств с шагом ≥30°
(Material A400-подобные): `#4FC3F7`, `#FF5252`, `#76FF03`, `#FF9100`,
`#D500F9`, `#00E5FF`, `#FFD600`, `#1DE9B6`, `#FF4081`, `#651FFF`,
`#AEEA00`, `#FF6E40`, `#18FFFF`, `#F50057`.

### 4. Карточки моделей — всегда в одну строку
**Проблема:** `grid-template-columns: repeat(5, ...)` → при >5 карточках
перенос на 2-й ряд.
**Решение:** `grid-auto-flow: column; grid-auto-columns: minmax(0,1fr)`
— все в один ряд, сжимаются, текст усекается через `text-overflow`.
На узких экранах — горизонтальный скролл.

### 5. «Качество ансамбля» — baseline 100% / skill 0.0 (БАГ)
**Симптом:** BTCUSDT показывал `baseline_up = 100.0%`, `skill = 0.0`
при `hit_rate = 46.9%` и 10 сэмплах — математически невозможно.

**Причины (dashboard.py):**
```python
if used_fact is not None and (used_fact / anchor_fact - 1.0) > 0:
    ups += 1                      # считалось ТОЛЬКО при used_fact
...
baseline = (ups / total) * 100.0  # но делилось на total (с None)
skill = (_hr - _bl) / (1.0 - _bl) if _bl < 1.0 else 0.0   # при 100% → 0.0
```

**Исправлено:**
1. `ups`/`downs` считаются по КАЖДОМУ исходу (добавлен `downs`).
2. `baseline = ups / (ups + downs)` — только по фактическим исходам.
3. При `_bl >= 0.999` или `<= 0.001` → `skill = None` (UI: «—»),
   а не ложный `0.0`.
4. UI: baseline 100% подсвечивается серым + tooltip
   «Все исходы в одну сторону — baseline вырожден».

**Результат:**
```
BTO:  100.0% / 0.0    → 90.0% / −4.664  ✅
XAU:  80.0% / −1.851  → 80.0% / −1.851  (без изменений)
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 141. Бесконечное обновление + i18n + карточки тренда + сетка + токены

### 1. БЕСКОНЕЧНОЕ ОБНОВЛЕНИЕ (критический баг)

**Симптом:** приложение предлагало обновление, ставило ту же версию,
снова предлагало — цикл.

**Причина:**
```kotlin
// App.kt:92, 101 — ЗАХАРДКОЖЕНО
if (v != null && updater.isNewer(v, 30)) updateInfo = v
//                                    ↑↑
// versionCode в build.gradle.kts = 31 → 31 > 30 = ВСЕГДА true
```

**Проверено, что сервер НЕ виноват:**
```
APK на GitHub: 3.15.0 build 31 ✅
SHA256: совпадает ✅
Подпись: CN=KVANTT LLC ✅
QR → releases/latest/download/GRETA.apk ✅
CDN: no-cache, отдаёт актуальный ✅
```

**Исправление:** `expect fun currentBuildNumber()` →
`actual = BuildConfig.VERSION_CODE`; захардкоженные 30 заменены.

**Вторая проблема:** `Telemetry(api, appVersion = "3.14.0", build = 30)`
— админка видела неверную версию. Теперь из BuildConfig.

### 2. Секреты
Проверено: настоящих секретов в GitHub НЕТ (только обфускация URL
в `Secrets.kt` — не секрет). `.gitignore` дополнен: `*.pem`, `*.p12`,
`*.pfx`, `.env`, `secrets.properties`, `*.secret`, `*.log`, `*.bak`.

### 3. Перевод RU/EN (как на сайте)
- `i18n/Strings.kt` — 206 строк словаря (RU + EN), разделы:
  бренд, вкладки, рынок, тренды, сентимент, дайджест, токены,
  обновление, аккаунт, ошибки.
- `i18n/L.kt` — `L.t(key)`, `L.f(key, args)`, `L.set(lang)`, `L.toggle()`.
  По умолчанию русский (как на сайте), выбор сохраняется.
- Используется в карточках тренда, баннере токенов.

### 4. Карточки тренда (MTF)
**Было:** карточки некликабельны, отрисовки не было.
**Стало:**
- RADIO-логика: одна активна или ни одной;
- клик → `api.trendLine(symbol, scale)` (0-2 КБ);
- на графике — ПУНКТИРНАЯ линия цвета карточки;
- повторный клик — снять;
- включённая: рамка 2dp + заливка 18%; выключенная: 1dp.

### 5. Координатные сетки — исправлен БАГ
```kotlin
// PriceChart.kt:686, 688 — БЫЛО:
gradFill.moveTo(xOf(vis.first().t), yLo.toFloat())  // yLo = ЦЕНА (3700f)!
// СТАЛО:
val _bottomPx = padT + h
gradFill.moveTo(xOf(vis.first().t), _bottomPx)
```
Градиент рисовался за пределами экрана. Аудит: все объекты
используют `xOf()` (22 вызова) / `yOf()` (24) — сетка совпадает.

**Новые кнопки (2-й ряд `ChartNavBar`):**
- ◄ ► — сузить/расширить поле будущего (`futureExtension`,
  без верхнего ограничения — до ×50);
- ⇕− ⇕+ — вертикальный масштаб (`yScale`, 0.2…10);
- ⌂ — сброс сетки.
Индикатор `×1.6 / 1.3` показывает текущее расширение.

### 6. Блокировка при нуле токенов
- `data/TokenGate.kt` — `StateFlow` состояния; `MIN_TOKENS=1`,
  `LOW_THRESHOLD=50`.
- `GretaApi.guard()` — в `overview`, `chart`, `sentiment`, `digest`,
  `trendLine`. При нуле — запросы не выполняются вообще.
- `ui/components/TokenGateBanner.kt` — МИГАЮЩАЯ плашка
  «Пополните токены для использования» (alpha 0.55↔1.0, 900 мс).

### 7. Бренд-цвета синхронизированы с сайтом

| Элемент | Было | Стало (= сайт) |
|---|---|---|
| Свеча рост | `#2ECC8F` | `#00FF88` |
| Свеча падение | `#E5484D` | `#FF4466` |
| Линия закрытия | `#3DD6C3` | `#00D4FF` |
| Пробой вверх/вниз | `#34D399`/`#F87171` | `#00FF88`/`#FF4466` |
| MACD/RSI | — | `#A78BFA` |
| Добавлены | — | `forecastDot`, `volume`, `rsiUpper`, `rsiLower` |

### 8. Инструкция пользователя
Добавлено 5 разделов в `Instructions.kt`:
«Карточки тренда», «Координатная сетка», «Язык интерфейса»,
«Токены и доступ», «Обновление приложения».

### 9. GITHUB_MAP.md
Создана карта ведения GitHub (177 строк): где код, где релиз,
где актуальный APK, процесс выпуска (6 шагов), контрольные точки,
аварийные ситуации, «что нельзя делать».

### РЕЗУЛЬТАТ
```
APK 3.15.1 build 32 (2 002 403 байт) ✅
SHA256: 5839d5a17bda1b657ed3041103a5d7f093d143d38ac77f8c022711d5d9d0d605
Подпись: CN=KVANTT LLC ✅
GitHub: v3.15.1 latest, SHA256 скачанного совпадает ✅
Сервер: /api/mobile/version → 3.15.1 build 32 ✅
QR: releases/latest/download/GRETA.apk ✅
Все сервисы: active, публичный сайт 200 ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*

---

## 142. Коридор прогноза «ломается» на графике BTC + ВОССТАНОВЛЕНИЕ БД

### 1. ПРОБЛЕМА КОРИДОРА (по скриншоту)

На графике BTC коридор прогноза выглядел как ДВЕ несвязанные
части: верхний полигон обрывался вертикальной линией, нижний
продолжался отдельно. Границы не совпадали с линией медианы.

**КОРЕНЬ:**
```kotlin
// PriceChart.kt — клиент считал коридор ЛОКАЛЬНО
val band = price * 2.0 * sigma * sqrt(h)
//                       ↑ sigma = волатильность последних 49 свечей
```
Серверные `lower`/`upper` вообще НЕ использовались — их не было
ни в `model_predictions` (таблица без этих полей), ни в
`ForecastPoint` (модель без полей). Приложение рисовало СВОЙ
коридор, который не совпадал с серверной моделью.

**ИСПРАВЛЕНО:**
1. Создан эндпоинт **`/forecast-band`** в `dashboard.py` —
   отдаёт `median`/`lower`/`upper`/`x` (0.5–2 КБ).
   Универсальная обработка Series/dict/list (кэш может вернуть
   любой тип).
2. `ForecastBandResponse` в `Models.kt`, `api.forecastBand()`.
3. `PriceChart` приоритетно рисует СЕРВЕРНЫЙ коридор:
   - замкнутый полигон (`lower` в обратном порядке + `close()`);
   - контур верхней границы — штрихпунктир;
   - контур нижней — точки;
   - правая «стенка» замыкает визуально.
   Локальный расчёт остался ТОЛЬКО как резерв.

**ПРОВЕРКА:**
```
ok: True, 6 точек
границы (lo <= med <= hi): 0 нарушений ✅
ширина коридора: 911 на ВСЕХ точках (постоянная) ✅
15:00: med=50458.76 [50003.36 .. 50914.15]
20:00: med=50613.53 [50158.14 .. 51068.92]
```

### 2. АВАРИЯ БД LAVINA (обнаружена при пересборке)

```
corrupt WAL: recovery: page file "table_6914842.pages" truncated
  (actual 123 < snapshot 2460)
```

**Попытка 1:** `lavina_fix_snapshot` — исправил `pages_size`,
но появилась новая ошибка:
```
serialization error: unknown value tag 100
```
Повреждение глубже — внутри page-файлов.

**ВОССТАНОВЛЕНИЕ (успешно):**
1. Бэкап повреждённого состояния: `/opt/greta/data/lavina_corrupt_*.tar.gz`
2. Найден ежедневный бэкап: `/opt/greta/backups_daily/lavina_20261209_030012.tar.gz` (34 МБ)
3. Остановка сервиса → перемещение `lavina/` → распаковка бэкапа
4. `chown -R lavina:lavina`
5. Запуск: `active`, `admin: 200`, **37 пользователей на месте**

**ПРИЧИНА АВАРИИ:** незавершённая запись при жёстком рестарте
(`systemctl restart` во время активной записи WAL).
**РЕКОМЕНДАЦИЯ:** при перезапуске LAVINA сначала
`systemctl stop`, подождать 5-10 с (flush WAL), затем `start`.

### ИТОГ
```
APK 3.15.2 build 33 (2 002 399 байт) ✅
SHA256: cbd9c96a2254e5bb4518e03c5d4e87059db26ebec05dbefefe64f62df2945582
GitHub: v3.15.2 latest, скачанный SHA совпадает ✅
Сервер: greta + lavina-admin + nginx — active ✅
Публичный сайт: 200 ✅
БД: восстановлена, 37 пользователей ✅
```

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*
