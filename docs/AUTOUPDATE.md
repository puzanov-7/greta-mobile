# Автообновление и релизы

## Как работает

```
Пользователь запускает приложение
         ↓
_boostrap: GET /api/mobile/version
         ↓
Сервер отвечает:
{
  "latest_version": "3.15.0",
  "latest_build": 31,
  "min_supported": "1.4.0",
  "apk_url": "https://github.com/.../releases/latest/download/GRETA.apk",
  "page_url": "https://github.com/.../releases/latest",
  "changelog": "...",
  "maintenance": false
}
         ↓
Сравнение currentBuild (6) с latestBuild (6)
         ↓
   ┌─────────────────────────────┐
   │ Если latestBuild > current  │ → экран "Доступна новая версия"
   │ Если current < min_supported│ → экран "Требуется обновление" (без «позже»)
   │ Иначе                       │ → гостевой вход → дашборд
   └─────────────────────────────┘
```

## Механизм блокировки старых версий

| Поле | Что делает |
|---|---|
| `latest_version` | Какая версия сейчас на сервере |
| `latest_build` | Число для сравнения (versionCode) |
| `min_supported` | Минимальная рабочая версия |

**Сценарий 1 — мягкое обновление** (`currentBuild < latestBuild`):
```
Экран: «Доступна новая версия»
Кнопки: [Скачать] [Позже]
→ Приложение продолжает работать
```

**Сценарий 2 — принудительное** (`currentVersion < min_supported`):
```
Экран: «Требуется обновление»
Кнопок «Позже» НЕТ
→ Без обновления в дашборд не попасть
```

**Сценарий 3 — обслуживание** (`maintenance: true`):
```
Экран: «Сервер на обслуживании»
→ Запуск заблокирован до окончания работ
```

## Как выпустить обновление

### Шаг 1: увеличить версию в коде

`pubspec.yaml`:
```yaml
version: 1.0.6+7   # ← было 1.0.5+6
```

`lib/core/app_update.dart`:
```dart
static const String currentVersion = '1.0.6';
static const int currentBuild = 7;
```

### Шаг 2: обновить версию на сервере

`src/app.rs`, функция `mobile_version`:
```rust
const LATEST_VERSION: &str = "1.0.6";   // ← новая
const LATEST_BUILD: i64 = 7;            // ← новое
const MIN_SUPPORTED: &str = "1.0.6";    // ← если старые несовместимы
```
Пересобрать: `cargo build --release` + `systemctl restart lavina-admin`.

### Шаг 3: собрать APK
```bash
flutter build apk --release
```

### Шаг 4: выложить релиз на GitHub

**ВАЖНО:** имя файла — всегда `GRETA.apk`. Это даёт постоянную ссылку:
```
https://github.com/puzanov-7/greta/releases/latest/download/GRETA.apk
```

Через веб-интерфейс:
1. https://github.com/puzanov-7/greta/releases
2. **Draft a new release**
3. Tag: `v1.0.6` → **Create new tag**
4. Attach: `GRETA.apk`
5. **Publish release**

Через API:
```bash
# 1. Создать релиз
curl -X POST https://api.github.com/repos/puzanov-7/greta/releases \
  -H "Authorization: Bearer $GH_TOKEN" \
  -d '{"tag_name":"v1.0.6","name":"ГРЭТА 1.0.6","body":"..."}'

# 2. Загрузить APK
curl -X POST "https://uploads.github.com/repos/puzanov-7/greta/releases/$ID/assets?name=GRETA.apk" \
  -H "Authorization: Bearer $GH_TOKEN" \
  -H "Content-Type: application/vnd.android.package-archive" \
  --data-binary @GRETA.apk
```

### Шаг 5: удалить старый релиз (опционально)

Старые версии можно оставить — они доступны по `tag`, но не по
`/latest/`. Если удаляете:

```bash
curl -X DELETE https://api.github.com/repos/puzanov-7/greta/releases/$OLD_ID \
  -H "Authorization: Bearer $GH_TOKEN"
```

## Почему ссылка `/latest/download/GRETA.apk`

```
https://github.com/puzanov-7/greta/releases/latest/download/GRETA.apk
                                                    ^^^^^^
                                             всегда последний релиз
```

**Плюсы:**
- ✅ **Не меняется** — QR-код и ссылка работают всегда
- ✅ Не нужно перевыпускать QR при каждом обновлении
- ✅ `min_supported` в API защищает от несовместимых версий

**Минусы:**
- ⚠️ Требует, чтобы у каждого релиза файл назывался `GRETA.apk`

## Как обновится приложение у пользователя

```
1. Пользователь запускает старое приложение
2. Оно спрашивает /api/mobile/version
3. Видит latestBuild=7 > currentBuild=6
4. Показывает «Доступна новая версия 1.0.6»
5. Пользователь жмёт «Скачать» → откроется ссылка /releases/latest/download/GRETA.apk
6. Скачивается APK 1.0.6
7. Открывает → Android обновляет поверх (данные сохранены)
8. Запускает → спрашивает версию → currentBuild=7 = latestBuild=7 → дашборд
```

## Тестовая проверка

```bash
# Версия
curl -sk https://gsign.duckdns.org:8443/api/mobile/version | python3 -m json.tool

# Гостевой вход
curl -sk -X POST https://gsign.duckdns.org:8443/api/mobile/guest \
  -H 'Content-Type: application/json' -d '{"device":"test"}'

# Ссылка на APK
curl -sIL https://github.com/puzanov-7/greta/releases/latest/download/GRETA.apk | head -1
```
