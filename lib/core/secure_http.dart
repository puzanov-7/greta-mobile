import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'cert_pin.dart';
import 'endpoints.dart';
import 'http_pool.dart';

/// HTTP-клиент GRETA: пул + TOFU-пиннинг + retry + fallback.
class SecureHttp {
  static const Duration readTimeout = Duration(seconds: 20);

  /// GET с retry и fallback.
  static Future<HttpResponse> get(String path, {Map<String, String>? headers}) =>
      _withFallback((b) => _getOnce(b, path, headers));

  /// POST с retry и fallback.
  static Future<HttpResponse> post(
    String path, {
    Map<String, String>? headers,
    String? body,
  }) =>
      _withFallback((b) => _postOnce(b, path, headers, body));

  static Future<HttpResponse> _withFallback(
    Future<HttpResponse> Function(String base) call,
  ) async {
    Object? lastErr;
    for (final base in Endpoints.all) {
      try {
        return await HttpPool.withRetry(() => call(base));
      } catch (e) {
        lastErr = e;
        HttpPool.instance.reset();
      }
    }
    throw lastErr ?? Exception('Нет соединения с сервером');
  }

  static Future<void> _check(X509Certificate? cert) async {
    final ok = await CertPin.verify(cert);
    if (!ok) throw const CertPinException('Сертификат сервера изменился');
  }

  static Future<HttpResponse> _getOnce(
      String base, String path, Map<String, String>? headers) async {
    final req = await HttpPool.instance.client.getUrl(Uri.parse('$base$path'));
    headers?.forEach(req.headers.set);
    req.headers.set(HttpHeaders.acceptHeader, 'application/json');
    final resp = await req.close().timeout(readTimeout);
    await _check(resp.certificate);
    final text = await resp.transform(utf8.decoder).join().timeout(readTimeout);
    return HttpResponse(resp.statusCode, text);
  }

  static Future<HttpResponse> _postOnce(
      String base, String path, Map<String, String>? headers, String? body) async {
    final req = await HttpPool.instance.client.postUrl(Uri.parse('$base$path'));
    headers?.forEach(req.headers.set);
    if (body != null) {
      final bytes = utf8.encode(body);
      req.headers.set(HttpHeaders.contentTypeHeader, 'application/json; charset=utf-8');
      req.headers.contentLength = bytes.length;
      req.add(bytes);
    }
    final resp = await req.close().timeout(readTimeout);
    await _check(resp.certificate);
    final text = await resp.transform(utf8.decoder).join().timeout(readTimeout);
    return HttpResponse(resp.statusCode, text);
  }
}

class HttpResponse {
  final int statusCode;
  final String body;
  HttpResponse(this.statusCode, this.body);
}

class CertPinException implements Exception {
  final String message;
  const CertPinException(this.message);
  @override
  String toString() => message;
}
