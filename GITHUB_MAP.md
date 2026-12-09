# 📚 КАРТА ВЕДЕНИЯ GITHUB — GRETA

> **Главный принцип:** одна истина, одно место для актуального файла.
> Репозиторий — это КОД. Релиз — это ФАЙЛ. Не путать.

---

## 1. ГДЕ ЧТО ЛЕЖИТ

| Что | Где | Зачем |
|---|---|---|
| **Код приложения** | `github.com/puzanov-7/greta-mobile` (ветка `main`) | Исходники KMP (Kotlin Multiplatform + Compose) |
| **Актуальный APK** | `github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA.apk` | ЕДИНСТВЕННЫЙ источник для пользователей и QR |
| **Страница релизов** | `github.com/puzanov-7/greta-mobile/releases` | История версий, changelog |
| **Код БД (LAVINA)** | `github.com/puzanov-7/lavinadb` | Rust-ядро БД |
| **Сайт + дашборд** | `github.com/puzanov-7/greta` | Python Dash |

### ⚠️ ЗОЛОТОЕ ПРАВИЛО

- **APK никогда не коммитится в git** — только в Release как asset.
- **Секреты никогда не попадают в git** — keystore, пароли, токены.
- **`releases/latest`** — всегда указывает на самую новую версию. Никаких `v3.15.0/GRETA.apk` в коде.

---

## 2. СТРУКТУРА РЕПОЗИТОРИЯ `greta-mobile`

```
greta-mobile/
├── README.md                    ← описание проекта, как собрать
├── CHANGELOG.md                 ← история версий (кратко)
├── GITHUB_MAP.md                ← ЭТОТ ФАЙЛ (карта ведения)
├── .gitignore                   ← секреты и артефакты сборки
├── build.gradle.kts             ← корневой Gradle
├── settings.gradle.kts
├── gradlew / gradlew.bat
├── keystore/                    ← ❌ НЕ В GIT (в .gitignore)
├── composeApp/
│   ├── build.gradle.kts         ← versionCode / versionName ЗДЕСЬ
│   ├── proguard-rules.pro       ← обфускация
│   └── src/
│       ├── commonMain/kotlin/app/lavina/greta/
│       │   ├── App.kt           ← главный composable
│       │   ├── core/            ← Secrets, Legal
│       │   ├── data/            ← API, модели, кеш, обновления
│       │   ├── i18n/            ← перевод RU/EN
│       │   └── ui/              ← экраны, компоненты, тема
│       └── androidMain/
│           ├── AndroidManifest.xml
│           ├── kotlin/          ← платформенные реализации
│           └── res/             ← иконки, стили
└── docs/
    ├── INSTRUCTIONS.md          ← инструкция пользователя
    ├── TECH_SPEC.md             ← техническое задание
    └── qr-download.png          ← QR (дубль с сервера)
```

---

## 3. ПРОЦЕСС ВЫПУСКА НОВОЙ ВЕРСИИ

### Шаг 1. Поднять версию
```bash
# composeApp/build.gradle.kts
versionCode = 33          # +1 всегда
versionName = "3.15.2"    # семантическое версионирование
```

### Шаг 2. Собрать
```bash
export JAVA_HOME=~/mobile/jdk/jdk-21
export ANDROID_HOME=~/mobile/sdk
export GRADLE_USER_HOME=/tmp/gradle_home
./gradlew :composeApp:assembleRelease --no-daemon \
  -Pgreta.keystore=keystore/greta.jks \
  -Pgreta.storePassword=<ПАРОЛЬ> \
  -Pgreta.keyAlias=greta \
  -Pgreta.keyPassword=<ПАРОЛЬ>
# → composeApp/build/outputs/apk/release/composeApp-release.apk
```

### Шаг 3. Проверить APK
```bash
AAPT=$ANDROID_HOME/build-tools/34.0.0/aapt2
$AAPT dump badging composeApp-release.apk | head -2
sha256sum composeApp-release.apk
# Должно: versionCode=33, versionName='3.15.2'
```

### Шаг 4. Обновить сервер (`/opt/greta/lavina/src/app.rs`)
```rust
const LATEST_VERSION: &str = "3.15.2";
const LATEST_BUILD: i64 = 33;
// apk_size и apk_sha256 — из шага 3
"apk_size": <РАЗМЕР>_i64,
"apk_sha256": "<SHA256>",
"released_at": <UNIX_TS>,
```
Пересобрать LAVINA и перезапустить.

### Шаг 5. Опубликовать Release на GitHub
```bash
gh release create v3.15.2 \
  composeApp-release.apk#GRETA.apk \
  --title "ГРЭТА 3.15.2" \
  --notes "Что нового..."
```

### Шаг 6. Проверить
```bash
curl -sL -o /tmp/check.apk \
  https://github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA.apk
sha256sum /tmp/check.apk   # должен совпасть с шагом 3
```

---

## 4. ЧТО НЕЛЬЗЯ ДЕЛАТЬ

| ❌ Нельзя | ✅ Правильно |
|---|---|
| Коммитить `*.apk` в git | Выкладывать в Releases |
| Коммитить `keystore/*.jks` | Хранить на сервере + бэкап |
| Хардкодить URL вида `v3.15.0/GRETA.apk` | Использовать `releases/latest/download/GRETA.apk` |
| Держать пароли в коде | Только в аргументах сборки (`-Pgreta.*`) |
| Оставлять `isNewer(v, 30)` захардкоженным | `currentBuildNumber()` из BuildConfig |
| Дублировать APK в нескольких местах | Один источник: `releases/latest` |
| Удалять старые релизы | Архив полезен для отката |

---

## 5. КОНТРОЛЬНЫЕ ТОЧКИ (перед публикацией)

- [ ] `versionCode` увеличился на 1
- [ ] `versionName` соответствует тегу
- [ ] APK подписан ключом KVANTT LLC
- [ ] SHA256 в `app.rs` совпадает с файлом
- [ ] `apk_size` в `app.rs` совпадает
- [ ] Release опубликован с именем `GRETA.apk`
- [ ] `releases/latest/download/GRETA.apk` отдаёт новую версию
- [ ] QR-код ведёт на `releases/latest/download/GRETA.apk`
- [ ] Приложение корректно определяет «обновление есть/нет»
- [ ] В админке видна новая версия устройств

---

## 6. ГДЕ СМОТРЕТЬ СОСТОЯНИЕ

| Вопрос | Где |
|---|---|
| Какая версия актуальна? | `https://gsign.duckdns.org/api/mobile/version` |
| Какие устройства на какой версии? | `https://gsign.duckdns.org/admin/` → «Контроль приложений» |
| Что реально лежит в релизе? | `https://github.com/puzanov-7/greta-mobile/releases/latest` |
| История изменений | `CHANGELOG.md` + `ERRORS_REGISTRY.md` §140+ |

---

## 7. АВАРИЙНЫЕ СИТУАЦИИ

### «Пользователи получают старую версию»
1. Проверить `releases/latest` — какой тег?
2. `curl -sI .../GRETA.apk | grep location` → должен вести на актуальный тег
3. Если GitHub CDN кэширует — опубликовать под НОВЫМ именем ассета

### «Бесконечное обновление»
- Проверить `versionCode` в `build.gradle.kts` = `LATEST_BUILD` на сервере
- Приложение сравнивает `latestBuild > currentBuildNumber()`
- Если равны — обновление НЕ предлагается

### «Утечка секретов»
1. Немедленно отозвать ключ (GitHub Settings → Tokens)
2. `git filter-repo --path keystore/ --invert-paths` (если уже в истории)
3. Проверить `https://api.github.com/repos/OWNER/REPO/git/trees/main?recursive=1`

---

*© ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748*
