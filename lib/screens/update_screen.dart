import 'dart:io';

import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';

import '../core/app_update.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Экран обновления.
///
/// Показывается при запуске, если на сервере новая версия.
/// Кнопки:
///   • «Обновить приложение» — открывает браузер на скачивание APK;
///   • «Позже» — нет, когда обновление обязательно (force).
///
/// Автообновление: экран открывается сам при старте (Bootstrap),
/// а при нажатии «Обновить» браузер скачивает APK, Android
/// ставит его поверх старой версии.
class UpdateScreen extends StatefulWidget {
  final AppUpdate update;
  final bool force;
  final VoidCallback? onSkip;
  const UpdateScreen({
    super.key,
    required this.update,
    this.force = false,
    this.onSkip,
  });

  @override
  State<UpdateScreen> createState() => _UpdateScreenState();
}

class _UpdateScreenState extends State<UpdateScreen> {
  bool _busy = false;
  String? _err;

  Future<void> _open() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _err = null;
    });

    // Пробуем по очереди: APK → страница релиза → страница latest
    final candidates = <Uri>[
      if (widget.update.apkUrl.isNotEmpty) Uri.parse(widget.update.apkUrl),
      if (widget.update.pageUrl.isNotEmpty) Uri.parse(widget.update.pageUrl),
      Uri.parse('https://github.com/puzanov-7/greta-mobile/releases/latest'),
    ];

    for (final uri in candidates) {
      try {
        // launchUrl сам проверяет доступность — canLaunchUrl
        // на Android 11+ часто врёт без <queries>.
        final ok = await launchUrl(
          uri,
          mode: LaunchMode.externalApplication,
        ).timeout(const Duration(seconds: 10));
        if (ok) {
          if (mounted) setState(() => _busy = false);
          return;
        }
      } catch (_) {
        // пробуем следующий
      }
    }

    if (mounted) {
      setState(() {
        _busy = false;
        _err = 'Не удалось открыть браузер.\n'
            'Скачайте APK вручную:\n${widget.update.apkUrl}';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: !widget.force,
      child: Scaffold(
        body: SafeArea(
          child: Center(
            child: SingleChildScrollView(
              padding: const EdgeInsets.all(24),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 420),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    const Icon(Icons.system_update,
                        size: 64, color: GretaColors.accent),
                    const SizedBox(height: 18),
                    Text(
                      widget.force
                          ? 'Требуется обновление'
                          : 'Доступна новая версия',
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          fontSize: 22, fontWeight: FontWeight.w700),
                    ),
                    const SizedBox(height: 10),
                    Text(
                      'Версия ${widget.update.latestVersion}',
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.accent,
                          fontSize: 14,
                          fontWeight: FontWeight.w600),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      'у вас ${AppUpdate.currentVersion}',
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 12),
                    ),
                    if (widget.update.changelog.isNotEmpty) ...[
                      const SizedBox(height: 20),
                      GCard(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            const Text('ЧТО НОВОГО',
                                style: TextStyle(
                                    color: GretaColors.textDim,
                                    fontSize: 10,
                                    letterSpacing: 1,
                                    fontWeight: FontWeight.w700)),
                            const SizedBox(height: 6),
                            Text(widget.update.changelog,
                                style: const TextStyle(
                                    fontSize: 12.5, height: 1.4)),
                          ],
                        ),
                      ),
                    ],
                    if (widget.force) ...[
                      const SizedBox(height: 16),
                      Container(
                        padding: const EdgeInsets.all(12),
                        decoration: BoxDecoration(
                          color: GretaColors.err.withValues(alpha: 0.12),
                          borderRadius: BorderRadius.circular(10),
                          border: Border.all(
                              color: GretaColors.err.withValues(alpha: 0.4)),
                        ),
                        child: const Text(
                          'Эта версия больше не поддерживается. '
                          'Обновите приложение, чтобы продолжить.',
                          style:
                              TextStyle(color: GretaColors.err, fontSize: 12),
                        ),
                      ),
                    ],
                    if (_err != null) ...[
                      const SizedBox(height: 14),
                      Container(
                        padding: const EdgeInsets.all(12),
                        decoration: BoxDecoration(
                          color: GretaColors.err.withValues(alpha: 0.12),
                          borderRadius: BorderRadius.circular(10),
                          border: Border.all(
                              color: GretaColors.err.withValues(alpha: 0.4)),
                        ),
                        child: SelectableText(_err!,
                            style: const TextStyle(
                                color: GretaColors.err, fontSize: 11)),
                      ),
                    ],
                    const SizedBox(height: 24),
                    ElevatedButton.icon(
                      onPressed: _busy ? null : _open,
                      icon: _busy
                          ? const SizedBox(
                              width: 18,
                              height: 18,
                              child: CircularProgressIndicator(
                                  strokeWidth: 2, color: GretaColors.bg))
                          : const Icon(Icons.download, size: 20),
                      label: Text(_busy ? 'Открываю браузер…' : 'Обновить приложение'),
                    ),
                    if (!widget.force && widget.onSkip != null) ...[
                      const SizedBox(height: 8),
                      TextButton(
                        onPressed: widget.onSkip,
                        child: const Text('Позже',
                            style: TextStyle(color: GretaColors.textDim)),
                      ),
                    ],
                    const SizedBox(height: 16),
                    const Text(
                      'После скачивания откройте файл — Android обновит '
                      'приложение поверх старого. Данные не потеряются.',
                      textAlign: TextAlign.center,
                      style: TextStyle(
                          color: GretaColors.textDim, fontSize: 10.5),
                    ),
                    const SizedBox(height: 12),
                    // Резервная ссылка — если браузер не открылся
                    SelectableText(
                      widget.update.apkUrl,
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.accent, fontSize: 10),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
