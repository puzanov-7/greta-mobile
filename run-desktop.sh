#!/usr/bin/env bash
# ═══════════════════════════════════════════════════════════════════
#  ЗАПУСК ГРЭТА DESKTOP — ЛОКАЛЬНО В WSL (12.12.2026)
# ═══════════════════════════════════════════════════════════════════
#
#  Решает проблемы WSL:
#   • /home/lavina не доступен для записи (AppArmor) → tmpdir в проекте
#   • Skiko не может распаковать нативную библиотеку → user.home в проекте
#   • Нет GPU → software rendering
#
#  Использование:
#    ./run-desktop.sh              — обычный запуск
#    ./run-desktop.sh --clean      — с очисткой кэша сборки
#    ./run-desktop.sh --stop       — остановить запущенный экземпляр
#    ./run-desktop.sh --log        — показать лог
#
# ═══════════════════════════════════════════════════════════════════
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_FILE="/tmp/greta-desktop.log"
SKIKO_TMP="$PROJECT_DIR/composeApp/.tmp-skiko"

# ── Цвета ──
C_CYAN='\033[0;36m'
C_GREEN='\033[0;32m'
C_YELLOW='\033[0;33m'
C_RED='\033[0;31m'
C_DIM='\033[2m'
C_RESET='\033[0m'

log()  { echo -e "${C_CYAN}[ГРЭТА]${C_RESET} $*"; }
ok()   { echo -e "${C_GREEN}[ OK ]${C_RESET} $*"; }
warn() { echo -e "${C_YELLOW}[WARN]${C_RESET} $*"; }
err()  { echo -e "${C_RED}[FAIL]${C_RESET} $*" >&2; }

# ── Команды ──

case "${1:-}" in
    --stop)
        log "Останавливаю запущенные экземпляры…"
        pkill -9 -f "app.lavina.greta.MainKt" 2>/dev/null || true
        pkill -9 -f "composeApp:run" 2>/dev/null || true
        sleep 1
        if pgrep -f "app.lavina.greta.MainKt" >/dev/null; then
            err "Не удалось остановить"
            exit 1
        fi
        ok "Остановлено"
        exit 0
        ;;

    --log)
        if [ -f "$LOG_FILE" ]; then
            tail -f "$LOG_FILE"
        else
            warn "Лог не найден: $LOG_FILE"
        fi
        exit 0
        ;;

    --clean)
        log "Очистка кэша сборки…"
        rm -rf "$PROJECT_DIR/composeApp/build/classes" 2>/dev/null || true
        rm -rf "$PROJECT_DIR/composeApp/build/kotlin" 2>/dev/null || true
        ok "Кэш очищен"
        shift
        ;;
esac

# ── Окружение ──

log "Подготовка окружения…"

# JDK
export JAVA_HOME="${JAVA_HOME:-/home/lavina/New1/mobile/jdk/jdk-21}"
if [ ! -x "$JAVA_HOME/bin/java" ]; then
    err "JDK не найден: $JAVA_HOME"
    err "Укажите JAVA_HOME или установите JDK 21"
    exit 1
fi
ok "JAVA_HOME = $JAVA_HOME"

# Android SDK
export ANDROID_HOME="${ANDROID_HOME:-/home/lavina/New1/mobile/sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
ok "ANDROID_HOME = $ANDROID_HOME"

# Gradle
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-/tmp/gradle_home}"
export ANDROID_USER_HOME="${ANDROID_USER_HOME:-/tmp/android_home}"
mkdir -p "$GRADLE_USER_HOME" "$ANDROID_USER_HOME"

# ── Решение проблем WSL ──
# Skiko не может писать в /home/lavina (AppArmor)
mkdir -p "$SKIKO_TMP"
if ! touch "$SKIKO_TMP/.write-test" 2>/dev/null; then
    err "Нет прав на запись в $SKIKO_TMP"
    exit 1
fi
rm -f "$SKIKO_TMP/.write-test"
ok "tmpdir доступен: $SKIKO_TMP"

# Дисплей (WSLg)
if [ -n "${DISPLAY:-}" ]; then
    ok "DISPLAY = $DISPLAY"
elif [ -S "/tmp/.X11-unix/X0" ]; then
    export DISPLAY=:0
    ok "DISPLAY = :0 (auto)"
else
    warn "DISPLAY не задан — окно может не открыться"
    warn "Проверьте WSLg: ls /mnt/wslg"
fi

# Software rendering (нет GPU в WSL)
export LIBGL_ALWAYS_SOFTWARE=1
export SKIKO_RENDER_API=SOFTWARE
ok "Software rendering включён"

# ── Проверка что не запущено ──

if pgrep -f "app.lavina.greta.MainKt" >/dev/null; then
    warn "Уже запущен экземпляр — останавливаю"
    pkill -9 -f "app.lavina.greta.MainKt" 2>/dev/null || true
    sleep 1
fi

# ── Запуск ──

log "Запуск ГРЭТА Desktop…"
log "Лог: $LOG_FILE"
echo ""

cd "$PROJECT_DIR"

nohup ./gradlew :composeApp:run --no-daemon \
    -Dorg.gradle.jvmargs="-Djava.io.tmpdir=$SKIKO_TMP -Duser.home=$SKIKO_TMP -Xmx2g" \
    > "$LOG_FILE" 2>&1 &

GRADLE_PID=$!
log "Gradle PID: $GRADLE_PID"

# Ждём запуск окна (до 3 минут)
log "Ожидание запуска (до 180 секунд)…"
APP_PID=""
for i in $(seq 1 180); do
    if grep -q "\[greta\] guest ok=true" "$LOG_FILE" 2>/dev/null; then
        APP_PID=$(pgrep -f "app.lavina.greta.MainKt" | head -1)
        if [ -n "$APP_PID" ]; then
            break
        fi
    fi
    # Проверка что gradle не умер
    if ! kill -0 "$GRADLE_PID" 2>/dev/null; then
        err "Gradle завершился с ошибкой"
        echo ""
        tail -30 "$LOG_FILE"
        exit 1
    fi
    sleep 1
    if [ $((i % 15)) -eq 0 ]; then
        echo -e "${C_DIM}  … ${i}с${C_RESET}"
    fi
done

echo ""
if [ -z "$APP_PID" ]; then
    err "Приложение не запустилось за 180 секунд"
    echo ""
    tail -30 "$LOG_FILE"
    exit 1
fi

ok "Приложение запущено (PID: $APP_PID)"
echo ""
echo -e "${C_GREEN}═══════════════════════════════════════════════════════${C_RESET}"
echo -e "${C_GREEN}  ГРЭТА Desktop работает${C_RESET}"
echo -e "${C_GREEN}═══════════════════════════════════════════════════════${C_RESET}"
echo -e "  Окно: ${C_CYAN}ГРЭТА · desktop preview${C_RESET} (420×900)"
echo -e "  Лог:  ${C_CYAN}./run-desktop.sh --log${C_RESET}"
echo -e "  Стоп: ${C_CYAN}./run-desktop.sh --stop${C_RESET}"
echo ""
echo -e "${C_DIM}Если окно не видно — проверьте панель задач Windows${C_RESET}"
echo -e "${C_DIM}или запустите: Get-Process java | Where MainWindowTitle${C_RESET}"
echo ""

# Проверка версии
sleep 2
if grep -q "greta.*version" "$LOG_FILE" 2>/dev/null; then
    grep "greta.*version" "$LOG_FILE" | tail -1
fi
