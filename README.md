# 📱 ГРЭТА Mobile

Android-приложение для мобильного доступа к аналитике GRETA.

> Основной проект (десктоп, Python + Rust): **[puzanov-7/greta](https://github.com/puzanov-7/greta)**

---

## ⬇️ Скачать

[![Скачать APK](https://img.shields.io/badge/Скачать-APK-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA-3.0.0-secure.apk)

<p align="center">
  <a href="https://github.com/puzanov-7/greta-mobile/releases/latest/download/GRETA-3.0.0-secure.apk">
    <img src="docs/qr-download.png" width="200" alt="QR-код ГРЭТА Mobile">
  </a>
</p>

**Наведите камеру телефона на QR-код** — откроется страница скачивания.

| | |
|---|---|
| **Версия** | 1.1.1 (Android 5.0+) |
| **Размер** | 21.3 МБ |
| **Пакет** | `app.lavina.greta_mobile` |
| **Документация** | [Установка](docs/INSTALL-ANDROID.md) · [Архитектура](docs/ARCHITECTURE.md) · [Автообновление](docs/AUTOUPDATE.md) |
| **Безопасность** | TOFU-пиннинг + автообновление хеша |
| **Обновления** | Автоматически при запуске |

## Что внутри

- **Привязка к устройству** — каждое устройство получает свой
  `guestNNNNNNN` (guest1197403, guest1197404, …) с отдельным балансом
- **График цены** как на десктопе: свечи + прогноз, поворот экрана —
  график на весь экран
- **Вкладки на графике:** Рынок · Сентимент · Дайджест
- **Арена:** карточки моделей с радаром «сингулярность» и анимацией
- **Токены:** реальный расход из «Эффективности моделей»
- **Автообновление** при запуске
- **Без авторизации** — открыл и сразу дашборд

## Безопасность

| Механизм | Что защищает |
|---|---|
| `device_hash` = SHA-256(android_id \| package \| salt) | Одно устройство = один гость |
| `pin` = HMAC-SHA256(секрет, device_hash\|uid\|number) | Подделать APK и эмулировать токены нельзя |
| TOFU-пиннинг TLS | MITM, корпоративный прокси |
| Argon2id для паролей | Утечка БД |

## Структура

```
lib/
├── main.dart                bootstrap: версия → гостевой вход → дашборд
├── core/
│   ├── api.dart             11 REST-эндпоинтов
│   ├── app_update.dart      проверка версий
│   ├── cert_pin.dart        ASN.1 SPKI + SHA-256 (чистый Dart)
│   ├── endpoints.dart       список серверов (fallback по IP)
│   ├── http_pool.dart       keep-alive + retry с backoff
│   ├── network_monitor.dart heartbeat 25 с
│   ├── secure_http.dart     HTTP + TOFU-пиннинг
│   └── theme.dart           тёмная тема (палитра админки)
├── widgets/common.dart      карточки, метрики
└── screens/
    ├── home_screen.dart     обзор + баланс
    ├── forecast_screen.dart рейтинг моделей + прогнозы
    ├── arena_screen.dart    арена по активам
    ├── news_screen.dart     новости с сентиментом
    ├── wallet_screen.dart   баланс, тарифы, история
    ├── profile_screen.dart  профиль + адрес сервера
    ├── update_screen.dart   экран обновления
    └── login_screen.dart    вход (зарезервировано)
```

## Сервер

```
https://gsign.duckdns.org/api/mobile/*
```

Порт 443, TLS (Let's Encrypt), SNI-роутинг nginx.

## Требования

- Flutter 3.27+
- JDK 21 (Temurin)
- Android SDK 35
- AGP 8.7+, Gradle 8.9+

## Сборка

```bash
flutter pub get
flutter analyze
flutter build apk --release
# → build/app/outputs/flutter-apk/app-release.apk
```

## Лицензия

Проприетарное ПО. © KVANTT LLC, 2026.
