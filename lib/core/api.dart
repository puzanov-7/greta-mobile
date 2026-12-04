import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import 'cert_pin.dart';
import 'device_id.dart';
import 'secure_http.dart';

/// Ошибка API с HTTP-кодом и текстом от сервера.
class ApiException implements Exception {
  final int code;
  final String message;
  ApiException(this.code, this.message);
  @override
  String toString() => message;
}

/// Клиент REST API GRETA.
///
/// Авторизация — Bearer-токен из `/api/mobile/login`. Токен хранится
/// в SharedPreferences и подставляется автоматически.
class Api {
  Api._();
  static final Api instance = Api._();

  /// Базовый адрес. Меняется в настройках приложения (экран «Сервер»).
  String baseUrl = 'https://gsign.duckdns.org:8443';
  static const _kBaseUrl = 'greta_base_url';
  static const _kToken = 'greta_token';

  String? _token;
  String? get token => _token;
  bool get isLoggedIn => _token != null && _token!.isNotEmpty;

  Future<void> load() async {
    final prefs = await SharedPreferences.getInstance();
    baseUrl = prefs.getString(_kBaseUrl) ?? baseUrl;
    _token = prefs.getString(_kToken);
  }

  Future<void> setBaseUrl(String url) async {
    baseUrl = url.trim().replaceAll(RegExp(r'/+$'), '');
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_kBaseUrl, baseUrl);
  }

  Future<void> _saveToken(String? t) async {
    _token = t;
    final prefs = await SharedPreferences.getInstance();
    if (t == null || t.isEmpty) {
      await prefs.remove(_kToken);
    } else {
      await prefs.setString(_kToken, t);
    }
  }

  Map<String, String> _headers({bool json = true}) => {
        if (json) 'Content-Type': 'application/json; charset=utf-8',
        if (_token != null) 'Authorization': 'Bearer $_token',
      };

  dynamic _decode(HttpResponse r) {
    dynamic body;
    try {
      body = jsonDecode(r.body);
    } catch (_) {
      body = null;
    }
    if (r.statusCode >= 200 && r.statusCode < 300) {
      return body;
    }
    final msg = (body is Map && (body['error'] ?? body['message']) != null)
        ? (body['error'] ?? body['message']).toString()
        : 'Ошибка сервера (${r.statusCode})';
    throw ApiException(r.statusCode, msg);
  }

  Future<dynamic> get(String path) async {
    final r = await SecureHttp.get(path, headers: _headers(json: false));
    return _decode(r);
  }

  Future<dynamic> post(String path,
      {Map<String, dynamic>? body, Map<String, String>? extraHeaders}) async {
    final h = _headers();
    if (extraHeaders != null) h.addAll(extraHeaders);
    final r = await SecureHttp.post(path, headers: h,
        body: jsonEncode(body ?? {}));
    return _decode(r);
  }

  // ── Авторизация ────────────────────────────────────────────────
  Future<Map<String, dynamic>> register(
      String email, String password, String device) async {
    final r = await post('/api/mobile/register', body: {
      'email': email,
      'password': password,
      'device': device,
    });
    await _saveToken(r['token'] as String?);
    return Map<String, dynamic>.from(r as Map);
  }

  /// Гостевой вход — привязка к устройству.
  ///
  /// Клиент присылает device_hash = SHA-256(android_id|package|salt).
  /// Сервер по нему выдаёт/находит guestNNNNNNN и HMAC-пин.
  Future<Map<String, dynamic>> guest(String device) async {
    final dh = await DeviceId.hash();
    final model = await DeviceId.model();
    final prefs = await SharedPreferences.getInstance();
    final oldPin = prefs.getString('greta_guest_pin');

    final r = await post('/api/mobile/guest', body: {
      'device_hash': dh,
      'device': device,
      'model': model,
    }, extraHeaders: oldPin != null ? {'X-Guest-Pin': oldPin} : null);

    await _saveToken(r['token'] as String?);
    final pin = r['pin'];
    if (pin is String && pin.isNotEmpty) {
      await prefs.setString('greta_guest_pin', pin);
    }
    final gname = r['guest_name'];
    if (gname is String && gname.isNotEmpty) {
      await prefs.setString('greta_guest_name', gname);
    }
    return Map<String, dynamic>.from(r as Map);
  }

  /// Номер гостя (guest1197403) — для отображения в профиле.
  Future<String?> guestName() async {
    final prefs = await SharedPreferences.getInstance();
    return prefs.getString('greta_guest_name');
  }

  /// Проверка версии для автообновления.
  /// Заодно обновляет сохранённый TLS-хеш (tls_pin с сервера).
  Future<Map<String, dynamic>> version() async {
    final r = Map<String, dynamic>.from(await get('/api/mobile/version') as Map);
    final pin = r['tls_pin'];
    if (pin is String && pin.isNotEmpty) {
      await CertPin.save(pin);
    }
    return r;
  }

  Future<Map<String, dynamic>> login(
      String email, String password, String device) async {
    final r = await post('/api/mobile/login', body: {
      'email': email,
      'password': password,
      'device': device,
    });
    await _saveToken(r['token'] as String?);
    return Map<String, dynamic>.from(r as Map);
  }

  Future<void> logout() async {
    try {
      await post('/api/mobile/logout');
    } catch (_) {}
    await _saveToken(null);
  }

  // ── Данные ─────────────────────────────────────────────────────
  Future<Map<String, dynamic>> me() async =>
      Map<String, dynamic>.from(await get('/api/mobile/me') as Map);

  Future<Map<String, dynamic>> wallet() async =>
      Map<String, dynamic>.from(await get('/api/mobile/wallet') as Map);

  Future<List<dynamic>> history() async =>
      (await get('/api/mobile/history') as Map)['items'] as List<dynamic>? ?? [];

  Future<Map<String, dynamic>> pricing() async =>
      Map<String, dynamic>.from(await get('/api/mobile/pricing') as Map);

  Future<List<dynamic>> forecasts() async =>
      (await get('/api/mobile/forecasts') as Map)['items'] as List<dynamic>? ?? [];

  Future<Map<String, dynamic>> forecast(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/forecast/$symbol') as Map);

  Future<List<dynamic>> arena() async =>
      (await get('/api/mobile/arena') as Map)['items'] as List<dynamic>? ?? [];

  Future<List<dynamic>> news() async =>
      (await get('/api/mobile/news') as Map)['items'] as List<dynamic>? ?? [];

  Future<Map<String, dynamic>> market(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/market/$symbol') as Map);

  /// График цены: свечи + прогноз.
  Future<Map<String, dynamic>> chart(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/chart/$symbol') as Map);

  /// Данные графика с сайта (свечи + прогноз + пробои + сентимент).
  /// Берём готовый расчёт сайта, чтобы приложение не расходилось с ним.
  Future<Map<String, dynamic>> chartData(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/embed/chart_data?symbol=$symbol') as Map);

  /// График сентимента: точки новостей со score.
  Future<Map<String, dynamic>> sentiment(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/sentiment/$symbol') as Map);

  /// Дайджест: проверки с баллом.
  Future<Map<String, dynamic>> digest(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/digest/$symbol') as Map);

  /// Сингулярность: 6 моделей с 5 реальными осями (как на сайте).
  Future<Map<String, dynamic>> singularity(String symbol) async =>
      Map<String, dynamic>.from(
          await get('/api/mobile/singularity/$symbol') as Map);

  /// Главный экран: активы + король + точность (лёгкий, для опроса).
  Future<Map<String, dynamic>> overview() async =>
      Map<String, dynamic>.from(await get('/api/mobile/overview') as Map);

  /// Личный расход токенов этого устройства (как в DeepSeek).
  Future<Map<String, dynamic>> usage() async =>
      Map<String, dynamic>.from(await get('/api/mobile/usage') as Map);
}
