import 'package:flutter/material.dart';
import 'package:kequi/kequi.dart';

@immutable
class VyspotThemePreset {
  const VyspotThemePreset({
    required this.id,
    required this.seed,
  });

  final String id;
  final Color? seed;
}

const List<VyspotThemePreset> kThemePresets = <VyspotThemePreset>[
  VyspotThemePreset(id: 'dynamic', seed: null),
  VyspotThemePreset(id: 'ocean', seed: Color(0xFF0E7C86)),
  VyspotThemePreset(id: 'emerald', seed: Color(0xFF1F7A5C)),
  VyspotThemePreset(id: 'amber', seed: Color(0xFFB8742A)),
  VyspotThemePreset(id: 'graphite', seed: Color(0xFF5A6572)),
];

const List<String> kSupportedFonts = <String>[
  'Rubik',
  'Montserrat',
  'Comfortaa',
  'System',
];

const Color kFallbackSeedColor = Color(0xFF0E7C86);

class VyspotTheme {
  const VyspotTheme._();

  static Color resolveSeedColor({
    required String presetId,
    required Color? systemSeed,
  }) {
    if (presetId == 'dynamic') {
      return systemSeed ?? kFallbackSeedColor;
    }
    for (final preset in kThemePresets) {
      if (preset.id == presetId && preset.seed != null) {
        return preset.seed!;
      }
    }
    return systemSeed ?? kFallbackSeedColor;
  }

  static ColorScheme resolveColorScheme({
    required Brightness brightness,
    required String presetId,
    required bool amoledBlack,
    ColorScheme? dynamicScheme,
    Color? systemSeed,
  }) {
    ColorScheme scheme;
    if (presetId == 'dynamic' && dynamicScheme != null) {
      scheme = dynamicScheme;
    } else {
      final seed = resolveSeedColor(
        presetId: presetId,
        systemSeed: systemSeed,
      );
      scheme = ColorScheme.fromSeed(
        seedColor: seed,
        brightness: brightness,
      );
    }

    if (brightness == Brightness.dark && amoledBlack) {
      scheme = scheme.copyWith(
        surface: const Color(0xFF000000),
        surfaceContainerLowest: const Color(0xFF000000),
        surfaceContainerLow: const Color(0xFF0A0C0E),
        surfaceContainer: const Color(0xFF101316),
        surfaceContainerHigh: const Color(0xFF161A1E),
        surfaceContainerHighest: const Color(0xFF1E2328),
      );
    }

    return scheme;
  }

  static String? resolveFontFamily(String configured) {
    if (configured.isEmpty || configured == 'System') {
      return null;
    }
    if (kSupportedFonts.contains(configured)) {
      return configured;
    }
    return 'Rubik';
  }

  static Locale? resolveLocale(String localeCode) {
    return switch (localeCode) {
      'ru' => const Locale('ru'),
      'en' => const Locale('en'),
      _ => null,
    };
  }

  static ThemeData buildThemeData({
    required ColorScheme scheme,
    required String fontFamily,
  }) {
    final resolvedFont = resolveFontFamily(fontFamily);
    final baseText = buildExpressiveTextTheme(scheme.brightness).apply(
      fontFamily: resolvedFont,
      bodyColor: scheme.onSurface,
      displayColor: scheme.onSurface,
    );
    final components = buildExpressiveComponentThemes(scheme);

    return ThemeData(
      useMaterial3: true,
      colorScheme: scheme,
      scaffoldBackgroundColor: scheme.surface,
      canvasColor: scheme.surface,
      fontFamily: resolvedFont,
      textTheme: baseText,
      appBarTheme: components.appBar,
      cardTheme: components.card,
      dialogTheme: components.dialog,
      bottomSheetTheme: components.sheet,
      snackBarTheme: components.snackBar,
      chipTheme: components.chip,
      filledButtonTheme: components.filledButton,
      outlinedButtonTheme: components.outlinedButton,
      textButtonTheme: components.textButton,
      floatingActionButtonTheme: components.fab,
      navigationBarTheme: components.navigationBar,
      listTileTheme: components.listTile,
      inputDecorationTheme: components.inputDecoration,
      popupMenuTheme: components.popupMenu,
      segmentedButtonTheme: components.segmentedButton,
      progressIndicatorTheme: components.progressIndicator,
      sliderTheme: components.slider,
      dividerTheme: DividerThemeData(
        color: scheme.outlineVariant.withValues(alpha: 0.5),
        thickness: 1,
        space: 1,
      ),
      extensions: const <ThemeExtension<dynamic>>[
        ExpressiveIconShapeTheme(),
      ],
    );
  }
}
