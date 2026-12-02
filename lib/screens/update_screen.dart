import 'package:flutter/material.dart';
import 'package:url_launcher/url_launcher.dart';
import '../core/app_update.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Экран обновления — показывается, когда на сервере новая версия.
///
/// [force] = true → кнопки «позже» нет, пользователь обязан обновиться.
class UpdateScreen extends StatelessWidget {
  final AppUpdate update;
  final bool force;
  final VoidCallback? onSkip;
  const UpdateScreen({
    super.key,
    required this.update,
    this.force = false,
    this.onSkip,
  });

  Future<void> _open() async {
    final uri = Uri.parse(update.apkUrl);
    if (await canLaunchUrl(uri)) {
      await launchUrl(uri, mode: LaunchMode.externalApplication);
      return;
    }
    // Запасной вариант — страница релиза
    final page = Uri.parse(update.pageUrl);
    if (await canLaunchUrl(page)) {
      await launchUrl(page, mode: LaunchMode.externalApplication);
    }
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: !force,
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
                      force ? 'Требуется обновление' : 'Доступна новая версия',
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          fontSize: 22, fontWeight: FontWeight.w700),
                    ),
                    const SizedBox(height: 10),
                    Text(
                      'Версия ${update.latestVersion}',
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
                    if (update.changelog.isNotEmpty) ...[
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
                            Text(update.changelog,
                                style: const TextStyle(
                                    fontSize: 12.5, height: 1.4)),
                          ],
                        ),
                      ),
                    ],
                    if (force) ...[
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
                    const SizedBox(height: 24),
                    ElevatedButton.icon(
                      onPressed: _open,
                      icon: const Icon(Icons.download, size: 20),
                      label: const Text('Скачать обновление'),
                    ),
                    if (!force && onSkip != null) ...[
                      const SizedBox(height: 8),
                      TextButton(
                        onPressed: onSkip,
                        child: const Text('Позже',
                            style: TextStyle(color: GretaColors.textDim)),
                      ),
                    ],
                    const SizedBox(height: 16),
                    Text(
                      'После скачивания откройте файл — Android обновит '
                      'приложение поверх старого. Данные не потеряются.',
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 10.5),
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
