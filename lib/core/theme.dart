import 'package:flutter/material.dart';

/// Тёмная тема GRETA — та же палитра, что в веб-админке.
class GretaColors {
  static const bg = Color(0xFF0B1220);
  static const surface = Color(0xFF121B2E);
  static const surfaceAlt = Color(0xFF18243C);
  static const border = Color(0xFF24314C);
  static const text = Color(0xFFE2E8F0);
  static const textDim = Color(0xFF8FA6BD);
  static const accent = Color(0xFF38BDF8);
  static const ok = Color(0xFF34D399);
  static const warn = Color(0xFFFBBF24);
  static const err = Color(0xFFF87171);
  static const gold = Color(0xFFEAB308);
}

ThemeData buildGretaTheme() {
  final base = ThemeData.dark(useMaterial3: true);
  return base.copyWith(
    scaffoldBackgroundColor: GretaColors.bg,
    colorScheme: base.colorScheme.copyWith(
      primary: GretaColors.accent,
      secondary: GretaColors.gold,
      surface: GretaColors.surface,
      error: GretaColors.err,
    ),
    appBarTheme: const AppBarTheme(
      backgroundColor: GretaColors.bg,
      surfaceTintColor: Colors.transparent,
      elevation: 0,
      centerTitle: false,
      titleTextStyle: TextStyle(
        color: GretaColors.text,
        fontSize: 18,
        fontWeight: FontWeight.w600,
        letterSpacing: 0.3,
      ),
    ),
    cardTheme: CardTheme(
      color: GretaColors.surface,
      elevation: 0,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(14),
        side: const BorderSide(color: GretaColors.border),
      ),
    ),
    inputDecorationTheme: InputDecorationTheme(
      filled: true,
      fillColor: GretaColors.surfaceAlt,
      border: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: GretaColors.border),
      ),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: GretaColors.border),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: const BorderSide(color: GretaColors.accent),
      ),
      labelStyle: const TextStyle(color: GretaColors.textDim),
      hintStyle: const TextStyle(color: GretaColors.textDim),
    ),
    elevatedButtonTheme: ElevatedButtonThemeData(
      style: ElevatedButton.styleFrom(
        backgroundColor: GretaColors.accent,
        foregroundColor: GretaColors.bg,
        minimumSize: const Size.fromHeight(48),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        textStyle: const TextStyle(fontWeight: FontWeight.w600, fontSize: 15),
      ),
    ),
    textTheme: base.textTheme.apply(
      bodyColor: GretaColors.text,
      displayColor: GretaColors.text,
    ),
    dividerTheme: const DividerThemeData(color: GretaColors.border, thickness: 1),
  );
}
