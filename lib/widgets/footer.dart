import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';
import 'package:url_launcher/url_launcher.dart';

import '../core/theme.dart';

/// Фирменный подвал — на всех экранах.
///
/// Содержит:
///   • кнопку перехода на десктопную версию (с эмблемой ГРЭТА);
///   • копирайт собственника;
///   • контактный e-mail.
class GretaFooter extends StatelessWidget {
  final bool compact;
  const GretaFooter({super.key, this.compact = false});

  static const String webUrl = 'https://gsign.duckdns.org';

  Future<void> _openSite(BuildContext context) async {
    final uri = Uri.parse(webUrl);
    final ok = await launchUrl(uri, mode: LaunchMode.externalApplication);
    if (!ok && context.mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Не удалось открыть $webUrl')),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.symmetric(vertical: compact ? 10 : 18),
      child: Column(
        children: [
          // ── Кнопка сайта ─────────────────────────────────────
          _SiteButton(
            compact: compact,
            onTap: () => _openSite(context),
          ),
          SizedBox(height: compact ? 10 : 16),
          Divider(
            height: 1,
            color: GretaColors.border.withValues(alpha: 0.6),
            indent: 24,
            endIndent: 24,
          ),
          SizedBox(height: compact ? 8 : 12),
          // ── Копирайт ─────────────────────────────────────────
          Text('© 2026 KVANTT LLC',
              style: TextStyle(
                  color: GretaColors.textDim,
                  fontSize: compact ? 9.5 : 10.5)),
          const SizedBox(height: 4),
          const SelectableText('llc-kvantt@yandex.ru',
              style: TextStyle(
                  color: GretaColors.accent, fontSize: 10.5)),
          const SizedBox(height: 4),
          SelectableText(webUrl,
              style: TextStyle(
                  color: GretaColors.textDim.withValues(alpha: 0.8),
                  fontSize: 9.5)),
        ],
      ),
    );
  }
}

/// Кнопка «ГРЭТА · Веб-версия» с эмблемой и градиентом.
class _SiteButton extends StatefulWidget {
  final bool compact;
  final VoidCallback onTap;
  const _SiteButton({required this.compact, required this.onTap});

  @override
  State<_SiteButton> createState() => _SiteButtonState();
}

class _SiteButtonState extends State<_SiteButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final h = widget.compact ? 42.0 : 50.0;
    return GestureDetector(
      onTapDown: (_) => setState(() => _pressed = true),
      onTapUp: (_) => setState(() => _pressed = false),
      onTapCancel: () => setState(() => _pressed = false),
      onTap: widget.onTap,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 120),
        height: h,
        margin: EdgeInsets.symmetric(horizontal: widget.compact ? 24 : 16),
        padding: const EdgeInsets.symmetric(horizontal: 18),
        decoration: BoxDecoration(
          gradient: LinearGradient(
            colors: _pressed
                ? [const Color(0xFF2A8BC4), const Color(0xFF1E6FA0)]
                : [const Color(0xFF3BA9E0), const Color(0xFF2A8BC4)],
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
          ),
          borderRadius: BorderRadius.circular(h / 2),
          border: Border.all(
            color: const Color(0xFF5DD6FF).withValues(alpha: 0.5),
            width: 1,
          ),
          boxShadow: [
            BoxShadow(
              color: const Color(0xFF38BDF8)
                  .withValues(alpha: _pressed ? 0.15 : 0.30),
              blurRadius: _pressed ? 6 : 12,
              offset: const Offset(0, 3),
            ),
          ],
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          mainAxisSize: MainAxisSize.max,
          children: [
            // Эмблема ГРЭТА
            Container(
              width: widget.compact ? 26 : 30,
              height: widget.compact ? 26 : 30,
              padding: const EdgeInsets.all(2),
              decoration: const BoxDecoration(
                color: Colors.white,
                shape: BoxShape.circle,
              ),
              child: SvgPicture.asset(
                'assets/greta-logo.svg',
                fit: BoxFit.contain,
              ),
            ),
            const SizedBox(width: 10),
            Column(
              mainAxisAlignment: MainAxisAlignment.center,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'ГРЭТА',
                  style: TextStyle(
                    color: Colors.white,
                    fontSize: widget.compact ? 13 : 14.5,
                    fontWeight: FontWeight.w800,
                    letterSpacing: 1.2,
                    height: 1.1,
                  ),
                ),
                Text(
                  'Веб-версия',
                  style: TextStyle(
                    color: Colors.white.withValues(alpha: 0.85),
                    fontSize: widget.compact ? 9 : 10,
                    height: 1.2,
                  ),
                ),
              ],
            ),
            const SizedBox(width: 8),
            Icon(
              Icons.open_in_new,
              color: Colors.white.withValues(alpha: 0.85),
              size: widget.compact ? 14 : 16,
            ),
          ],
        ),
      ),
    );
  }
}
