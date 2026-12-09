/* GRETA v1.0 — Админ-панель LAVINA: дашборд, аналитика, контакты, сессии
   © ООО «КВАНТЪ» (LLC "KVANTT") · ИНН 5024262519 · ОГРН 1265000044748
   watermark: GRETA/2026/KVANTT/7f3a9c1e */
/* ═══════════════════════════════════════════════════════════════════════
   LAVINA ADMIN — frontend
   ═══════════════════════════════════════════════════════════════════════ */

'use strict';

// ── CONFIG ──────────────────────────────────────────────────────────────

const SECTIONS = [
    'dashboard', 'analytics', 'database', 'security-bi',
    'contacts', 'consents', 'audit', 'sessions', 'account',
];

const MAX_CONSOLE_LINES = 500;
const MAX_CONSOLE_BUFFER = 2_000;
const POLL_INTERVAL_MS = 30_000;
const INBOX_INTERVAL_MS = 20_000;
const TOAST_DURATION_MS = 4_000;
const SSE_MAX_RETRIES = 3;
const RANGE_KEY = 'lavina_admin_range';
const BASE_TITLE = 'Lavina — Админ-панель';

const LOGIN_ERRORS = {
    invalid_credentials: 'Неверный логин или пароль',
    rate_limited: 'Слишком много попыток, повторите позже',
    too_many_attempts: 'Слишком много попыток, повторите позже',
    csrf_invalid: 'Сессия устарела, обновите страницу',
    forbidden: 'Доступ запрещён',
    'admin authentication is not configured': 'Аутентификация не настроена: задайте LAVINA_WEB_ADMIN_HASH',
};

// ═══════════════════════════════════════════════════════════════════════
// TODO (BACKEND, требует реализации РАНЬШЕ прод-запуска)
//
// Защита статичных файлов админки (admin.js / admin.css / index.html):
//   1. Проверка веса (bytes) и sha256 каждого файла в static/admin.
//   2. Защита от подмены (пиксель/майнер/сбор данных) — эталонный манифест.
//   3. Восстановление файла из безопасного источника (include_bytes! / backup)
//      при расхождении размера или хеша.
//   4. Fail-closed: если восстановить не удалось — отдавать 503, а не файл.
//
// Постоянный журнал безопасности (расширение):
//   5. Все ERROR/WARN с kind=threat/autoblock/blocked_ip дублировать в БД
//      (таблица security_events), не только события inspect_request.
//
// Правила блокировки при подозрениях (расширение):
//   6. При severity=attack блокировать IP немедленно; для bot — накопительно.
//
// ВО ФРОНТЕНДЕ ЭТИ ЗАДАЧИ НЕ РЕАЛИЗОВАНЫ — они относятся к backend на Rust.
// Заглушки с точным описанием находятся в backend_analysis/asset_guard_plan.md.
// ═══════════════════════════════════════════════════════════════════════

// ── STATE ───────────────────────────────────────────────────────────────

let isAuthenticated = false;
let currentSection = 'dashboard';
let currentRange = localStorage.getItem(RANGE_KEY) || '7d';
let currentCommentFilter = 'pending';
let pollingTimer = null;
let inboxTimer = null;

let eventSource = null;
let consolePaused = false;
let consoleLines = [];
let consoleSourceFilter = '';   // '' | 'lavina' | 'greta'
let consoleFilterText = '';
let consoleLevelFilter = '';
let lastRenderedLevel = null;
let consoleReconnectTimer = null;
let consoleErrorCount = 0;
let consoleGiveUp = false;

let mainChartInstance = null;
let pagesRadarInstance = null;
let sourcesChartInstance = null;
let devicesChartInstance = null;
let securityChartInstance = null;
let dbHealthChartInstance = null;

const expandedNews = new Set();
const newsCommentsCache = new Map();

const inboxState = {
    messagesCount: 0,
    commentsCount: 0,
    firstPoll: true,
};

// Сообщения, которые оператор уже открывал в модальном окне
// (храним в localStorage, чтобы счётчик непрочитанных переживал перезагрузку).
let readMessages = new Set(
    (localStorage.getItem('lavina_read_messages') || '').split(',').filter(Boolean)
);

// ═══════════════════════════════════════════════════════════════════════
// UTILITIES
// ═══════════════════════════════════════════════════════════════════════

function $(id) { return document.getElementById(id); }

function escapeHtml(s) {
    return String(s ?? '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function escapeAttr(s) {
    return escapeHtml(s);
}

function truncate(s, n) {
    const str = String(s ?? '');
    return str.length > n ? str.slice(0, n) + '…' : str;
}

function formatNumber(n) {
    const v = Number(n);
    if (!Number.isFinite(v)) return '—';
    return v.toLocaleString('ru-RU');
}

function formatTime(value) {
    if (value === null || value === undefined || value === '') return '—';
    let d;
    if (typeof value === 'number') {
        d = new Date(value > 1e12 ? value : value * 1000);
    } else if (/^\d+$/.test(String(value))) {
        const n = Number(value);
        d = new Date(n > 1e12 ? n : n * 1000);
    } else {
        d = new Date(value);
    }
    if (Number.isNaN(d.getTime())) return String(value);
    // ФИКС: время с точностью ДО СЕКУНДЫ (было только часы:минуты).
    return d.toLocaleString('ru-RU', {
        day: '2-digit', month: '2-digit', year: 'numeric',
        hour: '2-digit', minute: '2-digit', second: '2-digit',
    });
}

function formatAgo(seconds) {
    const n = Number(seconds);
    if (!Number.isFinite(n) || n < 0) return '—';
    if (n < 60) return `${Math.floor(n)} сек назад`;
    if (n < 3600) return `${Math.floor(n / 60)} мин назад`;
    if (n < 86400) return `${Math.floor(n / 3600)} ч назад`;
    return `${Math.floor(n / 86400)} дн назад`;
}

function formatBytes(n) {
    const v = Number(n) || 0;
    if (v < 1024) return `${v} B`;
    if (v < 1024 * 1024) return `${(v / 1024).toFixed(1)} KB`;
    if (v < 1024 * 1024 * 1024) return `${(v / (1024 * 1024)).toFixed(1)} MB`;
    return `${(v / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function getCookie(name) {
    const m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
    return m ? decodeURIComponent(m[1]) : null;
}

function toast(message, kind = 'info', durationMs = TOAST_DURATION_MS) {
    const el = $('toast');
    if (!el) return;
    el.textContent = message;
    el.className = `toast toast-${kind}`;
    requestAnimationFrame(() => requestAnimationFrame(() => el.classList.add('show')));
    clearTimeout(el._hideTimer);
    el._hideTimer = setTimeout(() => {
        el.classList.remove('show');
    }, Math.max(1500, Number(durationMs) || TOAST_DURATION_MS));
}

function setChartEmpty(boxId, message) {
    const box = $(boxId);
    if (!box) return;
    box.querySelector('.chart-empty')?.remove();
    if (message) {
        const div = document.createElement('div');
        div.className = 'chart-empty';
        div.textContent = message;
        box.appendChild(div);
    }
}

// ═══════════════════════════════════════════════════════════════════════
// API
// ═══════════════════════════════════════════════════════════════════════

async function api(path, opts = {}) {
    const method = (opts.method || 'GET').toUpperCase();
    const headers = new Headers(opts.headers || {});

    if (method !== 'GET' && method !== 'HEAD') {
        const csrf = getCookie('csrf_token');
        if (csrf) headers.set('X-CSRF-Token', csrf);
    }

    let body = opts.body;
    if (body && !(body instanceof FormData) && typeof body === 'object'
        && !headers.has('Content-Type')) {
        headers.set('Content-Type', 'application/json');
        body = JSON.stringify(body);
    }

    let res;
    try {
        res = await fetch(path, {
            ...opts,
            method,
            headers,
            body,
            credentials: 'same-origin',
            cache: 'no-store',
        });
    } catch (networkErr) {
        const err = new Error('network error');
        err.cause = networkErr;
        throw err;
    }

    if (res.status === 401) {
        onUnauthorized();
        const err = new Error('session expired');
        err.status = 401;
        throw err;
    }

    if (!res.ok) {
        let text = '';
        try { text = await res.text(); } catch { text = res.statusText; }
        let code = text;
        try {
            const parsed = JSON.parse(text);
            if (parsed && parsed.error) code = parsed.error;
        } catch { /* not JSON */ }
        const err = new Error(code || `HTTP ${res.status}`);
        err.status = res.status;
        throw err;
    }

    const ct = res.headers.get('content-type') || '';
    if (ct.includes('application/json')) return res.json();
    return res.text();
}

function uploadWithProgress(url, formData, onProgress) {
    return new Promise((resolve, reject) => {
        const xhr = new XMLHttpRequest();
        xhr.open('POST', url, true);
        xhr.withCredentials = true;

        const csrf = getCookie('csrf_token');
        if (csrf) xhr.setRequestHeader('X-CSRF-Token', csrf);

        if (typeof onProgress === 'function') {
            xhr.upload.onprogress = (e) => {
                if (e.lengthComputable) onProgress(e.loaded, e.total);
            };
        }

        xhr.onload = () => {
            if (xhr.status >= 200 && xhr.status < 300) {
                resolve(xhr.responseText);
            } else if (xhr.status === 401) {
                onUnauthorized();
                reject(Object.assign(new Error('session expired'), { status: 401 }));
            } else {
                reject(new Error(xhr.responseText || `HTTP ${xhr.status}`));
            }
        };
        xhr.onerror = () => reject(new Error('network error'));
        xhr.onabort = () => reject(new Error('aborted'));
        xhr.send(formData);
    });
}

// ═══════════════════════════════════════════════════════════════════════
// AUTH
// ═══════════════════════════════════════════════════════════════════════

function onUnauthorized() {
    isAuthenticated = false;
    stopPolling();
    stopInboxPolling();
    stopLogsSSE();
    showLogin();
}

function loginErrorMessage(err) {
    if (err.message === 'network error') return 'Нет связи с сервером';
    if (err.status === 429) {
        return err.retryAfter
            ? `Слишком много попыток, повторите через ${err.retryAfter} сек`
            : 'Слишком много попыток, повторите позже';
    }
    if (err.status === 403) return 'Доступ запрещён';
    if (err.status >= 500) return 'Ошибка сервера, повторите позже';
    if (err.message === 'unexpected response') return 'Неожиданный ответ сервера';
    if (LOGIN_ERRORS[err.message]) return LOGIN_ERRORS[err.message];
    return 'Неверный логин или пароль';
}

async function login(username, password) {
    const headers = { 'Content-Type': 'application/json' };
    const csrf = getCookie('csrf_token');
    if (csrf) headers['X-CSRF-Token'] = csrf;

    let res;
    try {
        res = await fetch('/admin/login', {
            method: 'POST',
            headers,
            credentials: 'same-origin',
            cache: 'no-store',
            body: JSON.stringify({ username, password }),
        });
    } catch (e) {
        const err = new Error('network error');
        err.cause = e;
        throw err;
    }

    if (!res.ok) {
        let msg = '';
        let text = '';
        try { text = await res.text(); } catch { text = ''; }
        try {
            const parsed = JSON.parse(text);
            if (parsed && parsed.error) msg = parsed.error;
            else if (text) msg = text;
        } catch {
            msg = text || res.statusText;
        }
        const err = new Error(msg || `HTTP ${res.status}`);
        err.status = res.status;
        const ra = res.headers.get('Retry-After');
        if (ra) err.retryAfter = ra;
        throw err;
    }

    const ct = res.headers.get('content-type') || '';
    let usernameDisplay = username;
    if (ct.includes('application/json')) {
        let data = null;
        try { data = await res.json(); } catch { data = null; }
        if (!data || typeof data !== 'object') {
            throw Object.assign(new Error('unexpected response'), { status: res.status });
        }
        if (data.username) usernameDisplay = data.username;
    } else if (res.status !== 204) {
        throw Object.assign(new Error('unexpected response'), { status: res.status });
    }

    isAuthenticated = true;
    $('loginScreen').hidden = true;
    $('adminScreen').hidden = false;

    const nameEl = $('adminUsername');
    if (nameEl) nameEl.textContent = usernameDisplay;

    const hash = location.hash.replace('#', '') || 'dashboard';
    const section = SECTIONS.includes(hash) ? hash : 'dashboard';
    await showSection(section);
    startPolling();
    startInboxPolling();
}

async function logout() {
    try {
        await api('/admin/logout', { method: 'POST' });
    } catch (e) {
        console.warn('logout request failed:', e);
    } finally {
        isAuthenticated = false;
        stopPolling();
        stopInboxPolling();
        stopLogsSSE();
        showLogin();
    }
}

function showLogin() {
    const loginScreen = $('loginScreen');
    const adminScreen = $('adminScreen');
    if (loginScreen) loginScreen.hidden = false;
    if (adminScreen) adminScreen.hidden = true;
    const errEl = $('loginError');
    if (errEl) errEl.textContent = '';
    const p = $('loginPassword');
    if (p) p.value = '';
    const u = document.querySelector('#loginForm input[name="username"]');
    if (u) setTimeout(() => u.focus(), 0);
    document.title = BASE_TITLE;
}

function showAdmin() {
    const loginScreen = $('loginScreen');
    const adminScreen = $('adminScreen');
    if (loginScreen) loginScreen.hidden = true;
    if (adminScreen) adminScreen.hidden = false;
}

function initPasswordToggle() {
    const btn = $('togglePasswordBtn');
    const input = $('loginPassword');
    if (!btn || !input) return;
    btn.addEventListener('click', () => {
        const show = input.type === 'password';
        input.type = show ? 'text' : 'password';
        btn.setAttribute('aria-pressed', String(show));
        btn.setAttribute('aria-label', show ? 'Скрыть пароль' : 'Показать пароль');
        btn.textContent = show ? '🙈' : '👁';
        input.focus();
    });
}

// ═══════════════════════════════════════════════════════════════════════
// NAVIGATION
// ═══════════════════════════════════════════════════════════════════════

async function showSection(name) {
    if (!SECTIONS.includes(name)) name = 'dashboard';
    currentSection = name;

    for (const s of SECTIONS) {
        const el = $(`section-${s}`);
        if (el) el.hidden = s !== name;
    }

    document.querySelectorAll('.sidebar a[data-section]').forEach((a) => {
        const on = a.dataset.section === name;
        a.classList.toggle('active', on);
        if (on) a.setAttribute('aria-current', 'page');
        else a.removeAttribute('aria-current');
    });

    if (location.hash !== '#' + name) {
        history.replaceState(null, '', '#' + name);
    }

    // Консоль объединена с безопасностью: SSE живёт, пока открыта
    // эта страница; при переходе на другую — отключается.
    if (name === 'security-bi') startLogsSSE();
    else stopLogsSSE();

    if (name === 'news') markCommentsSeen();

    try {
        switch (name) {
            case 'dashboard':
                await loadDashboard();
                // БАГ (исправлено): блок «Контроль приложений» живёт
                // в секции dashboard, но loadAppControl() вызывалась
                // только при переходе на «Аналитику» — поэтому таблицы
                // версий/устройств/событий оставались пустыми,
                // хотя данные в БД были.
                loadAppControl().catch((e) => console.warn('apps:', e));
                break;
            case 'database':
                await loadDatabaseMonitor();
                await loadBackups();
                await loadReplication();
                // ФИКС v24.82: карточка VACUUM (состояние сборки мусора)
                // и настройки репликации — чтобы временное окно знало период.
                vacuumCardLoad().catch(() => {});
                replCfgLoad().catch(() => {});
                break;
            case 'analytics': await loadAnalyticsOverview(); break;
            case 'security-bi': await loadBiSecurity(); break;
            case 'contacts': await loadContacts(); break;
            case 'consents': await loadConsents(); break;
            case 'audit': await loadAudit(); break;
            case 'sessions': await loadSessions(); break;
            case 'account': await loadAccount(); await loadUsers(); await loadNodeIdentity(); break;
        }
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка загрузки секции: ${e.message}`, 'error');
    }
}

function startPolling() {
    stopPolling();
    pollingTimer = setInterval(() => {
        if (currentSection === 'dashboard') loadDashboard().catch(() => {});
        if (currentSection === 'security-bi') loadBiSecurity().catch(() => {});
    }, POLL_INTERVAL_MS);
}

function stopPolling() {
    if (pollingTimer) {
        clearInterval(pollingTimer);
        pollingTimer = null;
    }
}

// ═══════════════════════════════════════════════════════════════════════
// INBOX POLLING — отдельные оповещения: новые комментарии и новые сообщения
// ═══════════════════════════════════════════════════════════════════════

async function pollInbox() {
    if (!isAuthenticated) return;

    // Комментарии — оповещаем только о новых (новости оператор пишет сам).
    let cmtCount = inboxState.commentsCount;
    try {
        const comments = await api('/admin/api/comments?status=pending&count_only=1').catch(() => null);
        cmtCount = comments && typeof comments.count === 'number' ? comments.count : 0;
    } catch (e) {
        /* silent — не заливаем консоль */
    }

    const newCmt = cmtCount - inboxState.commentsCount;
    const hasNewComments = !inboxState.firstPoll && newCmt > 0;
    updateBadge('news', cmtCount, hasNewComments);
    if (hasNewComments) {
        toast(`💬 Новых комментариев на модерации: ${newCmt}`, 'ok');
    }
    inboxState.commentsCount = cmtCount;

    // Сообщения от пользователей сайта — отдельное оповещение.
    let allMessages = [];
    let msgCount = inboxState.messagesCount;
    try {
        const messages = await api('/admin/api/contacts').catch(() => null);
        if (Array.isArray(messages)) {
            allMessages = messages;
            msgCount = messages.filter((m) => !isMessageRead(m)).length;
        }
    } catch (e) {
        /* silent */
    }

    // Бейдж показываем при любом числе непрочитанных (не только при приросте).
    const newMsg = msgCount - inboxState.messagesCount;
    const hasNewMessages = !inboxState.firstPoll && newMsg > 0;
    updateBadge('contacts', msgCount, hasNewMessages || msgCount > 0);
    if (hasNewMessages) {
        const latest = allMessages[0];
        const who = latest ? ` от ${latest.name || latest.email || 'пользователя'}` : '';
        toast(`📬 Новое сообщение${who}`, 'ok');
        // Дублируем в заголовке вкладки, чтобы не пропустить.
        updateTitle();
    }
    inboxState.messagesCount = msgCount;

    inboxState.firstPoll = false;
    updateTitle();
}

function startInboxPolling() {
    stopInboxPolling();
    inboxState.firstPoll = true;
    pollInbox();
    inboxTimer = setInterval(pollInbox, INBOX_INTERVAL_MS);
}

function stopInboxPolling() {
    if (inboxTimer) {
        clearInterval(inboxTimer);
        inboxTimer = null;
    }
    inboxState.firstPoll = true;
}

/**
 * Цветная шкала точности направления: 0–100%.
 * Заливка позиции + цвет по уровню + подпись.
 */
// Отображение подсистем: ТОЛЬКО название, без технических деталей.
// Внутренние ключи (base_words, learned_words, согласовано, верно/ошибок)
// наружу не выводим — они не нужны в карточках и таблицах.
function formatSubsystemExtra(_m) {
    return '—';
}

/**
 * ЕДИНАЯ расцветка процентов ТОЧНОСТИ во всех таблицах:
 *   < 50%  → красный
 *   50–55% → жёлтый
 *   > 55%  → зелёный
 * Значение — в процентах (0..100) или доля (0..1), если isFraction.
 */
function accuracyColor(pct) {
    const v = Number(pct);
    if (!Number.isFinite(v)) return '#94a3b8';
    if (v < 50) return '#f87171';   // красный
    if (v <= 55) return '#fbbf24';  // жёлтый
    return '#34d399';                // зелёный
}

function hitScale(value) {
    if (value === null || value === undefined) return '<span class="muted">—</span>';
    const v = Math.max(0, Math.min(100, Number(value)));
    const color = accuracyColor(v);
    const label = v.toFixed(1) + '%';
    return `<div style="display:flex;align-items:center;gap:8px;">
        <div style="position:relative;flex:1;height:18px;border-radius:9px;
                    background:linear-gradient(90deg,#7f1d1d 0%,#b45309 35%,#a3a30a 50%,#22c55e 100%);
                    opacity:.28;overflow:hidden;">
            <div style="position:absolute;top:0;bottom:0;left:0;width:${v}%;
                        background:${color};border-radius:9px;opacity:.95;"></div>
        </div>
        <span style="min-width:52px;text-align:right;font-weight:700;color:${color};
                     font-variant-numeric:tabular-nums;">${label}</span>
    </div>`;
}

function updateBadge(section, count, isNew = false) {
    const nav = document.querySelector(`.sidebar a[data-section="${section}"]`);
    if (!nav) return;
    let badge = nav.querySelector('.count-badge');
    if (count <= 0) {
        badge?.remove();
        nav.classList.remove('has-new');
        return;
    }
    if (!badge) {
        badge = document.createElement('span');
        badge.className = 'count-badge';
        nav.appendChild(badge);
    }
    badge.textContent = String(count);
    badge.classList.toggle('has-new', isNew);
    if (isNew) nav.classList.add('has-new');
}

function markCommentsSeen() {
    const nav = document.querySelector('.sidebar a[data-section="news"]');
    nav?.classList.remove('has-new');
    nav?.querySelector('.count-badge')?.classList.remove('has-new');
}

function updateTitle() {
    const total = inboxState.commentsCount + inboxState.messagesCount;
    document.title = total > 0 ? `(${total}) ${BASE_TITLE}` : BASE_TITLE;
}

// ═══════════════════════════════════════════════════════════════════════
// ACCOUNT — credentials rotation
// ═══════════════════════════════════════════════════════════════════════

const ACCOUNT_ERRORS = {
    invalid_current_password: 'Неверный текущий пароль',
    password_mismatch: 'Пароли не совпадают',
    password_too_short: 'Минимум 12 символов',
    password_too_long: 'Максимум 256 символов',
    password_blank: 'Пароль не может быть пустым',
    password_too_weak: 'Пароль слишком простой — используйте менее очевидный',
    password_unchanged: 'Новый пароль совпадает с текущим',
    invalid_username_length: 'Логин: от 3 до 64 символов',
    invalid_username_chars: 'Логин: только латиница, цифры, _ - .',
    username_unchanged: 'Новый логин совпадает с текущим',
};

function accountError(code) {
    return ACCOUNT_ERRORS[code] || `Ошибка: ${code}`;
}

async function loadAccount() {
    try {
        const data = await api('/admin/api/account');
        // НЕ показываем настоящий логин — только должность (безопасность)
        const u = $('accountUsername');
        if (u) u.textContent = data.display_title || 'Администратор';
        const rl = $('accountRole');
        if (rl) rl.textContent = data.role || '—';
        const t = $('accountUpdated');
        if (t) t.textContent = data.updated_at ? formatTime(data.updated_at) : '—';
        const hint = $('passwordMinHint');
        if (hint && data.password_min_len) {
            hint.textContent = `(мин. ${data.password_min_len} символов)`;
        }
    } catch (e) {
        if (e.status === 401) return;
        toast(accountError(e.message), 'error');
    }
}

function forceReauth(message) {
    toast(message, 'ok');
    setTimeout(() => {
        isAuthenticated = false;
        stopPolling();
        stopInboxPolling();
        stopLogsSSE();
        showLogin();
    }, 1_200);
}

async function submitPasswordChange(form) {
    const payload = {
        current_password: form.elements.current_password.value,
        new_password: form.elements.new_password.value,
        confirm_password: form.elements.confirm_password.value,
    };

    if (payload.new_password !== payload.confirm_password) {
        toast(ACCOUNT_ERRORS.password_mismatch, 'error');
        return;
    }

    const btn = form.querySelector('button[type="submit"]');
    if (btn) btn.disabled = true;
    try {
        await api('/admin/api/account/password', { method: 'POST', body: payload });
        form.reset();
        forceReauth('Пароль изменён. Войдите заново.');
    } catch (e) {
        if (e.status === 401) return;
        toast(accountError(e.message), 'error');
    } finally {
        if (btn) btn.disabled = false;
    }
}

async function submitUsernameChange(form) {
    const payload = {
        current_password: form.elements.current_password.value,
        new_username: form.elements.new_username.value.trim(),
    };

    const btn = form.querySelector('button[type="submit"]');
    if (btn) btn.disabled = true;
    try {
        await api('/admin/api/account/username', { method: 'POST', body: payload });
        form.reset();
        forceReauth('Логин изменён. Войдите заново.');
    } catch (e) {
        if (e.status === 401) return;
        toast(accountError(e.message), 'error');
    } finally {
        if (btn) btn.disabled = false;
    }
}

// ═══════════════════════════════════════════════════════════════════════
// DASHBOARD
// ═══════════════════════════════════════════════════════════════════════

async function loadDashboard() {
    // Дашборд = ТОЛЬКО диаграммы и карточки.
    // Период мониторинга выбирается в шапке (24ч / 7д / 30д / 90д / год).
    await Promise.all([
        loadOverview(),
        loadMainChart(),
    ]);
}


async function loadOverview() {
    const setValue = (id, value, fmt, isError) => {
        const el = $(id);
        if (!el) return;
        el.textContent = fmt ? fmt(value) : value;
        el.classList.toggle('is-error', Boolean(isError));
    };

    try {
        const data = await api(`/admin/api/bi/overview?range=${encodeURIComponent(currentRange)}`);
        setValue('ovOnline', data.online_now, formatNumber, false);
        setValue('ovViews', data.views, formatNumber, false);
        setValue('ovVisitors', data.unique_visitors, formatNumber, false);
        setValue('ovTokens', data.tokens_total, formatNumber, false);
        setValue('ovConversion', data.conversion_pct, (v) => `${v}%`, false);
        setValue('ovAttacks', data.security_events_attack, formatNumber, false);
        setValue('ovBlocked', data.blocked_ips, formatNumber, false);

        // В режиме GRETA события посещений/скачиваний/атак не собираются.
        // Если метрик нет — показываем заглушку, а не вводящие в заблуждение нули.
        const hasTraffic = (Number(data.views) || 0) + (Number(data.unique_visitors) || 0)
            + (Number(data.downloads) || 0) + (Number(data.security_events_attack) || 0)
            + (Number(data.blocked_ips) || 0);
        if (!hasTraffic) {
            ['ovViews', 'ovVisitors', 'ovTokens', 'ovAttacks', 'ovBlocked']
                .forEach((id) => setValue(id, '—', null, false));
            setValue('ovConversion', 'нет данных', null, false);
        }
    } catch (e) {
        if (e.status === 401) return;
        const msg = e.status ? `HTTP ${e.status}` : 'нет связи';
        ['ovOnline', 'ovViews', 'ovVisitors', 'ovTokens', 'ovConversion', 'ovAttacks', 'ovBlocked']
            .forEach((id) => setValue(id, msg, null, true));
        throw e;
    }

    // Трафик: среднее время, устройства, источники, страницы, контакты, актив.
    try {
        const traffic = await api(`/admin/api/analytics/overview?range=${encodeURIComponent(currentRange)}`);
        const avg = Number(traffic.avg_time_secs) || 0;
        const avgMin = Math.floor(avg / 60);
        const avgText = avg ? (avgMin ? `${avgMin} мин ${avg % 60} с` : `${avg} с`) : '—';
        setValue('ovAvgTime', avgText, null, false);

        // Сообщения в контакты
        try {
            const contacts = await api('/admin/api/contacts');
            setValue('ovContacts', formatNumber(Array.isArray(contacts) ? contacts.length : 0), null, false);
        } catch (e) { /* не критично */ }

        // Популярный актив
        const assets = traffic.assets || [];
        if (assets.length) {
            const top = assets.slice().sort((a, b) => (b.count || 0) - (a.count || 0))[0];
            const label = top.name === 'XAUUSDT' ? 'Золото' : (top.name === 'BTCUSDT' ? 'Биткоин' : top.name);
            setValue('ovTopAsset', label, null, false);
        } else {
            setValue('ovTopAsset', '—', null, false);
        }

        const fill = (id, rows, emptyText, extraFn) => {
            const tbody = $(id)?.querySelector('tbody');
            if (!tbody) return;
            const items = (rows || []).filter((r) => r && r.name);
            tbody.innerHTML = items.length
                ? items.map((r) => {
                    const extra = extraFn ? extraFn(r) : '';
                    return `<tr><td>${escapeHtml(r.name)}</td><td class="num">${formatNumber(r.count)}</td>${extra}</tr>`;
                }).join('')
                : `<tr><td colspan="${extraFn ? 3 : 2}" class="empty-state">${emptyText}</td></tr>`;
        };
        fill('ovDevicesTable', traffic.devices, 'Пока нет данных об устройствах');
        fill('ovSourcesTable', traffic.sources, 'Пока нет данных об источниках');
        // Радарная паутинка страниц: посетители/просмотры/время/доля.
        const radarCanvas = $('pagesRadarChart');
        if (radarCanvas && typeof Chart !== 'undefined') {
            if (pagesRadarInstance) { pagesRadarInstance.destroy(); pagesRadarInstance = null; }
            const PAGE_NAMES = {
                '/': 'Главная', '/news': 'Новости', '/digest': 'Дайджест',
                '/contacts': 'Контакты', '/info': 'Информация',
            };
            const known = ['/', '/news', '/digest', '/contacts', '/info'];
            const received = (traffic.pages || []).filter((r) => r && r.name);
            const byName = {};
            received.forEach((r) => { byName[r.name] = r; });
            const items = known.map((k) => byName[k] || {name: k, count: 0, uniques: 0, avg_time: 0});
            const labels = items.map((r) => PAGE_NAMES[r.name] || r.name);
            const maxViews = Math.max(1, ...items.map((r) => Number(r.count) || 0));
            const maxTime = Math.max(1, ...items.map((r) => Number(r.avg_time) || 0));
            pagesRadarInstance = new Chart(radarCanvas.getContext('2d'), {
                type: 'radar',
                data: {
                    labels,
                    datasets: [
                        { label: 'Просмотры', data: items.map((r) => (Number(r.count) || 0) / maxViews * 100),
                          borderColor: '#4a8aff', backgroundColor: 'rgba(74,138,255,0.2)' },
                        { label: 'Ср. время', data: items.map((r) => (Number(r.avg_time) || 0) / maxTime * 100),
                          borderColor: '#34d399', backgroundColor: 'rgba(52,211,153,0.15)' },
                    ],
                },
                options: {
                    responsive: true, maintainAspectRatio: false,
                    plugins: { legend: { labels: { color: '#c0cee8' } } },
                    scales: {
                        r: {
                            beginAtZero: true, max: 100,
                            ticks: { display: false },
                            grid: { color: 'rgba(70,130,255,0.12)' },
                            angleLines: { color: 'rgba(70,130,255,0.12)' },
                            pointLabels: { color: '#8a9ab5', font: { size: 10 } },
                        },
                    },
                },
            });
        }
    } catch (e) {
        if (e.status === 401) return;
        console.warn('traffic metrics failed:', e);
    }
}

async function loadMainChart() {
    const canvas = $('mainChart');
    const box = $('mainChartBox');
    if (!canvas || typeof Chart === 'undefined') return;

    try {
        // Реальные визиты сайта GRETA: ряд по дням/часам из site_events.
        const data = await api(`/admin/api/analytics/overview?range=${encodeURIComponent(currentRange)}`);
        const series = data.visits_series || {};
        // ФИКС v24.103: ось X — ДАТА + ВРЕМЯ (было только "02.12").
        // На диапазоне 1д бакет = 1 час, поэтому показываем «02.12 14:00».
        const bucketSecs = Number(series.bucket_secs || 3600);
        const showTime = bucketSecs < 86400;   // суточные бакеты — время не нужно
        const labels = (series.labels || []).map((ts) => {
            const d = new Date(Number(ts) * 1000);
            const date = d.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit' });
            if (!showTime) return date;
            const time = d.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
            return `${date} ${time}`;
        });
        const views = series.views || [];
        const visitors = series.uniques || [];
        const online = series.online || [];
        const contacts = series.contacts || [];

        if (labels.length === 0) {
            if (mainChartInstance) { mainChartInstance.destroy(); mainChartInstance = null; }
            canvas.getContext('2d')?.clearRect(0, 0, canvas.width, canvas.height);
            setChartEmpty('mainChartBox', 'Пока нет визитов за выбранный период');
            return;
        }

        setChartEmpty('mainChartBox', null);

        if (mainChartInstance) mainChartInstance.destroy();

        mainChartInstance = new Chart(canvas.getContext('2d'), {
            type: 'bar',
            data: {
                labels,
                datasets: [
                    {
                        type: 'bar', label: 'Просмотры', data: views,
                        backgroundColor: 'rgba(127,176,255,.45)', borderRadius: 4,
                    },
                    {
                        type: 'line', label: 'Уникальные', data: visitors,
                        borderColor: '#4a8aff', backgroundColor: 'rgba(74,138,255,.15)',
                        tension: .35, fill: false, pointRadius: 2,
                    },
                    {
                        type: 'line', label: 'Онлайн (день)', data: online,
                        borderColor: '#34d399', backgroundColor: 'rgba(52,211,153,.12)',
                        tension: .35, fill: true, pointRadius: 2,
                    },
                    {
                        type: 'line', label: 'Сообщения', data: contacts,
                        borderColor: '#fbbf24', backgroundColor: 'rgba(251,191,36,.12)',
                        tension: .35, fill: false, pointRadius: 2,
                    },
                ],
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                interaction: { mode: 'index', intersect: false },
                plugins: { legend: { labels: { color: '#c0cee8' } } },
                scales: {
                    x: { ticks: { color: '#8a9ab5' }, grid: { color: 'rgba(70,130,255,.08)' } },
                    y: {
                        beginAtZero: true,
                        ticks: { color: '#8a9ab5', precision: 0 },
                        grid: { color: 'rgba(70,130,255,.08)' },
                    },
                },
            },
        });
    } catch (e) {
        if (e.status === 401) return;
        if (mainChartInstance) { mainChartInstance.destroy(); mainChartInstance = null; }
        setChartEmpty('mainChartBox', `Ошибка загрузки: ${e.message}`);
        throw e;
    }
}

// ═══════════════════════════════════════════════════════════════════════
// DATABASE MONITOR (dashboard)
// ═══════════════════════════════════════════════════════════════════════

function scoreDbHealth(d) {
    // Нормализуем каждую метрику в 0..100. 100 = идеально.
    const clamp = (v, lo = 0, hi = 100) => Math.max(lo, Math.min(hi, Number(v) || 0));

    const latency = Number(d.latency_ms_avg || 0);
    const p95 = Number(d.latency_ms_p95 || 0);
    const hitRate = Number(d.row_cache_hit_rate ?? -1);
    const errors = Number(d.error_count || 0);
    const online = Number(d.online_now ?? d.online ?? 0);

    // Отклик: <5 мс отлично, 5–30 хорошо, 30–200 терпимо, >500 плохо.
    let latencyScore = clamp(100 - latency * 2.5);
    if (p95 > 0) latencyScore = clamp(Math.min(latencyScore, 100 - p95 * 1.5));

    // Ошибки: 0 — 100, каждые N ошибок снижают.
    const errorScore = clamp(100 - errors * 5);

    // Кэш: hit-rate 0..1 → 0..100; если нет данных — нейтрально 70.
    const cacheScore = hitRate >= 0 ? clamp(hitRate * 100) : 70;

    // Нагрузка посетителей (онлайн): жизнь системы; пик не должен караться.
    // До 50 онлайн — максимум, дальше плавно снижается до 60.
    const onlineScore = online <= 0 ? 70 : clamp(100 - Math.max(0, online - 50) * 0.4, 60, 100);

    // Свободное место для записи: нужен disk fields; fallback — по WAL/data.
    let diskScore = 70;
    if (d.disk_capacity_bytes && d.disk_free_bytes) {
        const usedRatio = 1 - (Number(d.disk_free_bytes) / Number(d.disk_capacity_bytes));
        diskScore = clamp(100 - usedRatio * 100);
    } else if (d.wal_size_bytes != null) {
        // Fallback без disk_capacity: оцениваем WAL по абсолютному размеру,
        // а не по отношению к данным (маленькая БД всегда давала бы перекос).
        const walBytes = Number(d.wal_size_bytes || 0);
        if (walBytes > 50 * 1024 * 1024) diskScore = 40;
        else if (walBytes > 10 * 1024 * 1024) diskScore = 70;
        else diskScore = 95;
    }

    // Целостность сегментов: 0 повреждённых — 100.
    const corrupt = Number(d.corrupt_segments || d.corruption_count || 0);
    const integrityScore = clamp(100 - corrupt * 20);

    return {
        latency: latencyScore,
        errors: errorScore,
        cache: cacheScore,
        online: onlineScore,
        disk: diskScore,
        integrity: integrityScore,
    };
}

function renderDbHealthChart(data) {
    const canvas = $('dbHealthChart');
    const verdict = $('dbHealthVerdict');
    if (!canvas || typeof Chart === 'undefined') return;

    const s = scoreDbHealth(data);
    const axes = [
        { key: 'latency',   label: 'Отклик' },
        { key: 'errors',    label: 'Ошибки' },
        { key: 'disk',      label: 'Свободное место' },
        { key: 'integrity', label: 'Целостность' },
        { key: 'cache',     label: 'Кэш' },
        { key: 'online',    label: 'Нагрузка (онлайн)' },
    ];

    if (dbHealthChartInstance) dbHealthChartInstance.destroy();
    dbHealthChartInstance = new Chart(canvas.getContext('2d'), {
        type: 'radar',
        data: {
            labels: axes.map((a) => a.label),
            datasets: [{
                label: 'Здоровье БД',
                data: axes.map((a) => s[a.key]),
                backgroundColor: 'rgba(52, 211, 153, 0.18)',
                borderColor: 'rgba(52, 211, 153, 0.9)',
                borderWidth: 2,
                pointBackgroundColor: '#34d399',
                pointBorderColor: '#0a0e1a',
                pointRadius: 3,
            }],
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            scales: {
                r: {
                    beginAtZero: true,
                    max: 100,
                    ticks: { display: false },
                    grid: { color: 'rgba(70,130,255,.15)' },
                    angleLines: { color: 'rgba(70,130,255,.15)' },
                    pointLabels: { color: '#c0cee8', font: { size: 11 } },
                },
            },
            plugins: {
                legend: { display: false },
                tooltip: {
                    callbacks: {
                        label: (ctx) => `${ctx.raw} / 100`,
                    },
                },
            },
        },
    });

    const values = axes.map((a) => s[a.key]);
    const avg = values.reduce((a, b) => a + b, 0) / values.length;
    const weak = axes.filter((a) => s[a.key] < 60).map((a) => a.label);

    if (verdict) {
        if (weak.length) {
            verdict.innerHTML = `<strong>Требует внимания:</strong> ${escapeHtml(weak.join(', '))}`;
            verdict.className = 'db-health-verdict bad';
        } else if (avg >= 85) {
            verdict.textContent = 'База данных здоровая: форма сбалансирована, проблем не видно.';
            verdict.className = 'db-health-verdict ok';
        } else {
            verdict.textContent = 'База работает штатно; следите за откликом и свободным местом.';
            verdict.className = 'db-health-verdict warn';
        }
    }
}

async function loadDatabaseMonitor() {
    const status = $('dbMonitorStatus');
    if (!status) return;

    let data = null;
    try {
        data = await api('/admin/api/database/stats');
    } catch (e) {
        if (e.status === 401) return;
        // Эндпоинт ещё не реализован на backend — показываем понятное
        // описание и не ломаем остальной дашборд.
        status.textContent = 'Метрики БД недоступны: нужен GET /admin/api/database/stats. '
            + `Причина: ${e.message || 'нет данных'}`;
        status.className = 'error-state';
        return;
    }

    if (!data || typeof data !== 'object') {
        status.textContent = 'Метрики БД: некорректный ответ сервера';
        status.className = 'error-state';
        return;
    }

    const num = (v) => (Number(v) || 0);

    const set = (id, value) => {
        const el = $(id);
        if (el) el.textContent = value;
    };

    const fmtBytes = (v) => formatBytes(v);
    const fmtNum = (v) => formatNumber(v);
    const fmtMs = (v) => `${num(v).toFixed(num(v) < 10 ? 1 : 0)} мс`;
    const fmtOps = (v) => `${formatNumber(v)}/с`;
    const fmtSec = (v) => formatUptime(v);

    set('dbSize', fmtBytes(data.data_size_bytes));
    set('dbWal', fmtBytes(data.wal_size_bytes));
    set('dbSnapshot', fmtBytes(data.snapshot_size_bytes));
    set('dbTables', fmtNum(data.table_count));
    set('dbOps', fmtOps(data.queries_per_sec));
    set('dbRead', fmtOps(data.reads_per_sec));
    set('dbWrite', fmtOps(data.writes_per_sec));
    set('dbLatency', fmtMs(data.latency_ms_avg));
    set('dbP95', fmtMs(data.latency_ms_p95));
    set('dbErrors', fmtNum(data.error_count));
    set('dbUptime', fmtSec(data.uptime_secs));
    set('dbTotalRows', fmtNum(data.total_rows));
    set('dbFiles', fmtBytes(data.dir_size_bytes ?? data.file_size_bytes ?? data.data_size_bytes ?? 0));
    // Подсказка: что входит в «Файлы БД»
    const filesBox = $('dbFiles')?.closest('.db-kpi');
    if (filesBox) {
        const bk = data.backup_size_bytes || 0;
        filesBox.title = 'Весь каталог данных ЛАВИНЫ БЕЗ бэкапов:\n'
            + 'table_*.pages (данные) + snapshot.bin + wal.log\n'
            + (bk > 0 ? `Бэкапы (отдельно): ${fmtBytes(bk)}` : '');
    }
    const dataBox = $('dbDataSize')?.closest('.db-kpi');
    if (dataBox) {
        dataBox.title = 'Только файлы table_*.pages (рабочие данные).\n'
            + 'Растут при записи, не уменьшаются при DELETE (append-only).\n'
            + 'Для сброса — кнопка «💣 Все таблицы».';
    }
    set('dbCacheUsed', `${fmtBytes(data.row_cache_current_bytes ?? 0)} / ${fmtBytes(data.row_cache_bytes ?? 0)}`);
    set('dbCacheHit', data.row_cache_hit_rate != null ? `${(Number(data.row_cache_hit_rate) * 100).toFixed(1)}%` : '—');

    // ── Статусная подсветка карточек (норма/предупреждение/авария) ──
    const markCard = (id, state) => {
        const el = $(id)?.closest('.db-kpi');
        if (!el) return;
        el.classList.remove('warn', 'bad');
        if (state === 'bad') el.classList.add('bad');
        else if (state === 'warn') el.classList.add('warn');
    };
    // Отклик: >30 мс — предупреждение, >200 мс — авария.
    const lat = num(data.latency_ms_avg);
    const p95 = num(data.latency_ms_p95);
    if (lat > 200 || p95 > 300) markCard('dbLatency', 'bad');
    else if (lat > 30 || p95 > 50) markCard('dbLatency', 'warn');
    if (p95 > 300) markCard('dbP95', 'bad');
    else if (p95 > 50) markCard('dbP95', 'warn');
    // Ошибки: >0 — предупреждение, >=5 — авария.
    const errs = num(data.error_count);
    if (errs >= 5) markCard('dbErrors', 'bad');
    else if (errs > 0) markCard('dbErrors', 'warn');
    // Кэш hit-rate: <60% — предупреждение, <30% — авария.
    const hit = Number(data.row_cache_hit_rate);
    if (hit >= 0) {
        if (hit < 0.3) markCard('dbCacheHit', 'bad');
        else if (hit < 0.6) markCard('dbCacheHit', 'warn');
    }
    // Занятость кэша: >90% — предупреждение, >97% — авария.
    const cacheCur = num(data.row_cache_current_bytes);
    const cacheMax = num(data.row_cache_bytes);
    if (cacheMax > 0) {
        const ratio = cacheCur / cacheMax;
        if (ratio > 0.97) markCard('dbCacheUsed', 'bad');
        else if (ratio > 0.9) markCard('dbCacheUsed', 'warn');
    }
    // WAL — журнал упреждающей записи, сбрасывается checkpoint'ом.
    // Пороги ПРИВЯЗАНЫ к размеру данных: база проектируется на 20 ГБ,
    // поэтому абсолютные 10/50 МБ давали бы вечное «предупреждение».
    //   ⚠️  warn  = 1% данных, но не меньше 64 МБ
    //   🔴  bad   = 5% данных, но не меньше 256 МБ
    // При 20 ГБ: warn = 200 МБ, bad = 1 ГБ.
    const wal = num(data.wal_size_bytes);
    const dataBytes = Math.max(num(data.data_size_bytes), num(data.file_size_bytes), 1);
    const MB = 1024 * 1024;
    const walWarn = Math.max(64 * MB, dataBytes * 0.01);
    const walBad = Math.max(256 * MB, dataBytes * 0.05);
    if (wal > walBad) markCard('dbWal', 'bad');
    else if (wal > walWarn) markCard('dbWal', 'warn');
    // Подсказка при наведении на карточку WAL
    const walBox = $('dbWal')?.closest('.db-kpi');
    if (walBox) {
        walBox.title = `WAL — журнал упреждающей записи. `
            + `Порог предупреждения: ${formatBytes(walWarn)}, `
            + `аварии: ${formatBytes(walBad)} `
            + `(1% и 5% от размера данных, минимум 64/256 МБ). `
            + `Сбрасывается автоматически при checkpoint.`;
    }

    // Число записей по ключевым таблицам
    const counts = (data.table_rows && typeof data.table_rows === 'object') ? data.table_rows
        : (data.table_counts && typeof data.table_counts === 'object') ? data.table_counts : {};
    const tbody = null; // «Таблицы и записи» удалена (дублировала «Важность разделов»)
    if (false && tbody) {
        // Показываем только таблицы, в которые реально поступают данные.
        // Пустые служебные таблицы (новости, артефакты и т.п.) не вводят в заблуждение.
        const entries = Object.entries(counts).filter(([, count]) => Number(count) > 0);
        if (!entries.length) {
            tbody.innerHTML = '<tr><td colspan="2" class="empty">Данные не поступают: все таблицы пусты</td></tr>';
        } else {
            tbody.innerHTML = entries.map(([table, count]) =>
                `<tr><td><code>${escapeHtml(table)}</code></td><td class="num">${formatNumber(count)}</td></tr>`
            ).join('');
        }
    }

    // Диаграмма здоровья на основе всех метрик
    try {
        renderDbHealthChart(data);
    } catch (e) { /* не ломаем дашборд из-за диаграммы */ }

    // Число строк по таблицам (для приоритетов)
    window.__bkTableRows = (data && data.table_rows) || {};

    // Бэкапы (независимая загрузка, не ломает дашборд при ошибке)
    loadBackups().catch(() => {});

    // Опрос GRETA (ответы кладутся в единую БД LAVINA).
    //
    // ФИКС v24.108: бэкенд отдаёт ВЛОЖЕННУЮ структуру
    //   { total, other_instrument:{yes,no}, subscription_ready:{yes,no}, ... }
    // а JS искал плоские ключи (timeframe_yes, object_yes, pay_yes) —
    // поэтому 6 из 7 карточек показывали «—» и «0.5».
    // Нормализуем оба формата, чтобы карточки читались корректно.
    const surveyRaw = data.survey || {};
    const _nested = (key) => {
        const v = surveyRaw[key];
        if (v && typeof v === 'object') {
            return { yes: Number(v.yes ?? v.да ?? 0) || 0, no: Number(v.no ?? v.нет ?? 0) || 0 };
        }
        return null;
    };
    const _oi = _nested('other_instrument') || _nested('object') || {};
    const _ot = _nested('other_timeframe') || _nested('timeframe') || {};
    const _sr = _nested('subscription_ready') || _nested('pay') || {};
    const survey = {
        total: Number(surveyRaw.total ?? 0),
        timeframe_yes: Number(surveyRaw.timeframe_yes ?? _ot.yes ?? 0),
        timeframe_no: Number(surveyRaw.timeframe_no ?? _ot.no ?? 0),
        object_yes: Number(surveyRaw.object_yes ?? _oi.yes ?? 0),
        object_no: Number(surveyRaw.object_no ?? _oi.no ?? 0),
        pay_yes: Number(surveyRaw.pay_yes ?? _sr.yes ?? 0),
        pay_no: Number(surveyRaw.pay_no ?? _sr.no ?? 0),
    };
    // 0 — это ВАЛИДНОЕ значение («ни один не ответил»), а не «нет данных».
    // «—» показываем только если бэкенд вообще не прислал поле survey.
    const hasSurvey = data.survey != null;
    const sv = (id, v) => {
        const el = $(id);
        if (!el) return;
        el.textContent = hasSurvey ? String(v ?? 0) : '—';
    };
    sv('svTotal', survey.total);
    sv('svTfYes', survey.timeframe_yes);
    sv('svTfNo', survey.timeframe_no);
    sv('svObjYes', survey.object_yes);
    sv('svObjNo', survey.object_no);
    sv('svPayYes', survey.pay_yes);
    sv('svPayNo', survey.pay_no);

    // Статус: здоров / предупреждение
    const healthy = data.healthy !== false;
    status.textContent = healthy
        ? (data.checkpoint_in_progress ? 'БД работает, идет checkpoint…' : 'БД работает нормально')
        : ('Проблемы с БД: ' + (data.issue || 'см. консоль'));
    status.className = healthy ? 'db-status ok' : 'db-status bad';
}

function formatUptime(seconds) {
    const s = Number(seconds);
    if (!Number.isFinite(s) || s < 0) return '—';
    const d = Math.floor(s / 86400);
    const h = Math.floor((s % 86400) / 3600);
    const m = Math.floor((s % 3600) / 60);
    if (d > 0) return `${d}д ${h}ч`;
    if (h > 0) return `${h}ч ${m}м`;
    if (m > 0) return `${m}м ${Math.floor(s % 60)}с`;
    return `${Math.floor(s)}с`;
}

// ═══════════════════════════════════════════════════════════════════════
// BI: ANALYTICS
// ═══════════════════════════════════════════════════════════════════════

async function loadBiAnalytics() {
    await Promise.all([loadSources(), loadDevices(), loadFunnel()]);
}

let analyticsRange = localStorage.getItem('gretaAnalyticsRange') || '30d';
let usageRoseChartInstance = null;
let usageLineChartInstance = null;

// ФИКС v24.31: ЕДИНАЯ палитра подсистем для ВСЕХ диаграмм.
// Цвет привязан к ключу подсистемы (фиксированный порядок), а не к позиции
// в отсортированном списке — поэтому роза и линия всегда совпадают.
// Порядок подсистем — только русские названия.
const SUBSYSTEM_ORDER = [
    'Бустинг', 'Сезонность', 'Статистика', 'Нейросеть остатков',
    'Ансамбль', 'Оркестратор', 'Векторная модель',
    'Теханализ', 'Сентимент', 'Дайджест', 'Пробой', 'Переводчик',
    'Микро-колебания', 'Лексикон',
];
const SUBSYSTEM_PALETTE = [
    // ── МАКСИМАЛЬНО РАЗЛИЧИМЫЕ ЦВЕТА (09.12.2026) ──────────
    // Правило: каждый цвет из РАЗНОГО hue-семейства, НЕ оттенок
    // соседнего. Шаг по hue ≥ 30°. Проверено на дейтеранопию.
    // Порядок = порядок SUBSYSTEM_ORDER (14 подсистем).
    '#4FC3F7',  // голубой      (hue 199)
    '#FF5252',  // красный      (hue 0)
    '#76FF03',  // лайм         (hue 92)
    '#FF9100',  // оранжевый    (hue 34)
    '#D500F9',  // пурпурный    (hue 292)
    '#00E5FF',  // циан         (hue 187)
    '#FFD600',  // жёлтый       (hue 50)
    '#1DE9B6',  // мятный       (hue 166)
    '#FF4081',  // розовый      (hue 340)
    '#651FFF',  // фиолетовый   (hue 262)
    '#AEEA00',  // салатовый    (hue 74)
    '#FF6E40',  // коралл       (hue 15)
    '#18FFFF',  // аква         (hue 184)
    '#F50057',  // малиновый    (hue 339)
];
const SUBSYSTEM_COLORS = (() => {
    const m = {};
    SUBSYSTEM_ORDER.forEach((k, i) => { m[k] = SUBSYSTEM_PALETTE[i % SUBSYSTEM_PALETTE.length]; });
    return m;
})();
function subsystemColor(key) {
    if (SUBSYSTEM_COLORS[key]) return SUBSYSTEM_COLORS[key];
    // неизвестный ключ — детерминированный цвет по хэшу
    let h = 0;
    for (let i = 0; i < (key || '').length; i++) h = (h * 31 + key.charCodeAt(i)) >>> 0;
    return SUBSYSTEM_PALETTE[h % SUBSYSTEM_PALETTE.length];
}

function fmtDuration(sec) {
    const s = Number(sec) || 0;
    if (s < 60) return `${s} с`;
    const m = Math.floor(s / 60);
    const rest = s % 60;
    return `${m} мин ${rest} с`;
}




/**
 * Контроль мобильных приложений.
 *
 * Показывает обратную связь от клиента: версии, устройства,
 * расход токенов, события и отладочный лог (debug-сборки).
 * Данные приходят из /admin/api/apps, куда пишут эндпоинты
 * /api/mobile/app/*.
 */
async function loadAppControl() {
    let data;
    try {
        data = await api(`/admin/api/apps?range=${encodeURIComponent(analyticsRange || '1d')}`);
    } catch (e) {
        console.warn('apps:', e);
        return;
    }
    if (!data || !data.ok) return;

    const set = (id, v) => { const el = $(id); if (el) el.textContent = v; };
    const fmt = (n) => Number(n || 0).toLocaleString('ru-RU');
    const when = (ts) => ts ? new Date(ts * 1000).toLocaleString('ru-RU',
        { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }) : '—';
    const ago = (ts) => {
        if (!ts) return '—';
        const d = Math.max(0, Math.floor(Date.now() / 1000 - ts));
        if (d < 60) return `${d} с назад`;
        if (d < 3600) return `${Math.floor(d / 60)} мин назад`;
        if (d < 86400) return `${Math.floor(d / 3600)} ч назад`;
        return `${Math.floor(d / 86400)} дн назад`;
    };

    const users = data.users || [];
    const usage = data.usage || [];
    const events = data.events || [];
    const debugRows = data.debug || [];
    const devices = data.devices || [];

    // ── KPI ──
    const tokDay = usage.reduce((a, u) => a + (Number(u.tokens) || 0), 0);
    const callsDay = usage.reduce((a, u) => a + (Number(u.calls) || 0), 0);
    const evDay = events.reduce((a, e) => a + (Number(e.count) || 0), 0);
    set('appActiveUsers', fmt(data.active_users ?? 0));
    set('appActiveHint', 'за 10 минут');
    set('appTokensDay', fmt(tokDay));
    set('appTokensHint', callsDay ? `${fmt(callsDay)} вызовов` : 'нет вызовов');
    set('appEventsDay', fmt(evDay));
    set('appEventsHint', events.length ? `${events.length} типов` : 'нет событий');
    const cache = data.cache || {};
    const ch = cache.charts || {};
    const se = cache.sentiment || {};
    set('appCacheRate', `${(Number(ch.hit_rate || 0)).toFixed(1)}%`);
    set('appCacheHint', `попаданий ${fmt(Number(ch.hits || 0) + Number(se.hits || 0))}`);

    // ── Агрегация по ID (объединяем user + devices) ──
    const activeCut = Math.floor(Date.now() / 1000) - 600;
    // индекс устройств по id
    const devById = {};
    devices.forEach(d => {
        // device_id в devices — попробуем guest_number
        devById[d.model] = d;  // model — сейчас это id-строка? на всякий случай
    });

    // ЕДИНАЯ строка на каждое приложение
    const rows = users.map(u => {
        const id = u.guest_number || u.user_id;
        const isOnline = (u.last_seen || 0) >= activeCut;
        const dev = devById[String(id)] || {};
        const sessions = Number(dev.sessions || 0);
        // событий и токенов по этому приложению — пока суммарно (нет per-user в overview)
        const blocked = Number(u.blocked) === 1;
        return { id, u, isOnline, sessions, dev, blocked };
    });

    // ── ГИСТОГРАММА МЕТРИК ──
    const hitRate = Number(ch.hit_rate || 0);
    renderAppMetricsChart(rows, usage, events, tokDay, evDay, hitRate);

    // ── КАНАЛ СВЯЗИ ──
    const push = data.push || {};
    set('appPushOnline', fmt(push.connected));
    set('appPushSubs', fmt(push.subscribers));
    set('appCacheHit', fmt(Number(ch.hits || 0) + Number(se.hits || 0)));
    set('appDebugLines', fmt(debugRows.length));

    // ── ЖУРНАЛ ──
    const logBox = $('appDebugLog');
    const filterEl = $('appLogFilter');
    const renderLog = () => {
        if (!logBox) return;
        const f = (filterEl && filterEl.value) || '';
        let r = debugRows;
        if (f === 'error') r = r.filter(x => x.level === 'error');
        else if (f === 'warn') r = r.filter(x => x.level === 'error' || x.level === 'warn');
        if (!r.length) { logBox.innerHTML = '<div class="muted">Записей нет</div>'; return; }
        const colors = { debug: '#6f8aa6', info: '#38BDF8', warn: '#FBBF24', error: '#F87171' };
        logBox.innerHTML = r.map(x => {
            const t = x.at ? new Date(x.at * 1000).toLocaleTimeString('ru-RU',
                { hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '';
            return `<div style="color:${colors[x.level] || '#8FA6BD'};">
                <span style="color:#5b7085;">${t}</span>
                <b>${escapeHtml(x.level || '')}</b>
                [${escapeHtml(x.tag || '')}] ${escapeHtml(x.message || '')}
            </div>`;
        }).join('');
    };
    renderLog();
    if (filterEl && !filterEl.dataset.bound) {
        filterEl.dataset.bound = '1';
        filterEl.addEventListener('change', renderLog);
    }

    set('appUpdatedAt', 'данные на ' + new Date().toLocaleTimeString('ru-RU',
        { hour: '2-digit', minute: '2-digit', second: '2-digit' }));
}

// ── Вспомогательные для loadAppControl ──
// ── ГИСТОГРАММА МЕТРИК (08.12.2026) ─────────────────────────
function renderAppMetricsChart(rows, usage, events, tokDay, evDay, hitRate) {
    const host = $('appMetricsChart');
    if (!host) return;
    const fmt = (n) => Number(n || 0).toLocaleString('ru-RU');
    const online = rows.filter(r => r.isOnline).length;
    const total = rows.length;
    const calls = usage.reduce((a,u)=>a+(Number(u.calls)||0),0);
    const tokMax = rows.reduce((a,r)=>Math.max(a, Number(r.u.balance)||0), 0);
    const blocked = rows.filter(r => r.blocked).length;
    const withSessions = rows.filter(r => Number(r.sessions||0) > 0).length;
    const sessionsSum = rows.reduce((a,r)=>a+Number(r.sessions||0), 0);
    const newApps = rows.filter(r => {
        const ts = Number((r.u && (r.u.created_at || r.u.createdAt)) || 0);
        return ts && (Date.now()/1000 - ts) < 86400;
    }).length;

    // Дельты (тренд) — сравниваем с предыдущим снимком
    window.__appMetricsPrev = window.__appMetricsPrev || {};
    const prev = window.__appMetricsPrev;
    const delta = (key, v) => {
        const p = prev[key];
        prev[key] = v;
        if (p === undefined || p === null) return '';
        const dv = v - p;
        if (Math.abs(dv) < 1e-9) return '<span style="color:#5f7488;">±0</span>';
        const up = dv > 0;
        return `<span style="color:${up ? '#34D399' : '#F87171'};">${up ? '▲' : '▼'} ${Math.abs(dv) >= 1000 ? fmt(Math.round(Math.abs(dv))) : Math.abs(dv).toFixed(dv % 1 ? 1 : 0)}</span>`;
    };

    // ── МЕТРИКИ (профессиональная визуализация) ───────────────
    // Каждая с: подписью, значением, долей, цветом, пояснением.
    const balanceSum = rows.reduce((a,r)=>a+(Number(r.u.balance)||0),0);
    const metrics = [
        { key:'online',  label:'Онлайн', value:online, max:Math.max(total,1),
          color:'#34D399', hint:'активны последние 10 минут',
          fmt:(v)=>`${fmt(v)} из ${fmt(total)}` },
        { key:'total', label:'Всего приложений', value:total, max:Math.max(total,1),
          color:'#8FA6BD', hint:'в базе',
          fmt:(v)=>fmt(v) },
        { key:'new', label:'Новые за сутки', value:newApps, max:Math.max(newApps,total,1),
          color:'#22D3EE', hint:'установили за 24 часа',
          fmt:(v)=>fmt(v) },
        { key:'balance', label:'Баланс токенов', value:balanceSum, max:Math.max(balanceSum,1),
          color:'#4FC3F7', hint:'суммарно на всех устройствах',
          fmt:(v)=>fmt(v) },
        { key:'tokDay', label:'Токенов израсходовано', value:tokDay, max:Math.max(tokDay,1),
          color:'#FBBF24', hint:'за выбранный период',
          fmt:(v)=>fmt(v) },
        { key:'calls', label:'Вызовов API', value:calls, max:Math.max(calls,1),
          color:'#A78BFA', hint:'за выбранный период',
          fmt:(v)=>fmt(v) },
        { key:'events', label:'Событий', value:evDay, max:Math.max(evDay,1),
          color:'#F472B6', hint:'за выбранный период',
          fmt:(v)=>fmt(v) },
        { key:'sessions', label:'Сессий', value:sessionsSum, max:Math.max(sessionsSum,1),
          color:'#FDE68A', hint:`у ${fmt(withSessions)} приложений`,
          fmt:(v)=>fmt(v) },
        { key:'blocked', label:'Заблокировано', value:blocked, max:Math.max(blocked,total,1),
          color:'#FB7185', hint:'заблокированные устройства',
          fmt:(v)=>`${fmt(v)}` },
        { key:'hitRate', label:'Кэш hit rate', value:hitRate, max:100,
          color:'#38BDF8', hint:'доля попаданий в кэш графиков',
          fmt:(v)=>`${v.toFixed(1)}%` },
        { key:'maxTok', label:'Токенов у лидера', value:tokMax, max:Math.max(tokMax,1),
          color:'#C084FC', hint:'максимальный баланс среди приложений',
          fmt:(v)=>fmt(v) },
        { key:'avgTok', label:'Средний баланс', value: total ? balanceSum/total : 0,
          max:Math.max(tokMax,1),
          color:'#2DD4BF', hint:'на одно приложение',
          fmt:(v)=>fmt(Math.round(v)) },
    ];

    // логарифмическая нормировка для наглядности (малые значения видны)
    const barPct = (v, mx) => {
        if (mx <= 0) return 0;
        // лог-шкала: 1 → 30%, max → 100%
        const lo = Math.log10(1), hi = Math.log10(Math.max(mx, 2));
        const x = Math.log10(Math.max(v, 1));
        return Math.min(100, 30 + 70 * ((x - lo) / Math.max(hi - lo, 1e-9)));
    };

    host.innerHTML = `
        <style>
            .ahist { display:flex; flex-direction:column; gap:8px; }
            .ahist-row { position:relative; display:grid;
                grid-template-columns:150px 1fr 110px; align-items:center;
                gap:10px; }
            .ahist-label { font-size:12px; color:#8fa6bd; text-align:right;
                white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
            .ahist-track { position:relative; height:20px; background:
                linear-gradient(180deg, rgba(10,22,34,.9), rgba(16,30,46,.9));
                border:1px solid #1c3045; border-radius:6px; overflow:hidden; }
            .ahist-grid { position:absolute; inset:0;
                display:flex; pointer-events:none; }
            .ahist-grid span { flex:1; border-left:1px solid rgba(148,163,184,.08); }
            .ahist-fill { position:absolute; left:0; top:0; bottom:0;
                border-radius:5px; opacity:.85;
                box-shadow:0 0 12px rgba(0,0,0,.3);
                animation:ahistIn .6s ease forwards; }
            .ahist-val { font-size:12.5px; color:#e6f1ff; text-align:right;
                font-variant-numeric:tabular-nums; font-weight:600; }
            .ahist-hint { grid-column:2 / 4; font-size:10.5px; color:#5f7488;
                margin-top:-6px; }
            @keyframes ahistIn { from{width:0;} }
        </style>
        <div class="ahist">
            ${metrics.map(m => {
                const pct = m.label==='Кэш hit rate'
                    ? Math.min(100, m.value)      // hit rate уже %
                    : barPct(m.value, m.max);
                const pctStr = pct.toFixed(1);
                const dl = (typeof delta === 'function') ? delta(m.key || m.label, m.value) : '';
                return `<div class="ahist-row">
                    <span class="ahist-label" title="${escapeHtml(m.label)}">${escapeHtml(m.label)}</span>
                    <div class="ahist-track">
                        <div class="ahist-grid"><span></span><span></span><span></span><span></span></div>
                        <div class="ahist-fill" style="width:${pct}%;
                            background:linear-gradient(90deg, ${m.color}55, ${m.color});"></div>
                    </div>
                    <span class="ahist-val">${m.fmt(m.value)} ${dl}</span>
                    <span class="ahist-hint">${escapeHtml(m.hint)} · ${pctStr}%</span>
                </div>`;
            }).join('')}
        </div>`;
}

// ── ПОЛНАЯ КАРТОЧКА ПРИЛОЖЕНИЯ (09.12.2026) ────────────────────
// Заполняет appDetailFull: KPI, расход токенов по подсистемам,
// сессии/устройство, события, журнал отладки.
function renderAppDetailFull(d) {
    const host = $('appDetailFull');
    if (!host) return;
    // локальные помощники (set() в loadAppControl недоступен здесь)

    if (!d || !d.ok) { host.style.display = 'none'; return; }
    host.style.display = 'block';

    const u = d.user || {};
    const g = d.guest || {};
    const w = d.wallet || {};
    const fmt = (n) => Number(n || 0).toLocaleString('ru-RU');
    const when2 = (ts) => ts ? new Date(ts * 1000).toLocaleString('ru-RU',
        { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }) : '—';
    const rel = (ts) => {
        if (!ts) return '—';
        const s = Math.floor(Date.now()/1000) - Number(ts);
        if (s < 60) return `${s} с назад`;
        if (s < 3600) return `${Math.floor(s/60)} мин назад`;
        if (s < 86400) return `${Math.floor(s/3600)} ч назад`;
        return `${Math.floor(s/86400)} дн назад`;
    };

    const id = g.guest_number || u.user_id || '—';
    _set('appDetailId', String(id));

    const lastSeen = Number(g.last_seen_at || u.last_seen || 0);
    const isOnline = lastSeen && (Date.now()/1000 - lastSeen) < 600;
    const statusEl = $('appDetailStatus');
    if (statusEl) {
        statusEl.innerHTML = isOnline
            ? '<span style="color:#34D399;font-weight:700;">● ОНЛАЙН</span>'
            : `<span style="color:#8FA6BD;">○ офлайн · ${rel(lastSeen)}</span>`;
    }

    const sessions = d.sessions || [];
    const usage = d.usage || [];
    const events = d.events || [];
    const dbg = d.debug || [];

    // ── KPI ──
    const kpi = $('appDetailKpi');
    if (kpi) {
        const callSum = usage.reduce((a,x)=>a+(Number(x.calls)||0),0);
        const tokSum = usage.reduce((a,x)=>a+(Number(x.tokens)||0),0);
        const cards = [
            ['Баланс', fmt(w.balance ?? 0), '#34D399', 'токенов'],
            ['Потрачено', fmt(w.total_spent ?? 0), '#FBBF24', 'всего'],
            ['Вызовов', fmt(callSum), '#4FC3F7', 'за всё время'],
            ['Токенов', fmt(tokSum), '#A78BFA', 'за всё время'],
            ['Сессий', fmt(sessions.length), '#22D3EE', 'устройств'],
            ['Создано', when2(g.created_at || u.created_at), '#8FA6BD', rel(g.created_at)],
        ];
        kpi.innerHTML = cards.map(([label, val, col, hint]) => `
            <div style="background:#0a1622;border:1px solid #1c3045;border-radius:8px;padding:8px 10px;">
                <div class="stat-label" style="font-size:9.5px;">${escapeHtml(label)}</div>
                <div style="color:${col};font-size:15px;font-weight:700;font-variant-numeric:tabular-nums;">${escapeHtml(String(val))}</div>
                <div style="color:#5f7488;font-size:10px;">${escapeHtml(hint)}</div>
            </div>`).join('');
    }

    // ── РАСХОД ТОКЕНОВ ПО ПОДСИСТЕМАМ ──
    const usageEl = $('appDetailUsage');
    if (usageEl) {
        const agg = {};
        usage.forEach(x => {
            const k = x.subsystem || x.feature || x.kind || 'прочее';
            if (!agg[k]) agg[k] = { tokens:0, calls:0 };
            agg[k].tokens += Number(x.tokens) || 0;
            agg[k].calls += Number(x.calls) || 0;
        });
        const list = Object.entries(agg).sort((a,b)=>b[1].tokens-a[1].tokens);
        if (!list.length) {
            usageEl.innerHTML = '<div class="muted" style="font-size:12px;">Расхода пока нет</div>';
        } else {
            const mx = Math.max(...list.map(([,v])=>v.tokens), 1);
            usageEl.innerHTML = list.slice(0,10).map(([k,v]) => {
                const pct = Math.max(2, (v.tokens / mx) * 100);
                return `<div style="display:grid;grid-template-columns:120px 1fr 70px;gap:8px;align-items:center;margin-bottom:6px;">
                    <span style="font-size:11.5px;color:#8fa6bd;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${escapeHtml(k)}</span>
                    <div style="height:14px;background:#0a1622;border-radius:4px;overflow:hidden;">
                        <div style="width:${pct}%;height:100%;background:linear-gradient(90deg,#4FC3F755,#4FC3F7);"></div>
                    </div>
                    <span style="font-size:11.5px;color:#e6f1ff;text-align:right;font-variant-numeric:tabular-nums;">${fmt(v.tokens)}</span>
                </div>`;
            }).join('');
        }
    }

    // ── СЕССИИ / УСТРОЙСТВО ──
    const sesEl = $('appDetailSessions');
    if (sesEl) {
        const rows = [];
        rows.push(['Устройство', g.device_info || '—']);
        rows.push(['Последняя активность', `${when2(lastSeen)} (${rel(lastSeen)})`]);
        rows.push(['Создано', when2(g.created_at || u.created_at)]);
        if (u.email) rows.push(['Email', u.email]);
        if (u.display_name) rows.push(['Имя', u.display_name]);
        rows.push(['Блокировка', Number(u.blocked) === 1
            ? '<span style="color:#F87171;">заблокировано</span>'
            : '<span style="color:#34D399;">нет</span>']);
        rows.push(['Аккаунт', u.user_id ? `#${u.user_id}` : 'гостевой']);
        let html = rows.map(([k,v]) =>
            `<div style="display:flex;justify-content:space-between;gap:10px;font-size:12px;padding:3px 0;border-bottom:1px solid #16283a;">
                <span style="color:#5f7488;">${escapeHtml(k)}</span>
                <span style="color:#e6f1ff;text-align:right;">${v && String(v).startsWith('<span') ? v : escapeHtml(String(v))}</span>
             </div>`).join('');
        if (sessions.length) {
            html += `<div style="margin-top:8px;font-size:11px;color:#5f7488;">Сессий: ${sessions.length}</div>`;
        }
        sesEl.innerHTML = html;
    }

    // ── СОБЫТИЯ ──
    const evEl = $('appDetailEvents');
    if (evEl) {
        if (!events.length) {
            evEl.innerHTML = '<div class="muted" style="font-size:12px;">Событий нет</div>';
        } else {
            const top = events.slice(0, 12);
            const cnt = {};
            top.forEach(e => {
                const k = e.kind || e.event_type || e.name || 'событие';
                cnt[k] = (cnt[k] || 0) + 1;
            });
            evEl.innerHTML = Object.entries(cnt)
                .sort((a,b)=>b[1]-a[1])
                .map(([k,v]) => `<div style="display:flex;justify-content:space-between;font-size:12px;padding:3px 0;border-bottom:1px solid #16283a;">
                    <span style="color:#8fa6bd;">${escapeHtml(k)}</span>
                    <span style="color:#4FC3F7;font-weight:600;">${fmt(v)}</span>
                </div>`).join('') +
                `<div style="margin-top:6px;font-size:10.5px;color:#5f7488;">всего событий: ${fmt(events.length)}</div>`;
        }
    }

    // ── ЖУРНАЛ ОТЛАДКИ ──
    const dbgEl = $('appDetailDebug');
    if (dbgEl) {
        if (!dbg.length) {
            dbgEl.innerHTML = '<div class="muted" style="font-size:12px;">Записей нет</div>';
        } else {
            const colors = { debug:'#6f8aa6', info:'#38BDF8', warn:'#FBBF24', error:'#F87171' };
            dbgEl.innerHTML = dbg.slice(0, 40).map(x => {
                const t = x.at ? new Date(x.at*1000).toLocaleTimeString('ru-RU',
                    { hour:'2-digit', minute:'2-digit', second:'2-digit' }) : '';
                return `<div style="color:${colors[x.level] || '#8FA6BD'};margin-bottom:2px;">
                    <span style="color:#5b7085;">${t}</span>
                    <b>${escapeHtml(x.level || '')}</b>
                    [${escapeHtml(x.tag || '')}] ${escapeHtml(x.message || '')}
                </div>`;
            }).join('');
        }
    }

    // подсказка про поиск
    _set('appSearchHint', isOnline ? 'найдено · онлайн' : 'найдено · офлайн');
}

// ── ПОИСК ПРИЛОЖЕНИЯ ПО ID (08.12.2026) ─────────────────────────
// глобальный помощник установки текста (09.12.2026)
function _set(id, v) { const el = document.getElementById(id); if (el) el.textContent = v; }

async function appSearchById(id) {
    const input = $('appSearchInput');
    // ── #appDetail удалён при перестройке (09.12.2026) ─────────
    // Раньше: const detail = $('appDetail'); if (!detail) return;
    // → ранний выход, поиск не работал. Теперь опционально.
    const detail = $('appDetail');
    const full = $('appDetailFull');
    const qid = (id !== undefined && id !== null && id !== '')
        ? String(id)
        : (input ? input.value.trim() : '');
    if (!qid) {
        if (full) full.style.display = 'none';
        _set('appSearchHint', 'введите ID приложения');
        return;
    }
    if (input) input.value = qid;
    _set('appSearchHint', 'поиск…');
    if (detail) detail.innerHTML = '<div class="muted">Поиск…</div>';
    try {
        const d = await api(`/admin/api/apps?id=${encodeURIComponent(qid)}`);
        if (!d || !d.ok) {
            if (detail) detail.innerHTML = '<div style="color:#F87171;">Приложение не найдено</div>';
            if (full) full.style.display = 'none';
            _set('appSearchHint', 'не найдено');
            return;
        }
        // ── ПОЛНАЯ КАРТОЧКА (09.12.2026) ─────────────────
        renderAppDetailFull(d);
        // префилл «Начислить токены»
        const topId = $('appTopupId');
        if (topId && !topId.value) topId.value = String((d.guest || {}).guest_number || qid);

        // (старая компактная карточка удалена — её заменил renderAppDetailFull)
    } catch (e) {
        if (detail) detail.innerHTML = `<div style="color:#F87171;">Ошибка: ${escapeHtml(String(e))}</div>`;
        _set('appSearchHint', 'ошибка запроса');
    }
}

// ── НАЧИСЛЕНИЕ ТОКЕНОВ (08.12.2026) ─────────────────────────────
async function appTopup() {
    const idEl = $('appTopupId');
    const tokEl = $('appTopupTokens');
    const noteEl = $('appTopupNote');
    const resEl = $('appTopupResult');
    const id = idEl ? idEl.value.trim() : '';
    const tokens = tokEl ? tokEl.value.trim() : '';
    if (!id || !tokens) {
        if (resEl) resEl.innerHTML = '<span style="color:#F87171;">Укажите ID и кол-во токенов</span>';
        return;
    }
    try {
        const r = await api('/admin/api/apps/topup', {
            method: 'POST',
            body: JSON.stringify({ id: Number(id), tokens: Number(tokens),
                                   note: noteEl ? noteEl.value.trim() : '' }),
        });
        if (r && r.ok) {
            if (resEl) resEl.innerHTML = `<span style="color:#34D399;">Начислено ${Number(r.tokens_added).toLocaleString('ru-RU')} токенов · баланс ${Number(r.balance_after).toLocaleString('ru-RU')}</span>`;
            loadAppControl();
        } else {
            if (resEl) resEl.innerHTML = `<span style="color:#F87171;">${escapeHtml((r && r.error) || 'Ошибка')}</span>`;
        }
    } catch (e) {
        if (resEl) resEl.innerHTML = `<span style="color:#F87171;">Ошибка: ${escapeHtml(String(e))}</span>`;
    }
}

// Привязка кнопок (один раз)
function bindAppControlButtons() {
    const btn = $('appSearchBtn');
    if (btn && !btn.dataset.bound) { btn.dataset.bound = '1'; btn.addEventListener('click', () => appSearchById()); }
    const clr = $('appSearchClear');
    if (clr && !clr.dataset.bound) {
        clr.dataset.bound = '1';
        clr.addEventListener('click', () => {
            const inp = $('appSearchInput'); if (inp) inp.value = '';
            const det = $('appDetail'); if (det) det.innerHTML = '';
        });
    }
    const top = $('appTopupBtn');
    if (top && !top.dataset.bound) { top.dataset.bound = '1'; top.addEventListener('click', appTopup); }
    const inp = $('appSearchInput');
    if (inp && !inp.dataset.bound) {
        inp.dataset.bound = '1';
        inp.addEventListener('keydown', (e) => { if (e.key === 'Enter') appSearchById(); });
    }
}

async function loadModelShapes() {
    // Геометрические фигуры эффективности моделей (мини-радары).
    try {
        const shapeData = await api(`/admin/api/analytics/models?range=${encodeURIComponent(analyticsRange)}`);
        // ФИКС v24.34: АРЕНА — король и рейтинги по активам.
        const arenaRows = (shapeData && shapeData.arena) || [];
        const arenaByModel = {};      // model -> {rank, is_king, penalized, accuracy}
        const kingsBySymbol = {};     // symbol -> display
        arenaRows.forEach((a) => {
            const key = a.model;
            if (!arenaByModel[key] || (a.rank || 0) > (arenaByModel[key].rank || 0)) {
                arenaByModel[key] = a;
            }
            if (a.is_king) kingsBySymbol[a.symbol] = a.display || a.model;
        });
        // ФИКС v24.33: карта качества включает и вспомогательные подсистемы
        // (сентимент, переводчик, дайджест, выход из флэта) — они приходят
        // отдельным массивом subsystems со своими метриками.
        const baseModels = ((shapeData && shapeData.models) || []);
        // ФИКС v24.37: карточки подсистем АГРЕГИРУЮТСЯ по всем активам —
        // одна карточка на подсистему. Раздельные данные по активам есть
        // в таблице, плодить карточки на каждый актив не нужно.
        const rawSubs = (shapeData && shapeData.subsystems) || [];
        const subAgg = {};
        rawSubs.forEach((s) => {
            const key = s.model;
            const rec = subAgg[key] || {
                model: s.model, display: s.display, samples: 0,
                acc_sum: 0, acc_w: 0, arena_rank: 0, extras: [],
            };
            const n = Number(s.samples) || 0;
            rec.samples += n;
            const hr = Number(s.hit_rate) || 0;
            rec.acc_sum += hr * Math.max(1, n);
            rec.acc_w += Math.max(1, n);
            // рейтинг арены — максимум по активам
            arenaRows.forEach((a) => {
                if (a.model === s.model) {
                    rec.arena_rank = Math.max(rec.arena_rank, Number(a.rank) || 0);
                }
            });
            if (s.extra && rec.extras.indexOf(s.extra) === -1) rec.extras.push(s.extra);
            subAgg[key] = rec;
        });
        // ФИКС v24.53: ЕДИНАЯ ГРУППА прогнозных моделей — все делят 100%.
        // Пробой и Сентимент — тоже прогнозные (пробой прогнозирует движение,
        // сентимент — влияние новостей на цену). Дайджест — вспомогательный.
        // ФИКС v25.14: Дайджест больше не исключается из паутинки.
        // Ждём его в карточке 2-го дивизиона: у него есть проверки
        // (20 за неделю) и точность 40%, которые раньше терялись.
        const subModels = Object.values(subAgg)
            .map((r) => ({
                model: r.model,
                display: r.display,
                samples: r.samples,
                hit_rate: r.acc_w > 0 ? (r.acc_sum / r.acc_w) : 0,
                mae: 0, rmse: 0, tokens: 0,
                weight: 0, status: 'subsystem',
                extra: r.extras[0] || '',
                arena_rank: r.arena_rank,
            }));
        const shapeModels = baseModels.concat(subModels);

        // ── ДВЕ ГРУППЫ: отдельные кворумы ───────────────────────────
        // Группа 1 — модели с весами (их прогнозы проверяются по MAE/RMSE).
        // Группа 2 — подсистемы, генерирующие данные для своих прогнозов.
        // Сравнивать их между собой нечестно — задачи разные.
        // API уже отдаёт РУССКИЕ названия моделей (английские ключи не
        // покидают сервер). Поэтому группируем по названию.
        // Группа 1 — модели с весами: их прогнозы проверяются по MAE/RMSE.
        const G1_NAMES = ['Ансамбль', 'Бустинг', 'Сезонность', 'Статистика',
                          'Нейросеть остатков', 'Оркестратор'];
        const _nameOf = (m) => String(m.display || m.model || m.name || m.key || '').trim();
        shapeModels.forEach((m) => { m._inG1 = G1_NAMES.includes(_nameOf(m)); });

        // ДОЛЯ ЭФФЕКТИВНОСТИ: нормируем 100% ВНУТРИ КАЖДОЙ ГРУППЫ.
        (() => {
            for (const inG1 of [true, false]) {
                const grp = shapeModels.filter((m) => m._inG1 === inG1);
                if (!grp.length) continue;
                const refTokens = Math.max(1, ...grp.map((m) => Number(m.tokens) || 0));
                const qs = grp.map((m) => {
                    const hit = Math.min(1, Math.max(0, (Number(m.hit_rate) || 0) / 100));
                    const mae = Number(m.mae) || 0;
                    const samples = Number(m.samples) || 0;
                    const tokens = Number(m.tokens) || 0;
                    const axR = mae > 0 ? Math.max(0, 1 - Math.log10(mae * 10000 + 1) / 4) : 0.5;
                    const axE = Math.min(1, samples / 300);
                    const axA = Math.min(1, tokens / refTokens);
                    return 0.50 * hit + 0.25 * axR + 0.15 * axE + 0.10 * axA;
                });
                const total = qs.reduce((a, b) => a + b, 0) || 1;
                grp.forEach((m, i) => {
                    m.eff_share = (qs[i] / total) * 100;
                    m.quality = qs[i];
                });
                grp.sort((a, b) => (b.eff_share || 0) - (a.eff_share || 0));
                // король — лучший В СВОЕЙ ГРУППЕ
                grp.forEach((m, i) => { m.is_eff_king = i === 0 && (m.samples || 0) > 0; });
            }
        })();
        // порядок: группа 1, затем группа 2
        shapeModels.sort((a, b) => (a._inG1 === b._inG1)
            ? ((b.eff_share || 0) - (a.eff_share || 0))
            : (a._inG1 ? -1 : 1));
        const host = $('modelShapes');
        // ФИКС v24.54: дайджест убран из карточек — его метрики только в таблице.
        const allCards = shapeModels;
        if (host) {
            if (!allCards.length) {
                host.innerHTML = '<div class="empty-state">Нет данных о моделях</div>';
            } else {
                // Группы уже отсортированы выше (_inG1), кворум — внутри группы.
                const target = Number(shapeData.experience_target) || 200;
                // ФИКС v24.27: паутинка из 5 осей с учётом КОНКУРЕНЦИИ:
                // точность, опыт, вес в конкуренции, надёжность (инверсия MAE), активность.
                const maxW = Math.max(0.01, ...shapeModels.map((m) => Number(m.weight) || 0));
                // ДВЕ ГРУППЫ = ДВЕ СЕТКИ, без заголовков и разделителей.
                // Внутри каждой — свой кворум (считается выше).
                const _renderCard = (m, mi) => {
                    const samples = Number(m.samples) || 0;
                    const tokens = Number(m.tokens) || 0;
                    const mae = Number(m.mae) || 0;
                    const hit = Number(m.hit_rate) || 0;
                    const weight = Number(m.weight) || 0;
                    const status = m.status || 'normal';
                    const checksN = Number(m.checks) || 0;
                    // Опыт считаем по ПРОВЕРКАМ (у подсистем samples часто 0)
                    const exp = Math.min(1, (checksN > 0 ? checksN : samples) / Math.max(1, target));
                    // Цвет: серый только если НЕТ вообще никаких данных.
                    // Раньше ориентировался на samples===0 — у дайджеста,
                    // пробоя и сентимента samples всегда 0 (это объём
                    // опыта, а не проверки), и карточка была серой.
                    const _hasData = hit > 0 || samples > 0 || checksN > 0 || tokens > 0;
                    let color = !_hasData ? '#64748b' : accuracyColor(hit);
                    if (status === 'leader') color = '#22d3ee';

                    // ── 5 ОСЕЙ ─────────────────────────────────────────
                    const axisT = Math.min(1, Math.max(0, hit / 100));           // Т точность
                    // axisE объявлен через let: ниже, в ветке subsystem,
                    // он пересчитывается по числу проверок. С const
                    // возникал TypeError «Assignment to constant variable»,
                    // который валил весь loadModelShapes() — карта здоровья
                    // оставалась пустой, хотя данные были.
                    let axisE = Math.min(1, Math.max(0, exp));                   // О опыт
                    let axisW, axisM, axisV;
                    if (status === 'subsystem') {
                        // ФИКС v25.17: у контекстных подсистем (дайджест,
                        // пробой, сентимент, микро-колебания, лексикон)
                        // samples в subsystem_metrics — это ОБЪЁМ ОПЫТА
                        // (размер словаря, число обновлений), а не число
                        // проверок. Чаще всего он 0, из-за чего оси О и А
                        // схлопывались в 0 и паутинка вырождалась в точку.
                        // Берём реальные ЧИСЛА ПРОВЕРОК (m.checks) и
                        // токены — они всегда есть.
                        const checks = Number(m.checks) || 0;
                        const expN = checks > 0 ? checks : samples;
                        // Ось опыта — ЛОГАРИФМИЧЕСКАЯ, как в «Карте
                        // здоровья» сайта (log10(n)/log10(5000)).
                        // Линейная expN/target давала 0.01 у дайджеста
                        // (42 проверки / 200) — фигура вырождалась.
                        const _exp = expN > 0
                            ? Math.min(1, Math.log10(expN + 1) / Math.log10(5000))
                            : 0;
                        // В — вес в группе: у подсистем рейтинга арены нет,
                        // поэтому используем точность как относительную силу.
                        axisW = Math.min(1, Math.max(0, Number(m.arena_rank) || 0)) || axisT;
                        axisE = _exp;                                       // О опыт
                        axisM = axisT;                                      // Н надёжность
                        // А активность — по расходу токенов
                        axisV = Math.min(1, Math.log10(tokens + 1) / Math.log10(50000));
                    } else {
                        axisW = Math.min(1, Math.max(0, weight / maxW));              // В вес в конкуренции
                        axisM = mae > 0 ? Math.max(0, 1 - Math.log10(mae * 10000 + 1) / 4) : 0.5;
                        axisV = Math.min(1, Math.log10(tokens + 1) / Math.log10(20000));
                    }
                    const baseAxes = [axisT, axisE, axisW, axisM, axisV];

                    // ── ГЕОМЕТРИЯ ──────────────────────────────────────
                    const N = 5, R = 42, C = 50, TURN = -Math.PI / 2;
                    const axisLabels = ['Т', 'О', 'В', 'Н', 'А'];

                    // рандомный seed на модель (стабилен в пределах загрузки)
                    const seed = (mi + 1) * 7919;
                    let _sd = seed;
                    const rnd = () => { _sd = (_sd * 9301 + 49297) % 233280; return _sd / 233280; };
                    const ph = [], frq = [], amp = [];
                    for (let k = 0; k < N; k++) {
                        ph.push(rnd() * Math.PI * 2);
                        frq.push(1.7 + rnd() * 2.6);
                        amp.push(0.55 + rnd() * 0.40);
                    }

                    // Путь пятиугольника: roundness 0 = острые углы, 1 = капли
                    function polyPath(rs, roundness) {
                        const verts = [];
                        for (let k = 0; k < N; k++) {
                            const a = TURN + k * Math.PI * 2 / N;
                            verts.push([C + rs[k] * Math.cos(a), C + rs[k] * Math.sin(a)]);
                        }
                        if (roundness <= 0.01) {
                            let d0 = `M${verts[0][0].toFixed(2)},${verts[0][1].toFixed(2)}`;
                            for (let k = 1; k < N; k++) {
                                d0 += `L${verts[k][0].toFixed(2)},${verts[k][1].toFixed(2)}`;
                            }
                            return d0 + 'Z';
                        }
                        let d = '';
                        for (let k = 0; k < N; k++) {
                            const pPrev = verts[(k - 1 + N) % N], pCur = verts[k], pNext = verts[(k + 1) % N];
                            const v1 = [pPrev[0] - pCur[0], pPrev[1] - pCur[1]];
                            const v2 = [pNext[0] - pCur[0], pNext[1] - pCur[1]];
                            const l1 = Math.hypot(v1[0], v1[1]) || 1e-6;
                            const l2 = Math.hypot(v2[0], v2[1]) || 1e-6;
                            const f = 0.42 * roundness * Math.min(l1, l2) / Math.max(l1, l2);
                            const a1 = [pCur[0] + v1[0] * f, pCur[1] + v1[1] * f];
                            const a2 = [pCur[0] + v2[0] * f, pCur[1] + v2[1] * f];
                            d += (k === 0 ? `M${a1[0].toFixed(2)},${a1[1].toFixed(2)}`
                                          : `L${a1[0].toFixed(2)},${a1[1].toFixed(2)}`);
                            d += `Q${pCur[0].toFixed(2)},${pCur[1].toFixed(2)} ${a2[0].toFixed(2)},${a2[1].toFixed(2)}`;
                        }
                        return d + 'Z';
                    }

                    // Хаотические радиусы (нецелые частоты — без возврата)
                    function chaosR(phase) {
                        const out = [];
                        for (let k = 0; k < N; k++) {
                            const p1 = Math.sin(phase * 2 * Math.PI * (2.37 + frq[k]) + ph[k]);
                            const p2 = Math.sin(phase * 2 * Math.PI * (5.19 + frq[k] * 1.7) + ph[k] * 2.1);
                            const p3 = Math.sin(phase * 2 * Math.PI * (8.71 + frq[k] * 2.3) + ph[(k + 1) % N]);
                            const beat = 1 + amp[k] * (0.50 * p1 + 0.32 * p2 + 0.18 * p3);
                            out.push(R * Math.max(0.06, baseAxes[k]) * Math.max(0.12, Math.min(2.6, beat)));
                        }
                        return out;
                    }

                    // ЦИКЛ: статика 5с → распад → пик → сборка → статика 5с
                    const CYCLE = 22.0;         // сек (увеличен под паузу 5с)
                    const HOLD = 5.0 / CYCLE;   // 5 сек статики
                    const FIN = HOLD;
                    const PEAK0 = 0.48, PEAK1 = 0.62;
                    const NF = 48;
                    const baseR = baseAxes.map((v) => R * Math.max(0.06, v));
                    const frames = [];
                    for (let i = 0; i < NF; i++) {
                        const c = i / (NF - 1);
                        let mf;
                        if (c <= HOLD) mf = 0;
                        else if (c <= PEAK0) mf = Math.pow((c - HOLD) / (PEAK0 - HOLD), 1.6);
                        else if (c <= PEAK1) mf = 1;
                        else if (c <= 1 - FIN) mf = 1 - Math.pow((c - PEAK1) / ((1 - FIN) - PEAK1), 1.6);
                        else mf = 0;
                        const cr = chaosR(c);
                        const blend = [];
                        for (let k = 0; k < N; k++) blend.push(baseR[k] * (1 - mf) + cr[k] * mf);
                        frames.push(polyPath(blend, mf));
                    }
                    frames.push(frames[0]);
                    const fv = frames.join(';');
                    const dur = (CYCLE * (0.85 + 0.30 * rnd())).toFixed(1);

                    // сетка: 2 кольца
                    let grid = '';
                    [0.5, 1].forEach((g) => {
                        const pts = [];
                        for (let k = 0; k < N; k++) {
                            const a = TURN + k * Math.PI * 2 / N;
                            pts.push(`${(C + R * g * Math.cos(a)).toFixed(1)},${(C + R * g * Math.sin(a)).toFixed(1)}`);
                        }
                        grid += `<polygon points="${pts.join(' ')}" fill="none" stroke="#2f4a5f" stroke-width=".45" opacity="${g < 1 ? '.22' : '.38'}"/>`;
                    });
                    // оси
                    for (let k = 0; k < N; k++) {
                        const a = TURN + k * Math.PI * 2 / N;
                        grid += `<line x1="${C}" y1="${C}" x2="${(C + R * Math.cos(a)).toFixed(1)}" y2="${(C + R * Math.sin(a)).toFixed(1)}" stroke="#2f4a5f" stroke-width=".45" opacity=".5"/>`;
                    }
                    // подписи осей — крупные
                    let axisText = '';
                    for (let k = 0; k < N; k++) {
                        const a = TURN + k * Math.PI * 2 / N;
                        const lx = C + (R + 5) * Math.cos(a);
                        const ly = C + (R + 5) * Math.sin(a) + 2.4;
                        const hi = baseAxes[k] >= 0.6;
                        axisText += `<text x="${lx.toFixed(1)}" y="${ly.toFixed(1)}" text-anchor="middle" font-size="7.4" font-weight="400" fill="${hi ? color : '#5b7186'}">${axisLabels[k]}</text>`;
                    }

                    // ТОЧНОСТЬ — как в дашборде GRETA (3 знака, % сходимости с ценой)
                    // ФИКС v25.18: прочерк появлялся, когда samples === 0.
                    // У контекстных подсистем (дайджест, пробой, сентимент)
                    // samples — это ОБЪЁМ ОПЫТА, а не число проверок, и
                    // он часто 0. Показываем точность, если она известна
                    // (hit > 0), — данные реально есть.
                    const _showHit = hit > 0 || samples > 0 || (Number(m.checks) || 0) > 0;
                    const effText = _showHit ? `${hit.toFixed(3)}%` : '—';
                    const ar = arenaByModel[m.model] || {};
                    let crown = '';
                    if (m.is_eff_king) crown = ' 👑';
                    else if (m.eff_share > 0) crown = ' ⚔️';
                    if (ar.penalized) crown = crown + ' ⚠️';

                    // Король всегда первым в сетке (order:-1) — даже если
                    // DOM/сортировка по каким-то причинам его сдвинули.
                    return `<div class="card sing-card${m.is_eff_king ? ' sing-card-king' : ''}" style="position:relative;">
                        <div class="sing-name">${escapeHtml(m.display || m.model)}${crown}</div>
                        <svg viewBox="0 0 100 100" preserveAspectRatio="xMidYMid meet" style="width:100%;height:auto;aspect-ratio:1/1;overflow:visible;display:block;margin:0 auto;">
                            <defs>
                                <linearGradient id="ag${mi}" x1="0%" y1="0%" x2="100%" y2="100%">
                                    <stop offset="0%" stop-color="${color}" stop-opacity=".45"/>
                                    <stop offset="100%" stop-color="${color}" stop-opacity=".12"/>
                                </linearGradient>
                            </defs>
                            ${grid}${axisText}
                            <path d="${frames[0]}" fill="url(#ag${mi})" stroke="${color}" stroke-width="1.15" stroke-linejoin="miter">
                                <animate attributeName="d" values="${fv}" dur="${dur}s" repeatCount="indefinite"/>
                            </path>
                        </svg>
                        <div class="sing-pct" style="color:${color}">${effText}</div>
                    </div>`;
                };   // конец _renderCard

                // ── ДВЕ СЕТКИ: модели с весами / другие модели ──────
                const _g1 = allCards.filter((m) => m._inG1);
                const _g2 = allCards.filter((m) => !m._inG1);
                const _grid1 = _g1.map((m, i) => _renderCard(m, i)).join('');
                const _grid2 = _g2.map((m, i) => _renderCard(m, i + _g1.length)).join('');
                // ФИКС v24.76: ДВА ДИВИЗИОНА с заголовками и чертой.
                host.innerHTML =
                    (_grid1
                        ? '<div class="division-title division-title-1">1-й дивизион — прогнозные и мета-модели</div>'
                          + `<div class="cards model-shapes-grid">${_grid1}</div>`
                        : '')
                    + (_grid2
                        ? '<div class="division-divider"></div>'
                          + '<div class="division-title division-title-2">2-й дивизион — контекстные и NLP-модели</div>'
                          + `<div class="cards model-shapes-grid">${_grid2}</div>`
                        : '');
            }
        }
    } catch (e) {
        if (e.status === 401) return;
        console.warn('model shapes failed:', e);
    }
}

// ═══════════════════════════════════════════════════════════════════════
// ЧЕСТНЫЙ БЭКТЕСТ (09.12.2026)
// Показывает реальный PnL с издержками, Sharpe, Sortino, MaxDrawdown.
// Это главный индикатор доверия — не «точность», а деньги.
// ═══════════════════════════════════════════════════════════════════════
async function loadBacktest() {
    const tbody = $('backtestTable')?.querySelector('tbody');
    const cards = $('backtestCards');
    if (!tbody) return;
    try {
        // Бэктест считается в Dash (Python). Прямой запрос с порта
        // админки — cross-origin. Используем ПРОКСИ в LAVINA:
        // /admin/api/backtest → LAVINA проксирует в Dash (8050).
        const r = await fetch('/admin/api/backtest', { credentials: 'same-origin' });
        const d = await r.json();
        const rows = (d && d.ok && d.rows) || [];
        if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="10" class="empty-state">Бэктест ещё не рассчитан</td></tr>';
            if (cards) cards.innerHTML = '';
            return;
        }
        const fmtPct = (v) => (v > 0 ? '+' : '') + Number(v).toFixed(1) + '%';
        const color = (v) => v > 0 ? '#34d399' : (v < 0 ? '#f87171' : '#94a3b8');

        tbody.innerHTML = rows.map((b) => {
            const net = Number(b.net_pnl_pct);
            const gross = Number(b.gross_pnl_pct);
            const sharpe = Number(b.sharpe);
            const verdictColor = b.verdict === 'negative' ? '#f87171'
                : (b.verdict === 'eaten_by_costs' ? '#fbbf24'
                : (b.verdict === 'positive_significant' ? '#34d399' : '#94a3b8'));
            return `<tr>
                <td><code>${escapeHtml(b.symbol || '')}</code></td>
                <td>${escapeHtml(b.model || '')}</td>
                <td class="num">${formatNumber(b.trades)}</td>
                <td class="num">${Number(b.direction_pct).toFixed(1)}%</td>
                <td class="num" style="color:${color(gross)};font-weight:600">${fmtPct(gross)}</td>
                <td class="num" style="color:${color(net)};font-weight:700">${fmtPct(net)}</td>
                <td class="num" style="color:${color(sharpe)}">${sharpe.toFixed(2)}</td>
                <td class="num" style="color:${color(Number(b.sortino))}">${Number(b.sortino).toFixed(2)}</td>
                <td class="num">${Number(b.max_drawdown_pct).toFixed(1)}%</td>
                <td style="font-size:10.5px;">${(() => {
                    const st = b.model_status || 'unknown';
                    const map = {
                        tradeable:   ['#34d399', 'торговая'],
                        conditional: ['#fbbf24', 'условная'],
                        context:     ['#64748b', 'контекст'],
                        disabled:    ['#475569', 'отключена'],
                    };
                    const [col, lbl] = map[st] || ['#64748b', st];
                    return `<span style="color:${col};">${lbl}</span>`;
                })()}</td>
                <td style="color:${verdictColor}">${escapeHtml(b.verdict_text || '')}</td>
            </tr>`;
        }).join('');

        // Сводные карточки по активам
        if (cards) {
            const bySym = {};
            rows.forEach((b) => {
                if (!bySym[b.symbol]) bySym[b.symbol] = b;
            });
            cards.innerHTML = Object.entries(bySym).map(([sym, b]) => {
                const net = Number(b.net_pnl_pct);
                const gross = Number(b.gross_pnl_pct);
                const isBad = b.verdict === 'negative';
                return `<div style="background:linear-gradient(160deg,#122236,#0d1a28);
                    border:1px solid ${isBad ? '#7f1d1d' : '#24405a'};border-radius:12px;padding:14px;">
                    <div style="display:flex;justify-content:space-between;align-items:baseline;">
                        <b style="color:#7dd3fc;font-size:16px;">${escapeHtml(sym)}</b>
                        <span style="font-size:11px;color:#5f7488;">${formatNumber(b.trades)} сделок</span>
                    </div>
                    <div style="margin-top:10px;font-size:12px;color:#8fa6bd;">
                        Направление: <b style="color:#e6f1ff;">${Number(b.direction_pct).toFixed(1)}%</b>
                        · Winrate: <b style="color:#e6f1ff;">${Number(b.winrate_pct).toFixed(1)}%</b>
                    </div>
                    <div style="margin-top:8px;display:flex;gap:14px;font-size:13px;">
                        <span>Gross: <b style="color:${color(gross)}">${fmtPct(gross)}</b></span>
                        <span>Net: <b style="color:${color(net)}">${fmtPct(net)}</b></span>
                    </div>
                    <div style="margin-top:8px;font-size:11px;color:#5f7488;">
                        Sharpe ${Number(b.sharpe).toFixed(2)} · Sortino ${Number(b.sortino).toFixed(2)}
                        · MaxDD ${Number(b.max_drawdown_pct).toFixed(0)}%
                        · t-stat ${Number(b.tstat).toFixed(1)}
                    </div>
                    <div style="margin-top:8px;padding:6px 8px;border-radius:6px;
                        background:${isBad ? 'rgba(248,113,113,.12)' : 'rgba(52,211,153,.10)'};
                        color:${isBad ? '#f87171' : '#34d399'};font-size:11.5px;font-weight:600;">
                        ${escapeHtml(b.verdict_text || '')}
                    </div>
                    <div style="margin-top:6px;font-size:10px;color:#5f7488;">
                        Издержки: ${Number(b.cost_total_pct).toFixed(0)}% всего
                        (${Number(b.cost_per_trade_pct).toFixed(2)}% за сделку)
                    </div>
                </div>`;
            }).join('');
        }
    } catch (e) {
        console.warn('backtest:', e);
        tbody.innerHTML = '<tr><td colspan="10" class="empty-state">Бэктест временно недоступен</td></tr>';
    }
}


// ═══════════════════════════════════════════════════════════════════════
// ТЕКУЩИЙ ТОРГОВЫЙ СИГНАЛ (09.12.2026)
// Прибыльная конфигурация: micro_motion h=4 (основной) +
// orchestrator h=2 (подтверждение). Обновляется каждые 30 секунд.
// ═══════════════════════════════════════════════════════════════════════
async function loadSignalStatus() {
    const host = $('signalStatus');
    if (!host) return;
    try {
        const proxy = await api('/admin/api/signal-status-all').catch(() => null);
        let d = proxy;
        if (!d || !d.ok) {
            const r = await fetch('/signal-status-all');
            d = await r.json();
        }
        if (!d || !d.ok || !d.items || !d.items.length) {
            host.innerHTML = '<div class="muted">Сигнал недоступен</div>';
            return;
        }

        // ЯРКИЕ цвета по решению (10.12.2026: было тускло).
        const styles = {
            STRONG:   { c: '#34d399', bg: 'rgba(52,211,153,.14)', bd: 'rgba(52,211,153,.75)', icon: '●', label: 'ТОРГОВАТЬ' },
            BREAKOUT: { c: '#34d399', bg: 'rgba(52,211,153,.14)', bd: 'rgba(52,211,153,.75)', icon: '▲', label: 'ПРОБОЙ' },
            NORMAL:   { c: '#fbbf24', bg: 'rgba(251,191,36,.14)', bd: 'rgba(251,191,36,.75)', icon: '◐', label: 'ПОЛОВИНА' },
            CONFLICT: { c: '#f87171', bg: 'rgba(248,113,113,.14)', bd: 'rgba(248,113,113,.75)', icon: '⚠', label: 'КОНФЛИКТ' },
            WATCH:    { c: '#7dd3fc', bg: 'rgba(125,211,252,.10)', bd: 'rgba(125,211,252,.55)', icon: '○', label: 'НАБЛЮДЕНИЕ' },
            NONE:     { c: '#94a3b8', bg: 'rgba(148,163,184,.10)', bd: 'rgba(148,163,184,.45)', icon: '—', label: 'НЕТ ДАННЫХ' }
        };
        const fmt = (v) => (Number(v) * 100).toFixed(3) + '%';
        const dirIcon = (v) => Number(v) > 0 ? '▲' : '▼';
        const dirCol = (v) => Number(v) > 0 ? '#34d399' : '#f87171';

        host.innerHTML = d.items.map((item) => {
            const dec = item.decision || 'WATCH';
            const st = styles[dec] || styles.WATCH;
            const p = item.primary || {};
            const c = item.confirm || {};
            const sent = item.sentiment || null;
            const brk = item.breakouts || [];

            const brkHtml = brk.length
                ? brk.slice(0, 4).map(b => {
                    const up = b.direction === 'up';
                    const col = up ? '#34d399' : '#f87171';
                    const strong = Number(b.confidence) >= 0.45;
                    return `<span style="display:inline-block;color:${col};opacity:${strong ? 1 : 0.55};` +
                           `font-size:12px;font-weight:600;margin-right:8px;">` +
                           `${up ? '▲' : '▼'} ${(Number(b.confidence)*100).toFixed(0)}%` +
                           `${b.scale ? ' ' + escapeHtml(b.scale) : ''}</span>`;
                }).join('')
                : '<span style="color:#64748b;font-size:12px;">нет активных</span>';

            // Блок sentiment — показываем ВСЕГДА (даже если null)
            let sentHtml = '';
            if (sent) {
                const sc = Number(sent.score || 0);
                const isTrade = !!sent.tradeable;
                const scol = isTrade ? '#34d399' : '#94a3b8';
                sentHtml = `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.08);border-radius:8px;padding:10px;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">СЕНТИМЕНТ</div>
                    <div style="font-size:18px;font-weight:800;color:${sc >= 0 ? '#34d399' : '#f87171'};margin-top:2px;">
                        ${dirIcon(sc)} ${sc.toFixed(3)}
                    </div>
                    <div style="font-size:11px;color:${scol};margin-top:2px;">
                        ${isTrade ? '● ТОРГУЕМ' : '○ наблюдаем'} · порог ${Number(sent.threshold || 0).toFixed(2)}
                    </div>
                    <div style="font-size:10px;color:#94a3b8;margin-top:3px;">h=${sent.horizon || '—'}</div>
                </div>`;
            } else {
                sentHtml = `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.06);border-radius:8px;padding:10px;opacity:.65;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">СЕНТИМЕНТ</div>
                    <div style="font-size:13px;color:#64748b;margin-top:6px;">не включён</div>
                    <div style="font-size:10px;color:#64748b;margin-top:3px;">контекст</div>
                </div>`;
            }

            // Основной сигнал
            let pOk = !!p.tradeable;
            const pHtml = p.model ? `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.08);border-radius:8px;padding:10px;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">ОСНОВНОЙ</div>
                    <div style="font-size:12px;color:#e2e8f0;margin-top:2px;font-weight:600;">${escapeHtml(p.model)} · h=${p.horizon || '—'}</div>
                    <div style="font-size:18px;font-weight:800;color:${dirCol(p.predicted_return || 0)};margin-top:2px;">
                        ${dirIcon(p.predicted_return || 0)} ${fmt(p.predicted_return || 0)}
                    </div>
                    <div style="font-size:10px;color:#94a3b8;margin-top:2px;">
                        порог ${fmt(p.threshold || 0)} · ${pOk ? '<span style="color:#34d399;font-weight:700;">ок</span>' : '<span style="color:#fbbf24;font-weight:700;">ниже</span>'}
                    </div>
                </div>` : `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.06);border-radius:8px;padding:10px;opacity:.65;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">ОСНОВНОЙ</div>
                    <div style="font-size:13px;color:#64748b;margin-top:6px;">нет конфигурации</div>
                    <div style="font-size:10px;color:#64748b;margin-top:3px;">только пробои + контекст</div>
                </div>`;

            // Подтверждение
            const cHtml = c.model ? `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.08);border-radius:8px;padding:10px;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">ПОДТВЕРЖДЕНИЕ</div>
                    <div style="font-size:12px;color:#e2e8f0;margin-top:2px;font-weight:600;">${escapeHtml(c.model)} · h=${c.horizon || '—'}</div>
                    <div style="font-size:18px;font-weight:800;color:${dirCol(c.predicted_return || 0)};margin-top:2px;">
                        ${c.predicted_return !== undefined ? dirIcon(c.predicted_return) + ' ' + fmt(c.predicted_return) : '—'}
                    </div>
                    <div style="font-size:10px;color:#94a3b8;margin-top:2px;">порог ${fmt(c.threshold || 0)}</div>
                </div>` : `
                <div style="background:#0f1e2e;border:1px solid rgba(255,255,255,.06);border-radius:8px;padding:10px;opacity:.65;">
                    <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;">ПОДТВЕРЖДЕНИЕ</div>
                    <div style="font-size:13px;color:#64748b;margin-top:6px;">—</div>
                    <div style="font-size:10px;color:#64748b;margin-top:3px;">не настроено</div>
                </div>`;

            return `
            <div style="background:#132233;border:2px solid ${st.bd};border-radius:12px;padding:14px;margin-bottom:10px;box-shadow:0 4px 16px rgba(0,0,0,.4);">
                <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:14px;flex-wrap:wrap;">
                    <div style="flex:1;min-width:220px;">
                        <div style="font-size:11px;color:#94a3b8;letter-spacing:1.4px;font-weight:600;">${escapeHtml(item.symbol || '')}</div>
                        <div style="font-size:22px;font-weight:900;color:${st.c};margin-top:3px;letter-spacing:.5px;">
                            ${st.icon} ${st.label}
                        </div>
                        <div style="font-size:12px;color:#cbd5e1;margin-top:4px;">${escapeHtml(item.reason || '')}</div>
                    </div>
                    <div style="text-align:right;min-width:160px;">
                        <div style="font-size:10px;color:#94a3b8;letter-spacing:1px;font-weight:600;">ПРОБОИ</div>
                        <div style="margin-top:4px;">${brkHtml}</div>
                    </div>
                </div>
                <div style="display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin-top:12px;">
                    ${pHtml}
                    ${cHtml}
                    ${sentHtml}
                </div>
                <div style="margin-top:10px;padding:8px 12px;border-radius:8px;background:${st.bg};color:${st.c};font-size:13px;font-weight:700;">
                    ${escapeHtml(item.hint || '')}
                </div>
            </div>`;
        }).join('');
    } catch (e) {
        console.warn('signal-status:', e);
        host.innerHTML = '<div class="muted">Сигнал временно недоступен</div>';
    }
}

async function loadAnalyticsOverview() {
    loadModelShapes().catch((e) => console.warn('shapes:', e));
    loadAppControl().catch((e) => console.warn('apps:', e));
    bindAppControlButtons();
    loadBacktest().catch((e) => console.warn('backtest:', e));
    loadSignalStatus().catch((e) => console.warn('signal:', e));
    // Автообновление сигнала каждые 30 секунд (только на вкладке аналитики)
    if (window.__signalTimer) clearInterval(window.__signalTimer);
    window.__signalTimer = setInterval(() => {
        if (currentSection === 'analytics') {
            loadSignalStatus().catch(() => {});
        }
    }, 30000);
    document.querySelectorAll('[data-analytics-range]').forEach((b) => {
        b.classList.toggle('primary', b.dataset.analyticsRange === analyticsRange);
    });

    let data;
    try {
        data = await api(`/admin/api/analytics/overview?range=${encodeURIComponent(analyticsRange)}`);
    } catch (e) {
        if (e.status === 401) return;
        toast('Не удалось загрузить аналитику', 'error');
        return;
    }

    const set = (id, value) => { const el = $(id); if (el) el.textContent = value; };
    set('anNews', formatNumber(data.news_count));
    set('anTokens', formatNumber((data.usage || {}).total || 0));

    const fillTable = (id, rows, emptyText) => {
        const tbody = $(id)?.querySelector('tbody');
        if (!tbody) return;
        const items = (rows || []).filter((r) => r && r.name);
        tbody.innerHTML = items.length
            ? items.map((r) => `<tr><td>${escapeHtml(r.name)}</td><td class="num">${formatNumber(r.count)}</td></tr>`).join('')
            : `<tr><td colspan="2" class="empty-state">${emptyText}</td></tr>`;
    };

    const ftbody = $('forecastMetricsTable')?.querySelector('tbody');
    if (ftbody) {
        const rows = data.forecast || [];
        ftbody.innerHTML = rows.length ? rows.map((f) => {
            // Веса моделей больше не показываем (скрыто по требованию).
            const base = Number(f.baseline_up);
            const skill = Number(f.skill);
            const _skillNull = (f.skill === null || f.skill === undefined || isNaN(skill));
            const skillColor = _skillNull ? '#64748b'
                : (skill > 0.2 ? '#34d399' : (skill > 0 ? '#fbbf24' : (skill < 0 ? '#f87171' : '#94a3b8')));
            // ФИКС v24.57: обе метрики — обычные числа без шкал.
            const baseColor = (base >= 99.5 || base <= 0.5) ? '#64748b' : accuracyColor(base);
            const _baseTitle = (base >= 99.5 || base <= 0.5) ? 'Все исходы в одну сторону — baseline вырожден' : '';
            const hitVal = Number(f.hit_rate);
            const hitColor = accuracyColor(hitVal);
            return `<tr>
                <td><code>${escapeHtml(f.symbol)}</code></td>
                <td>${escapeHtml(f.timeframe || '')}</td>
                <td class="num" style="color:${baseColor};font-weight:700" title="${_baseTitle}">${base != null && !isNaN(base) ? base.toFixed(1) + '%' : '—'}</td>
                <td class="num" style="color:${hitColor};font-weight:700">${hitVal != null && !isNaN(hitVal) ? hitVal.toFixed(1) + '%' : '—'}</td>
                <td class="num" style="color:${skillColor}" title="${_skillNull ? 'Нет вариативности исходов — скилл не определён' : ''}">${(_skillNull) ? '—' : ((skill > 0 ? '+' : '') + skill.toFixed(2))}</td>
                <td class="num">${f.mae != null ? Number(f.mae).toFixed(2) : '—'}</td>
                <td class="num">${f.rmse != null ? Number(f.rmse).toFixed(2) : '—'}</td>
                <td class="num"${f.low_sample ? ' style="color:#fbbf24" title="Мало прогнозов — выводы предварительные"' : ''}>${formatNumber(f.samples)}${f.low_sample ? ' ⚠' : ''}</td>
            </tr>`;
        }).join('') : '<tr><td colspan="9" class="empty-state">Метрики появятся после нескольких пересчётов прогноза</td></tr>';
    }


    // Эффективность отдельных моделей
    try {
        const [models, dgChecks] = await Promise.all([
            api(`/admin/api/analytics/models?range=${encodeURIComponent(analyticsRange)}`),
            api(`/admin/api/analytics/digest-checks?range=${encodeURIComponent(analyticsRange)}`)
                .catch(() => ({ items: [] })),
        ]);
        if (models) models.digest_checks = (dgChecks && dgChecks.items) || [];
        const mbody = $('modelMetricsTable')?.querySelector('tbody');
        if (mbody) {
            // ФИКС v24.29: таблица «Эффективность моделей» разбита ПО АКТИВАМ.
            // Каждая строка = (модель, актив); активы группируются. В будущем
            // активов будет много — суммирование исключено.
            // ФИКС v24.77: per_symbol содержал контекстные модели
            // (sentiment, Микро-колебания) — они дублировались со
            // subsystems. Оставляем в «Эффективности» только
            // прогнозные и мета-модели.
            const _CTX_NAMES = new Set(["sentiment", "Микро-колебания",
                "Сентимент", "Пробой", "Лексикон", "Дайджест",
                "micro_motion", "breakout", "lexicon", "digest"]);
            const rows = ((models && models.per_symbol) || [])
                .filter((r) => !_CTX_NAMES.has(r.model));
            const dispMap = {};
            (models && models.models || []).forEach((m) => {
                dispMap[m.model] = m.display || m.model;
            });
            // ФИКС v24.38: дополняем таблицу недостающими подсистемами
            // (сентимент, переводчик, дайджест, выход из флэта) — по активам.
            // MAE/RMSE у них нет (показываем «—»), опыт — от числа проверок.
            ((models && models.subsystems) || []).forEach((s) => {
                dispMap[s.model] = s.display || s.model;
                rows.push({
                    symbol: s.symbol,
                    model: s.model,
                    hit_rate: Number(s.hit_rate) || 0,
                    mae: null, rmse: null,
                    // ФИКС v24.80: samples и checks — РАЗНЫЕ вещи.
                    //   samples — объём опыта (у микро-колебаний 483088
                    //             обновлений, у лексикона размер словаря);
                    //   checks  — реальное число самопроверок за период.
                    // Раньше сюда клали checks, из-за чего у Микро-колебаний
                    // samples=0 → «Балл» показывался как «—».
                    samples: Number(s.samples) || 0,
                    checks: Number(s.checks) || 0,
                    // ОПЫТ: бэкенд считает его для всех подсистем
                    // (объём выученного + качество + стабильность).
                    // Если пришёл — используем; иначе — из журнала обучения.
                    experience: (Number(s.experience) > 0)
                        ? Number(s.experience)
                        : (() => {
                            const tr = (s.training) || {};
                            if (!tr.epochs) return 0;
                            const ep = Number(tr.epochs) || 0;
                            const vl = Number(tr.val_loss) || 0;
                            const epScore = Math.min(1, Math.log10(ep + 1) / 4);
                            const genScore = vl > 0 ? Math.max(0, 1 / (1 + vl * 1000)) : 0;
                            return Math.round((0.6 * epScore + 0.4 * genScore) * 1000) / 10;
                        })(),
                    is_subsystem: true,
                    extra: s.extra || '',
                    // Токены подсистемы: берём то, что посчитал бэкенд
                    // (usage_events × пропорция по активам).
                    tokens: Number(s.tokens) || 0,
                });
            });
            if (rows.length) {
                // Токены подсистем: общий расход subsystem -> делим по активам
                // пропорционально числу проверок этой подсистемы.
                // usage приходит с ЛАТИНСКИМИ ключами (lexicon, micro_motion,
                // news_sentiment, breakout...), а r.model теперь русский —
                // поэтому нужна явная карта соответствия.
                const rawUsage = (models && models.usage) || (data && data.usage) || {};
                const RU_TO_USAGE = {
                    'Микро-колебания': 'micro_motion',
                    'Лексикон': 'lexicon',
                    'Сентимент': 'news_sentiment',
                    'Пробой': 'breakout',
                    'Дайджест': 'digest',
                    'Теханализ': 'technical',
                    'Ансамбль': 'ensemble',
                    'Оркестратор': 'orchestrator',
                    'Бустинг': 'lightgbm',
                    'Сезонность': 'prophet',
                    'Статистика': 'statistical',
                    'Нейросеть остатков': 'residual_net',
                };
                const tokensFor = (name) => {
                    const key = RU_TO_USAGE[name] || name;
                    let v = Number(rawUsage[key]);
                    if (!Number.isFinite(v) || v === 0) {
                        // fallback: точное совпадение по русскому ключу
                        v = Number(rawUsage[name]);
                    }
                    return Number.isFinite(v) ? v : 0;
                };
                // ФИКС v24.79: фолбэк УДАЛЁН. Бэкенд уже посчитал tokens
                // по каждому (актив, подсистема) из subsystem_checks —
                // делит корректно по активам. Раньше при tokens=0 JS
                // подставлял ОБЩИЕ токены подсистемы из overview.usage,
                // из-за чего у Дайджеста (0 проверок) появлялось 436 992.
                // ДЕЛИМ на две группы:
                //  • прогнозные модели (есть MAE/RMSE) — основная таблица;
                //  • самопроверки (подсистемы без MAE/RMSE) — подтаблица.
                // ФИКС v24.75: контекстные модели всегда в «Самопроверках», даже когда у них
                // появились MAE/RMSE (они считаются по форме, но остаются контекстными).
                const _CONTEXT_ONLY = new Set(["sentiment", "micro_motion", "breakout", "lexicon", "digest", "Сентимент", "Микро-колебания", "Пробой", "Лексикон", "Дайджест"]);
                const isSelfCheck = (r) => r.is_subsystem || r.mae == null || r.rmse == null || _CONTEXT_ONLY.has(r.model);
                const renderGroup = (list, withMae) => {
                    const bySym = {};
                    list.forEach((r) => { (bySym[r.symbol] = bySym[r.symbol] || []).push(r); });
                    let html = '';
                    Object.keys(bySym).sort().forEach((sym) => {
                        const arr = bySym[sym].slice().sort((a, b) => (b.hit_rate || 0) - (a.hit_rate || 0));
                        arr.forEach((r, i) => {
                            const exp = Number(r.experience) || 0;
                            const expColor = exp >= 70 ? '#34d399' : (exp >= 30 ? '#fbbf24' : '#94a3b8');
                            const acc = Number(r.hit_rate) || 0;
                            const accColor = accuracyColor(acc);
                            const nameTxt = escapeHtml(dispMap[r.model] || r.display || r.model);
                            // ФИКС v24.80: показываем точность, если бэкенд
                            // её знает — даже когда самопроверок за период 0.
                            // У Микро-колебаний hit_rate=53.2% считается по
                            // внутренней истории модели (не по subsystem_checks),
                            // и раньше он скрывался за прочерком.
                            const accTxt = (acc > 0) ? acc.toFixed(1) + '%' : '—';
                            html += `<tr>
                                ${i === 0 ? `<td rowspan="${arr.length}" style="font-weight:600;color:#7dd3fc">${escapeHtml(sym)}</td>` : ''}
                                <td>${nameTxt}</td>
                                <td class="num" style="color:${accColor}">${accTxt}</td>
                                ${withMae ? `<td class="num">${r.mae != null ? Number(r.mae).toExponential(2) : '—'}</td>
                                <td class="num">${r.rmse != null ? Number(r.rmse).toExponential(2) : '—'}</td>` : ''}
                                ${withMae ? '' : `<td class="num" title="Для моделей без дайджеста — не считается">—</td>
                                <td class="num">—</td>
                                <td class="num">—</td>`}
                                <td class="num" title="${withMae ? "Проверок за период" : "Реальное число самопроверок за период"}">${(!withMae && (!r.checks || r.checks === 0)) ? "—" : formatNumber(withMae ? r.samples : r.checks)}</td>
                                <td class="num" style="color:#7dd3fc">${formatNumber(r.tokens || 0)}</td>
                                <td class="num" style="color:${expColor}">${exp > 0 ? exp.toFixed(0) + '%' : '—'}</td>
                            </tr>`;
                        });
                    });
                    return html;
                };
                const forecastRows = rows.filter((r) => !isSelfCheck(r));
                const selfRows = rows.filter((r) => isSelfCheck(r));
                mbody.innerHTML = forecastRows.length
                    ? renderGroup(forecastRows, true)
                    : '<tr><td colspan="8" class="empty-state">Модели ещё не набрали проверок</td></tr>';
                // Подтаблица самопроверок (без MAE/RMSE) + ДАЙДЖЕСТ
                const selfBody = $('selfCheckTable')?.querySelector('tbody');
                if (selfBody) {
                    const baseHtml = selfRows.length
                        ? renderGroup(selfRows, false)
                        : '';
                    // Дайджест проверяется фактом цены через 1 час —
                    // отдельная строка, т.к. его метрики иные (направление + коридор).
                    const dg = data.digest_checks || [];
                    const dgHtml = dg.length ? dg.map((d) => {
                        const name = (d.symbol || '').replace('USDT', '');
                        const scoreColor = d.score >= 60 ? '#34d399'
                            : (d.score >= 45 ? '#fbbf24' : '#f87171');
                        return `<tr>
                            <td>${escapeHtml(name)}</td>
                            <td title="Проверка контекста дайджеста против факта цены (горизонт 1 час)">
                                📰 Дайджест${d.urgent ? ` <small style="color:#fbbf24" title="Срочные проверяются через 15 мин">(${d.urgent} срочн.)</small>` : ''}</td>
                            <td class="num" title="Совокупный балл: 50% направление + 30% близость цены + 20% попадание в коридор"
                                style="color:${scoreColor};font-weight:600">${d.score.toFixed(1)}%</td>
                            <td class="num" title="Сколько раз направление совпало с реальным движением">${d.dir_rate.toFixed(0)}%</td>
                            <td class="num" title="Средняя ошибка до цели (потолок/дно)">${d.err_pct.toFixed(2)}%</td>
                            <td class="num" title="Сколько раз цена осталась внутри коридора дно…потолок">${d.range_rate.toFixed(0)}%</td>
                            <td class="num" title="Проверок за период">${formatNumber(d.checks)}</td>
                        </tr>`;
                    }).join('') : '';
                    const allHtml = baseHtml + dgHtml;
                    selfBody.innerHTML = allHtml
                        ? allHtml
                        : '<tr><td colspan="7" class="empty-state">Самопроверок пока нет</td></tr>';
                }
            } else {
                mbody.innerHTML = '<tr><td colspan="8" class="empty-state">Модели ещё не набрали проверок — данные появятся после пересчётов</td></tr>';
            }
        }

    } catch (e) {
        if (e.status === 401) return;
        console.warn('model metrics failed:', e);
    }

    const usage = data.usage || {};
    const roseCanvas = $('usageRoseChart');
    if (roseCanvas) {
        if (usageRoseChartInstance) { usageRoseChartInstance.destroy(); usageRoseChartInstance = null; }
        // ФИКС v24.27: роза показывает ВСЕ действующие подсистемы GRETA из
        // usage (синхронизировано с карточками «Эффективность моделей»),
        // а не жёстко 4. «total» исключаем (это сумма).
        // Полная карта: ключи usage_events → русские названия.
        const nameMap = {
            'Бустинг': 'Бустинг',
            'Сезонность': 'Сезонность',
            'Статистика': 'Статистика',
            'Нейросеть остатков': 'Нейросеть остатков',
            lightgbm: 'Бустинг',
            prophet: 'Сезонность',
            statistical: 'Статистика',
            residual_net: 'Нейросеть остатков',
            ensemble: 'Ансамбль',
            orchestrator: 'Оркестратор',
            var: 'Векторная модель',
            news_sentiment: 'Сентимент',
            sentiment_model: 'Сентимент',
            technical: 'Теханализ',
            digest: 'Дайджест',
            breakout: 'Пробой',
            breakout_model: 'Пробой',
            micro_motion: 'Микро-колебания',
            translator_vocab: 'Лексикон',
            lexicon: 'Лексикон',
            translator: 'Переводчик',
        };
        let entries = Object.keys(usage)
            .filter((k) => k !== 'total' && Number(usage[k]) > 0)
            .map((k) => [k, Number(usage[k])])
            .sort((a, b) => b[1] - a[1]);
        if (!entries.length) entries = [['total', 0]];
        const labels = entries.map(([k]) => nameMap[k] || k);
        const values = entries.map(([, v]) => v);
        // цвет строго по ключу подсистемы (единый с линейным графиком)
        const roseColors = entries.map(([k]) => subsystemColor(k));
        usageRoseChartInstance = new Chart(roseCanvas.getContext('2d'), {
            type: 'polarArea',
            data: {
                labels,
                datasets: [{
                    data: values,
                    backgroundColor: roseColors.map((c) => c + 'a6'),
                    borderColor: roseColors,
                    borderWidth: 1,
                }],
            },
            options: {
                responsive: true, maintainAspectRatio: false,
                plugins: {
                    legend: { labels: { color: '#c8d2e0', boxWidth: 12, font: { size: 10 } } },
                    tooltip: { callbacks: { label: (ctx) => {
                        const t = values.reduce((a, b) => a + b, 0) || 1;
                        const share = ((ctx.raw / t) * 100).toFixed(1);
                        return `${ctx.label}: ${formatNumber(ctx.raw)} т. (${share}%)`;
                    } } },
                },
                scales: { r: { grid: { color: 'rgba(148,163,184,0.2)' }, ticks: { display: false } } },
            },
        });
    }

    const lineCanvas = $('usageLineChart');
    const series = data.usage_series || {};
    if (lineCanvas) {
        if (usageLineChartInstance) { usageLineChartInstance.destroy(); usageLineChartInstance = null; }
        // ФИКС v24.111: ось X «Расход токенов по подсистемам» —
        // ДАТА + ВРЕМЯ (было только «02.12»). На 1д бакет = 1 час.
        const _bucketSecs = Number(series.bucket_secs || 3600);
        const _showTime = _bucketSecs < 86400;
        const labels = (series.labels || []).map((ts) => {
            const d = new Date(Number(ts) * 1000);
            const date = d.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit' });
            if (!_showTime) return date;
            const time = d.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
            return `${date} ${time}`;
        });
        usageLineChartInstance = new Chart(lineCanvas.getContext('2d'), {
            type: 'line',
            data: {
                labels,
                datasets: (() => {
                    // ФИКС v24.27: все подсистемы из series_map (кроме total),
                    // синхронно с карточками «Эффективность моделей».
                    const sm = series.series_map || {};
                    // ФИКС v24.111: полная карта ключей → русские названия.
                    // Ранее отсутствовали lightgbm / prophet / statistical /
                    // residual_net / ensemble — на диаграмме они подписывались
                    // ЛАТИНИЦЕЙ, хотя роза слева показывает «Бустинг»,
                    // «Сезонность», «Статистика», «Нейросеть остатков»,
                    // «Ансамбль». Теперь подписи совпадают с розой.
                    const map = {
                        'Бустинг': 'Бустинг', 'Сезонность': 'Сезонность',
                        'Статистика': 'Статистика', 'Нейросеть остатков': 'Нейросеть остатков',
                        'Ансамбль': 'Ансамбль',
                        lightgbm: 'Бустинг',
                        prophet: 'Сезонность',
                        statistical: 'Статистика',
                        residual_net: 'Нейросеть остатков',
                        ensemble: 'Ансамбль',
                        orchestrator: 'Оркестратор',
                        var: 'Векторная модель',
                        news_sentiment: 'Сентимент новостей',
                        sentiment_model: 'Сентимент новостей',
                        technical: 'Теханализ',
                        digest: 'Дайджест',
                        breakout: 'Пробой',
                        breakout_model: 'Пробой',
                        micro_motion: 'Микро-колебания',
                        translator_vocab: 'Лексикон',
                        lexicon: 'Лексикон',
                    };
                    // цвет строго по ключу (единый с розой)
                    const keys = Object.keys(sm).filter((k) => k !== 'total');
                    // ФИКС v24.103: 0 → null.
                    // Бакет с 0 токенов = «модель спала», а НЕ «потратила 0».
                    // Chart.js с null НЕ рисует точку и НЕ соединяет линию
                    // вниз к оси — синусоида больше не проваливается в 0
                    // между реальными всплесками.
                    const nullify = (arr) => (arr || []).map((v) => (Number(v) > 0 ? Number(v) : null));
                    return keys.map((k) => ({
                        label: map[k] || k,
                        data: nullify(sm[k]),
                        borderColor: subsystemColor(k),
                        backgroundColor: subsystemColor(k) + '26',
                        tension: 0.35, fill: false, borderWidth: 1.6,
                        spanGaps: true,          // соединять через пропуски
                        pointRadius: 2.5,
                        pointHoverRadius: 4,
                    }));
                })(),
            },
            options: {
                responsive: true, maintainAspectRatio: false,
                interaction: { mode: 'index', intersect: false },
                plugins: {
                    legend: { labels: { color: '#c8d2e0', boxWidth: 14, font: { size: 11 } } },
                    tooltip: {
                        callbacks: {
                            title: (items) => items.length ? labels[items[0].dataIndex] : '',
                            label: (ctx) => {
                                if (ctx.raw == null) return null;   // пропуск — не показываем
                                return `${ctx.dataset.label}: ${formatNumber(ctx.raw)} ток.`;
                            },
                        },
                    },
                },
                scales: {
                    x: {
                        ticks: {
                            color: '#8fa6bd',
                            maxRotation: 45, minRotation: 45,
                            autoSkip: true, maxTicksLimit: 12,
                            font: { size: 10 },
                        },
                        grid: { color: 'rgba(148,163,184,0.12)' },
                    },
                    y: {
                        beginAtZero: true,
                        ticks: {
                            color: '#8fa6bd',
                            callback: (v) => formatNumber(v),
                        },
                        grid: { color: 'rgba(148,163,184,0.12)' },
                    },
                },
            },
        });
    }
}

document.addEventListener('click', (event) => {
    const btn = event.target.closest('[data-analytics-range]');
    if (!btn) return;
    analyticsRange = btn.dataset.analyticsRange;
    localStorage.setItem('gretaAnalyticsRange', analyticsRange);
    loadAnalyticsOverview();
});

async function loadSources() {
    const tbody = $('sourcesTable')?.querySelector('tbody');
    setChartEmpty('sourcesChartBox', null);

    let list = [];
    try {
        const rows = await api(`/admin/api/bi/sources?range=${encodeURIComponent(currentRange)}`);
        list = Array.isArray(rows) ? rows : [];
    } catch (e) {
        if (e.status === 401) return;
        if (tbody) tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
        setChartEmpty('sourcesChartBox', `Ошибка: ${e.message}`);
        return;
    }

    const agg = new Map();
    for (const r of list) {
        const key = `${r.source}|${r.medium}`;
        const cur = agg.get(key) || {
            source: r.source, medium: r.medium, views: 0, visitors: 0, campaigns: new Set(),
        };
        cur.views += Number(r.views) || 0;
        cur.visitors += Number(r.visitors) || 0;
        if (r.campaign) cur.campaigns.add(r.campaign);
        agg.set(key, cur);
    }
    const sorted = [...agg.values()].sort((a, b) => b.views - a.views);

    if (false && tbody) {
        tbody.innerHTML = sorted.length
            ? sorted.map((r) => `
                <tr>
                    <td><code>${escapeHtml(r.source)}</code></td>
                    <td><span class="badge">${escapeHtml(r.medium)}</span></td>
                    <td>${escapeHtml([...r.campaigns].join(', ') || '—')}</td>
                    <td class="num">${formatNumber(r.views)}</td>
                    <td class="num">${formatNumber(r.visitors)}</td>
                </tr>`).join('')
            : '<tr><td colspan="5" class="empty">Данные не поступают: BI-события не собираются</td></tr>';
    }

    const canvas = $('sourcesChart');
    if (!canvas || typeof Chart === 'undefined') return;

    if (sorted.length === 0) {
        if (sourcesChartInstance) { sourcesChartInstance.destroy(); sourcesChartInstance = null; }
        setChartEmpty('sourcesChartBox', 'Данные не поступают: источники не собираются');
        return;
    }

    const top = sorted.slice(0, 8);
    if (sourcesChartInstance) sourcesChartInstance.destroy();
    sourcesChartInstance = new Chart(canvas.getContext('2d'), {
        type: 'doughnut',
        data: {
            labels: top.map((r) => `${r.source}/${r.medium}`),
            datasets: [{
                data: top.map((r) => r.views),
                backgroundColor: [
                    '#4fc3f7', '#34d399', '#fbbf24', '#f87171',
                    '#a78bfa', '#22d3ee', '#f472b6', '#a3e635',
                ],
                borderWidth: 0,
            }],
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            plugins: {
                legend: {
                    position: 'right',
                    labels: { color: '#c0cee8', boxWidth: 12, font: { size: 11 } },
                },
            },
        },
    });
}

async function loadDevices() {
    const tbody = $('devicesTable')?.querySelector('tbody');
    setChartEmpty('devicesChartBox', null);

    let list = [];
    try {
        const rows = await api(`/admin/api/bi/devices?range=${encodeURIComponent(currentRange)}`);
        list = Array.isArray(rows) ? rows : [];
    } catch (e) {
        if (e.status === 401) return;
        if (tbody) tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
        setChartEmpty('devicesChartBox', `Ошибка: ${e.message}`);
        return;
    }

    const agg = new Map();
    for (const r of list) {
        const key = `${r.device_type}|${r.browser}|${r.os}`;
        const cur = agg.get(key) || {
            device_type: r.device_type, browser: r.browser, os: r.os, views: 0, visitors: 0,
        };
        cur.views += Number(r.views) || 0;
        cur.visitors += Number(r.visitors) || 0;
        agg.set(key, cur);
    }
    const sorted = [...agg.values()].sort((a, b) => b.views - a.views);

    if (false && tbody) {
        tbody.innerHTML = sorted.length
            ? sorted.map((r) => `
                <tr>
                    <td><span class="badge">${escapeHtml(r.device_type)}</span></td>
                    <td>${escapeHtml(r.browser)}</td>
                    <td>${escapeHtml(r.os)}</td>
                    <td class="num">${formatNumber(r.views)}</td>
                    <td class="num">${formatNumber(r.visitors)}</td>
                </tr>`).join('')
            : '<tr><td colspan="5" class="empty">Данные не поступают: BI-события не собираются</td></tr>';
    }

    const canvas = $('devicesChart');
    if (!canvas || typeof Chart === 'undefined') return;

    const byType = new Map();
    for (const r of sorted) {
        byType.set(r.device_type, (byType.get(r.device_type) || 0) + r.views);
    }

    if (byType.size === 0) {
        if (devicesChartInstance) { devicesChartInstance.destroy(); devicesChartInstance = null; }
        setChartEmpty('devicesChartBox', 'Данные не поступают: устройства не собираются');
        return;
    }

    if (devicesChartInstance) devicesChartInstance.destroy();
    devicesChartInstance = new Chart(canvas.getContext('2d'), {
        type: 'bar',
        data: {
            labels: [...byType.keys()],
            datasets: [{
                data: [...byType.values()],
                backgroundColor: ['#4a8aff', '#34d399', '#fbbf24', '#94a3b8'],
                borderRadius: 6,
            }],
        },
        options: {
            indexAxis: 'y',
            responsive: true,
            maintainAspectRatio: false,
            plugins: { legend: { display: false } },
            scales: {
                x: {
                    ticks: { color: '#8a9ab5', precision: 0 },
                    grid: { color: 'rgba(70,130,255,.08)' },
                },
                y: { ticks: { color: '#c0cee8' }, grid: { display: false } },
            },
        },
    });
}

async function loadFunnel() {
    const host = $('funnelChart');
    if (!host) return;

    let steps = [];
    try {
        const data = await api(`/admin/api/bi/funnel?range=${encodeURIComponent(currentRange)}`);
        steps = Array.isArray(data.steps) ? data.steps : [];
    } catch (e) {
        if (e.status === 401) return;
        host.innerHTML = `<div class="empty-state">Ошибка загрузки: ${escapeHtml(e.message)}</div>`;
        return;
    }

    if (!steps.length || steps.every((s) => !Number(s.events))) {
        host.innerHTML = '<div class="empty-state">Данные не поступают: воронка не собирается</div>';
        return;
    }

    host.innerHTML = steps.map((s) => {
        const events = Number(s.events) || 0;
        // Бэкенд уже отдаёт conv_pct — конверсию к первому шагу воронки.
        const pct = Math.max(0, Math.min(100, Number(s.conv_pct) || 0));
        return `
            <div class="funnel-step">
                <span class="funnel-step-label">${escapeHtml(s.label || s.step)}</span>
                <div class="funnel-bar-track">
                    <div class="funnel-bar" style="width:${pct}%"></div>
                </div>
                <span class="funnel-step-value">
                    ${formatNumber(events)}
                    <small>(${s.conv_pct}%)</small>
                </span>
            </div>`;
    }).join('');
}

// ═══════════════════════════════════════════════════════════════════════
// BI: SECURITY
// ═══════════════════════════════════════════════════════════════════════

async function loadBiSecurity() {
    await Promise.all([loadSecurityChart(), loadActiveIps()]);
}

async function loadSecurityChart() {
    const tbody = $('securityTable')?.querySelector('tbody');
    setChartEmpty('securityChartBox', null);

    let list = [];
    try {
        const rows = await api(`/admin/api/bi/security?range=${encodeURIComponent(currentRange)}`);
        list = Array.isArray(rows) ? rows : [];
    } catch (e) {
        if (e.status === 401) return;
        if (tbody) tbody.innerHTML = `<tr><td colspan="4" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
        setChartEmpty('securityChartBox', `Ошибка: ${e.message}`);
        return;
    }

    const byDate = new Map();
    for (const r of list) {
        const cur = byDate.get(r.date) || { attack: 0, bot: 0 };
        if (r.severity === 'attack') cur.attack += Number(r.events) || 0;
        else cur.bot += Number(r.events) || 0;
        byDate.set(r.date, cur);
    }
    const dates = [...byDate.keys()].sort();

    const byKind = new Map();
    for (const r of list) {
        const key = `${r.kind}|${r.severity}`;
        const cur = byKind.get(key) || {
            kind: r.kind, severity: r.severity, events: 0, unique_ips: 0,
        };
        cur.events += Number(r.events) || 0;
        cur.unique_ips += Number(r.unique_ips) || 0;
        byKind.set(key, cur);
    }
    const sorted = [...byKind.values()].sort((a, b) => b.events - a.events);

    if (false && tbody) {
        tbody.innerHTML = sorted.length
            ? sorted.map((r) => `
                <tr>
                    <td><code>${escapeHtml(r.kind)}</code></td>
                    <td><span class="badge ${r.severity === 'attack' ? 'bad' : ''}">${escapeHtml(r.severity)}</span></td>
                    <td class="num">${formatNumber(r.events)}</td>
                    <td class="num">${formatNumber(r.unique_ips)}</td>
                </tr>`).join('')
            : '<tr><td colspan="4" class="empty">Данные не поступают: события безопасности не собираются</td></tr>';
    }

    const canvas = $('securityChart');
    if (!canvas || typeof Chart === 'undefined') return;

    if (!dates.length) {
        if (securityChartInstance) { securityChartInstance.destroy(); securityChartInstance = null; }
        setChartEmpty('securityChartBox', 'Данные не поступают: безопасность не собирается');
        return;
    }

    if (securityChartInstance) securityChartInstance.destroy();
    securityChartInstance = new Chart(canvas.getContext('2d'), {
        type: 'bar',
        data: {
            labels: dates,
            datasets: [
                {
                    label: 'Атаки',
                    data: dates.map((d) => byDate.get(d).attack),
                    backgroundColor: 'rgba(248,113,113,.7)',
                    borderRadius: 4,
                },
                {
                    label: 'Боты/сканеры',
                    data: dates.map((d) => byDate.get(d).bot),
                    backgroundColor: 'rgba(251,191,36,.6)',
                    borderRadius: 4,
                },
            ],
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            plugins: { legend: { labels: { color: '#c0cee8' } } },
            scales: {
                x: {
                    stacked: true,
                    ticks: { color: '#8a9ab5' },
                    grid: { color: 'rgba(70,130,255,.08)' },
                },
                y: {
                    stacked: true,
                    beginAtZero: true,
                    ticks: { color: '#8a9ab5', precision: 0 },
                    grid: { color: 'rgba(70,130,255,.08)' },
                },
            },
        },
    });
}

async function loadActiveIps() {
    const tbody = $('activeIpsTable')?.querySelector('tbody');
    if (!tbody) return;

    let data = [];
    try {
        data = await api('/admin/api/security/active-ips');
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
        return;
    }

    if (!Array.isArray(data) || data.length === 0) {
        tbody.innerHTML = '<tr><td colspan="6" class="empty">Нет активных IP</td></tr>';
        return;
    }

    tbody.innerHTML = data.map((ip) => {
        const blocked = ip.is_blocked;
        const reason = ip.block_reason ? escapeAttr(ip.block_reason) : '';
        return `
            <tr>
                <td><code>${escapeHtml(ip.ip)}</code></td>
                <td>${escapeHtml(ip.country || '')}</td>
                <td class="num">${formatNumber(ip.hits)}</td>
                <td><time datetime="${escapeAttr(String(ip.last_seen || ''))}">${escapeHtml(formatTime(ip.last_seen))}</time></td>
                <td><small title="${escapeAttr(ip.user_agent || '')}">${escapeHtml(truncate(ip.user_agent || '', 30))}</small></td>
                <td class="actions">
                    ${blocked
                        ? `<span class="badge bad" title="${reason}">Заблокирован</span>
                           <button type="button" data-action="unblock-ip" data-ip="${escapeAttr(ip.ip)}">Разблокировать</button>`
                        : `<button type="button" data-action="block-ip" data-ip="${escapeAttr(ip.ip)}" class="danger">Блок</button>`}
                </td>
            </tr>`;
    }).join('');
}

async function blockIp(ip) {
    if (!confirm(`Заблокировать IP ${ip} на 24 часа?`)) return;
    try {
        await api('/admin/api/security/block', {
            method: 'POST',
            body: { ip, reason: 'Manual block', duration_secs: 86400 },
        });
        toast(`IP ${ip} заблокирован`, 'ok');
        await loadActiveIps();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка блокировки: ${e.message}`, 'error');
    }
}

async function unblockIp(ip) {
    if (!confirm(`Снять блокировку с IP ${ip}?`)) return;
    try {
        await api('/admin/api/security/unblock', { method: 'POST', body: { ip } });
        toast(`Блокировка снята: ${ip}`, 'ok');
        await loadActiveIps();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка разблокировки: ${e.message}`, 'error');
    }
}

// ═══════════════════════════════════════════════════════════════════════
// NEWS + INLINE COMMENTS (merged view)
// ═══════════════════════════════════════════════════════════════════════

async function loadNews() {
    const tbl = $('newsTable');
    const tbody = tbl?.querySelector('tbody');
    if (!tbody) return;

    try {
        const data = await api('/admin/api/news');
        tbl._cache = Array.isArray(data) ? data : [];
        if (!tbl._cache.length) {
            tbody.innerHTML = '<tr><td colspan="5" class="empty">Новостей нет</td></tr>';
            return;
        }
        tbody.innerHTML = tbl._cache.map((n) => {
            const expanded = expandedNews.has(n.slug);
            return `
            <tr class="news-row${expanded ? ' expanded' : ''}" data-news-slug="${escapeAttr(n.slug)}" tabindex="0" aria-expanded="${expanded}">
                <td><code>${escapeHtml(n.slug)}</code></td>
                <td>${escapeHtml(n.title || n.title_ru || '')}</td>
                <td><time datetime="${escapeAttr(n.published_at || '')}">${escapeHtml(formatTime(n.published_at))}</time></td>
                <td>${n.is_published ? '<span class="badge ok">Опубликовано</span>' : '<span class="badge">Черновик</span>'}</td>
                <td class="actions">
                    <button type="button" data-action="toggle-news-comments" data-slug="${escapeAttr(n.slug)}">💬</button>
                    <button type="button" data-action="edit-news" data-id="${escapeAttr(n.slug)}">✎</button>
                    <button type="button" data-action="delete-news" data-id="${escapeAttr(n.slug)}" class="danger">✗</button>
                </td>
            </tr>
            ${expanded ? `<tr class="news-comments-row"><td colspan="5"><div class="news-comments-panel" data-comments-for="${escapeAttr(n.slug)}"></div></td></tr>` : ''}`;
        }).join('');

        for (const slug of expandedNews) {
            await renderNewsComments(slug);
        }
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка загрузки: ${escapeHtml(e.message)}</td></tr>`;
    }
}

async function toggleNewsComments(slug) {
    if (expandedNews.has(slug)) {
        expandedNews.delete(slug);
    } else {
        expandedNews.add(slug);
    }
    const tbl = $('newsTable');
    const tbody = tbl?.querySelector('tbody');
    if (!tbody) return;
    const row = tbody.querySelector(`tr.news-row[data-news-slug="${CSS.escape(slug)}"]`);
    if (!row) return;
    const expanded = expandedNews.has(slug);
    row.classList.toggle('expanded', expanded);
    row.setAttribute('aria-expanded', String(expanded));
    const next = row.nextElementSibling;
    if (expanded) {
        if (!next || !next.classList.contains('news-comments-row')) {
            const tr = document.createElement('tr');
            tr.className = 'news-comments-row';
            tr.innerHTML = `<td colspan="5"><div class="news-comments-panel" data-comments-for="${escapeAttr(slug)}"></div></td>`;
            row.after(tr);
        }
        await renderNewsComments(slug);
    } else if (next && next.classList.contains('news-comments-row')) {
        next.remove();
    }
}

async function renderNewsComments(slug) {
    const host = document.querySelector(`[data-comments-for="${CSS.escape(slug)}"]`);
    if (!host) return;
    host.innerHTML = '<div class="empty-state">Загрузка комментариев…</div>';

    let comments = [];
    try {
        comments = await api(`/admin/api/comments?status=all&news_slug=${encodeURIComponent(slug)}`);
        if (!Array.isArray(comments)) comments = [];
    } catch (e) {
        if (e.status === 401) return;
        host.innerHTML = `<div class="error-state">Не удалось загрузить комментарии: ${escapeHtml(e.message)}</div>`;
        return;
    }
    newsCommentsCache.set(slug, comments);

    if (!comments.length) {
        host.innerHTML = `<div class="empty-state">Комментариев к этой новости нет.</div>${replyFormHtml(slug)}`;
        return;
    }

    host.innerHTML = comments.map((c) => `
        <article class="comment-inline" data-id="${c.id}">
            <header>
                <span class="who">${escapeHtml(c.author_name || 'Аноним')}</span>
                <span class="when">${escapeHtml(formatTime(c.created_at))}</span>
                <span class="badge ${c.status === 'approved' ? 'ok' : (c.status === 'rejected' ? 'bad' : '')}">${escapeHtml(c.status)}</span>
                <code>${escapeHtml(c.author_email || '')}</code>
                ${c.parent_id != null ? `<span class="badge">ответ #${c.parent_id}</span>` : ''}
            </header>
            <div class="body">${escapeHtml(c.body)}</div>
            <div class="actions">
                ${c.status !== 'approved' ? `<button type="button" data-action="approve-comment" data-id="${c.id}" data-slug="${escapeAttr(slug)}" class="primary">Одобрить</button>` : ''}
                ${c.status !== 'rejected' ? `<button type="button" data-action="reject-comment" data-id="${c.id}" data-slug="${escapeAttr(slug)}" class="danger">Отклонить</button>` : ''}
                <button type="button" data-action="reply-comment" data-id="${c.id}" data-slug="${escapeAttr(slug)}">Ответить</button>
            </div>
            <form class="inline-reply-form" data-reply-form="${c.id}" hidden>
                <textarea name="body" rows="3" placeholder="Ответ на комментарий…" required></textarea>
                <div class="form-actions">
                    <button type="button" data-action="cancel-reply" data-id="${c.id}">Отмена</button>
                    <button type="submit" class="primary">Отправить ответ</button>
                </div>
            </form>
        </article>`).join('') + replyFormHtml(slug);

    host.querySelectorAll('form[data-reply-form]').forEach((form) => {
        form.addEventListener('submit', (e) => {
            e.preventDefault();
            const body = form.elements.body.value.trim();
            if (!body) return;
            replyComment(Number(form.dataset.replyForm), body, slug);
        });
    });
    const newForm = host.querySelector('form[data-new-comment]');
    if (newForm) {
        newForm.addEventListener('submit', (e) => {
            e.preventDefault();
            const body = newForm.elements.body.value.trim();
            if (!body) return;
            replyComment(null, body, slug);
            newForm.reset();
        });
    }
}

function replyFormHtml(slug) {
    return `
        <form class="inline-reply-form" data-new-comment>
            <textarea name="body" rows="2" placeholder="Ответ от имени администратора…" required></textarea>
            <div class="form-actions">
                <button type="submit" class="primary">Отправить ответ</button>
            </div>
        </form>`;
}

function slugify(str) {
    // Только a-z, 0-9 и дефис, как требует backend (is_valid_slug).
    let out = String(str || '')
        .toLowerCase()
        .replace(/[^a-z0-9\u0400-\u04ff]+/g, '-')   // разделители
        .replace(/^-+|-+$/g, '');
    // Транслитерация кириллицы в латиницу
    const map = {
        'а':'a','б':'b','в':'v','г':'g','д':'d','е':'e','ё':'e','ж':'zh',
        'з':'z','и':'i','й':'y','к':'k','л':'l','м':'m','н':'n','о':'o',
        'п':'p','р':'r','с':'s','т':'t','у':'u','ф':'f','х':'h','ц':'ts',
        'ч':'ch','ш':'sh','щ':'sch','ъ':'','ы':'y','ь':'','э':'e','ю':'yu','я':'ya'
    };
    out = out.replace(/[а-яё]/g, (ch) => map[ch] || '');
    // Убираем всё, что не a-z0-9-
    out = out.replace(/[^a-z0-9-]+/g, '-').replace(/-+/g, '-').replace(/^-+|-+$/g, '');
    return out.slice(0, 128);
}

function resetNewsImagePreview() {
    const input = $('newsImageInput');
    const wrap = $('newsImagePreviewWrap');
    const img = $('newsImagePreview');
    if (input) input.value = '';
    if (wrap) wrap.hidden = true;
    if (img) img.removeAttribute('src');
}

function showNewsImagePreview(src) {
    const wrap = $('newsImagePreviewWrap');
    const img = $('newsImagePreview');
    if (!wrap || !img || !src) return;
    img.src = src;
    wrap.hidden = false;
}

function openNewsEditor(news) {
    const dlg = $('newsEditor');
    const form = $('newsForm');
    if (!dlg || !form) return;

    const isEdit = Boolean(news);
    $('newsEditorTitle').textContent = isEdit ? 'Редактировать новость' : 'Новая новость';

    form.reset();
    resetNewsImagePreview();

    if (isEdit) {
        form.elements.slug.value = news.slug || '';
        // Backend хранит title_ru/body_ru; свободная форма отображает их.
        form.elements.title.value = news.title || news.title_ru || '';
        form.elements.body.value = news.body || news.body_ru || '';
        // Дата в форме больше не вводится вручную: при редактировании
        // сохраняем существующую, при создании проставляется текущая.
        form._existingPublishedAt = news.published_at || '';
        form.elements.is_published.checked = Boolean(news.is_published);

        // Картинка хранится в БД как image_path, а отдаётся по
        // public-эндпоинту /api/news/{slug}/image.
        const existingImage = news.image_path
            ? `/api/news/${encodeURIComponent(news.slug || '')}/image`
            : (news.image_url || news.image || '');
        form._existingImage = existingImage;
        showNewsImagePreview(existingImage);
    } else {
        form._existingImage = '';
        form._existingPublishedAt = '';
    }

    form._isEdit = isEdit;
    form._id = isEdit ? news.id : null;
    dlg.showModal();
}

async function submitNews(form) {
    const btn = form.querySelector('button[type="submit"]');
    if (btn) btn.disabled = true;

    try {
        const slug = form.elements.slug.value.trim();
        const title = form.elements.title.value.trim();
        const body = form.elements.body.value.trim();
        if (!slug) {
            toast('Укажите идентификатор новости', 'error');
            return;
        }

        // Backend-контракт: база хранит title_ru/en/zh и body_ru/en/zh.
        // Свободная форма пишет один текст во все локали — перевод на
        // нужный язык делает пользовательский фронтенд.
        const publishedAt = form._existingPublishedAt
            || new Date().toISOString().slice(0, 10);

        const payload = {
            slug,
            category_key: 'benchmark',
            title_ru: title,
            title_en: title,
            title_zh: title,
            body_ru: body,
            body_en: body,
            body_zh: body,
            published_at: publishedAt,
            is_published: form.elements.is_published.checked,
        };

        const fileInput = form.elements.image;
        const imageToRemove = form._removeImage === true;
        const hasFile = fileInput && fileInput.files && fileInput.files.length > 0;

        if (hasFile) {
            // Отдельный multipart-эндпоинт для загрузки изображения.
            const fd = new FormData();
            fd.append('file', fileInput.files[0]);
            const uploaded = await api('/admin/api/news/image', { method: 'POST', body: fd });
            const imagePath = uploaded && uploaded.image_path ? uploaded.image_path : null;
            if (!imagePath) {
                toast('Не удалось загрузить изображение', 'error');
                return;
            }
            payload.image_path = imagePath;
        } else if (imageToRemove) {
            payload.image_path = null;
        } else if (form._existingImage && !imageToRemove) {
            // Без изменений — оставляем текущий image_path в БД.
            const old = ($('newsTable')?._cache || []).find((n) => n.slug === slug);
            payload.image_path = old?.image_path ?? null;
        } else {
            payload.image_path = null;
        }

        if (form._isEdit && form._id != null) {
            await api(`/admin/api/news/${encodeURIComponent(form._id)}`, {
                method: 'PUT',
                body: payload,
            });
        } else {
            await api('/admin/api/news', { method: 'POST', body: payload });
        }

        $('newsEditor').close();
        toast('Сохранено', 'ok');
        await loadNews();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    } finally {
        if (btn) btn.disabled = false;
    }
}

async function deleteNews(slug) {
    const tbl = $('newsTable');
    const item = (tbl?._cache || []).find((n) => n.slug === slug);
    if (!item || item.id == null) {
        toast('Не удалось определить ID новости', 'error');
        return;
    }
    if (!confirm(`Удалить новость ${slug}?`)) return;
    try {
        await api(`/admin/api/news/${encodeURIComponent(item.id)}`, { method: 'DELETE' });
        toast('Удалено', 'ok');
        await loadNews();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    }
}

// ═══════════════════════════════════════════════════════════════════════
// ARTIFACTS
// ═══════════════════════════════════════════════════════════════════════

async function loadArtifacts() {
    const tbl = $('artifactsTable');
    const tbody = tbl?.querySelector('tbody');
    if (!tbody) return;

    try {
        const data = await api('/admin/api/artifacts');
        tbl._cache = data || [];
        if (!Array.isArray(data) || data.length === 0) {
            tbody.innerHTML = '<tr><td colspan="6" class="empty">Артефактов нет</td></tr>';
            return;
        }
        tbody.innerHTML = data.map((a) => `
            <tr>
                <td><code>${escapeHtml(a.slug)}</code></td>
                <td>${escapeHtml(a.version || '')}</td>
                <td class="num">${formatBytes(a.file_size)}</td>
                <td class="num">${formatNumber(a.download_count)}</td>
                <td><time datetime="${escapeAttr(a.uploaded_at || '')}">${escapeHtml(formatTime(a.uploaded_at))}</time></td>
                <td class="actions">
                    <button type="button" data-action="delete-artifact" data-id="${escapeAttr(a.id)}" data-slug="${escapeAttr(a.slug)}" class="danger">✗</button>
                </td>
            </tr>`).join('');
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка загрузки: ${escapeHtml(e.message)}</td></tr>`;
    }
}

async function handleUpload(form) {
    const fd = new FormData(form);
    const bar = $('uploadProgress');
    const btn = form.querySelector('button[type="submit"]');

    if (bar) { bar.hidden = false; bar.value = 0; }
    if (btn) btn.disabled = true;

    try {
        await uploadWithProgress('/admin/api/artifacts', fd, (loaded, total) => {
            if (bar && total) bar.value = Math.round((loaded / total) * 100);
        });
        form.reset();
        toast('Файл загружен', 'ok');
        await loadArtifacts();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка загрузки: ${e.message}`, 'error');
    } finally {
        if (bar) bar.hidden = true;
        if (btn) btn.disabled = false;
    }
}

async function deleteArtifact(id, slug) {
    if (!confirm(`Удалить артефакт ${slug}?`)) return;
    try {
        await api(`/admin/api/artifacts/${encodeURIComponent(id)}`, { method: 'DELETE' });
        toast('Удалено', 'ok');
        await loadArtifacts();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    }
}

// ═══════════════════════════════════════════════════════════════════════
// COMMENTS (dedicated list — kept for the "Комментарии" tab)
// ═══════════════════════════════════════════════════════════════════════

async function loadComments(status) {
    currentCommentFilter = status || 'pending';
    const host = $('commentsList');
    if (!host) return;

    try {
        const data = await api(`/admin/api/comments?status=${encodeURIComponent(currentCommentFilter)}`);
        if (!Array.isArray(data) || data.length === 0) {
            host.innerHTML = '<div class="empty-state">Комментариев нет</div>';
            return;
        }

        host.innerHTML = data.map((c) => `
            <article class="comment-inline" data-id="${c.id}">
                <header>
                    <span class="who">${escapeHtml(c.author_name)}</span>
                    <span class="when">${escapeHtml(formatTime(c.created_at))}</span>
                    <span class="badge">${escapeHtml(c.status)}</span>
                    <code>${escapeHtml(c.news_slug)}</code>
                </header>
                <div class="body">${escapeHtml(c.body)}</div>
                <div class="actions">
                    ${c.status === 'pending' ? `
                        <button type="button" class="primary" data-action="approve-comment" data-id="${c.id}" data-slug="${escapeAttr(c.news_slug)}">Одобрить</button>
                        <button type="button" class="danger" data-action="reject-comment" data-id="${c.id}" data-slug="${escapeAttr(c.news_slug)}">Отклонить</button>
                    ` : ''}
                    <button type="button" data-action="reply-comment" data-id="${c.id}" data-slug="${escapeAttr(c.news_slug)}">Ответить</button>
                </div>
                <form class="inline-reply-form" data-reply-form="${c.id}" hidden>
                    <textarea name="body" rows="3" placeholder="Ответ на комментарий…" required></textarea>
                    <div class="form-actions">
                        <button type="button" data-action="cancel-reply" data-id="${c.id}">Отмена</button>
                        <button type="submit" class="primary">Отправить ответ</button>
                    </div>
                </form>
            </article>`).join('');

        host.querySelectorAll('form[data-reply-form]').forEach((form) => {
            form.addEventListener('submit', (e) => {
                e.preventDefault();
                const body = form.elements.body.value.trim();
                if (!body) return;
                const slug = form.closest('[data-id]')?.querySelector('code')?.textContent || '';
                replyComment(Number(form.dataset.replyForm), body, slug);
            });
        });
    } catch (e) {
        if (e.status === 401) return;
        host.innerHTML = `<div class="error-state">Ошибка загрузки: ${escapeHtml(e.message)}</div>`;
    }
}

async function approveComment(id, slug) {
    try {
        await api(`/admin/api/comments/${id}/approve`, { method: 'POST' });
        toast('Одобрено', 'ok');
        await refreshCommentsView(slug);
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    }
}

async function rejectComment(id, slug) {
    const row = document.querySelector(`.comment-inline[data-id="${CSS.escape(String(id))}"]`);
    if (row) {
        let form = row.querySelector('.inline-reject-form');
        if (!form) {
            form = document.createElement('form');
            form.className = 'inline-reply-form inline-reject-form';
            form.innerHTML = `
                <input type="text" name="reason" placeholder="Причина отклонения (необязательно)" maxlength="200">
                <div class="form-actions">
                    <button type="button" data-action="cancel-reply" data-id="${id}">Отмена</button>
                    <button type="submit" class="danger">Отклонить комментарий</button>
                </div>`;
            row.appendChild(form);
            form.addEventListener('submit', async (e) => {
                e.preventDefault();
                const reason = form.elements.reason.value.trim();
                try {
                    await api(`/admin/api/comments/${id}/reject`, { method: 'POST', body: { reason } });
                    toast('Отклонено', 'ok');
                    form.remove();
                    await refreshCommentsView(slug);
                } catch (err) {
                    if (err.status === 401) return;
                    toast(`Ошибка: ${err.message}`, 'error');
                }
            });
        }
        form.hidden = false;
        form.elements.reason?.focus();
        return;
    }
}

async function replyComment(id, body, slug) {
    if (!body) return;
    try {
        // Backend: id = 0 означает ответ в корень новости (без родителя),
        // в этом случае вместе с телом передаётся news_slug.
        const payload = { body };
        if (!id) payload.news_slug = slug;
        await api(`/admin/api/comments/${id || 0}/reply`, { method: 'POST', body: payload });
        toast('Ответ добавлен', 'ok');
        await refreshCommentsView(slug);
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    }
}

async function refreshCommentsView(slug) {
    if (currentSection === 'news') {
        if (slug) await renderNewsComments(slug);
        await loadComments(currentCommentFilter);
    }
}

// ═══════════════════════════════════════════════════════════════════════
// CONTACTS / CONSENTS
// ═══════════════════════════════════════════════════════════════════════

function contactKey(c) {
    // У контактов может не быть id — используем составной ключ как fallback.
    return String(c.id ?? `${c.created_at}|${c.email}|${c.subject}`);
}

function isMessageRead(c) {
    return readMessages.has(contactKey(c));
}

function persistReadMessages() {
    localStorage.setItem('lavina_read_messages', Array.from(readMessages).join(','));
}

async function loadContacts() {
    const tbody = $('contactsTable')?.querySelector('tbody');
    const tbl = $('contactsTable');
    if (!tbody) return;
    const filter = ($('messagesFilter')?.value || '').trim().toLowerCase();
    try {
        let data = await api('/admin/api/contacts');
        if (!Array.isArray(data)) data = [];
        if (filter) {
            data = data.filter((c) =>
                String(c.name || '').toLowerCase().includes(filter)
                || String(c.email || '').toLowerCase().includes(filter)
                || String(c.subject || '').toLowerCase().includes(filter));
        }
        const sortMode = ($('contactsSort')?.value || 'date_desc');
        data.sort((a, b) => {
            if (sortMode === 'date_asc') return String(a.created_at || '').localeCompare(String(b.created_at || ''));
            if (sortMode === 'name_asc') return String(a.name || '').localeCompare(String(b.name || ''), 'ru');
            if (sortMode === 'subject_asc') return String(a.subject || '').localeCompare(String(b.subject || ''), 'ru');
            return String(b.created_at || '').localeCompare(String(a.created_at || ''));
        });
        tbl._cache = data;
        tbody.innerHTML = data.length
            ? data.map((c) => {
                const k = contactKey(c);
                const unread = !isMessageRead(c);
                return `
                <tr class="contact-row${unread ? ' unread' : ''}" data-contact-key="${escapeAttr(k)}" tabindex="0">
                    <td>${escapeHtml(formatTime(c.created_at))}</td>
                    <td>${escapeHtml(c.name)}</td>
                    <td><a href="mailto:${escapeAttr(c.email)}" data-stop-click>${escapeHtml(c.email)}</a></td>
                    <td>${escapeHtml(c.subject)}</td>
                    <td>${escapeHtml(truncate(c.message, 160))}${unread ? ' <span class="badge new">новое</span>' : ''}</td>
                    <td>
                        <button type="button" data-action="open-contact" data-id="${escapeAttr(k)}" class="primary">Открыть</button>
                        <button type="button" class="danger" data-delete-contact="${escapeAttr(c.id)}">Удалить</button>
                    </td>
                </tr>`;
            }).join('')
            : '<tr><td colspan="6" class="empty">Сообщений нет</td></tr>';
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
    }
}

function openContactModal(key) {
    const item = (($('contactsTable')?._cache) || []).find((c) => contactKey(c) === key);
    if (!item) {
        toast('Сообщение не найдено', 'error');
        return;
    }

    $('contactViewerName').textContent = item.name || '—';
    $('contactViewerEmail').textContent = item.email || '—';
    $('contactViewerEmail').title = item.email || '';
    $('contactViewerSubject').textContent = item.subject || '—';
    $('contactViewerDate').textContent = formatTime(item.created_at);
    $('contactViewerBody').textContent = item.message || '';

    // Помечаем прочитанным только в момент открытия конкретного сообщения.
    if (!isMessageRead(item)) {
        readMessages.add(contactKey(item));
        persistReadMessages();

        try {
            pollInbox().catch(() => {});
        } catch { /* ignore */ }

        // Обновляем визуально список, не сбивая фокус и фильтр.
        loadContacts().catch(() => {});
    }

    $('contactViewer').showModal();
}

async function loadConsents() {
    const tbody = $('consentsTable')?.querySelector('tbody');
    if (!tbody) return;

    let rows;
    try {
        const needle = ($('consentSearch')?.value || '').trim();
        const qs = needle ? `?q=${encodeURIComponent(needle)}` : '';
        rows = await api(`/admin/api/consents${qs}`);
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = '<tr><td colspan="9" class="empty-state">Не удалось загрузить согласия</td></tr>';
        return;
    }

    if (!rows || rows.length === 0) {
        tbody.innerHTML = '<tr><td colspan="9" class="empty-state">Согласий пока нет</td></tr>';
        return;
    }

    tbody.innerHTML = rows.map((c) => {
        const revoked = Boolean(c.revoked_at);
        const status = revoked
            ? `<span style="color:#f87171">отозвано ${escapeHtml(String(c.revoked_at).slice(0, 10))}</span>`
            : '<span style="color:#34d399">активно</span>';
        return `<tr>
            <td class="num">${c.id}</td>
            <td>${escapeHtml(c.consent_type || '')}</td>
            <td>${escapeHtml(c.contact_email || '—')}</td>
            <td><code>${escapeHtml((c.subject_ref || '').slice(0, 16))}</code></td>
            <td>${escapeHtml(c.form_ref || '')}</td>
            <td>${escapeHtml(c.policy_version || '')}</td>
            <td>${escapeHtml(String(c.created_at || '').slice(0, 19))}</td>
            <td>${status}</td>
            <td>
                ${revoked ? '' : `<button type="button" class="btn" data-consent-revoke="${c.id}">Отозвать</button>`}
                <button type="button" class="btn danger" data-consent-erase="${c.id}">Удалить данные</button>
            </td>
        </tr>`;
    }).join('');
}

document.addEventListener('click', async (event) => {
    const delContact = event.target.closest('[data-delete-contact]');
    if (delContact) {
        const id = delContact.dataset.deleteContact;
        if (!window.confirm('Удалить это сообщение безвозвратно?')) return;
        try {
            await api(`/admin/api/contacts/${id}`, {method: 'DELETE'});
            toast('Сообщение удалено');
            await loadContacts();
        } catch (e) {
            toast('Не удалось удалить сообщение', 'error');
        }
        return;
    }
    if (event.target.closest('#contactsRefresh')) { await loadContacts(); return; }
    if (event.target.closest('#contactsSort')) { await loadContacts(); return; }
    const cleanBtn = event.target.closest('[data-disk-clean]');
    if (cleanBtn) {
        const kind = cleanBtn.dataset.diskClean;
        if (!window.confirm('Выполнить очистку? Действие необратимо.')) return;
        try {
            const res = await api(`/admin/api/maintenance/cleanup?kind=${encodeURIComponent(kind)}`,
                                  {method: 'POST', body: '{}'});
            const box = $('diskCleanResult');
            if (box) box.textContent = `Удалено записей: ${res.deleted ?? 0}. Освобождено: ${res.freed_bytes ? (res.freed_bytes / 1048576).toFixed(2) + ' МБ' : '—'}`;
            toast('Очистка выполнена');
        } catch (e) {
            toast('Не удалось выполнить очистку', 'error');
        }
        return;
    }
    if (event.target.closest('#consentSearchBtn')) { await loadConsents(); return; }
    if (event.target.closest('#consentResetBtn')) {
        const input = $('consentSearch');
        if (input) input.value = '';
        await loadConsents();
        return;
    }
    const revoke = event.target.closest('[data-consent-revoke]');
    const erase = event.target.closest('[data-consent-erase]');
    if (!revoke && !erase) return;

    if (erase) {
        const id = erase.dataset.consentErase;
        if (!window.confirm('Удалить запись согласия и связанные данные субъекта?')) return;
        try {
            await api(`/admin/api/consents/${id}/erase`, {method: 'POST', body: '{}'});
            toast('Данные субъекта удалены');
            await loadConsents();
        } catch (e) {
            toast('Не удалось удалить данные', 'error');
        }
        return;
    }

    if (revoke) {
        const id = revoke.dataset.consentRevoke;
        try {
            await api(`/admin/api/consents/${id}/revoke`, {method: 'POST', body: '{}'});
            toast('Согласие отозвано');
            await loadConsents();
        } catch (e) {
            toast('Не удалось отозвать согласие', 'error');
        }
    }
});

// ═══════════════════════════════════════════════════════════════════════
// CONSOLE (SSE)
// ═══════════════════════════════════════════════════════════════════════

function setConsoleStatus(kind, text) {
    const el = $('consoleStatus');
    if (!el) return;
    el.className = `console-status ${kind}`;
    el.textContent = text;
}

function startLogsSSE() {
    if (eventSource) return;
    const out = $('consoleOutput');
    if (!out) return;

    if (consoleGiveUp) return;
    if (consoleErrorCount >= SSE_MAX_RETRIES) {
        consoleGiveUp = true;
        setConsoleStatus('off', 'остановлено');
        appendConsoleLine('--- Поток логов недоступен. Проверьте /admin/api/logs или journalctl -u lavina -f ---', 'error');
        return;
    }

    if (out.querySelector('.empty')) {
        out.innerHTML = '<div class="empty">Подключение к логам…</div>';
    }

    setConsoleStatus('retry', 'подключение…');

    eventSource = new EventSource('/admin/api/logs');

    eventSource.onopen = () => {
        consoleErrorCount = 0;
        setConsoleStatus('live', 'live');
        appendConsoleLine('--- Подключено к живому потоку логов ---', 'info');
        handleConsoleFilter();
    };

    // Backend отправляет события с именем `log` (event: log), поэтому
    // слушаем именно его, а не стандартный `onmessage` (message) —
    // иначе поток бы не отображался.
    const handleLogEvent = (event) => {
        const raw = event.data;
        const colorClass = classifyLine(raw);
        const level = logLevelOf(raw);
        const kind = logKindOf(raw);
        const line = { text: raw, colorClass, level, kind };

        pushConsoleBuffer(line);
        maybeRaiseThreatToast(raw, colorClass);

        if (consolePaused) return;
        if (consoleFilterText && !raw.toLowerCase().includes(consoleFilterText.toLowerCase())) return;
        if (!consoleMatchesLevel(raw)) return;
        renderConsoleLine(line);
    };
    eventSource.addEventListener('log', handleLogEvent);

    eventSource.onerror = () => {
        if (eventSource && eventSource.readyState === EventSource.CLOSED) {
            consoleErrorCount += 1;
            setConsoleStatus('off', `закрыто (${consoleErrorCount}/${SSE_MAX_RETRIES})`);
            appendConsoleLine(`--- Соединение закрыто, переподключение… (попытка ${consoleErrorCount}/${SSE_MAX_RETRIES}) ---`, 'error');
            stopLogsSSE(false);
            if (consoleErrorCount >= SSE_MAX_RETRIES) {
                consoleGiveUp = true;
                setConsoleStatus('off', 'остановлено');
                appendConsoleLine('--- Переподключения остановлены. Проверьте, что /admin/api/logs отдаёт text/event-stream, или запустите journalctl -u lavina -f ---', 'error');
                return;
            }
            clearTimeout(consoleReconnectTimer);
            consoleReconnectTimer = setTimeout(() => {
                if (currentSection === 'security-bi' && isAuthenticated) startLogsSSE();
            }, 3000 * consoleErrorCount);
        } else if (!consoleGiveUp) {
            setConsoleStatus('retry', 'переподключение…');
        }
    };
}

function stopLogsSSE(resetStatus = true) {
    clearTimeout(consoleReconnectTimer);
    consoleReconnectTimer = null;
    if (eventSource) {
        eventSource.close();
        eventSource = null;
    }
    if (resetStatus) setConsoleStatus('off', 'отключено');
}

async function testLogsEndpoint() {
    appendConsoleLine('--- Проверка /admin/api/logs ---', 'info');
    try {
        const res = await fetch('/admin/api/logs', {
            credentials: 'same-origin',
            headers: { Accept: 'text/event-stream' },
            cache: 'no-store',
        });
        const ct = res.headers.get('content-type') || '(нет)';
        appendConsoleLine(`HTTP ${res.status}, Content-Type: ${ct}`, res.ok && ct.includes('text/event-stream') ? 'info' : 'warn');
        try { await res.body?.cancel(); } catch (e) {}
        if (!res.ok) {
            appendConsoleLine('--- Endpoint вернул ошибку; см. статус выше ---', 'error');
        } else if (!ct.includes('text/event-stream')) {
            appendConsoleLine('--- Endpoint не отдаёт text/event-stream: SSE не работает, используйте journalctl -u lavina -f ---', 'error');
        } else {
            appendConsoleLine('--- Endpoint корректный. Перезапустите подключение кнопкой «Очистить» + переходом в раздел ---', 'info');
        }
    } catch (e) {
        appendConsoleLine(`--- Сетевая ошибка: ${e.message} ---`, 'error');
    }
}

function classifyLine(text) {
    if (!text) return '';
    // tracing-subscriber в .json() отдаёт уровень либо как "level":"ERROR",
    // либо pretty-printed "level": "ERROR"; пользовательские поля при этом
    // лежат в объекте fields.
    let level = '';
    try {
        const parsed = JSON.parse(text);
        level = String(parsed.level || parsed.fields?.level || '');
    } catch { /* не JSON — используем подстрочный поиск ниже */ }
    if (!level) {
        if (text.includes('"level":"ERROR"') || text.includes('"level": "ERROR"')) level = 'ERROR';
        else if (text.includes('"level":"WARN"') || text.includes('"level": "WARN"')) level = 'WARN';
        else if (text.includes('"level":"INFO"') || text.includes('"level": "INFO"')) level = 'INFO';
    }
    if (level === 'ERROR') return 'error';
    if (level === 'WARN') return 'warn';
    if (level === 'INFO') return 'info';
    return '';
}

let lastThreatToastAt = 0;

function maybeRaiseThreatToast(raw, colorClass) {
    if (colorClass !== 'error' && colorClass !== 'warn') return;

    let parsed;
    try { parsed = JSON.parse(raw); } catch { return; }
    if (!parsed) return;

    // В tracing JSON пользовательские поля находятся в `fields`; в других
    // форматах `kind`/`threats` могут быть на верхнем уровне.
    const fields = parsed.fields || {};
    const kind = parsed.kind || fields.kind;
    if (kind !== 'threat') return;

    const now = Date.now();
    if (now - lastThreatToastAt < 8000) return;
    lastThreatToastAt = now;

    const rawThreats = Array.isArray(parsed.threats) ? parsed.threats : fields.threats;
    const threats = Array.isArray(rawThreats)
        ? rawThreats.map(String).join(', ')
        : 'активность';
    const ip = parsed.ip || fields.ip || '';
    toast(`⚠ ${threats}${ip ? ` — ${ip}` : ''}`, 'error');
}

function pushConsoleBuffer(line) {
    consoleLines.push(line);
    if (consoleLines.length > MAX_CONSOLE_BUFFER) {
        consoleLines.splice(0, consoleLines.length - MAX_CONSOLE_BUFFER);
    }
}

function formatLogTime(ts) {
    if (!ts) return '';
    const d = new Date(ts);
    if (Number.isNaN(d.getTime())) return '';
    const p = (n, w = 2) => String(n).padStart(w, '0');
    return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}`;
}

function logLevelOf(raw) {
    try {
        const parsed = JSON.parse(raw);
        return String(parsed.level || parsed.fields?.level || '').toUpperCase();
    } catch { return ''; }
}

function logKindOf(raw) {
    try {
        const parsed = JSON.parse(raw);
        return String(parsed.kind || parsed.fields?.kind || '').toLowerCase();
    } catch { return ''; }
}

function highlightTokens(msgEl, text) {
    if (!text) return;
    // Паттерны: IPv4/IPv6, путь (/...), query (?a=b&...)
    const pattern = /\b\d{1,3}(?:\.\d{1,3}){3}\b|\b[a-fA-F0-9:]{2,}:+[a-fA-F0-9:]{2,}\b|\/[A-Za-z0-9_\-./]+|\?[A-Za-z0-9_\-.=&%+]+/g;
    let last = 0;
    let m;
    const frag = document.createDocumentFragment();
    let matched = false;
    while ((m = pattern.exec(text))) {
        matched = true;
        if (m.index > last) frag.appendChild(document.createTextNode(text.slice(last, m.index)));
        const span = document.createElement('span');
        span.className = 'log-token';
        span.textContent = m[0];
        span.dataset.type = m[0].startsWith('/') || m[0].startsWith('?') ? 'path' : 'ip';
        frag.appendChild(span);
        last = m.index + m[0].length;
    }
    if (matched) {
        if (last < text.length) frag.appendChild(document.createTextNode(text.slice(last)));
        msgEl.appendChild(frag);
    } else {
        msgEl.textContent = text;
    }
}

function buildLogElement(raw) {
    const wrap = document.createElement('div');
    wrap.className = 'console-line';

    let parsed = null;
    try { parsed = JSON.parse(raw); } catch { parsed = null; }

    if (!parsed || typeof parsed !== 'object') {
        wrap.textContent = raw;
        return wrap;
    }

    const fields = (parsed.fields && typeof parsed.fields === 'object') ? parsed.fields : {};
    const level = String(parsed.level || fields.level || '').toUpperCase();
    const kind = String(parsed.kind || fields.kind || '').toLowerCase();
    const message = String(fields.message || parsed.message || '');

    wrap.dataset.level = level.toLowerCase();
    wrap.dataset.kind = kind;
    if (kind === 'threat') wrap.classList.add('threat');
    if (kind === 'bot_ranges') wrap.classList.add('bot-ranges');
    if (/sql|database|checkpoint|wal|storage|table|migration/i.test(raw)) wrap.classList.add('db');

    // Уровень → класс выделения
    const levelClass =
        level === 'ERROR' ? 'error'
        : level === 'WARN' ? 'warn'
        : level === 'INFO' ? 'info'
        : level === 'DEBUG' || level === 'TRACE' ? 'debug'
        : '';
    if (levelClass) wrap.classList.add(levelClass);

    const row = document.createElement('div');
    row.className = 'console-row';

    if (parsed.timestamp) {
        const time = document.createElement('span');
        time.className = 'log-time';
        time.textContent = formatLogTime(parsed.timestamp);
        row.appendChild(time);
    }

    if (level) {
        const badge = document.createElement('span');
        badge.className = `log-badge lv-${level.toLowerCase()}`;
        badge.textContent = level;
        row.appendChild(badge);
    }

    const msg = document.createElement('span');
    msg.className = 'log-msg';
    highlightTokens(msg, message || '(без сообщения)');
    row.appendChild(msg);

    wrap.appendChild(row);

    // Метаданные события (кроме message) — человекочитаемые чипы key=value.
    const metaKeys = Object.keys(fields).filter((k) => k !== 'message');
    const meta = document.createElement('div');
    meta.className = 'log-meta';

    metaKeys.forEach((key) => {
        const chip = document.createElement('span');
        chip.className = 'log-chip';
        let value = fields[key];
        if (Array.isArray(value)) value = value.join(', ');
        chip.textContent = `${key}=${value ?? ''}`;
        meta.appendChild(chip);
    });

    // Отдельные top-level поля (кроме служебных) тоже показываем.
    const topKeys = Object.keys(parsed).filter((k) => !['timestamp', 'level', 'message', 'fields', 'target', 'span', 'spans'].includes(k));
    topKeys.forEach((key) => {
        const chip = document.createElement('span');
        chip.className = 'log-chip';
        let value = parsed[key];
        if (Array.isArray(value)) value = value.join(', ');
        chip.textContent = `${key}=${value ?? ''}`;
        meta.appendChild(chip);
    });

    if (meta.childElementCount > 0) wrap.appendChild(meta);

    return wrap;
}

function maybeRenderLevelSeparator(out, level) {
    if (level && level !== lastRenderedLevel) {
        const sep = document.createElement('div');
        sep.className = `console-separator sev-${level.toLowerCase()}`;
        sep.textContent = `── ${level} ──`;
        out.appendChild(sep);
        lastRenderedLevel = level;
    }
}

function renderConsoleLine(line) {
    const out = $('consoleOutput');
    if (!out) return;

    const empty = out.querySelector('.empty');
    if (empty) empty.remove();

    maybeRenderLevelSeparator(out, line.level);

    const lineEl = buildLogElement(line.text);
    lineEl.classList.add(line.colorClass || '');
    out.appendChild(lineEl);

    while (out.childElementCount > MAX_CONSOLE_LINES) {
        out.removeChild(out.firstChild);
    }

    const nearBottom = out.scrollHeight - out.clientHeight - out.scrollTop < 60;
    if (nearBottom) out.scrollTop = out.scrollHeight;
}

function appendConsoleLine(text, type = '') {
    const colorClass = type || classifyLine(text);
    const line = { text, colorClass, level: logLevelOf(text), kind: logKindOf(text) };
    pushConsoleBuffer(line);
    if (consolePaused) return;
    if (consoleFilterText && !text.toLowerCase().includes(consoleFilterText.toLowerCase())) return;
    if (!consoleMatchesLevel(text)) return;
    renderConsoleLine(line);
}

function consoleMatchesLevel(raw) {
    if (!consoleLevelFilter) return true;
    let parsed = null;
    try { parsed = JSON.parse(raw); } catch { return false; }
    const fields = parsed && parsed.fields ? parsed.fields : {};
    const level = String(parsed.level || fields.level || '').toLowerCase();
    const kind = String(parsed.kind || fields.kind || '').toLowerCase();
    if (consoleLevelFilter === 'error') return level === 'error';
    if (consoleLevelFilter === 'warn') return level === 'warn';
    if (consoleLevelFilter === 'threat') return kind === 'threat';
    if (consoleLevelFilter === 'db') return /sql|database|checkpoint|wal|storage|table|migration/i.test(raw);
    if (consoleLevelFilter === 'bot_ranges') return kind === 'bot_ranges';
    return true;
}

/** Источник события: GRETA (Python) или Лавина (Rust). */
function consoleSourceOf(raw) {
    try {
        const p = JSON.parse(raw);
        if (p && p.source === 'greta') return 'greta';
        if (p && (p.module || p.target === 'monitor')) return 'lavina';
    } catch (e) { /* не JSON */ }
    return 'lavina';
}

function consoleMatchesSource(raw) {
    if (!consoleSourceFilter) return true;
    return consoleSourceOf(raw) === consoleSourceFilter;
}

function handleConsoleFilter() {
    const input = $('consoleFilter');
    consoleFilterText = input ? input.value.trim() : '';
    const out = $('consoleOutput');
    if (!out) return;

    out.innerHTML = '';
    lastRenderedLevel = null;
    const filtered = consoleLines.filter((l) =>
        (!consoleFilterText || l.text.toLowerCase().includes(consoleFilterText.toLowerCase()))
        && consoleMatchesLevel(l.text)
        && consoleMatchesSource(l.text)
    );

    if (filtered.length === 0) {
        out.innerHTML = '<div class="empty">Нет строк, соответствующих фильтру.</div>';
        return;
    }

    const tail = filtered.slice(-MAX_CONSOLE_LINES);
    const frag = document.createDocumentFragment();
    tail.forEach((l) => {
        const level = logLevelOf(l.text);
        if (level && level !== lastRenderedLevel) {
            const sep = document.createElement('div');
            sep.className = `console-separator sev-${level.toLowerCase()}`;
            sep.textContent = `── ${level} ──`;
            frag.appendChild(sep);
            lastRenderedLevel = level;
        }
        const el = buildLogElement(l.text);
        el.classList.add(l.colorClass || '');
        el.classList.add('src-' + consoleSourceOf(l.text));
        frag.appendChild(el);
    });
    out.appendChild(frag);
    out.scrollTop = out.scrollHeight;
}

function handleConsolePause() {
    consolePaused = !consolePaused;
    const btn = $('consolePauseBtn');
    if (btn) {
        btn.textContent = consolePaused ? '▶ Продолжить' : '⏸ Пауза';
        btn.classList.toggle('active', consolePaused);
        btn.setAttribute('aria-pressed', String(consolePaused));
    }
    if (!consolePaused) handleConsoleFilter();
}

function handleConsoleClear() {
    consoleLines = [];
    lastRenderedLevel = null;
    const out = $('consoleOutput');
    if (out) out.innerHTML = '<div class="empty">Очищено.</div>';
}

function handleConsoleExport() {
    // Экспортируем то, что сейчас отображается в DOM (видимый буфер),
    // в человекочитаемом текстовом виде.
    const out = $('consoleOutput');
    if (!out) return;
    const lines = [];
    out.querySelectorAll('.console-line').forEach((el) => {
        const time = el.querySelector('.log-time')?.textContent || '';
        const badge = el.querySelector('.log-badge')?.textContent || '';
        const msg = el.querySelector('.log-msg')?.textContent || '';
        const meta = Array.from(el.querySelectorAll('.log-chip'))
            .map((c) => c.textContent)
            .join('  ');
        if (time || badge || msg) {
            lines.push(`[${time}] ${badge.padEnd(6)} ${msg}${meta ? '  | ' + meta : ''}`);
        } else {
            lines.push(el.textContent || '');
        }
    });
    if (!lines.length) {
        toast('Нет строк для экспорта', 'error');
        return;
    }
    const blob = new Blob([lines.join('\n') + '\n'], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `lavina-console-${new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')}.txt`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    toast('Буфер экспортирован', 'ok');
}

function handleConsoleReconnect() {
    consoleErrorCount = 0;
    consoleGiveUp = false;
    stopLogsSSE(false);
    startLogsSSE();
}

// ═══════════════════════════════════════════════════════════════════════
// AUDIT / SESSIONS
// ═══════════════════════════════════════════════════════════════════════

async function loadAudit() {
    const tbody = $('auditTable')?.querySelector('tbody');
    if (!tbody) return;

    const filter = ($('auditFilter')?.value || '').trim();
    const url = filter
        ? `/admin/api/audit?filter=${encodeURIComponent(filter)}`
        : '/admin/api/audit';

    try {
        const data = await api(url);
        tbody.innerHTML = (Array.isArray(data) && data.length)
            ? data.map((a) => `
                <tr>
                    <td>${escapeHtml(formatTime(a.created_at))}</td>
                    <td>${escapeHtml(a.admin_username || '—')}</td>
                    <td><code>${escapeHtml(a.action)}</code></td>
                    <td>${escapeHtml(a.target_kind || '')}${a.target_id != null ? ' #' + escapeHtml(String(a.target_id)) : ''}</td>
                    <td><small>${escapeHtml(truncate(a.payload || '', 60))}</small></td>
                    <td>
                        <code class="ip-hash" data-ip-hash="${escapeHtml(a.ip_hash || '')}"
                            title="Нажмите, чтобы расшифровать IP (перебор известных адресов)"
                            style="cursor:pointer;border-bottom:1px dotted #6f8aa6;">
                            ${escapeHtml(a.ip_hash || '')}
                        </code>
                    </td>
                </tr>`).join('')
            : '<tr><td colspan="6" class="empty">Записей нет</td></tr>';
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
    }
}

async function loadSessions() {
    const tbody = $('sessionsTable')?.querySelector('tbody');
    if (!tbody) return;

    try {
        const data = await api('/admin/api/sessions');
        tbody.innerHTML = (Array.isArray(data) && data.length)
            ? data.map((s) => `
                <tr>
                    <td><code>${escapeHtml(s.token_prefix)}</code></td>
                    <td>${escapeHtml(s.admin_username || '')}</td>
                    <td>${escapeHtml(formatAgo(s.created_at_secs))}</td>
                    <td>${escapeHtml(formatAgo(s.last_seen_secs))}</td>
                    <td>
                        <code class="ip-hash" data-ip-hash="${escapeAttr(s.ip_hash || '')}"
                            title="Нажмите, чтобы расшифровать IP (потребуется пароль)"
                            style="cursor:pointer;border-bottom:1px dotted #6f8aa6;">
                            ${escapeHtml(s.ip_hash || '')}
                        </code>
                    </td>
                    <td><small>${escapeHtml(truncate(s.user_agent || '', 30))}</small></td>
                    <td class="actions">
                        ${s.is_current
                            ? '<span class="badge ok">Текущая</span>'
                            : `<button type="button" data-action="revoke-session" data-prefix="${escapeAttr(s.token_prefix)}" class="danger">Завершить</button>`}
                    </td>
                </tr>`).join('')
            : '<tr><td colspan="7" class="empty">Активных сессий нет</td></tr>';
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="7" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
    }
}

async function revokeSession(prefix) {
    if (!confirm(`Завершить сессию ${prefix}…?`)) return;
    try {
        await api(`/admin/api/sessions/${encodeURIComponent(prefix)}/revoke`, { method: 'POST' });
        toast('Сессия завершена', 'ok');
        await loadSessions();
    } catch (e) {
        if (e.status === 401) return;
        toast(`Ошибка: ${e.message}`, 'error');
    }
}

// ═══════════════════════════════════════════════════════════════════════
// CSV EXPORT
// ═══════════════════════════════════════════════════════════════════════

async function exportCsv(metric) {
    const path = `/admin/api/bi/export?metric=${encodeURIComponent(metric)}&range=${encodeURIComponent(currentRange)}`;

    try {
        const res = await fetch(path, { credentials: 'same-origin', cache: 'no-store' });
        if (res.status === 401) { onUnauthorized(); return; }
        if (!res.ok) {
            toast(`Ошибка экспорта: HTTP ${res.status}`, 'error');
            return;
        }

        const blob = await res.blob();
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `lavina-${metric}-${currentRange}.csv`;
        document.body.appendChild(a);
        a.click();
        a.remove();
        URL.revokeObjectURL(url);
        toast('Файл выгружен', 'ok');
    } catch (e) {
        toast(`Ошибка экспорта: ${e.message}`, 'error');
    }
}

// ═══════════════════════════════════════════════════════════════════════
// EVENT BINDING
// ═══════════════════════════════════════════════════════════════════════

function bindEvents() {
    $('loginForm')?.addEventListener('submit', async (e) => {
        e.preventDefault();
        const errEl = $('loginError');
        if (errEl) errEl.textContent = '';

        const username = $('loginUsername').value.trim();
        const password = $('loginPassword').value;

        if (!username || !password) {
            if (errEl) errEl.textContent = 'Введите логин и пароль';
            return;
        }

        const btn = e.target.querySelector('button[type="submit"]');
        const originalLabel = btn ? btn.textContent : '';
        if (btn) { btn.disabled = true; btn.textContent = 'Вход…'; }

        try {
            await login(username, password);
        } catch (err) {
            if (errEl) errEl.textContent = loginErrorMessage(err);
            const p = $('loginPassword');
            if (p) p.value = '';
        } finally {
            if (btn) { btn.disabled = false; btn.textContent = originalLabel; }
        }
    });

    initPasswordToggle();

    $('logoutBtn')?.addEventListener('click', () => {
        if (confirm('Выйти из админ-панели?')) logout().catch(console.warn);
    });

    document.querySelectorAll('.sidebar a[data-section]').forEach((a) => {
        a.addEventListener('click', (e) => {
            e.preventDefault();
            if (!isAuthenticated) return;
            showSection(a.dataset.section).catch(console.warn);
        });
    });

    window.addEventListener('hashchange', () => {
        if (!isAuthenticated) return;
        const hash = location.hash.replace('#', '');
        if (SECTIONS.includes(hash) && hash !== currentSection) {
            showSection(hash).catch(console.warn);
        }
    });

    $('rangeTabs')?.addEventListener('click', (e) => {
        const btn = e.target.closest('button[data-range]');
        if (!btn) return;
        currentRange = btn.dataset.range;
        localStorage.setItem(RANGE_KEY, currentRange);
        $('rangeTabs').querySelectorAll('button').forEach((b) => {
            b.classList.toggle('active', b === btn);
        });
        if (currentSection === 'dashboard') loadDashboard().catch(console.warn);
        else if (currentSection === 'analytics') loadBiAnalytics().catch(console.warn);
        else if (currentSection === 'security-bi') loadBiSecurity().catch(console.warn);
    });

    $('section-news')?.querySelectorAll('.filter-tabs button').forEach((b) => {
        b.addEventListener('click', () => {
            $('section-news').querySelectorAll('.filter-tabs button')
                .forEach((x) => x.classList.toggle('active', x === b));
            loadComments(b.dataset.status).catch(console.warn);
        });
    });

    $('messagesFilter')?.addEventListener('input', () => loadContacts().catch(console.warn));

    document.addEventListener('click', (e) => {
        // Открытие строки контактов по клику (кроме ссылок и кнопок).
        const contactRow = e.target.closest?.('tr.contact-row');
        if (contactRow && !e.target.closest?.('a, button')) {
            openContactModal(contactRow.dataset.contactKey);
            return;
        }

        const el = e.target.closest('[data-action], [data-export]');
        if (!el) return;

        const action = el.dataset.action;
        const slug = el.dataset.slug;
        if (action === 'block-ip') return blockIp(el.dataset.ip);
        if (action === 'unblock-ip') return unblockIp(el.dataset.ip);
        if (action === 'toggle-news-comments') return toggleNewsComments(slug);
        if (action === 'approve-comment') return approveComment(Number(el.dataset.id), slug);
        if (action === 'reject-comment') return rejectComment(Number(el.dataset.id), slug);
        if (action === 'reply-comment') {
            const row = el.closest('.comment-inline');
            const form = row?.querySelector(`form[data-reply-form="${CSS.escape(String(el.dataset.id))}"]`);
            if (form) { form.hidden = false; form.elements.body?.focus(); }
            return;
        }
        if (action === 'cancel-reply') {
            const row = el.closest('.comment-inline');
            row?.querySelectorAll('form.inline-reply-form').forEach((f) => { f.hidden = true; f.remove(); });
            return;
        }
        if (action === 'open-contact') {
            openContactModal(el.dataset.id);
            return;
        }
        if (action === 'delete-news') return deleteNews(el.dataset.id);
        if (action === 'delete-artifact') return deleteArtifact(el.dataset.id, el.dataset.slug);
        if (action === 'revoke-session') return revokeSession(el.dataset.prefix);
        if (action === 'edit-news') {
            const tbl = $('newsTable');
            const news = (tbl?._cache || []).find((n) => n.slug === el.dataset.id);
            if (news) openNewsEditor(news);
            return;
        }
        if (action === 'new-news') return openNewsEditor(null);
        if (action === 'remove-news-image') {
            const form = $('newsForm');
            if (form) form._removeImage = true;
            resetNewsImagePreview();
            return;
        }

        if (el.dataset.export) return exportCsv(el.dataset.export);
    });

    document.addEventListener('keydown', (e) => {
        const newsRow = e.target.closest?.('tr.news-row');
        if (newsRow && (e.key === 'Enter' || e.key === ' ')) {
            e.preventDefault();
            toggleNewsComments(newsRow.dataset.newsSlug).catch(console.warn);
            return;
        }
        const contactRow = e.target.closest?.('tr.contact-row');
        if (contactRow && (e.key === 'Enter' || e.key === ' ')) {
            if (e.target.closest?.('a, button')) return;
            e.preventDefault();
            openContactModal(contactRow.dataset.contactKey);
        }
    });

    $('newsForm')?.addEventListener('submit', (e) => {
        e.preventDefault();
        submitNews(e.target);
    });

    $('newsForm')?.querySelector('input[name="title"]')?.addEventListener('input', (e) => {
        const slugInput = $('newsForm')?.elements.slug;
        if (slugInput && !slugInput.value.trim()) {
            slugInput.value = slugify(e.target.value);
        }
    });

    $('newsImageInput')?.addEventListener('change', (e) => {
        const file = e.target.files && e.target.files[0];
        if (!file) return;
        // Отменяем предыдущий флаг удаления, если выбрали новый файл.
        const form = $('newsForm');
        if (form) form._removeImage = false;
        showNewsImagePreview(URL.createObjectURL(file));
    });
    document.querySelectorAll('[data-close-dialog]').forEach((b) => {
        b.addEventListener('click', (e) => {
            const dialog = e.target.closest('dialog');
            if (dialog) dialog.close();
            else $('newsEditor')?.close();
        });
    });

    const contactViewer = $('contactViewer');
    contactViewer?.addEventListener('click', (e) => {
        if (e.target === contactViewer) contactViewer.close();
    });

    $('uploadForm')?.addEventListener('submit', (e) => {
        e.preventDefault();
        handleUpload(e.target);
    });

    $('credentialsForm')?.addEventListener('submit', (e) => {
        e.preventDefault();
        submitCredentialsChange(e.target);
    });

    $('consoleFilter')?.addEventListener('input', handleConsoleFilter);
    $('consoleHistoryBtn')?.addEventListener('click', loadConsoleHistory);
    $('consolePauseBtn')?.addEventListener('click', handleConsolePause);
    $('consoleClearBtn')?.addEventListener('click', handleConsoleClear);
    $('consoleTestBtn')?.addEventListener('click', testLogsEndpoint);
    $('consoleReconnectBtn')?.addEventListener('click', handleConsoleReconnect);
    $('consoleExportBtn')?.addEventListener('click', handleConsoleExport);

    document.querySelectorAll('.console-source-filters button[data-console-source]').forEach((b) => {
        b.addEventListener('click', () => {
            document.querySelectorAll('.console-source-filters button[data-console-source]')
                .forEach((x) => x.classList.remove('active'));
            b.classList.add('active');
            consoleSourceFilter = b.dataset.consoleSource || '';
            handleConsoleFilter();
        });
    });
    document.querySelectorAll('.console-level-filters button').forEach((b) => {
        b.addEventListener('click', () => {
            consoleLevelFilter = b.dataset.consoleLevel || '';
            document.querySelectorAll('.console-level-filters button')
                .forEach((x) => x.classList.toggle('active', x === b));
            handleConsoleFilter();
        });
    });

    $('auditFilterBtn')?.addEventListener('click', () => loadAudit().catch(console.warn));
    $('auditExportBtn')?.addEventListener('click', () => {
        // Скачиваем журнал как файл через cookie-сессию
        window.location.href = '/admin/api/audit/export?limit=20000';
        toast('💾 Экспорт журнала начат', 'ok');
    });
    $('auditFilter')?.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') loadAudit().catch(console.warn);
    });
}

// ═══════════════════════════════════════════════════════════════════════
// BOOT
// ═══════════════════════════════════════════════════════════════════════

async function init() {
    bindEvents();

    $('rangeTabs')?.querySelectorAll('button').forEach((b) => {
        b.classList.toggle('active', b.dataset.range === currentRange);
    });

    const loginScreen = $('loginScreen');
    const adminScreen = $('adminScreen');
    if (loginScreen) loginScreen.hidden = true;
    if (adminScreen) adminScreen.hidden = true;

    const hash = location.hash.replace('#', '') || 'dashboard';
    const initialSection = SECTIONS.includes(hash) ? hash : 'dashboard';

    try {
        await api('/admin/api/account');
    } catch (e) {
        if (e.status === 401) return;
        console.warn('init probe failed:', e);
        showLogin();
        return;
    }

    isAuthenticated = true;
    showAdmin();
    await showSection(initialSection);
    startPolling();
    startInboxPolling();
}

if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => {
        init().catch((e) => {
            console.error('init failed:', e);
            toast('Ошибка инициализации админ-панели', 'error');
        });
    });
} else {
    init().catch((e) => {
        console.error('init failed:', e);
        toast('Ошибка инициализации админ-панели', 'error');
    });
}

// ═══════════════════════════════════════════════════════════════════════
// БЭКАПЫ v3: модальные окна, режимы, интервал д/ч/м, число копий
// ═══════════════════════════════════════════════════════════════════════

const bkState = {
    entries: [], allow_nodes: [], intervalSecs: 900, keep: 14,
    profile: 'full', tables: [], mode: 'source', selectedRestore: null,
};

function bkSetText(id, v) {
    const el = $(id);
    if (el) el.textContent = (v == null) ? '—' : String(v);
}

function bkFmtBytes(n) {
    const v = Number(n) || 0;
    if (v < 1024) return v + ' Б';
    if (v < 1048576) return (v / 1024).toFixed(1) + ' КБ';
    if (v < 1073741824) return (v / 1048576).toFixed(1) + ' МБ';
    return (v / 1073741824).toFixed(2) + ' ГБ';
}

/** Длительность в секундах → «ЧЧ:ММ:СС» (24-часовой формат, часы без потолка). */
function bkFmtDuration(secs) {
    const n = Math.max(0, Math.floor(Number(secs) || 0));
    const h = Math.floor(n / 3600);
    const m = Math.floor((n % 3600) / 60);
    const sec = n % 60;
    const p = (x) => String(x).padStart(2, '0');
    return `${p(h)}:${p(m)}:${p(sec)}`;
}

function bkFmtTs(ts) {
    try {
        return new Date(Number(ts) * 1000).toLocaleString('ru-RU', {
            year: 'numeric', month: '2-digit', day: '2-digit',
            hour: '2-digit', minute: '2-digit', second: '2-digit',
        });
    } catch (e) { return '—'; }
}

/** Секунды → {d,h,m} */
function bkSplitSecs(secs) {
    const s = Math.max(60, Number(secs) || 900);
    return { d: Math.floor(s / 86400), h: Math.floor((s % 86400) / 3600), m: Math.floor((s % 3600) / 60) };
}
/** Секунды → «2 д 3 ч 15 мин» */
function bkHumanSecs(secs) {
    const { d, h, m } = bkSplitSecs(secs);
    const parts = [];
    if (d) parts.push(d + ' д');
    if (h) parts.push(h + ' ч');
    if (m || !parts.length) parts.push(m + ' мин');
    return parts.join(' ');
}

// ── Модальные окна ────────────────────────────────────────────────────
function bkOpenModal(id) {
    document.querySelectorAll('.bk-modal-overlay').forEach((m) => { m.hidden = true; });
    const m = $(id);
    if (m) m.hidden = false;
}
function bkCloseModals() {
    document.querySelectorAll('.bk-modal-overlay').forEach((m) => { m.hidden = true; });
}

// закрытие по клику вне окна / Esc
document.addEventListener('click', (ev) => {
    if (ev.target.classList && ev.target.classList.contains('bk-modal-overlay')) {
        bkCloseModals();
    }
});
document.addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape') bkCloseModals();
});

// ── Режим источник / приёмник ─────────────────────────────────────────
function bkSetMode(mode) {
    bkState.mode = mode;
    document.querySelectorAll('.bk-tab').forEach((b) => {
        b.classList.toggle('active', b.dataset.bkTab === mode);
    });
    // (вкладки удалены — единая панель)
    // Всё сосредоточено в одном месте: вкладки лишь скрывают
    // неподходящие кнопки действий (дельта/скачивание — только для приёмника).
    document.querySelectorAll('.bk-action-card.sink-only').forEach((b) => {
        b.classList.toggle('hidden-by-mode', mode !== 'sink');
    });
    const src = $('bkPaneSource');
    if (src) src.hidden = false;
}

// ── Настройки ─────────────────────────────────────────────────────────
function bkFillSettingsForm() {
    const s = bkSplitSecs(bkState.intervalSecs);
    const d = $('bkIntDays'), h = $('bkIntHours'), m = $('bkIntMins');
    if (d) d.value = s.d;
    if (h) h.value = s.h;
    if (m) m.value = s.m;
    const hint = $('bkIntervalHint');
    if (hint) hint.textContent = '= ' + bkHumanSecs(bkState.intervalSecs);
    const sel = $('bkProfileSelect');
    if (sel) sel.value = bkState.profile;
    const keep = $('bkKeepSelect');
    if (keep) keep.value = String(bkState.keep);
    const tw = $('bkTablesWrap');
    if (tw) tw.hidden = bkState.profile !== 'custom';
}

function bkReadIntervalSecs() {
    const d = Number($('bkIntDays')?.value || 0);
    const h = Number($('bkIntHours')?.value || 0);
    const m = Number($('bkIntMins')?.value || 0);
    return Math.max(60, d * 86400 + h * 3600 + m * 60);
}

async function bkLoadSettings() {
    try {
        const d = await api('/admin/api/backup/settings');
        if (d.interval_secs) bkState.intervalSecs = d.interval_secs;
        if (d.keep) bkState.keep = d.keep;
    } catch (e) { if (e.status !== 401) console.warn('settings', e); }
}

async function bkApplySettings() {
    const secs = bkReadIntervalSecs();
    if (!secs || secs < 60) { toast('⚠️ Интервал должен быть ≥ 1 минуты', 'warn'); return; }
    const profile = $('bkProfileSelect')?.value || 'full';
    const keep = Number($('bkKeepSelect')?.value || 0);
    const tablesRaw = ($('bkTablesInput')?.value || '').trim();
    const tables = tablesRaw ? tablesRaw.split(',').map((s) => s.trim()).filter(Boolean) : [];
    if (profile === 'custom' && !tables.length) {
        toast('⚠️ Для профиля «Выборочно» укажите таблицы', 'warn'); return;
    }
    try {
        await api('/admin/api/backup/settings', {
            method: 'POST',
            body: { interval_secs: secs, keep, profile, tables },
        });
        bkState.intervalSecs = secs;
        bkState.keep = keep;
        bkState.profile = profile;
        bkState.tables = tables;
        toast(`✅ Настройки применены · интервал ${bkHumanSecs(secs)}`, 'ok');
        bkCloseModals();
        await loadBackups();
    } catch (e) {
        toast('❌ Не удалось применить настройки: ' + (e.message || e), 'err');
    }
}

// ── Обновление списка ─────────────────────────────────────────────────
async function loadBackups(showToast) {
    const statusEl = $('backupStatus');
    const tbody = $('backupTable')?.querySelector('tbody');
    const emptyEl = $('backupEmpty');
    const refreshBtn = $('backupRefreshBtn');
    if (refreshBtn) refreshBtn.classList.add('loading');
    try {
        const data = await api('/admin/api/backup/list');
        if (!data || data.enabled === false) {
            if (statusEl) {
                statusEl.className = 'backup-status warn';
                statusEl.innerHTML = `⚠️ Бэкап <b>отключён</b>: ${escapeHtml(data?.reason || 'не настроен')}`;
            }
            if (tbody) tbody.innerHTML = '';
            if (emptyEl) emptyEl.hidden = false;
            return;
        }
        bkState.entries = data.entries || [];
        bkState.allow_nodes = data.allow_nodes || [];
        if (data.min_interval_secs) bkState.intervalSecs = data.min_interval_secs;
        if (data.keep) bkState.keep = data.keep;

        bkSetText('bkCount', data.count ?? 0);
        bkSetText('bkTotalSize', bkFmtBytes(data.total_bytes));
        bkSetText('bkKeep', data.keep === 0 ? '∞' : String(data.keep ?? 1));
        bkSetText('bkInterval', bkHumanSecs(data.min_interval_secs));
        bkSetText('bkLatest', data.latest
            ? `${bkFmtTs(data.latest.created_at)} (${bkFmtDuration(
                Math.max(0, Math.floor(Date.now() / 1000 - data.latest.created_at)))} назад)`
            : '—');
        // Карточка «Разрешённые узлы»: лицензия разрешает 1 ноду.
        // Расширенная лицензия (∞ нод) — следующий шаг, кнопка станет активной.
        const nodes = data.allow_nodes || [];
        bkSetText('bkNodes', nodes.length ? nodes.join(', ') : 'Нода №1');
        const nh = $('bkNodesHint');
        if (nh) {
            nh.textContent = nodes.length
                ? 'лицензия: до ' + nodes.length + ' узл.'
                : 'лицензия: до 1 узла';
        }

        if (statusEl) {
            const latest = data.latest;
            const ageSec = latest ? Math.max(0, Math.floor(Date.now() / 1000 - latest.created_at)) : null;
            const ageStr = latest ? bkFmtDuration(ageSec) : '—';
            const stale = latest ? ageSec > (data.min_interval_secs || 900) * 2 : false;
            if (!latest) {
                statusEl.className = 'backup-status warn';
                statusEl.innerHTML = '⚠️ Бэкапов нет — нажмите «Создать бэкап»';
            } else if (stale) {
                statusEl.className = 'backup-status warn';
                statusEl.innerHTML =
                    `⚠️ Последний бэкап <b>${ageStr}</b> назад — проверьте интервал`;
            } else {
                statusEl.className = 'backup-status ok';
                statusEl.innerHTML =
                    `✅ Бэкапы активны · последний <b>${ageStr}</b> назад · ` +
                    `интервал ${bkHumanSecs(data.min_interval_secs)} · ` +
                    `узлов: <b>${(data.allow_nodes || []).length || 1}</b> · ` +
                    `шифрование: <b>AES-256-GCM</b>`;
            }
        }

        if (tbody) {
            const rows = data.entries || [];
            if (emptyEl) emptyEl.hidden = rows.length > 0;
            tbody.innerHTML = rows.map((e) => `
                <tr>
                    <td>${bkFmtTs(e.created_at)}<br><span class="bk-sha">${escapeHtml(e.id)}</span></td>
                    <td class="num">${bkFmtBytes(e.size_bytes)}</td>
                    <td class="num">${formatNumber(e.files)}</td>
                    <td class="num">${formatNumber(e.tables || 0)}</td>
                    <td class="bk-sha">${escapeHtml(String(e.sha256 || '').slice(0, 16))}…</td>
                    <td><div class="bk-actions">
                        <button class="bk-btn restore" data-bk-restore="${escapeHtml(e.id)}"
                            title="Восстановить данные из этого бэкапа">♻ Восстановить</button>
                        <button class="bk-btn download" data-bk-download="${escapeHtml(e.id)}"
                            title="Скачать архив одним файлом (как обычный файл)">⬇ Скачать</button>
                        <span class="bk-actions-gap"></span>
                        <button class="bk-btn danger" data-bk-delete="${escapeHtml(e.id)}"
                            title="Удалить бэкап (потребуется пароль)">🗑 Удалить</button>
                    </div></td>
                </tr>`).join('');
        }

        const sel = $('bkTransferSelect');
        if (sel) {
            sel.innerHTML = (data.entries || []).map((e) =>
                `<option value="${escapeHtml(e.id)}">${bkFmtTs(e.created_at)} · ${bkFmtBytes(e.size_bytes)}</option>`
            ).join('') || '<option value="">— нет бэкапов —</option>';
        }
        const auditEl = $('backupAudit');
        if (auditEl) {
            const ev = data.audit || [];
            auditEl.innerHTML = ev.length
                ? ev.map((l) => escapeHtml(l)).join('<br>')
                : '<span class="muted">нет событий</span>';
        }
        await bkLoadSettings();
        await bkLoadPriorities();
        if (showToast) {
            toast('✅ Обновлено', 'ok');
            if (refreshBtn) {
                refreshBtn.classList.add('bk-refresh-ok');
                setTimeout(() => refreshBtn.classList.remove('bk-refresh-ok'), 950);
            }
            bkSetText('bkRefreshSub', 'обновлено ✓');
            setTimeout(() => bkSetText('bkRefreshSub', 'список и статус'), 1800);
        }
    } catch (e) {
        if (e.status === 401) return;
        if (statusEl) {
            statusEl.className = 'backup-status err';
            statusEl.innerHTML = `❌ Ошибка загрузки: ${escapeHtml(e.message || String(e))}`;
        }
    } finally {
        if (refreshBtn) refreshBtn.classList.remove('loading');
    }
}

// ── Приоритеты ────────────────────────────────────────────────────────
async function bkLoadPriorities() {
    const tbody = $('bkPriorityTable')?.querySelector('tbody');
    const summaryEl = $('bkPrioritySummary');
    if (!tbody) return;
    try {
        const d = await api('/admin/api/backup/priorities');
        const rows = d.tables || [];
        const sm = d.summary || {};
        if (summaryEl) {
            // Компактно в одну строку: критичных · средних · мусора · рекомендуем N из M
            summaryEl.innerHTML =
                `${sm.critical || 0} крит · ${sm.medium || 0} ср · ${sm.junk || 0} мусор · ` +
                `реком. ${d.recommended_count || 0}/${sm.total || 0}`;
        }
        const order = { critical: 0, medium: 1, junk: 2 };
        rows.sort((a, b) => (order[a.priority] ?? 9) - (order[b.priority] ?? 9) ||
                            a.table.localeCompare(b.table));
        const counts = window.__bkTableRows || {};
        tbody.innerHTML = rows.map((r) => `
            <tr class="pri-${r.priority}">
                <td>${r.icon}</td>
                <td><code>${escapeHtml(r.table)}</code>${r.encrypted ? ' 🔒' : ''}</td>
                <td>${escapeHtml(r.priority)}</td>
                <td style="font-size:11px;color:#8b95a7;">${escapeHtml(r.reason)}</td>
                <td class="num">${counts[r.table] != null ? formatNumber(counts[r.table]) : '—'}</td>
            </tr>`).join('');
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="5" class="empty-state">Ошибка: ${escapeHtml(e.message || e)}</td></tr>`;
    }
}

// ── Создать бэкап ─────────────────────────────────────────────────────
async function bkCreateBackup() {
    const btn = $('backupCreateBtn');
    if (btn) { btn.classList.add('loading'); }
    try {
        const r = await api('/admin/api/backup/create-profiles', {
            method: 'POST',
            body: { profile: bkState.profile, tables: bkState.tables },
        });
        toast(`✅ Бэкап создан: ${r?.entry?.id || ''}`, 'ok');
        await loadBackups();
    } catch (e) {
        toast('❌ Не удалось: ' + (e.message || e), 'err');
    } finally {
        if (btn) btn.classList.remove('loading');
    }
}




// ── Восстановление ────────────────────────────────────────────────────






// ── События ───────────────────────────────────────────────────────────
document.addEventListener('click', (ev) => {
    const t = ev.target.closest('[data-bk-tab], [data-bk-close], ' +
        '#backupRefreshBtn, #bkOpenSettingsBtn, #backupCreateBtn, #bkOpenRestoreBtn, ' +
        '#bkApplySettingsBtn');
    if (!t) return;
    if (t.hasAttribute('data-bk-close')) { bkCloseModals(); return; }
    if (t.dataset.bkQuick) {
        const map = { '1h': 3600, '6h': 21600, '1d': 86400, '7d': 604800 };
        const d = new Date((Math.floor(Date.now() / 1000) - map[t.dataset.bkQuick]) * 1000);
        const p = (n) => String(n).padStart(2, '0');
        const inp = $('bkRestoreDateTime');
        if (inp) inp.value = `${d.getFullYear()}-${p(d.getMonth()+1)}-${p(d.getDate())}` +
                             `T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
        return;
    }
    switch (t.id) {
        case 'backupRefreshBtn': loadBackups(true); break;
        case 'bkOpenSettingsBtn': bkFillSettingsForm(); bkOpenModal('bkSettingsModal'); break;
        case 'backupCreateBtn': bkCreateBackup(); break;
        case 'bkOpenRestoreBtn': {
            // Прокручиваем к списку бэкапов — там у каждого кнопка «♻ Восстановить»
            const list = $('backupTable');
            if (list) list.scrollIntoView({ behavior: 'smooth', block: 'center' });
            toast('Выберите бэкап и нажмите «♻ Восстановить»', 'ok', 6000);
            break;
        }

        case 'bkApplySettingsBtn': bkApplySettings(); break;
    }
});

// live-подсказка интервала в настройках
document.addEventListener('input', (ev) => {
    if (['bkIntDays', 'bkIntHours', 'bkIntMins'].includes(ev.target?.id)) {
        const hint = $('bkIntervalHint');
        if (hint) hint.textContent = '= ' + bkHumanSecs(bkReadIntervalSecs());
    }
    if (ev.target?.id === 'bkProfileSelect') {
        const tw = $('bkTablesWrap');
        if (tw) tw.hidden = ev.target.value !== 'custom';
    }
    if (ev.target?.id === 'bkRestoreMode') {
        const tw = $('bkRestoreTablesWrap');
        if (tw) tw.hidden = ev.target.value !== 'custom';
    }
});

// Автоподгрузка при открытии раздела БД (без отдельной верхней кнопки)

// ═══════════════════════════════════════════════════════════════════════
// ПРОСТАЯ ПЕРЕДАЧА: «Поделиться» → одна ссылка; «Скачать» → вставить
// ═══════════════════════════════════════════════════════════════════════

/** Копирует текст в буфер обмена с fallback для http:// (не HTTPS).
 *  Возвращает true при успехе. */
async function copyText(text) {
    // 1) Современный API (работает на HTTPS и localhost)
    try {
        if (navigator.clipboard && window.isSecureContext) {
            await navigator.clipboard.writeText(text);
            return true;
        }
    } catch (e) { /* падаем в fallback */ }
    // 2) Fallback: скрытая textarea + execCommand('copy')
    try {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.setAttribute('readonly', '');
        ta.style.position = 'fixed';
        ta.style.top = '-1000px';
        ta.style.left = '-1000px';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.focus();
        ta.select();
        ta.setSelectionRange(0, ta.value.length);
        const ok = document.execCommand('copy');
        document.body.removeChild(ta);
        return ok;
    } catch (e) {
        // 3) Последний шанс: prompt — пользователь скопирует вручную
        try { window.prompt('Скопируйте код (Ctrl+C):', text); return false; }
        catch (_) { return false; }
    }
}



async function bkFetch() {
    const raw = ($('bkFetchCode')?.value || '').trim();
    // ИЗВЛЕКАЕМ адрес источника из ссылки вида
    //   http://host:port/download#LVN1-...
    // Без этого приёмник не знает, куда идти за сегментами.
    let src = '';
    let code = raw;
    if (raw.includes('#')) {
        const [base, hash] = raw.split('#');
        code = hash.trim();
        try {
            const u = new URL(base);
            src = u.origin;                    // http://host:port
        } catch (e) {
            src = base.replace(/\/download\/?$/, '').replace(/\/$/, '');
        }
    }
    // Если вставили голый код — источник берём с текущего хоста
    // (пользователь обычно принимает на этом же сервере).
    if (!src && !localStorage.getItem('bkLastSource')) {
        src = location.origin;
    } else if (!src) {
        src = localStorage.getItem('bkLastSource');
    }
    const el = $('bkFetchResult');
    if (!raw) { toast('⚠️ Вставьте код или ссылку', 'warn'); $('bkFetchCode')?.focus(); return; }
    if (el) el.textContent = '⏳ Скачивание и применение…';
    try {
        const r = await api('/admin/api/backup/fetch', {
            method: 'POST', body: { code: code, source_url: src },
        });
        const segs = (r.segments || []).map((s) =>
            `  • ${s.segment}: записано ${s.written}, пропущено ${s.skipped}`).join('\n');
        if (el) el.innerHTML =
            `✅ Бэкап ${escapeHtml(r.backup_id)} скачан\n\n${segs}\n\n${escapeHtml(r.note || '')}`;
        localStorage.setItem('bkLastSource', src);
        toast('✅ Бэкап скачан', 'ok');
    } catch (e) {
        if (el) el.textContent = '❌ ' + (e.message || e);
        toast('❌ ' + (e.message || e), 'err');
    }
}

document.addEventListener('click', async (ev) => {
    const t = ev.target.closest('[data-bk-delete], #bkDelConfirmBtn');
    if (!t) return;
    if (t.dataset.bkDelete) { bkOpenDeleteModal(t.dataset.bkDelete); return; }
    if (t.id === 'bkDelConfirmBtn') { bkDeleteConfirm(); return; }
});

// ═══════════════════════════════════════════════════════════════════════
// МИКРО-КОЛЕБАНИЯ: третья строка в таблице «Качество ансамбля»
// ═══════════════════════════════════════════════════════════════════════



// ═══════════════════════════════════════════════════════════════════════
// НАСТРОЙКИ: чекбокс «не создавать бэкап»
// ═══════════════════════════════════════════════════════════════════════

function bkFillEnabled(settings) {
    const chk = $('bkEnabledChk');
    if (chk && settings) chk.checked = settings.enabled !== false;
}

// подхват настроек
const _origBkLoadSettings = bkLoadSettings;
bkLoadSettings = async function () {   // eslint-disable-line no-func-assign
    const r = await _origBkLoadSettings.apply(this, arguments);
    try {
        const s = await api('/admin/api/backup/settings');
        bkState.enabled = s.enabled !== false;
        bkFillEnabled(s);
    } catch (e) { /* игнорируем */ }
    return r;
};

// применение настроек: добавлен enabled
const _origBkApplySettings = bkApplySettings;
bkApplySettings = async function () {   // eslint-disable-line no-func-assign
    const chk = $('bkEnabledChk');
    if (chk) {
        try {
            await api('/admin/api/backup/settings', {
                method: 'POST', body: { enabled: chk.checked },
            });
        } catch (e) { /* ниже основная логика */ }
    }
    return _origBkApplySettings.apply(this, arguments);
};

// ═══════════════════════════════════════════════════════════════════════
// УДАЛЕНИЕ БЭКАПА (требует пароль администратора)
// ═══════════════════════════════════════════════════════════════════════

let _bkDelId = null;

function bkOpenDeleteModal(backupId) {
    _bkDelId = backupId;
    bkOpenModal('bkDeleteModal');
    const t = $('bkDelTarget');
    if (t) t.textContent = backupId;
    const e = $('bkDelError');
    if (e) e.textContent = '';
    const p = $('bkDelPassword');
    if (p) { p.value = ''; setTimeout(() => p.focus(), 60); }
    const all = $('bkDelAll');
    if (all) all.checked = false;
}

async function bkDeleteConfirm() {
    const pwd = ($('bkDelPassword')?.value || '');
    const errEl = $('bkDelError');
    const btn = $('bkDelConfirmBtn');
    const delAll = Boolean($('bkDelAll')?.checked);
    if (!_bkDelId) return;
    if (!pwd.trim()) {
        if (errEl) errEl.textContent = 'Введите пароль';
        return;
    }
    if (btn) { btn.disabled = true; btn.textContent = '⏳ Удаление…'; }
    try {
        const r = await api('/admin/api/backup/delete', {
            method: 'POST',
            body: { backup_id: _bkDelId, password: pwd, all: delAll },
        });
        bkCloseModals();
        toast(delAll
            ? `🗑 ${r.note || 'Бэкапы удалены'}`
            : '🗑 Бэкап удалён', 'ok');
        await loadBackups();
    } catch (e) {
        const msg = String(e.message || e);
        let human = msg;
        if (msg.includes('invalid_password')) human = 'Неверный пароль';
        else if (msg.includes('not_found') || msg.includes('Not Found')) human = 'Бэкап не найден';
        if (errEl) errEl.textContent = '❌ ' + human;
        toast('❌ ' + human, 'err');
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = '🗑 Удалить'; }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// АУДИТ СКАЧИВАНИЙ — детально: кто, откуда, когда
// ═══════════════════════════════════════════════════════════════════════

function bkFmtBytesShort(n) {
    const v = Number(n) || 0;
    if (v < 1024) return v + ' Б';
    if (v < 1048576) return (v / 1024).toFixed(1) + ' КБ';
    if (v < 1073741824) return (v / 1048576).toFixed(1) + ' МБ';
    return (v / 1073741824).toFixed(2) + ' ГБ';
}

async function bkLoadDownloads() {
    const tbody = $('bkDownloadsTable')?.querySelector('tbody');
    const sumEl = $('bkAuditSummary');
    if (!tbody) return;
    try {
        const d = await api('/admin/api/backup/downloads?limit=200');
        const rows = d.records || [];
        if (sumEl) {
            sumEl.innerHTML =
                `<span class="bk-as">Всего <b>${formatNumber(d.total)}</b></span>` +
                `<span class="bk-as">✅ успешно <b>${formatNumber(d.ok)}</b></span>` +
                `<span class="bk-as">❌ отказов <b>${formatNumber(d.denied)}</b></span>` +
                `<span class="bk-as">🌐 уникальных IP <b>${formatNumber(d.unique_ips)}</b></span>` +
                `<span class="bk-as">🖥 узлов <b>${formatNumber(d.unique_nodes)}</b></span>` +
                `<span class="bk-as">📦 отдано <b>${bkFmtBytesShort(d.total_bytes)}</b></span>`;
        }
        if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="7" class="empty-state">скачиваний ещё не было</td></tr>';
            return;
        }
        tbody.innerHTML = rows.map((r) => {
            const ok = r.result === 'ok';
            const resCls = ok ? 'res-ok' : 'res-deny';
            const resTxt = ok ? '✅ ok' : '❌ ' + escapeHtml(r.result.replace('denied:', ''));
            // UA сокращаем, полный — в title (для разбора)
            const ua = r.user_agent || '—';
            const uaShort = ua.length > 42 ? ua.slice(0, 42) + '…' : ua;
            // Заголовки в title для полного разбора
            const hdrs = (r.headers || []).map((h) => `${h[0]}: ${h[1]}`).join('\n');
            const tip = [
                `IP: ${r.ip}`,
                r.forwarded_for ? `X-Forwarded-For: ${r.forwarded_for}` : '',
                r.host ? `Host: ${r.host}` : '',
                `UA: ${ua}`,
                r.referer ? `Referer: ${r.referer}` : '',
                r.accept_language ? `Lang: ${r.accept_language}` : '',
                r.accept_encoding ? `Enc: ${r.accept_encoding}` : '',
                r.path ? `Path: ${r.path}` : '',
                hdrs ? '\n--- все заголовки ---\n' + hdrs : '',
            ].filter(Boolean).join('\n');
            return `<tr>
                <td>${escapeHtml((r.at_iso || '').replace('T', ' ').replace('Z', ''))}</td>
                <td><span class="bk-sha">${escapeHtml(r.backup_id)}</span></td>
                <td><code>${escapeHtml(r.ip || '—')}</code></td>
                <td>${escapeHtml(r.node || '—')}</td>
                <td class="ua-cell" title="${escapeHtml(tip)}">${escapeHtml(uaShort)}</td>
                <td class="num">${bkFmtBytesShort(r.bytes)}</td>
                <td class="${resCls}">${resTxt}</td>
            </tr>`;
        }).join('');
        // текстовый лог (краткий) — под таблицей
        const auditEl = $('backupAudit');
        if (auditEl) {
            const ev = (d.records || []).slice(0, 20).map((r) =>
                `${r.at_iso} ${r.result} ${r.backup_id} by ${r.node || '?'}@${r.ip}`);
            auditEl.innerHTML = ev.length
                ? ev.map((l) => escapeHtml(l)).join('<br>')
                : '<span class="muted">нет событий</span>';
        }
    } catch (e) {
        if (e.status === 401) return;
        tbody.innerHTML = `<tr><td colspan="7" class="empty-state">Ошибка: ${escapeHtml(e.message || e)}</td></tr>`;
    }
}

// подгружаем аудит вместе с бэкапами
const _origLoadBackupsDl = loadBackups;
loadBackups = async function () {   // eslint-disable-line no-func-assign
    await _origLoadBackupsDl.apply(this, arguments);
    await bkLoadDownloads();
};

// ═══════════════════════════════════════════════════════════════════════
// РАЗРЕШЁННЫЕ УЗЛЫ (информационная карточка)
// Текущая лицензия: 1 узел-реплика с тем же ключом.
// Расширенная лицензия: ∞ нод — кнопка станет активной.
// ═══════════════════════════════════════════════════════════════════════

async function bkShowNodes() {
    bkOpenModal('bkNodesModal');
    const info = $('bkNodesInfo');
    try {
        // НИКОГДА не показываем лицензионный ключ — только публичный Node ID
        const n = await api('/admin/api/node');
        if (!n.ok) {
            if (info) info.textContent = 'Лицензия не установлена — идентичность недоступна.';
            return;
        }
        if (info) {
            info.innerHTML =
                `Идентификационный номер: <b>${escapeHtml(n.node_id)}</b><br>` +
                `Роль: <b>${escapeHtml(n.role_display)}</b><br>` +
                `Узлов по лицензии: <b>1</b> (расширенная лицензия — ∞)`;
        }
        const keyEl = $('bkNode1Key');
        if (keyEl) keyEl.textContent = n.node_id;
        const roleEl = $('bkNode1Role');
        if (roleEl) roleEl.textContent = '✅ ' + n.role_display;
        const pKey = $('bkNodePartner');
        if (pKey) pKey.textContent = n.paired_with || '— не задан —';
        const pRole = $('bkNodePartnerRole');
        if (pRole) pRole.textContent = n.paired_with ? '🔗 связан' : '🔓 любой';
    } catch (e) {
        if (info) info.textContent = 'Не удалось получить идентичность узла';
    }
}

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#bkNodesBtn')) { bkShowNodes(); }
});

// ═══════════════════════════════════════════════════════════════════════
// РАСШИФРОВКА IP-ХЭША (перебор известных IP из analytics_raw)
// IP хранится только хэшем (GDPR). Обратное восстановление — только
// сопоставлением с реальными IP, которые заходили на сайт.
// ═══════════════════════════════════════════════════════════════════════

let _ipDecodeEl = null;

/** Открывает окно запроса пароля перед расшифровкой IP. */
function decodeAuditIp(el) {
    const hash = el.dataset.ipHash || '';
    if (!hash) {
        toast('⚠️ У этой записи нет IP-хэша', 'warn');
        return;
    }
    _ipDecodeEl = el;
    // Открываем через общий механизм — он уже проверен на других окнах.
    bkOpenModal('ipDecodeModal');
    const h = $('ipDecodeHash');
    if (h) h.textContent = hash;
    const err = $('ipDecodeError');
    if (err) err.textContent = '';
    const p = $('ipDecodePassword');
    if (p) { p.value = ''; p.focus(); }
}

/** Выполняет расшифровку после подтверждения паролем. */
async function ipDecodeConfirm() {
    const el = _ipDecodeEl;
    if (!el) return;
    const hash = el.dataset.ipHash || '';
    const pwd = ($('ipDecodePassword')?.value || '');
    const errEl = $('ipDecodeError');
    const btn = $('ipDecodeConfirmBtn');
    if (!pwd.trim()) {
        if (errEl) errEl.textContent = 'Введите пароль';
        return;
    }
    if (btn) { btn.disabled = true; btn.textContent = '⏳ поиск…'; }
    const orig = el.textContent;
    try {
        const r = await api(`/admin/api/audit/decode-ip?hash=${encodeURIComponent(hash)}` +
                            `&password=${encodeURIComponent(pwd)}`);
        bkCloseModals();
        if (r.decoded) {
            el.textContent = r.ip;
            el.style.color = '#34d399';
            el.title = `Хэш ${hash} → IP ${r.ip} (проверено ${r.checked} адресов)`;
            toast(`IP расшифрован: ${r.ip}`, 'ok');
        } else {
            el.style.color = '#fbbf24';
            el.title = r.note || 'не найден';
            toast('IP не найден среди известных посетителей', 'warn');
        }
    } catch (e) {
        const msg = String(e.message || e);
        const human = msg.includes('invalid_password') ? 'Неверный пароль'
            : (msg.includes('password_required') ? 'Введите пароль' : msg);
        if (errEl) errEl.textContent = '❌ ' + human;
        el.textContent = orig;
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = '🔓 Расшифровать'; }
    }
}

document.addEventListener('click', (ev) => {
    const el = ev.target.closest('.ip-hash');
    if (el) { decodeAuditIp(el); return; }
    if (ev.target.closest('#ipDecodeConfirmBtn')) { ipDecodeConfirm(); }
});

// ═══════════════════════════════════════════════════════════════════════
// ИСТОРИЯ КОНСОЛИ ИЗ journald
// Позволяет увидеть логи, которые были ДО подключения к Live-потоку
// (в памяти они не хранятся, но journald пишет всё на диск).
// ═══════════════════════════════════════════════════════════════════════

async function loadConsoleHistory() {
    const btn = $('consoleHistoryBtn');
    const info = $('consoleHistoryInfo');
    const out = $('consoleOutput');
    if (!out) return;
    const since = $('consoleHistorySince')?.value || '1h';
    const unit = $('consoleHistoryUnit')?.value || 'all';
    const level = $('consoleHistoryLevel')?.value || '';
    if (btn) { btn.disabled = true; btn.textContent = '⏳ загрузка…'; }
    if (info) info.textContent = '';
    try {
        const q = new URLSearchParams({ lines: '500', since, unit });
        if (level) q.set('level', level);
        const r = await api(`/admin/api/logs/history?${q.toString()}`);
        const events = r.events || [];
        if (!events.length) {
            if (info) info.textContent = 'записей не найдено';
            toast('История пуста за этот период', 'warn');
            return;
        }
        // Добавляем в буфер консоли как обычные строки
        const lines = events.map((e) => JSON.stringify({
            timestamp: e.timestamp,
            level: e.level,
            source: e.source,
            message: e.message,
            fields: {},
        }));
        // вставляем в НАЧАЛО буфера (это прошлое)
        consoleLines = [...lines, ...consoleLines];
        if (consoleLines.length > MAX_CONSOLE_BUFFER) {
            consoleLines.splice(0, consoleLines.length - MAX_CONSOLE_BUFFER);
        }
        handleConsoleFilter();
        if (info) info.textContent = `загружено ${events.length} записей за ${since}`;
        toast(`📜 Загружено ${events.length} записей из истории`, 'ok');
    } catch (e) {
        if (info) info.textContent = 'ошибка загрузки';
        toast('❌ ' + (e.message || e), 'err');
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = '⏪ Загрузить'; }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// УПРАВЛЕНИЕ ПОЛЬЗОВАТЕЛЯМИ (RBAC)
// Пароли передаются ТОЛЬКО POST-телом, никогда в URL.
// ═══════════════════════════════════════════════════════════════════════

let _userPages = [];   // [{key,title}]

async function loadUsers() {
    const tbody = $('usersTable')?.querySelector('tbody');
    const grid = $('userPagesGrid');
    if (!tbody) return;
    try {
        const d = await api('/admin/api/users');
        _userPages = d.pages || [];
        // рендер чекбоксов страниц
        if (grid && !grid.children.length) {
            const groups = [
                { name: '📊 Основное', keys: ['dashboard', 'analytics', 'security-bi'] },
                { name: '📰 Контент', keys: ['news', 'comments', 'artifacts', 'contacts'] },
                { name: '🔧 Система', keys: ['audit', 'sessions', 'consents', 'account'] },
            ];
            grid.innerHTML = groups.map((g) => {
                const items = _userPages.filter((p) => g.keys.includes(p.key));
                if (!items.length) return '';
                return `<div class="upg-group">
                    <div class="upg-title">${g.name}</div>
                    <div class="upg-items">${items.map((p) => `
                        <label class="upg-item ${p.key === 'dashboard' ? 'locked' : ''}">
                            <input type="checkbox" value="${escapeHtml(p.key)}"
                                ${p.key === 'dashboard' ? 'checked disabled' : ''}>
                            <span>${escapeHtml(p.title)}</span>
                        </label>`).join('')}
                    </div>
                </div>`;
            }).join('');
            // «выбрать все / снять все»
            const bar = document.createElement('div');
            bar.className = 'upg-actions';
            bar.innerHTML = `
                <button type="button" class="btn" id="upgAll">Выбрать все</button>
                <button type="button" class="btn" id="upgNone">Снять все</button>
                <span class="upg-count" id="upgCount"></span>`;
            grid.parentElement.appendChild(bar);
            bar.querySelector('#upgAll').onclick = () => {
                grid.querySelectorAll('input:not(:disabled)').forEach((c) => { c.checked = true; });
                updCount();
            };
            bar.querySelector('#upgNone').onclick = () => {
                grid.querySelectorAll('input:not(:disabled)').forEach((c) => { c.checked = false; });
                updCount();
            };
            grid.addEventListener('change', updCount);
            function updCount() {
                const n = grid.querySelectorAll('input:checked').length;
                const el = $('upgCount');
                if (el) el.textContent = `выбрано: ${n} из ${_userPages.length}`;
            }
            updCount();
        }
        const users = d.users || [];
        tbody.innerHTML = users.length ? users.map((u) => {
            const isSuper = u.role === 'superadmin';
            const chips = (u.pages || []).slice(0, 6).map((p) =>
                `<span>${escapeHtml(_userPages.find((x) => x.key === p)?.title || p)}</span>`
            ).join('');
            const more = (u.pages || []).length > 6
                ? `<span>+${u.pages.length - 6}</span>` : '';
            return `<tr>
                <td><strong>${escapeHtml(u.display_title || '—')}</strong>${isSuper ? ' <span class="user-badge-super" title="Супер-администратор — нельзя отключить">👑</span>' : ''}</td>
                <td><div class="users-pages-chips">${chips}${more}</div></td>
                <td>${escapeHtml(formatTime(u.created_at))}</td>
                <td>${isSuper
                    ? '<span title="Супер-администратор всегда активен">👑 супер-админ</span>'
                    : (u.is_active ? '✅ активен' : '⛔ отключён')}</td>
                <td class="actions">
                    ${isSuper
                        ? '<button type="button" class="danger" disabled title="Супер-администратора нельзя отключить — это защита от потери доступа">🔒 защищён</button>'
                        : (u.is_active ? `<button type="button" class="danger"
                            data-user-delete="${u.id}" data-user-name="${escapeAttr(u.username)}"
                            title="Отключить пользователя (сессии закроются)">Отключить</button>` : '')}
                </td>
            </tr>`;
        }).join('') : '<tr><td colspan="6" class="empty">Пользователей нет</td></tr>';
    } catch (e) {
        if (e.status === 401 || e.status === 403) {
            const blk = $('usersBlock');
            if (blk) blk.hidden = true;
            return;
        }
        tbody.innerHTML = `<tr><td colspan="5" class="empty">Ошибка: ${escapeHtml(e.message)}</td></tr>`;
    }
}

async function createUser(form) {
    const fd = new FormData(form);
    const pages = Array.from(form.querySelectorAll('#userPagesGrid input:checked'))
        .map((c) => c.value);
    const body = {
        display_title: String(fd.get('display_title') || '').trim(),
        username: String(fd.get('username') || '').trim(),
        // роль не выбирается вручную — по умолчанию «менеджер»;
        // администратором может сделать только суперпользователь
        role: 'manager',
        password: String(fd.get('password') || ''),
        password_confirm: String(fd.get('password_confirm') || ''),
        pages,
    };
    if (body.password !== body.password_confirm) {
        toast('❌ Пароли не совпадают', 'err');
        return;
    }
    if (body.password.length < 12) {
        toast('❌ Пароль короче 12 символов', 'err');
        return;
    }
    try {
        await api('/admin/api/users', { method: 'POST', body });
        toast('✅ Пользователь создан', 'ok');
        form.reset();
        form.querySelectorAll('#userPagesGrid input').forEach((c) => {
            c.checked = c.value === 'dashboard';
        });
        await loadUsers();
    } catch (e) {
        const m = String(e.message || e);
        const map = {
            username_exists: 'Такой логин уже существует',
            username_length: 'Логин 3–32 символа',
            username_chars: 'Логин: только латиница, цифры, _ . -',
            password_too_short: 'Пароль короче 12 символов',
            password_mismatch: 'Пароли не совпадают',
            invalid_role: 'Неверная роль',
        };
        toast('❌ ' + (map[m] || m), 'err');
    }
}

async function deleteUser(id, name) {
    if (!window.confirm(`Отключить пользователя «${name}»? Он больше не сможет войти.`)) return;
    try {
        await api(`/admin/api/users/${id}`, { method: 'DELETE' });
        toast('Пользователь отключён', 'ok');
        await loadUsers();
    } catch (e) {
        const m = String(e.message || e);
        const map = {
            last_superadmin: 'Нельзя отключить последнего суперпользователя',
            cannot_delete_self: 'Нельзя отключить самого себя',
        };
        toast('❌ ' + (map[m] || m), 'err');
    }
}

document.addEventListener('click', (ev) => {
    const del = ev.target.closest('[data-user-delete]');
    if (del) { deleteUser(del.dataset.userDelete, del.dataset.userName); }
});

document.addEventListener('submit', (ev) => {
    if (ev.target?.id === 'userCreateForm') {
        ev.preventDefault();
        createUser(ev.target);
    }
});

// ═══════════════════════════════════════════════════════════════════════
// ЕДИНАЯ СМЕНА ЛОГИНА + ПАРОЛЯ
// Оба поля обязательны: нельзя оставить старый пароль при новом логине.
// Пароль уходит ТОЛЬКО POST-телом (не в URL, не в логах).
// ═══════════════════════════════════════════════════════════════════════

async function submitCredentialsChange(form) {
    const fd = new FormData(form);
    const body = {
        current_password: String(fd.get('current_password') || ''),
        new_username: String(fd.get('new_username') || '').trim(),
        new_password: String(fd.get('new_password') || ''),
        confirm_password: String(fd.get('confirm_password') || ''),
    };
    if (body.new_password !== body.confirm_password) {
        toast('❌ Пароли не совпадают', 'err');
        return;
    }
    if (body.new_password.length < 12) {
        toast('❌ Пароль короче 12 символов', 'err');
        return;
    }
    const btn = form.querySelector('button[type=submit]');
    if (btn) { btn.disabled = true; btn.textContent = '⏳ сохранение…'; }
    try {
        const r = await api('/admin/api/account/credentials', { method: 'POST', body });
        form.reset();
        toast('✅ ' + (r.note || 'Учётные данные изменены. Войдите заново.'), 'ok', 6000);
        setTimeout(() => { isAuthenticated = false; showLogin(); }, 1200);
    } catch (e) {
        const m = String(e.message || e);
        const map = {
            invalid_current_password: 'Неверный текущий пароль',
            invalid_username_length: 'Логин должен быть 3–64 символа',
            invalid_username_chars: 'Логин: только латиница, цифры, _ . -',
            password_too_short: 'Пароль короче 12 символов',
            password_mismatch: 'Пароли не совпадают',
            password_unchanged: 'Новый пароль совпадает со старым',
        };
        toast('❌ ' + (map[m] || m), 'err');
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = 'Сохранить изменения'; }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// ИДЕНТИЧНОСТЬ УЗЛА (мастер / нода) — в разделе «Аккаунт»
// ═══════════════════════════════════════════════════════════════════════

async function loadNodeIdentity() {
    try {
        const n = await api('/admin/api/node');
        const set = (id, v) => { const el = $(id); if (el) el.textContent = v; };
        if (!n.ok) {
            set('nodeIdValue', 'лицензия не установлена');
            return;
        }
        set('nodeIdValue', n.node_id);
        set('nodeRoleValue', n.role_display);
        set('nodeNameValue', n.display_name || '—');
        set('nodePartnerValue', n.paired_with || '— не задан —');
        const sel = $('nodeRoleSelect');
        if (sel) sel.value = n.role || 'master';
        const form = $('nodeForm');
        if (form) {
            const dn = form.querySelector('[name=display_name]');
            if (dn) dn.value = n.display_name || '';
            const pw = form.querySelector('[name=paired_with]');
            if (pw) pw.value = n.paired_with || '';
        }
    } catch (e) {
        if (e.status === 401) return;
        console.warn('node identity:', e);
    }
}

document.addEventListener('submit', async (ev) => {
    if (ev.target?.id !== 'nodeForm') return;
    ev.preventDefault();
    const fd = new FormData(ev.target);
    try {
        const r = await api('/admin/api/node', {
            method: 'POST',
            body: {
                role: String(fd.get('role') || 'master'),
                display_name: String(fd.get('display_name') || '').trim(),
                paired_with: String(fd.get('paired_with') || '').trim(),
            },
        });
        toast(`✅ ${r.role_display}: ${r.node_id}`, 'ok', 6000);
        await loadNodeIdentity();
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    }
});

// ═══════════════════════════════════════════════════════════════════════
// РЕПЛИКАЦИЯ: управление (мастер ↔ нода)
// ═══════════════════════════════════════════════════════════════════════

async function loadReplication() {
    try {
        const d = await api('/admin/api/replication');
        const set = (id, v) => { const el = $(id); if (el) el.textContent = v; };
        const r = d.replica || {};
        const isMaster = d.role === 'master';

        set('replRole', isMaster ? '👑 Главный' : '🛡 Резервный');
        set('replNodeId', d.node_id || '—');
        set('replPartner', d.paired_with || 'не связан');
        const lag = Number(r.lag_ops || 0);
        set('replLag', isMaster
            ? '— (раздаёт)'
            : (lag > 0 ? `${formatNumber(lag)} оп.` : '0 — всё синхронно'));

        // БОЛЬШОЙ СТАТУС
        const hero = $('replStatusBox');
        const icon = $('replDot');
        const title = $('replStatusText');
        const sub = $('replStatusSub');
        let cls = '', ic = '', ttl = '', sbt = '';

        if (isMaster) {
            // Главный сервер «раздаёт данные» только если журнал ВКЛЮЧЁН.
            // Если журнал выключен — раздавать нечего: плашка меняется.
            const journalOn = d.replog_enabled !== false;
            if (journalOn) {
                cls = 'is-ok'; ic = '👑';
                ttl = 'Главный сервер — раздаёт данные';
                sbt = `Журнал изменений: ${formatNumber(d.master_lsn || 0)} операций`;
            } else {
                cls = 'is-stop'; ic = '⏸';
                ttl = 'Журнал выключен — данные не раздаются';
                sbt = 'Включите «📜 Журнал репликации», чтобы резервный сервер получал изменения.';
            }
        } else if (!r.enabled) {
            cls = 'is-stop'; ic = '⏸';
            ttl = 'Репликация остановлена';
            sbt = 'Данные с главного сервера НЕ поступают. Нажмите «▶ Запустить».';
        } else if (r.status === 'connected') {
            cls = 'is-ok'; ic = '✅';
            ttl = 'Репликация работает';
            sbt = `Данные поступают с ${r.master_url || 'главного сервера'}` +
                  (r.lag_secs ? ` · задержка ${r.lag_secs} с` : ' · задержки нет');
        } else if (r.status === 'reconnecting') {
            cls = 'is-error'; ic = '⚠️';
            ttl = 'Нет связи с главным сервером';
            sbt = `Пытаемся переподключиться к ${r.master_url || '—'} · ошибок: ${r.errors || 0}`;
        } else if (r.status === 'no_master_url') {
            cls = 'is-error'; ic = '❓';
            ttl = 'Не указан адрес главного сервера';
            sbt = 'Откройте «Расширенные настройки» и укажите адрес.';
        } else {
            cls = 'is-error'; ic = '⚠️';
            ttl = 'Состояние: ' + (r.status || 'неизвестно');
            sbt = 'Нажмите «⟳ Обновить» или проверьте настройки.';
        }

        if (hero) hero.className = 'repl-hero ' + cls;
        if (icon) icon.textContent = ic;
        if (title) title.textContent = ttl;
        if (sub) sub.textContent = sbt;

        // Временное окно синхронизации — только когда связь в порядке
        replWindowRender(cls === 'is-ok');

        // КНОПКИ: активность
        const startBtn = $('replStartBtn');
        const stopBtn = $('replStopBtn');
        if (startBtn) {
            startBtn.disabled = isMaster || Boolean(r.enabled);
            startBtn.title = isMaster
                ? 'На главном сервере репликация не запускается — он раздаёт данные'
                : (r.enabled ? 'Уже запущена' : 'Начать копирование данных с главного сервера');
        }
        if (stopBtn) {
            stopBtn.disabled = isMaster || !r.enabled;
            stopBtn.title = isMaster
                ? 'На главном сервере нечего останавливать'
                : (!r.enabled ? 'Репликация уже остановлена' : 'Остановить поступление данных');
        }

        // форма
        const form = $('replForm');
        if (form) {
            const mu = form.querySelector('[name=master_url]');
            if (mu && document.activeElement !== mu) mu.value = r.master_url || '';
            const ps = form.querySelector('[name=poll_secs]');
            if (ps && document.activeElement !== ps && r.poll_interval_secs) {
                ps.value = r.poll_interval_secs;
            }
            const en = $('replEnabled');
            if (en) en.checked = Boolean(r.enabled);
        }
    } catch (e) {
        if (e.status === 401) return;
        const hero = $('replStatusBox');
        const title = $('replStatusText');
        const sub = $('replStatusSub');
        if (hero) hero.className = 'repl-hero is-error';
        if ($('replDot')) $('replDot').textContent = '❌';
        replWindowRender(false);
        if (title) title.textContent = 'Не удалось получить состояние';
        if (sub) sub.textContent = 'Ошибка: ' + (e.message || e);
    }
}

/** Кнопка «Запустить» */
async function replStart() {
    try {
        await api('/admin/api/replication', {
            method: 'POST', body: { enabled: true },
        });
        toast('Репликация запущена', 'success');
        loadReplication();
    } catch (e) {
        toast('Не удалось запустить: ' + (e.message || e), 'error');
    }
}

/** Кнопка «Остановить» */
async function replStop() {
    try {
        await api('/admin/api/replication', {
            method: 'POST', body: { enabled: false },
        });
        toast('Репликация остановлена', 'success');
        loadReplication();
    } catch (e) {
        toast('Не удалось остановить: ' + (e.message || e), 'error');
    }
}

document.addEventListener('submit', async (ev) => {
    if (ev.target?.id !== 'replForm') return;
    ev.preventDefault();
    const fd = new FormData(ev.target);
    try {
        await api('/admin/api/replication', { method: 'POST', body: {
            master_url: String(fd.get('master_url') || '').trim(),
            enabled: Boolean($('replEnabled')?.checked),
            poll_secs: Number(fd.get('poll_secs') || 5),
        }});
        toast('✅ Настройки репликации применены', 'ok');
        await loadReplication();
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    }
});

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#replRefreshBtn')) { loadReplication(); }
    if (ev.target.closest('#replStartBtn')) { replStart(); }
    if (ev.target.closest('#replStopBtn')) { replStop(); }
});

// Автообновление статуса репликации каждые 10 сек, пока открыт «Аккаунт»
setInterval(() => {
    if (currentSection === 'database' && isAuthenticated) {
        loadReplication().catch(() => {});
    }
}, 10000);


// ═══ ДИАГНОСТИКА (временно) ═══
window.__adminDiag = { errors: [], sections: {} };
window.addEventListener('error', (e) => {
    window.__adminDiag.errors.push({
        msg: e.message, file: e.filename, line: e.lineno,
    });
    console.error('[admin] JS error:', e.message, e.filename + ':' + e.lineno);
});
window.addEventListener('unhandledrejection', (e) => {
    window.__adminDiag.errors.push({ msg: String(e.reason), type: 'promise' });
    console.error('[admin] Promise rejection:', e.reason);
});

// ═══════════════════════════════════════════════════════════════════
// АВАРИЙНОЕ УПРАВЛЕНИЕ: GRETA (СТОП/ПУСК) + РЕЖИМ УЗЛА (мастер/реплика)
// ═══════════════════════════════════════════════════════════════════

function emSetBadge(id, text, cls) {
    const el = $(id);
    if (!el) return;
    el.textContent = text;
    el.className = 'emergency-badge' + (cls ? ' ' + cls : '');
}

async function emLoadState() {
    try {
        const [g, m] = await Promise.all([
            api('/admin/api/greta/status').catch(() => null),
            api('/admin/api/node/mode').catch(() => null),
        ]);
        if (g) {
            const running = !!g.running;
            if (running) emSetBadge('gretaStateBadge', '✅ работает', 'ok');
            else if (g.state === 'inactive') emSetBadge('gretaStateBadge', '⛔ остановлена', 'bad');
            else emSetBadge('gretaStateBadge', g.state || '?', 'warn');
            // СТОП активна только когда работает; ПУСК — только когда остановлена
            const sb = $('gretaStopBtn'); if (sb) sb.disabled = !running;
            const pb = $('gretaStartBtn'); if (pb) pb.disabled = running;
            const rb = $('gretaRestartBtn'); if (rb) rb.disabled = !running;
        }
        if (m) {
            if (m.is_master) emSetBadge('nodeModeBadge', '👑 мастер', 'warn');
            else emSetBadge('nodeModeBadge', '⤓ реплика', 'ok');
            // «Журнал репликации» — ТОЛЬКО на главном сервере
            const rbLog = $('replogSettingsBtn');
            if (rbLog) rbLog.style.display = m.is_master ? '' : 'none';
            const mb = $('nodeMasterBtn'); const rb = $('nodeReplicaBtn');
            // На мастере «Стать мастером» неактивна, «Стать репликой» активна
            if (mb) mb.disabled = !!m.is_master;
            if (rb) rb.disabled = !m.is_master;
            const badge = $('nodeModeBadge');
            if (badge) {
                badge.title = (m.is_master
                    ? 'Этот сервер — ГЛАВНЫЙ. Репликация выключена, данные ниоткуда не тянутся.'
                    : 'Этот сервер — РЕПЛИКА. Данные приходят с ' + (m.master_url || 'главного сервера'))
                    + (m.mode_source ? ' · режим: ' + m.mode_source : '');
            }
        }
    } catch (e) {
        console.warn('emLoadState:', e);
    }
}

async function emGreta(action, label) {
    const btnIds = ['gretaStopBtn', 'gretaStartBtn', 'gretaRestartBtn'];
    btnIds.forEach((id) => { const b = $(id); if (b) b.disabled = true; });
    try {
        const r = await api('/admin/api/greta/control', {
            method: 'POST', body: { action },
        });
        if (r && r.ok) toast(`✅ GRETA: ${label}`, 'ok');
        else toast(`⚠️ ${r && r.message ? r.message : 'не удалось'}`, 'err');
        setTimeout(emLoadState, 1500);
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    } finally {
        btnIds.forEach((id) => { const b = $(id); if (b) b.disabled = false; });
    }
}

async function emSetMode(mode) {
    const isMaster = mode === 'master';
    const msg = isMaster
        ? 'Сделать этот сервер МАСТЕРОМ?\n\nРепликация будет выключена, данные перестанут\nприходить с главного сервера. Продолжить?'
        : 'Вернуть режим РЕПЛИКИ?\n\nДанные снова начнут приходить с главного\nсервера и перезапишут локальные. Продолжить?';
    if (!confirm(msg)) return;
    try {
        const r = await api('/admin/api/node/mode', { method: 'POST', body: { mode } });
        if (r && r.ok) toast(isMaster ? '👑 Сервер теперь МАСТЕР' : '⤓ Режим реплики', 'ok');
        else toast('❌ ' + (r && r.error ? r.error : 'не удалось'), 'err');
        await emLoadState();
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    }
}

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#gretaStopBtn')) emGreta('stop', 'остановлена');
    else if (ev.target.closest('#gretaStartBtn')) emGreta('start', 'запущена');
    else if (ev.target.closest('#gretaRestartBtn')) emGreta('restart', 'перезапущена');
    else if (ev.target.closest('#nodeMasterBtn')) emSetMode('master');
    else if (ev.target.closest('#nodeReplicaBtn')) emSetMode('replica');
});

// Подгружаем состояние при открытии раздела «База данных»
document.addEventListener('DOMContentLoaded', () => {
    setTimeout(emLoadState, 2500);
    setInterval(() => {
        if (document.getElementById('emergencyPanel')) emLoadState();
    }, 15000);
});

// ═══════════════════════════════════════════════════════════════════
// ВОССТАНОВЛЕНИЕ ИЗ БЭКАПА: модальное окно (авто / ручной режим)
// ═══════════════════════════════════════════════════════════════════

const bkRestoreState = { id: '', mode: 'auto', preview: null, files: [] };

function bkRestoreOpen(backupId) {
    bkRestoreState.id = backupId;
    bkRestoreState.mode = 'auto';
    bkRestoreState.preview = null;
    const m = $('bkRestoreModal');
    if (!m) return;
    m.hidden = false;
    const idEl = $('bkRestoreId');
    if (idEl) idEl.textContent = 'Бэкап: ' + backupId;
    $('bkModeAuto')?.classList.add('active');
    $('bkModeManual')?.classList.remove('active');
    const ap = $('bkAutoPane'); if (ap) ap.hidden = false;
    const mp = $('bkManualPane'); if (mp) mp.hidden = true;
    const cb = $('bkConflictBox'); if (cb) cb.hidden = true;
    const rc = $('bkResolveConflicts'); if (rc) rc.checked = false;
    bkRestorePreview(backupId);
}

function bkRestoreClose() {
    const m = $('bkRestoreModal');
    if (m) m.hidden = true;
}

async function bkRestorePreview(backupId) {
    const info = $('bkRestoreInfo');
    if (info) info.textContent = 'Анализируем бэкап…';
    try {
        const p = await api('/admin/api/backup/restore/preview', {
            method: 'POST', body: { backup_id: backupId },
        });
        bkRestoreState.preview = p;
        bkRestoreState.files = (p.files_list || []);
        const sizeMb = ((p.size_bytes || 0) / 1024 / 1024).toFixed(1);
        const dt = p.created_at ? new Date(p.created_at * 1000).toLocaleString('ru-RU') : '—';
        if (info) {
            const integ = p.integrity_ok === false
                ? `<div style="color:#fca5a5;margin-top:6px;">⚠️ Целостность: `
                  + escapeHtml((p.integrity_issues || []).join('; ')) + `</div>`
                : `<div style="color:#6ee7b7;margin-top:6px;">✅ Целостность: архив полный</div>`;
            info.innerHTML =
                `<b>Создан:</b> ${escapeHtml(dt)}<br>` +
                `<b>Файлов:</b> ${p.files || 0} · <b>Размер:</b> ${sizeMb} МБ<br>` +
                `<b>Сохранятся локально:</b> ${(p.kept_local || []).join(', ') || '—'}` + integ;
        }
        // ручной список
        const list = $('bkManualList');
        if (list) {
            const files = p.files_list || [];
            list.innerHTML = files.length
                ? files.map((f) => `
                    <label class="bk-manual-item">
                        <input type="checkbox" value="${escapeHtml(f)}" checked>
                        <span>${escapeHtml(f)}</span>
                    </label>`).join('')
                : '<div class="bk-manual-item">Нет файлов</div>';
        }
        // конфликты
        const cb = $('bkConflictBox');
        if (p.has_conflicts) {
            if (cb) cb.hidden = false;
            const ct = $('bkConflictText');
            if (ct) {
                ct.innerHTML = `Найдено <b>${p.conflicts_count}</b> файлов, которые новее бэкапа.`
                    + `<br>Примеры: ${(p.conflicts || []).slice(0, 5)
                        .map((c) => escapeHtml(c.file)).join(', ')}`;
            }
        } else if (cb) {
            cb.hidden = true;
        }
    } catch (e) {
        if (info) info.textContent = 'Ошибка анализа: ' + (e.message || e);
    }
}

async function bkRestoreGo() {
    const btn = $('bkRestoreGo');
    const id = bkRestoreState.id;
    if (!id) return;
    if (!confirm('Восстановить данные из бэкапа?\n\n'
        + 'Текущие рабочие данные будут заменены.\n'
        + 'Пароли, сессии и ID узла сохранятся.')) return;

    if (btn) { btn.disabled = true; btn.textContent = '⏳ Восстановление…'; }
    try {
        const r = await api('/admin/api/backup/restore/apply', {
            method: 'POST',
            body: { backup_id: id },
        });
        if (r && r.ok) {
            toast(`✅ Восстановлено файлов: ${r.restored}. Перезапуск сервиса…`, 'ok', 12000);
            bkRestoreClose();
            // автоматический перезапуск через 3 секунды
            setTimeout(async () => {
                try {
                    await api('/admin/api/greta/control', { method: 'POST', body: { action: 'restart' } });
                } catch (e) { /* LAVINA сама перезапустится systemd */ }
            }, 3000);
        } else if (r && r.error === 'backup_not_found') {
            toast('❌ Бэкап не найден', 'err');
        } else {
            const msg = r && r.errors && r.errors.length
                ? r.errors.slice(0, 2).join('; ')
                : (r && r.message) || 'не удалось';
            toast('❌ ' + msg, 'err', 9000);
        }
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = '♻ Восстановить'; }
    }
}

document.addEventListener('click', (ev) => {
    const restoreBtn = ev.target.closest('[data-bk-restore]');
    if (restoreBtn) { bkRestoreOpen(restoreBtn.getAttribute('data-bk-restore')); return; }
    if (ev.target.closest('[data-bk-modal-close]')) { bkRestoreClose(); return; }
    if (ev.target.closest('#bkModeAuto')) {
        bkRestoreState.mode = 'auto';
        $('bkModeAuto')?.classList.add('active');
        $('bkModeManual')?.classList.remove('active');
        const ap = $('bkAutoPane'); if (ap) ap.hidden = false;
        const mp = $('bkManualPane'); if (mp) mp.hidden = true;
        return;
    }
    if (ev.target.closest('#bkModeManual')) {
        bkRestoreState.mode = 'manual';
        $('bkModeManual')?.classList.add('active');
        $('bkModeAuto')?.classList.remove('active');
        const ap = $('bkAutoPane'); if (ap) ap.hidden = true;
        const mp = $('bkManualPane'); if (mp) mp.hidden = false;
        return;
    }
    if (ev.target.closest('#bkRestoreGo')) { bkRestoreGo(); }
});

// ═══════════════════════════════════════════════════════════════════
// ОЧИСТКА ВСЕХ ТАБЛИЦ (с паролем) + ЖУРНАЛ РЕПЛИКАЦИИ
// ═══════════════════════════════════════════════════════════════════

function wipeOpen() {
    const m = $('wipeModal'); if (!m) return;
    m.hidden = false;
    const p = $('wipePassword'); if (p) { p.value = ''; p.focus(); }
    const i = $('wipeInfo');
    if (i) i.textContent = 'Действие необратимо. Сделайте бэкап заранее.';
}
function wipeClose() { const m = $('wipeModal'); if (m) m.hidden = true; }

async function wipeGo() {
    const pwd = ($('wipePassword')?.value || '');
    if (!pwd) { toast('Введите пароль', 'err'); return; }
    if (!confirm('⚠️ УДАЛИТЬ ВСЕ рабочие данные?\n\nПароли и сессии сохранятся.\nЭто необратимо!')) return;
    const btn = $('wipeGo'); if (btn) btn.disabled = true;
    try {
        const r = await api('/admin/api/maintenance/wipe', {
            method: 'POST', body: { password: pwd },
        });
        if (r && r.ok) {
            const fr = r.freed_bytes ? ` · освобождено ${formatBytes(r.freed_bytes)}` : '';
            toast(`✅ Очищено таблиц: ${r.tables_cleared}${fr}. Перезапуск…`, 'ok', 12000);
            wipeClose();
            if (r.needs_restart) {
                // LAVINA перезапустится сама (systemd Restart=always)
                setTimeout(() => location.reload(), 4000);
                return;
            }
            if (typeof loadDatabaseMonitor === 'function') loadDatabaseMonitor();
        } else if (r && r.error === 'invalid_password') {
            toast('❌ Неверный пароль', 'err');
            const i = $('wipeInfo'); if (i) i.textContent = '❌ Неверный пароль.';
        } else {
            toast('❌ ' + ((r && (r.error || r.message)) || 'не удалось'), 'err');
        }
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    } finally { if (btn) btn.disabled = false; }
}

async function replogOpen() {
    const m = $('replogModal'); if (!m) return;
    m.hidden = false;
    try {
        const s = await api('/admin/api/maintenance/replog');
        const en = $('replogEnabled'); if (en) en.checked = !!s.enabled;
        const d = $('replogDays'); if (d) d.value = s.retention_days || 30;
        const i = $('replogInfo');
        if (i) i.innerHTML = `Записей в журнале: <b>${formatNumber(s.rows || 0)}</b>`;
        const row = $('replogRetRow');
        if (row) row.style.opacity = s.enabled ? '1' : '.45';
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    }
}
function replogClose() { const m = $('replogModal'); if (m) m.hidden = true; }

async function replogSave() {
    const enabled = !!$('replogEnabled')?.checked;
    const days = Number($('replogDays')?.value || 30);
    if (!enabled && !confirm('Выключить журнал репликации?\n\nВСЕ старые записи будут удалены,\nреплика перестанет получать изменения.')) return;
    const btn = $('replogSave'); if (btn) btn.disabled = true;
    try {
        const r = await api('/admin/api/maintenance/replog', {
            method: 'POST', body: { enabled, retention_days: days },
        });
        if (r && r.ok) {
            toast(enabled
                ? `✅ Журнал включён (хранение ${days} дн.)`
                : '✅ Журнал выключен, записи очищены', 'ok', 8000);
            replogClose();
            if (typeof loadReplication === 'function') loadReplication();
        } else {
            toast('❌ ' + ((r && r.error) || 'не удалось'), 'err');
        }
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    } finally { if (btn) btn.disabled = false; }
}

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#wipeAllBtn')) { wipeOpen(); return; }
    if (ev.target.closest('[data-wipe-close]')) { wipeClose(); return; }
    if (ev.target.closest('#wipeGo')) { wipeGo(); return; }
    if (ev.target.closest('#replogSettingsBtn')) { replogOpen(); return; }
    if (ev.target.closest('[data-replog-close]')) { replogClose(); return; }
    if (ev.target.closest('#replogSave')) { replogSave(); return; }
});
document.addEventListener('change', (ev) => {
    if (ev.target && ev.target.id === 'replogEnabled') {
        const row = $('replogRetRow');
        if (row) row.style.opacity = ev.target.checked ? '1' : '.45';
    }
});

// ═══════════════════════════════════════════════════════════════════
// БЭКАП КАК ФАЙЛ: скачать .lvnbak / загрузить .lvnbak
// ═══════════════════════════════════════════════════════════════════

/** Скачивает бэкап одним файлом через браузер (как обычный файл). */
function bkDownloadFile(backupId) {
    // Прямая ссылка: браузер сам покажет диалог «Сохранить как…»
    const url = `/admin/api/backup/export/${encodeURIComponent(backupId)}`;
    const a = document.createElement('a');
    a.href = url;
    a.download = `greta-${backupId}.lvnbak`;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    toast('⬇ Скачивание архива началось', 'ok', 5000);
}

/** Загружает .lvnbak на сервер (multipart). */
async function bkImportFile() {
    const inp = $('bkImportFile');
    const out = $('bkImportResult');
    const file = inp && inp.files && inp.files[0];
    if (!file) { toast('Выберите файл бэкапа', 'err'); return; }
    if (out) out.textContent = `⏳ Загрузка ${file.name} (${(file.size/1024/1024).toFixed(1)} МБ)…`;

    // CSRF-токен из cookie
    const csrf = (document.cookie.split('; ').find((c) => c.startsWith('csrf_token=')) || '')
        .split('=')[1] || '';

    const pwd = ($('bkImportPassword')?.value || '').trim();
    if (!pwd) { toast('Введите пароль администратора', 'err'); return; }

    const fd = new FormData();
    fd.append('file', file, file.name);
    fd.append('password', pwd);
    // лицензионный ключ сервер берёт сам (license.key)
    const btn = $('bkImportBtn'); if (btn) btn.disabled = true;
    try {
        const resp = await fetch('/admin/api/backup/import', {
            method: 'POST',
            headers: { 'X-CSRF-Token': csrf },
            body: fd,
            credentials: 'same-origin',
        });
        const r = await resp.json().catch(() => ({}));
        if (r.ok) {
            if (out) out.innerHTML = `✅ Загружено файлов: <b>${r.files}</b> · `
                + `${(r.bytes/1024/1024).toFixed(1)} МБ<br>`
                + `<span style="color:#94a3b8">${escapeHtml(r.message || '')}</span>`;
            if (typeof loadBackups === 'function') await loadBackups();
            // ЕДИНЫЙ ПОТОК: сразу предлагаем восстановить загруженный архив
            if (r.backup_id) {
                if (confirm('✅ Архив загружен и проверен.\n\nВосстановить его сейчас?')) {
                    bkRestoreOpen(r.backup_id);
                    // автозапуск после открытия (превью уже прошло в импорте)
                    setTimeout(() => bkRestoreGo(), 800);
                } else {
                    toast('Архив добавлен в список — можно восстановить позже', 'ok', 7000);
                }
            } else {
                toast('✅ Архив загружен', 'ok', 7000);
            }
        } else {
            const map = {
                password_required: 'Введите пароль администратора',
                invalid_password:  'Неверный пароль администратора',
                license_required:  'Введите лицензионный ключ этого сервера',
                invalid_license:   'Лицензионный ключ не совпадает с ключом этого сервера',
                integrity_failed:  'Архив повреждён или неполный: '
                    + ((r.issues || []).slice(0, 3).join('; ') || ''),
                license_required:  'Лицензия не установлена или недействительна. '
                    + 'Функции бэкапа недоступны.', 
            };
            const msg = '❌ ' + (map[r.error] || r.message || r.error || 'ошибка загрузки');
            if (out) out.textContent = msg;
            toast(msg, 'err', 10000);
        }
    } catch (e) {
        if (out) out.textContent = '❌ ' + (e.message || e);
        toast('❌ ' + (e.message || e), 'err');
    } finally {
        if (btn) btn.disabled = false;
    }
}

document.addEventListener('click', (ev) => {
    const dl = ev.target.closest('[data-bk-download]');
    if (dl) { bkDownloadFile(dl.getAttribute('data-bk-download')); return; }
    if (ev.target.closest('#bkImportBtn')) { bkImportFile(); }
});

// ═══════════════════════════════════════════════════════════════════
// ЛИЦЕНЗИЯ: отображение состояния + ввод/смена ключа
// ═══════════════════════════════════════════════════════════════════

function licFmtDate(ts) {
    if (!ts) return 'бессрочно';
    const d = new Date(ts * 1000);
    return d.toLocaleDateString('ru-RU', { day: '2-digit', month: '2-digit', year: 'numeric' });
}

async function licLoad() {
    const set = (id, v) => { const el = $(id); if (el) el.textContent = v; };
    try {
        const [lic, node] = await Promise.all([
            api('/admin/api/license').catch(() => null),
            api('/admin/api/node').catch(() => null),
        ]);
        if (node) set('licOsId', node.node_id || '—');
        if (lic && lic.licensed) {
            set('licVersion', 'LAVINA ' + (lic.version || '1.0'));
            set('licExpires', licFmtDate(lic.expires_at));
            set('licLicensee', lic.licensee || '—');
            const b = $('licStateBanner'); if (b) b.hidden = true;
            const res = $('licResult');
            if (res) res.innerHTML = '<span style="color:#6ee7b7">✅ Лицензия активна</span>';
        } else {
            set('licVersion', 'LAVINA');
            set('licExpires', '—');
            set('licLicensee', '—');
            const b = $('licStateBanner'); if (b) b.hidden = false;
        }
        // Сведения об установке (первый запуск, число запусков)
        try {
            const inst = await api('/admin/api/install').catch(() => null);
            if (inst && inst.first_run) {
                const d = new Date(inst.first_run * 1000).toLocaleDateString('ru-RU');
                const res = $('licResult');
                if (res && lic && lic.licensed) {
                    res.innerHTML += `<br><span style="color:#8b9cb0;font-size:11.5px;">`
                        + `Установлено: ${d} · запусков: ${formatNumber(inst.launches || 0)}`
                        + ` · версия ${escapeHtml(inst.version || '')}</span>`;
                }
            }
        } catch (e) { /* не критично */ }
        // Показываем/скрываем разделы в зависимости от лицензии
        licApplyAccess(!!(lic && lic.licensed));
    } catch (e) {
        console.warn('licLoad:', e);
    }
}

/** Без лицензии доступен только раздел «Аккаунт». */
function licApplyAccess(licensed) {
    document.querySelectorAll('[data-section]').forEach((a) => {
        const id = a.getAttribute('data-section');
        if (!id) return;
        const allowed = licensed || id === 'account';
        a.style.display = allowed ? '' : 'none';
    });
    if (!licensed) {
        // если открыт закрытый раздел — переключаемся на «Аккаунт»
        document.querySelectorAll('.section').forEach((sec) => {
            if (sec.id !== 'section-account') sec.hidden = true;
        });
        const acc = document.getElementById('section-account');
        if (acc) acc.hidden = false;
    }
}

async function licApply() {
    const inp = $('licKeyInput');
    const out = $('licResult');
    const key = (inp?.value || '').trim();
    if (!key) { toast('Вставьте лицензионный ключ', 'err'); return; }
    if (!key.startsWith('LVN-')) { toast('Ключ должен начинаться с LVN-', 'err'); return; }
    const btn = $('licApplyBtn'); if (btn) btn.disabled = true;
    try {
        const r = await api('/admin/api/license', { method: 'POST', body: { key } });
        if (out) out.innerHTML = '<span style="color:#6ee7b7">✅ Ключ принят — перезагрузка…</span>';
        toast('✅ Лицензия активирована', 'ok', 8000);
        if (inp) inp.value = '';
        setTimeout(() => location.reload(), 1200);
    } catch (e) {
        const msg = e.message || String(e);
        if (out) out.innerHTML = '<span style="color:#fca5a5">❌ ' + escapeHtml(msg) + '</span>';
        toast('❌ ' + msg, 'err', 9000);
    } finally {
        if (btn) btn.disabled = false;
    }
}

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#licApplyBtn')) { licApply(); return; }
    if (ev.target.closest('#licToggleBtn')) {
        const inp = $('licKeyInput');
        if (inp) inp.type = inp.type === 'password' ? 'text' : 'password';
        return;
    }
});

document.addEventListener('DOMContentLoaded', () => {
    setTimeout(licLoad, 1500);
});

// ═══════════════════════════════════════════════════════════════════
// КАРТОЧКИ УПРАВЛЕНИЯ РЕПЛИКАЦИЕЙ (в блоке статуса)
// ═══════════════════════════════════════════════════════════════════

const replCfgState = { enabled: false, period: 3600, pollSecs: 0, sections: [] };

/** Обновляет вид карточки «Репликация». */
function replogCardRender(enabled) {
    const card = $('replogToggleCard');
    if (!card) return;
    card.classList.toggle('on', !!enabled);
    card.classList.toggle('off', !enabled);
    const ic = $('replogCardIcon'); if (ic) ic.textContent = enabled ? '📜' : '⏸';
    const st = $('replogCardState');
    if (st) st.textContent = enabled ? 'включена' : 'выключена';
    card.title = enabled
        ? 'Журнал репликации ведётся. Нажмите, чтобы выключить (журнал обнулится)'
        : 'Журнал репликации выключен. Нажмите, чтобы включить';
}

/** Обновляет вид карточки «Настройки». */

/** Показывает временное окно синхронизации в блоке репликации.
 *  Видно ТОЛЬКО когда связь OK (cls === 'is-ok').
 *  Значение берётся из настроек (replCfgState.period, секунды).
 */

/** Обновляет карточку VACUUM в блоке «Мониторинг базы данных».
 *  Показывает: размер БД · долю мусора · когда сработает авто-VACUUM.
 */
async function vacuumCardLoad() {
    const st = $('vacuumState');
    const sub = $('vacuumSub');
    const card = $('vacuumCard');
    if (!st) return;
    try {
        const v = await api('/admin/api/maintenance/vacuum/status');
        const pct = Number(v.dead_pct || 0);
        const mb = Number(v.data_mb || 0);
        const need = !!v.needs_vacuum;

        // Иконка состояния: чисто / накопилось / пора
        let icon = '🧹';
        let color = '#34d399';
        if (need) { icon = '⚠️'; color = '#fbbf24'; }
        else if (pct > 10) { icon = '🧽'; color = '#7dd3fc'; }

        st.textContent = `${mb.toFixed(1)} МБ · мусор ${pct}%`;
        st.style.color = color;
        if (sub) sub.textContent = need
            ? 'сработает в ближайший час'
            : (v.interval_secs === 3600 ? 'каждый час · порог 20%' : 'каждый час · порог 20%');
        if (card) {
            card.title =
                `VACUUM физически удаляет MVCC-версии удалённых и обновлённых строк.\n\n` +
                `Размер БД: ${mb.toFixed(1)} МБ\n` +
                `Мусор: ${pct}% (порог ${v.threshold_pct}%)\n` +
                `Периодичность: каждый час\n` +
                (need ? 'Статус: пора сжать (сработает автоматически)' : 'Статус: в норме');
        }
    } catch (e) {
        st.textContent = '—';
        if (sub) sub.textContent = 'каждый час · порог 20%';
    }
}

/** Человекочитаемый период: 5 минут / 1 час / 24 часа / 7 дней. */
function _periodLabel(secs) {
    const map = {
        0: 'сразу', 300: '5 мин', 900: '15 мин', 1800: '30 мин',
        3600: '1 ч', 21600: '6 ч', 43200: '12 ч', 86400: '24 ч',
        259200: '3 дн', 604800: '7 дн',
    };
    const n = Number(secs || 0);
    return map[n] || (n > 0 ? `${n} с` : '—');
}

/** ДВА индикатора в блоке репликации (видны только когда связь OK):
 *    ⚡ скорость опроса  — технический интервал poll_secs;
 *    📅 окно репликации  — период синхронизации из «Настроек».
 */
function replWindowRender(isOk) {
    const box = $('replWindow');
    if (!box) return;
    if (!isOk) { box.hidden = true; return; }

    // Опрос реплики (poll_secs, секунды).
    const poll = Number(
        (typeof replCfgState !== 'undefined' && replCfgState.pollSecs) || 0
    );
    const v1 = $('replWindowValue');
    const n1 = $('replWindowNote');
    // Компактно: 5 с / 60 с / 1 ч — без длинных подписей.
    if (v1) {
        v1.textContent = poll >= 3600 && poll % 3600 === 0
            ? `${poll / 3600} ч`
            : (poll >= 60 && poll % 60 === 0 ? `${poll / 60} мин` : `${poll} с`);
    }
    if (n1) n1.textContent = '';

    // Окно репликации — выбранный вручную период.
    const period = Number(
        (typeof replCfgState !== 'undefined' && replCfgState.period) || 0
    );
    const v2 = $('replCfgWindowValue');
    const n2 = $('replCfgWindowNote');
    if (v2) v2.textContent = _periodLabel(period);
    if (n2) n2.textContent = '';

    box.hidden = false;
}

function replCfgCardRender(period) {
    const st = $('replSettingsState');
    if (!st) return;
    const map = { 300: '5 мин', 1800: '30 мин', 3600: '1 час', 21600: '6 ч',
                  43200: '12 ч', 86400: '24 ч', 259200: '3 дня',
                  604800: '7 дней', 0: 'сразу' };
    st.textContent = map[period] || 'период';
}

/** Загружает состояние карточек. */
async function replCfgLoad() {
    try {
        const [r, l] = await Promise.all([
            api('/admin/api/replication').catch(() => null),
            api('/admin/api/maintenance/replog').catch(() => null),
        ]);
        if (r) {
            // журнал репликации — верхний уровень replog_enabled
            const rep = r.replica || {};
            const isReplica = (r.role === 'replica');
            replCfgState.enabled = !!r.replog_enabled;
            // ФИКС v24.83: выбранный вручную период — из localStorage.
            // poll_secs — скорость опроса (техническая), НЕ период.
            const savedPeriod = Number(localStorage.getItem('repl_cfg_period') || 0);
            replCfgState.period = savedPeriod > 0 ? savedPeriod : 3600;
            // Отдельно сохраняем скорость опроса для индикатора.
            replCfgState.pollSecs = Number(rep.poll_secs || 0);
            replCfgState.isReplica = isReplica;
            // На РЕПЛИКЕ журнал всегда выключен (она ПРИНИМАЕТ данные).
            // Показываем не «выключен», а «получает данные» — иначе
            // выглядит, будто репликация сломана.
            if (isReplica) {
                const card = $('replogToggleCard');
                if (card) {
                    card.classList.remove('on', 'off');
                    card.classList.add(rep.enabled ? 'on' : 'off');
                    const ic = $('replogCardIcon');
                    if (ic) ic.textContent = rep.enabled ? '📥' : '⏸';
                    const st = $('replogCardState');
                    if (st) st.textContent = rep.enabled ? 'получает данные' : 'остановлена';
                    card.title = rep.enabled
                        ? `Это резервный сервер. Данные поступают с главного` +
                          (rep.last_lsn ? ` · LSN ${formatNumber(rep.last_lsn)}` : '')
                        : 'Репликация остановлена — данные не поступают';
                    card.dataset.replicaMode = '1';
                }
            } else {
                replogCardRender(replCfgState.enabled);
                const card = $('replogToggleCard');
                if (card) {
                    card.dataset.replicaMode = '';
                    card.title = r.replog_enabled
                        ? `Журнал ведётся · операций: ${formatNumber(r.master_lsn || 0)}`
                        : 'Журнал выключен — данные не раздаются';
                }
            }
            replCfgCardRender(replCfgState.period);
        }
        if (l) {
            const info = $('replCfgInfo');
            if (info) info.innerHTML = `Журнал репликации: <b>${formatNumber(l.rows || 0)}</b> операций`;
            const sel = $('replCfgPeriod');
            if (sel && l.retention_days) { /* период хранения — отдельно */ }
        }
    } catch (e) { console.warn('replCfgLoad:', e); }
}

/** Переключает журнал репликации. */
async function replogCardToggle() {
    const want = !replCfgState.enabled;
    if (!want && !confirm('Выключить журнал репликации?\n\nВсе записи журнала будут УДАЛЕНЫ.\nРеплика перестанет получать изменения.')) return;
    try {
        await api('/admin/api/maintenance/replog', {
            method: 'POST', body: { enabled: want },
        });
        replCfgState.enabled = want;
        replogCardRender(want);
        toast(want ? '✅ Репликация включена' : '⏸ Репликация выключена, журнал обнулён',
              'ok', 6000);
        if (typeof loadReplication === 'function') loadReplication();
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    }
}

/** Открывает модалку настроек. */
function replCfgOpen() {
    const m = $('replCfgModal'); if (!m) return;
    m.hidden = false;
    const sel = $('replCfgPeriod');
    if (sel) sel.value = String(replCfgState.period || 3600);
    replCfgLoad();
}
function replCfgClose() { const m = $('replCfgModal'); if (m) m.hidden = true; }

/** Сохраняет настройки. */
async function replCfgSave() {
    const period = Number($('replCfgPeriod')?.value || 3600);
    const sections = Array.from(document.querySelectorAll('#replCfgSections input:checked'))
        .map((x) => x.value);
    const btn = $('replCfgSave'); if (btn) btn.disabled = true;
    try {
        await api('/admin/api/replication', {
            method: 'POST',
            body: { enabled: replCfgState.enabled, poll_secs: Math.max(2, period || 2) },
        });
        localStorage.setItem('repl_sections', JSON.stringify(sections));
        // ФИКС v24.83: период репликации (окно) сохраняем в localStorage,
        // потому что бэкенд держит poll_secs только в памяти и сбрасывает
        // его при рестарте. Это ДВА разных значения:
        //   • poll_secs    — скорость опроса реплики (технический интервал);
        //   • replCfgPeriod — окно/период синхронизации, выбранный вручную.
        localStorage.setItem('repl_cfg_period', String(period));
        replCfgState.period = period;
        replCfgCardRender(period);
        toast('✅ Настройки сохранены', 'ok');
        replCfgClose();
    } catch (e) {
        toast('❌ ' + (e.message || e), 'err');
    } finally { if (btn) btn.disabled = false; }
}

document.addEventListener('click', (ev) => {
    if (ev.target.closest('#replogToggleCard')) {
        // На реплике журнал не переключается — карточка информационная.
        const card = $('replogToggleCard');
        if (card && card.dataset.replicaMode === '1') {
            toast('Резервный сервер получает данные с главного — журнал ведётся только на мастере', 'info', 5000);
            return;
        }
        replogCardToggle();
        return;
    }
    if (ev.target.closest('#replSettingsCard')) { replCfgOpen(); return; }
    if (ev.target.closest('[data-replcfg-close]')) { replCfgClose(); return; }
    if (ev.target.closest('#replCfgSave')) { replCfgSave(); }
});

// восстанавливаем выбранные разделы
document.addEventListener('DOMContentLoaded', () => {
    try {
        const saved = JSON.parse(localStorage.getItem('repl_sections') || 'null');
        if (Array.isArray(saved)) {
            document.querySelectorAll('#replCfgSections input').forEach((c) => {
                c.checked = saved.includes(c.value);
            });
        }
    } catch (e) { /* ignore */ }
    setTimeout(replCfgLoad, 2000);
    setInterval(replCfgLoad, 20000);
});

// ── ПРИВЯЗКА КНОПОК ПРИЛОЖЕНИЙ СРАЗУ (09.12.2026) ────────────
// Кнопка поиска должна работать без ожидания загрузки аналитики.
if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () {
        try { bindAppControlButtons(); } catch (e) { console.warn('bind apps:', e); }
    });
} else {
    try { bindAppControlButtons(); } catch (e) { console.warn('bind apps:', e); }
}
// повторно — после возможной перерисовки (инициализация секций)
setTimeout(function () {
    try { bindAppControlButtons(); } catch (e) {}
}, 1500);
