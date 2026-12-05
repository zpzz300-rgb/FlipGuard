import 'package:flutter/material.dart';

/// FlipGuard v2.1 look: light background with pink.
/// Every colour on a normal screen comes from here, so the whole app can be
/// retuned in one place. Screens that show live video keep a black background
/// behind the picture (camera, player, zones) and use [Fg.onVideo] there.
class Fg {
  Fg._();

  static const bg = Color(0xFFFFF6F9); // page: very light pink
  static const card = Color(0xFFFFFFFF); // cards and bars
  static const tint = Color(0xFFFCE8EF); // soft pink panel / chip / pressed
  static const line = Color(0xFFF0D0DC); // borders and dividers
  static const text = Color(0xFF2B1A23); // main text
  static const soft = Color(0xFF6E5560); // secondary text (7:1 on white)
  static const faint = Color(0xFF9C8590); // hints, disabled
  static const accent = Color(0xFFC2185B); // pink: buttons, "on", selected (5.9:1 on white)
  static const accentSoft = Color(0xFFFCE4EC); // pink container
  static const onAccent = Colors.white;
  static const ok = Color(0xFF17804F);
  static const warn = Color(0xFFA05F00);
  static const danger = Color(0xFFD32F2F);
  static const info = Color(0xFF1565C0);

  /// Text/icons drawn over live video or photos.
  static const onVideo = Colors.white;
  static const videoBg = Colors.black;

  /// Light pink that reads on black (accent is too dark there).
  static const pinkOnVideo = Color(0xFFFF80AB);
  static const videoPanel = Color(0xFF1A1216);

  /// Dark theme for screens over live video / photos, same pink family.
  static ThemeData videoTheme() {
    final base = ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      colorScheme: ColorScheme.fromSeed(seedColor: accent, brightness: Brightness.dark).copyWith(
        primary: pinkOnVideo,
        onPrimary: const Color(0xFF3B0A1E),
        secondary: pinkOnVideo,
        surface: videoPanel,
        onSurface: Colors.white,
      ),
    );
    return base.copyWith(
      scaffoldBackgroundColor: videoBg,
      appBarTheme: const AppBarTheme(
        backgroundColor: videoBg,
        foregroundColor: Colors.white,
        surfaceTintColor: Colors.transparent,
      ),
    );
  }

  static ThemeData theme() {
    final scheme = ColorScheme.fromSeed(seedColor: accent, brightness: Brightness.light).copyWith(
      primary: accent,
      onPrimary: onAccent,
      primaryContainer: accentSoft,
      onPrimaryContainer: const Color(0xFF5E0B2E),
      secondary: accent,
      onSecondary: onAccent,
      secondaryContainer: tint,
      onSecondaryContainer: text,
      surface: card,
      onSurface: text,
      onSurfaceVariant: soft,
      surfaceContainerLowest: card,
      surfaceContainerLow: const Color(0xFFFFFAFC),
      surfaceContainer: bg,
      surfaceContainerHigh: tint,
      surfaceContainerHighest: const Color(0xFFF8DCE6),
      outline: const Color(0xFFD9AFC0),
      outlineVariant: line,
      error: danger,
    );
    final base = ThemeData(useMaterial3: true, colorScheme: scheme, brightness: Brightness.light);
    return base.copyWith(
      scaffoldBackgroundColor: bg,
      canvasColor: bg,
      dividerColor: line,
      appBarTheme: const AppBarTheme(
        backgroundColor: bg,
        foregroundColor: text,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        scrolledUnderElevation: 0.5,
        titleTextStyle: TextStyle(color: text, fontSize: 18, fontWeight: FontWeight.w700),
      ),
      cardTheme: CardThemeData(
        color: card,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16), side: const BorderSide(color: line)),
      ),
      dividerTheme: const DividerThemeData(color: line, thickness: 1, space: 1),
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith((s) => s.contains(WidgetState.selected) ? onAccent : faint),
        trackColor: WidgetStateProperty.resolveWith((s) => s.contains(WidgetState.selected) ? accent : tint),
        trackOutlineColor: WidgetStateProperty.resolveWith(
          (s) => s.contains(WidgetState.selected) ? accent : const Color(0xFFD9AFC0),
        ),
      ),
      chipTheme: const ChipThemeData(
        backgroundColor: card,
        selectedColor: accentSoft,
        side: BorderSide(color: line),
        labelStyle: TextStyle(color: text),
        checkmarkColor: accent,
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: card,
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(12), borderSide: const BorderSide(color: line)),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(12),
          borderSide: const BorderSide(color: line),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(12),
          borderSide: const BorderSide(color: accent, width: 2),
        ),
        labelStyle: const TextStyle(color: soft),
        hintStyle: const TextStyle(color: faint),
      ),
      dialogTheme: const DialogThemeData(backgroundColor: card, surfaceTintColor: Colors.transparent),
      bottomSheetTheme: const BottomSheetThemeData(backgroundColor: card, surfaceTintColor: Colors.transparent),
      snackBarTheme: const SnackBarThemeData(
        backgroundColor: text,
        contentTextStyle: TextStyle(color: Colors.white),
        behavior: SnackBarBehavior.floating,
      ),
      listTileTheme: const ListTileThemeData(iconColor: soft, textColor: text),
      iconTheme: const IconThemeData(color: soft),
      sliderTheme: const SliderThemeData(activeTrackColor: accent, thumbColor: accent, inactiveTrackColor: tint),
      progressIndicatorTheme: const ProgressIndicatorThemeData(color: accent, linearTrackColor: tint),
    );
  }
}
