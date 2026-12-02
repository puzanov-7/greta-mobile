import 'dart:convert';
import 'dart:io';
import 'package:shared_preferences/shared_preferences.dart';

/// Сертификатный пиннинг с ДИНАМИЧЕСКИМ обновлением.
///
/// Схема (TOFU + автообновление):
///   1. При первом запуске СПИСОК хешей пуст → пиннинг выключен,
///      но TLS-проверка ОС работает (сертификат должен быть валидным).
///   2. После успешного рукопожатия сохраняем SPKI в SharedPreferences.
///   3. Дальше сверяем с сохранённым. Не совпало → ошибка.
///   4. Сервер в /api/mobile/version отдаёт `tls_pin` — актуальный хеш.
///      Приложение обновляет сохранённый хеш (защита от «залипания»
///      при плановом перевыпуске Let's Encrypt раз в 90 дней).
///
/// Почему не жёстко захардкожено: Let's Encrypt меняет сертификат
/// каждые 90 дней. Захардкоженный хеш сломал бы приложение.
class CertPin {
  static const _kStored = 'greta_tls_pin_spki';

  static String? _cached;
  static bool _loaded = false;

  /// Загрузить сохранённый хеш из SharedPreferences.
  static Future<String?> load() async {
    if (_loaded) return _cached;
    final prefs = await SharedPreferences.getInstance();
    _cached = prefs.getString(_kStored);
    _loaded = true;
    return _cached;
  }

  /// Сохранить хеш (первое соединение или обновление с сервера).
  static Future<void> save(String spki) async {
    _cached = spki;
    _loaded = true;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_kStored, spki);
  }

  /// Проверить сертификат.
  ///   • если хеша ещё нет — сохраняем и пропускаем (TOFU);
  ///   • если есть — сравниваем.
  static Future<bool> verify(X509Certificate? cert) async {
    if (cert == null) return false;
    final got = spkiSha256(cert.der);
    final stored = await load();
    if (stored == null || stored.isEmpty) {
      await save(got);
      return true;
    }
    return _eq(stored, got);
  }

  /// SPKI-хеш из DER-сертификата.
  static String spkiSha256(List<int> der) {
    final spki = _extractSpki(der);
    if (spki == null) return '';
    return base64.encode(_Sha256.digest(spki));
  }

  static List<int>? _extractSpki(List<int> der) {
    final outer = _readTlv(der, 0);
    if (outer == null || outer.tag != 0x30) return null;
    final tbs = _readTlv(der, outer.valueOffset);
    if (tbs == null || tbs.tag != 0x30) return null;
    var pos = tbs.valueOffset;
    final end = tbs.valueOffset + tbs.length;
    var idx = 0;
    while (pos < end) {
      final tlv = _readTlv(der, pos);
      if (tlv == null) return null;
      if (idx == 0 && tlv.tag == 0xa0) {
        pos = tlv.valueOffset + tlv.length;
        idx++;
        continue;
      }
      final normalIndex = idx == 0 ? 0 : idx - 1;
      if (normalIndex == 5) {
        return der.sublist(tlv.start, tlv.valueOffset + tlv.length);
      }
      pos = tlv.valueOffset + tlv.length;
      idx++;
    }
    return null;
  }

  static _Tlv? _readTlv(List<int> data, int offset) {
    if (offset + 2 > data.length) return null;
    final start = offset;
    final tag = data[offset++];
    var len = data[offset++];
    if (len & 0x80 != 0) {
      final n = len & 0x7f;
      if (n == 0 || n > 4 || offset + n > data.length) return null;
      len = 0;
      for (var i = 0; i < n; i++) {
        len = (len << 8) | data[offset++];
      }
    }
    if (offset + len > data.length) return null;
    return _Tlv(tag, offset, len, start);
  }

  static bool _eq(String a, String b) {
    if (a.length != b.length) return false;
    var r = 0;
    for (var i = 0; i < a.length; i++) {
      r |= a.codeUnitAt(i) ^ b.codeUnitAt(i);
    }
    return r == 0;
  }
}

class _Tlv {
  final int tag;
  final int valueOffset;
  final int length;
  final int start;
  _Tlv(this.tag, this.valueOffset, this.length, this.start);
}

class _Sha256 {
  static const _k = <int>[
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b,
    0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01,
    0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7,
    0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152,
    0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147,
    0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
    0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819,
    0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116, 0x1e376c08,
    0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f,
    0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
  ];

  static List<int> digest(List<int> data) {
    final buf = <int>[...data];
    final bitLen = data.length * 8;
    buf.add(0x80);
    while (buf.length % 64 != 56) buf.add(0);
    for (var i = 7; i >= 0; i--) buf.add((bitLen >> (i * 8)) & 0xff);

    var h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372,
        h3 = 0xa54ff53a, h4 = 0x510e527f, h5 = 0x9b05688c,
        h6 = 0x1f83d9ab, h7 = 0x5be0cd19;

    for (var off = 0; off < buf.length; off += 64) {
      final w = List<int>.filled(64, 0);
      for (var i = 0; i < 16; i++) {
        w[i] = (buf[off + i * 4] << 24) | (buf[off + i * 4 + 1] << 16) |
            (buf[off + i * 4 + 2] << 8) | buf[off + i * 4 + 3];
      }
      for (var i = 16; i < 64; i++) {
        final s0 = _rotr(w[i - 15], 7) ^ _rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
        final s1 = _rotr(w[i - 2], 17) ^ _rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) & 0xffffffff;
      }
      var a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
      for (var i = 0; i < 64; i++) {
        final s1 = _rotr(e, 6) ^ _rotr(e, 11) ^ _rotr(e, 25);
        final ch = (e & f) ^ (~e & g);
        final t1 = (h + s1 + ch + _k[i] + w[i]) & 0xffffffff;
        final s0 = _rotr(a, 2) ^ _rotr(a, 13) ^ _rotr(a, 22);
        final maj = (a & b) ^ (a & c) ^ (b & c);
        final t2 = (s0 + maj) & 0xffffffff;
        h = g; g = f; f = e;
        e = (d + t1) & 0xffffffff;
        d = c; c = b; b = a;
        a = (t1 + t2) & 0xffffffff;
      }
      h0 = (h0 + a) & 0xffffffff; h1 = (h1 + b) & 0xffffffff;
      h2 = (h2 + c) & 0xffffffff; h3 = (h3 + d) & 0xffffffff;
      h4 = (h4 + e) & 0xffffffff; h5 = (h5 + f) & 0xffffffff;
      h6 = (h6 + g) & 0xffffffff; h7 = (h7 + h) & 0xffffffff;
    }

    final out = <int>[];
    for (final v in [h0, h1, h2, h3, h4, h5, h6, h7]) {
      out.addAll([(v >> 24) & 0xff, (v >> 16) & 0xff, (v >> 8) & 0xff, v & 0xff]);
    }
    return out;
  }

  static int _rotr(int x, int n) => ((x >> n) | (x << (32 - n))) & 0xffffffff;
}
