# 📱 ГРЭТА Mobile

Android-приложение для мобильного доступа к аналитике GRETA.

> Основной проект (десктоп, Python + Rust): **[puzanov-7/greta](https://github.com/puzanov-7/greta)**

---

## ⬇️ Скачать

[![Скачать APK](https://img.shields.io/badge/Скачать-APK-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA.apk)

<p align="center">
  <a href="https://github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA.apk">
    <img src="docs/qr-download.png" width="200" alt="QR-код ГРЭТА Mobile">
  </a>
</p>

**Наведите камеру телефона на QR-код** — откроется страница скачивания.

| | |
|---|---|
| **Версия** | 3.3.0 (Android 7.0+) |
| **Размер** | 1.8 МБ |
| **Пакет** | `app.lavina.greta` |
| **Документация** | [Установка](docs/INSTALL-ANDROID.md) · [Архитектура](docs/ARCHITECTURE.md) · [Автообновление](docs/AUTOUPDATE.md) |
| **Обновления** | Автоматически при запуске |

---

## Что внутри

Приложение переписано на **Kotlin Multiplatform + Compose**. WebView убран полностью — все графики рисуются нативно на Canvas. Размер уменьшился с 21.3 МБ до 1.8 МБ.

### График цены

- Свечи, прогнозная линия с коридором, метки пробоя
- Зум двумя пальцами, прокрутка одним, двойной тап — сброс
- По умолчанию читаемый масштаб: последние 72 свечи
- **Треугольник пробоя** стоит в точке старта на **живой цене** (обновляется каждые 30 секунд)
- **Компактная подпись** на левой ценовой шкале: `▼80% T43% 2ч`
- История отработанных точек — треугольники без подписи

### Сентимент

- Собственный график тональности по окнам времени
- Список новостей с оценкой каждой
- Видно, совпадает ли новостной фон с движением цены

### Дайджест

- Текст «почему цена движется именно так», а не таблица метрик
- Структура рынка, аналитическое резюме, факторы
- Новости, формирующие сентимент
- Обновляется каждые 15 минут

### Токены

- Баланс и потрачено
- За 24 часа: токены и число запросов
- Разбивка по типам: график, сентимент, дайджест

### Аккаунт

- Гостевой режим без регистрации
- Привязка к устройству по хешу
- Лицензия и правообладатель

---

## Логика точки пробоя

```
1. Модель пробоя находит сжатие и направление
2. Оркестратор решает: показывать или нет
   • горизонт ≤ 6 часов
   • уверенность времени > 20%
   • вероятность направления > 51%
   • подтверждение: сентимент ИЛИ арена ≥ 0.55
3. Якорь ставится в БД:
   • target_at — КОНСТАНТА (когда начнётся)
   • anchor_price — ЖИВАЯ цена (обновляется каждую минуту)
4. Треугольник рисуется в будущем на живой цене
5. Живая цена догоняет точку по времени
6. 15 минут ожидания:
   • пробой состоялся → outcome=hit
   • нет → outcome=miss
7. Точка уходит в историю, появляется новая
```

---

## Сервер

```
https://gsign.duckdns.org/api/mobile/*
```

Порт 443, TLS (Let's Encrypt), SNI-роутинг nginx.

| Эндпоинт | Назначение |
|---|---|
| `/api/mobile/guest` | гостевой вход по хешу устройства |
| `/api/mobile/overview` | активы и точность ансамбля |
| `/api/mobile/chart/{symbol}` | свечи + прогноз + пробои + история |
| `/api/mobile/sentiment/{symbol}` | график тональности + новости |
| `/api/mobile/usage` | расход токенов по типам |
| `/embed/digest.json` | текст дайджеста |
| `/api/mobile/ws` | WebSocket push |

---

## Технологии

- **Kotlin Multiplatform** + Compose Multiplatform 1.8
- **Ktor** — HTTP-клиент (OkHttp на Android)
- **kotlinx.serialization** — JSON
- **Canvas Compose** — собственные графики без сторонних библиотек
- **Lavina** — встроенная БД (Rust, JNI)

---

## Требования

- Kotlin 2.1+
- Compose Multiplatform 1.8+
- JDK 21 (Temurin)
- Android SDK 35
- AGP 8.7+, Gradle 8.9+

## Сборка

```bash
./gradlew :composeApp:assembleRelease
# → composeApp/build/outputs/apk/release/composeApp-release.apk
```

R8-минификация включена: APK 1.8 МБ, один DEX 3.5 МБ.

---

## Безопасность

| Механизм | Что защищает |
|---|---|
| `device_hash` = SHA-256(android_id \| package \| salt) | Одно устройство = один гость |
| `pin` = HMAC-SHA256(секрет, device_hash\|uid\|number) | Подделать APK и эмулировать токены нельзя |
| Кэш ответов на сервере | Один расчёт отдаётся всем клиентам |
| Веса моделей на сервере | Декомпиляция не даёт доступа к ноу-хау |
| Обфускация адреса сервера | Сканеры не находят endpoint в DEX |
| Водяные знаки | Определить утёкшую сборку |

---

## Структура

```
composeApp/src/
├── commonMain/kotlin/app/lavina/greta/
│   ├── data/
│   │   ├── Models.kt          модели API
│   │   ├── GretaApi.kt        HTTP-клиент
│   │   ├── ChartCache.kt      локальный кэш графиков
│   │   ├── PushClient.kt      WebSocket
│   │   ├── Telemetry.kt       телеметрия
│   │   └── Log.kt             логи с учётом сборки
│   ├── core/
│   │   ├── Legal.kt           лицензия и водяные знаки
│   │   └── Secrets.kt         обфускация конфигурации
│   └── ui/
│       ├── theme/Theme.kt     палитра ГРЭТА
│       ├── components/
│       │   ├── PriceChart.kt      график цены (Canvas)
│       │   ├── SentimentChart.kt  график тональности
│       │   ├── DigestText.kt      текст дайджеста
│       │   ├── BottomNav.kt       нижнее меню
│       │   └── LegalFooter.kt     копирайт
│       └── screens/
│           ├── HomeScreen.kt      активы
│           ├── AssetScreen.kt     три вкладки
│           ├── TokensScreen.kt    баланс и расход
│           └── AccountScreen.kt   профиль
└── androidMain/kotlin/app/lavina/greta/
    ├── MainActivity.kt        точка входа
    └── GretaApp.kt            Application
```

---

## Лицензия

Проприетарное ПО. © ООО «КВАНТЪ» (LLC "KVANTT"), 2026
ИНН 5024262519 · ОГРН 1265000044748 · llc-kvantt@yandex.ru
