import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Вход и регистрация. Регистрация даёт стартовый бонус токенов.
class LoginScreen extends StatefulWidget {
  final VoidCallback onLoggedIn;
  const LoginScreen({super.key, required this.onLoggedIn});

  @override
  State<LoginScreen> createState() => _LoginScreenState();
}

class _LoginScreenState extends State<LoginScreen> {
  final _email = TextEditingController();
  final _password = TextEditingController();
  bool _register = false;
  bool _busy = false;
  String? _err;

  @override
  void dispose() {
    _email.dispose();
    _password.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    setState(() {
      _busy = true;
      _err = null;
    });
    try {
      if (_register) {
        await Api.instance.register(_email.text.trim(), _password.text, 'android');
      } else {
        await Api.instance.login(_email.text.trim(), _password.text, 'android');
      }
      widget.onLoggedIn();
    } catch (e) {
      setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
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
                  // ФИКС v24.117: логотип и название как на сайте gsign.duckdns.org
                  //   • SVG-монета с прогнозной стрелкой (assets/greta-logo.svg)
                  //   • название «ГРЭТА» кириллицей
                  //   • шрифтовой градиент #4fc3f7 → #00d4ff → #38bdf8
                  Center(
                    child: SvgPicture.asset(
                      'assets/greta-logo.svg',
                      width: 72,
                      height: 72,
                    ),
                  ),
                  const SizedBox(height: 12),
                  ShaderMask(
                    shaderCallback: (bounds) => const LinearGradient(
                      colors: [Color(0xFF4FC3F7), Color(0xFF00D4FF), Color(0xFF38BDF8)],
                      stops: [0.0, 0.45, 1.0],
                      begin: Alignment.centerLeft,
                      end: Alignment.centerRight,
                    ).createShader(bounds),
                    child: const Text(
                      'ГРЭТА',
                      textAlign: TextAlign.center,
                      style: TextStyle(
                        color: Colors.white,
                        fontSize: 40,
                        fontWeight: FontWeight.w800,
                        letterSpacing: 3,
                      ),
                    ),
                  ),
                  const SizedBox(height: 6),
                  const Text(
                    'Аналитика Gold & Bitcoin',
                    textAlign: TextAlign.center,
                    style: TextStyle(color: GretaColors.textDim, fontSize: 13),
                  ),
                  const SizedBox(height: 32),
                  TextField(
                    controller: _email,
                    keyboardType: TextInputType.emailAddress,
                    autocorrect: false,
                    decoration: const InputDecoration(
                      labelText: 'E-mail',
                      prefixIcon:
                          Icon(Icons.alternate_email, color: GretaColors.textDim),
                    ),
                  ),
                  const SizedBox(height: 14),
                  TextField(
                    controller: _password,
                    obscureText: true,
                    decoration: const InputDecoration(
                      labelText: 'Пароль',
                      helperText: 'Минимум 12 символов',
                      prefixIcon:
                          Icon(Icons.lock_outline, color: GretaColors.textDim),
                    ),
                  ),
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
                      child: Text(_err!,
                          style: const TextStyle(
                              color: GretaColors.err, fontSize: 12.5)),
                    ),
                  ],
                  const SizedBox(height: 22),
                  ElevatedButton(
                    onPressed: _busy ? null : _submit,
                    child: _busy
                        ? const SizedBox(
                            height: 20,
                            width: 20,
                            child: CircularProgressIndicator(
                                strokeWidth: 2, color: GretaColors.bg))
                        : Text(_register ? 'Создать аккаунт' : 'Войти'),
                  ),
                  const SizedBox(height: 8),
                  TextButton(
                    onPressed: _busy
                        ? null
                        : () => setState(() => _register = !_register),
                    child: Text(
                      _register
                          ? 'Уже есть аккаунт? Войти'
                          : 'Нет аккаунта? Зарегистрироваться',
                      style: const TextStyle(color: GretaColors.accent),
                    ),
                  ),
                  const SizedBox(height: 18),
                  const GCard(
                    padding: EdgeInsets.all(14),
                    child: Row(
                      children: [
                        Icon(Icons.card_giftcard,
                            color: GretaColors.gold, size: 22),
                        SizedBox(width: 12),
                        Expanded(
                          child: Text(
                            'Новым пользователям — 100 000 токенов в подарок.\n'
                            'Сервис пока бесплатный, токены учитывают нагрузку.',
                            style: TextStyle(
                                color: GretaColors.textDim, fontSize: 11.5),
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
