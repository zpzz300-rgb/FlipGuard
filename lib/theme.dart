import 'package:flutter/material.dart';

/// FlipGuard visual styles: Light Pink + White + My WE / e& palettes, inspired by Pro Ledger.
enum FgPreset {
  cleanWhite('clean_white', '⚪ أبيض نظيف (التصميم 14)', Color(0xFF2563EB), Color(0xFF475569), Color(0xFFF4F6F8), Color(0xFFFFFFFF), Color(0xFFE6ECF5), false),
  pinkWe('pink_we', '🌸 وردي فاتح & أبيض (ماي وي / اتصالات)', Color(0xFFD81B60), Color(0xFF6A1B9A), Color(0xFFFFF5F8), Color(0xFFFFFFFF), Color(0xFFFCE4EC), false),
  myWe('my_we', '🟣 My WE بنفسجي × وردي', Color(0xFF6A1B9A), Color(0xFFC2185B), Color(0xFFFAF5FF), Color(0xFFFFFFFF), Color(0xFFF3E5F5), false),
  etisalat('etisalat', '🟢 اتصالات e& أخضر × أبيض', Color(0xFF5D8A14), Color(0xFFD81B60), Color(0xFFF6FBF2), Color(0xFFFFFFFF), Color(0xFFE8F5E9), false),
  vodafone('vodafone', '🔴 فودافون أحمر × أبيض', Color(0xFFD32F2F), Color(0xFFC2185B), Color(0xFFFFF5F5), Color(0xFFFFFFFF), Color(0xFFFFEBEE), false),
  darkPro('dark_pro', '🖤 داكن فوشيا احترافي', Color(0xFFFF4081), Color(0xFF7C4DFF), Color(0xFF10141C), Color(0xFF19212E), Color(0xFF263042), true);

  final String id;
  final String label;
  final Color primary;
  final Color secondary;
  final Color bg;
  final Color card;
  final Color tint;
  final bool dark;

  const FgPreset(this.id, this.label, this.primary, this.secondary, this.bg, this.card, this.tint, this.dark);
}

class FgStyle {
  FgStyle._();

  static final ValueNotifier<FgPreset> notifier = ValueNotifier<FgPreset>(FgPreset.cleanWhite);

  static FgPreset get current => notifier.value;

  static void setById(String? id) {
    final match = FgPreset.values.where((e) => e.id == id).firstOrNull;
    if (match != null && match != notifier.value) {
      notifier.value = match;
    }
  }

  static FgPreset cycleNext() {
    final list = FgPreset.values;
    final idx = (list.indexOf(notifier.value) + 1) % list.length;
    notifier.value = list[idx];
    return notifier.value;
  }

  static ThemeData buildTheme([FgPreset? p]) {
    final s = p ?? notifier.value;
    if (s.id == 'clean_white' || s.id == 'pink_we') return Fg.theme(s);
    final br = s.dark ? Brightness.dark : Brightness.light;
    final txt = s.dark ? Colors.white : const Color(0xFF23192D);
    final soft = s.dark ? const Color(0xFFB8C2D4) : const Color(0xFF6B556B);
    final line = s.dark ? const Color(0xFF2D394D) : s.primary.withValues(alpha: 0.18);
    final scheme = ColorScheme.fromSeed(seedColor: s.primary, brightness: br).copyWith(
      primary: s.primary,
      onPrimary: Colors.white,
      primaryContainer: s.tint,
      secondary: s.secondary,
      onSecondary: Colors.white,
      surface: s.card,
      onSurface: txt,
      onSurfaceVariant: soft,
      outline: line,
      error: Fg.danger,
    );
    return ThemeData(useMaterial3: true, colorScheme: scheme, brightness: br).copyWith(
      scaffoldBackgroundColor: s.bg,
      canvasColor: s.bg,
      dividerColor: line,
      appBarTheme: AppBarTheme(
        backgroundColor: s.card,
        foregroundColor: txt,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        titleTextStyle: TextStyle(color: txt, fontSize: 18, fontWeight: FontWeight.w700),
      ),
      cardTheme: CardThemeData(
        color: s.card,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18), side: BorderSide(color: line)),
      ),
      chipTheme: ChipThemeData(
        backgroundColor: s.card,
        selectedColor: s.tint,
        side: BorderSide(color: line),
        labelStyle: TextStyle(color: txt),
        checkmarkColor: s.primary,
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          backgroundColor: s.primary,
          foregroundColor: Colors.white,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          foregroundColor: s.primary,
          side: BorderSide(color: s.primary.withValues(alpha: 0.45)),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        ),
      ),
      dialogTheme: DialogThemeData(backgroundColor: s.card, surfaceTintColor: Colors.transparent),
      bottomSheetTheme: BottomSheetThemeData(backgroundColor: s.card, surfaceTintColor: Colors.transparent),
    );
  }
}

/// FlipGuard v2.8 look: Light Pink + White + My WE / e& palette defaults.
class Fg {
  Fg._();

  static const bg = Color(0xFFF4F6F8); // clean light grey-white
  static const card = Color(0xFFFFFFFF); // clean white cards
  static const tint = Color(0xFFE6ECF5); // soft blue-grey panel / chip
  static const line = Color(0xFFD6DEEB); // hairline border
  static const text = Color(0xFF1A2230); // crisp deep navy text
  static const soft = Color(0xFF5D6B7E); // secondary text
  static const faint = Color(0xFF94A0B2); // hints, disabled
  static const accent = Color(0xFF2563EB); // clean blue accent
  static const wePurple = Color(0xFF6A1B9A); // My WE purple
  static const eGreen = Color(0xFF689F38); // Etisalat e& green
  static const accentSoft = Color(0xFFE6ECF5);
  static const onAccent = Colors.white;
  static const ok = Color(0xFF17804F);
  static const warn = Color(0xFFA05F00);
  static const danger = Color(0xFFD32F2F);
  static const info = Color(0xFF1565C0);

  /// Text/icons drawn over live video or photos.
  static const onVideo = Colors.white;
  static const videoBg = Colors.black;

  /// Light pink that reads on black.
  static const pinkOnVideo = Color(0xFFFF80AB);
  static const videoPanel = Color(0xFF1A1216);

  /// Dark theme for screens over live video / photos.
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

  static ThemeData theme([FgPreset? preset]) {
    final s = preset ?? FgStyle.current;
    final scheme = ColorScheme.fromSeed(seedColor: s.primary, brightness: Brightness.light).copyWith(
      primary: s.primary,
      onPrimary: onAccent,
      primaryContainer: s.tint,
      onPrimaryContainer: const Color(0xFF0F2A6B),
      secondary: s.secondary,
      onSecondary: onAccent,
      secondaryContainer: tint,
      onSecondaryContainer: text,
      surface: card,
      onSurface: text,
      onSurfaceVariant: soft,
      surfaceContainerLowest: card,
      surfaceContainerLow: const Color(0xFFF9FAFC),
      surfaceContainer: bg,
      surfaceContainerHigh: tint,
      surfaceContainerHighest: const Color(0xFFDDE5F2),
      outline: const Color(0xFFB7C3D6),
      outlineVariant: line,
      error: danger,
    );
    final base = ThemeData(useMaterial3: true, colorScheme: scheme, brightness: Brightness.light);
    return base.copyWith(
      scaffoldBackgroundColor: s.bg,
      canvasColor: s.bg,
      dividerColor: line,
      appBarTheme: const AppBarTheme(
        backgroundColor: card,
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
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18), side: const BorderSide(color: line)),
      ),
      dividerTheme: const DividerThemeData(color: line, thickness: 1, space: 1),
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith((st) => st.contains(WidgetState.selected) ? onAccent : faint),
        trackColor: WidgetStateProperty.resolveWith((st) => st.contains(WidgetState.selected) ? s.primary : tint),
        trackOutlineColor: WidgetStateProperty.resolveWith(
          (st) => st.contains(WidgetState.selected) ? s.primary : const Color(0xFFB7C3D6),
        ),
      ),
      chipTheme: const ChipThemeData(
        backgroundColor: card,
        selectedColor: accentSoft,
        side: BorderSide(color: line),
        labelStyle: TextStyle(color: text),
        checkmarkColor: accent,
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          backgroundColor: s.primary,
          foregroundColor: onAccent,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        ),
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
          borderSide: BorderSide(color: s.primary, width: 2),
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
      sliderTheme: SliderThemeData(activeTrackColor: s.primary, thumbColor: s.primary, inactiveTrackColor: tint),
      progressIndicatorTheme: ProgressIndicatorThemeData(color: s.primary, linearTrackColor: tint),
    );
  }
}
