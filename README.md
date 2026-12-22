# GRETA Mobile (English)

**GTIN:** app.lavina.greta.en · **version:** 3.19.20-en (build 59)

English-language build of the GRETA Mobile app — an analytics client for
market data and ML-based forecasts for gold (XAUUSDT) and Bitcoin (BTCUSDT).

> This is the **English branch**. The Russian build lives on the `main` branch
> (`app.lavina.greta`). Both builds install side-by-side (different
> application IDs).

---

## Download (English build)

**English APK (pinned to the EN release):**
https://github.com/puzanov-7/greta-mobile/releases/download/v3.19.20-en/GRETA-EN.apk

![QR](docs/qr-en-download.png)

---

## What's inside

- Price line + forecast corridor (ensemble v2), breakout markers with
  **% and time-to-breakout label next to the left price axis**
- Sentiment chart, news digest, multi-trend cards (12h/48h/7d/30d)
- Tokens balance / usage tracking; token purchase, promo codes
- Auto-update over HTTPS (SHA-256 + signature verified)
- Full English UI (no language switch — the app is English by default)

## Build

```bash
export JAVA_HOME=~/mobile/jdk/jdk-21
export ANDROID_HOME=~/mobile/sdk
export GRADLE_USER_HOME=/tmp/gradle_home

# English build (directEn flavor):
./gradlew :composeApp:assembleDirectEnRelease \
  -Pgreta.keystore=keystore/greta.jks \
  -Pgreta.storePassword=<PASS> -Pgreta.keyAlias=greta -Pgreta.keyPassword=<PASS>
# → composeApp/build/outputs/apk/directEn/release/composeApp-directEn-release.apk
```

## Flavor

| | `direct` (main, RU) | `directEn` (this branch, EN) |
|---|---|---|
| applicationId | `app.lavina.greta` | `app.lavina.greta.en` |
| app label | ГРЭТА | GRETA |
| default language | Russian | English |
| `BuildFlags.forceEn` | false | true |

## Legal

- Public offer, user guide and license texts are provided **in English**
  and worded for international law (EU Software Directive 2009/24/EC,
  US DMCA; no RF Civil-Code references).

© 2026 KVANTT LLC
