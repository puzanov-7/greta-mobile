import 'package:flutter_test/flutter_test.dart';
import 'package:greta_mobile/core/theme.dart';

void main() {
  test('тема собирается без ошибок', () {
    final t = buildGretaTheme();
    expect(t.scaffoldBackgroundColor, GretaColors.bg);
  });
}
