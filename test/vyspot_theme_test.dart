import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:kequi/kequi.dart';
import 'package:vyspot/app/vyspot_theme.dart';

void main() {
  group('VyspotTheme.resolveSeedColor', () {
    test('uses systemSeed for dynamic preset and falls back when null', () {
      const system = Color(0xFFAA44CC);
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'dynamic', systemSeed: system),
        system,
      );
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'dynamic', systemSeed: null),
        kFallbackSeedColor,
      );
    });

    test('resolves all named presets and falls back on unknown id', () {
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'ocean', systemSeed: null),
        const Color(0xFF0E7C86),
      );
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'emerald', systemSeed: null),
        const Color(0xFF1F7A5C),
      );
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'amber', systemSeed: null),
        const Color(0xFFB8742A),
      );
      expect(
        VyspotTheme.resolveSeedColor(presetId: 'graphite', systemSeed: null),
        const Color(0xFF5A6572),
      );
      const customSystem = Color(0xFF123456);
      expect(
        VyspotTheme.resolveSeedColor(
          presetId: 'unknown_preset',
          systemSeed: customSystem,
        ),
        customSystem,
      );
      expect(
        VyspotTheme.resolveSeedColor(
          presetId: 'unknown_preset',
          systemSeed: null,
        ),
        kFallbackSeedColor,
      );
    });
  });

  group('VyspotTheme.resolveColorScheme', () {
    test('uses dynamicScheme when preset is dynamic', () {
      final dynamicDark = ColorScheme.fromSeed(
        seedColor: const Color(0xFF772299),
        brightness: Brightness.dark,
      );
      final resolved = VyspotTheme.resolveColorScheme(
        brightness: Brightness.dark,
        presetId: 'dynamic',
        amoledBlack: false,
        dynamicScheme: dynamicDark,
      );
      expect(resolved, equals(dynamicDark));
    });

    test(
      'applies pure #000000 surface only in dark mode when amoledBlack is enabled',
      () {
        final amoledDark = VyspotTheme.resolveColorScheme(
          brightness: Brightness.dark,
          presetId: 'ocean',
          amoledBlack: true,
        );
        expect(amoledDark.surface, const Color(0xFF000000));
        expect(amoledDark.surfaceContainerLowest, const Color(0xFF000000));
        expect(amoledDark.surfaceContainerHigh, const Color(0xFF161A1E));

        final amoledLight = VyspotTheme.resolveColorScheme(
          brightness: Brightness.light,
          presetId: 'ocean',
          amoledBlack: true,
        );
        expect(amoledLight.surface, isNot(const Color(0xFF000000)));
        expect(amoledLight.brightness, Brightness.light);

        final regularDark = VyspotTheme.resolveColorScheme(
          brightness: Brightness.dark,
          presetId: 'ocean',
          amoledBlack: false,
        );
        expect(regularDark.surface, isNot(const Color(0xFF000000)));
      },
    );
  });

  group('VyspotTheme.resolveFontFamily and resolveLocale', () {
    test('resolves supported fonts, System, empty, and unknown names', () {
      expect(VyspotTheme.resolveFontFamily('Rubik'), 'Rubik');
      expect(VyspotTheme.resolveFontFamily('Montserrat'), 'Montserrat');
      expect(VyspotTheme.resolveFontFamily('Comfortaa'), 'Comfortaa');
      expect(VyspotTheme.resolveFontFamily('System'), isNull);
      expect(VyspotTheme.resolveFontFamily(''), isNull);
      expect(VyspotTheme.resolveFontFamily('NonExistentFont'), 'Rubik');
    });

    test('resolves ru, en, and system/unknown locales', () {
      expect(VyspotTheme.resolveLocale('ru'), const Locale('ru'));
      expect(VyspotTheme.resolveLocale('en'), const Locale('en'));
      expect(VyspotTheme.resolveLocale('system'), isNull);
      expect(VyspotTheme.resolveLocale('de'), isNull);
    });

    test(
      'buildThemeData builds Material 3 theme with ExpressiveIconShapeTheme',
      () {
        final scheme = VyspotTheme.resolveColorScheme(
          brightness: Brightness.dark,
          presetId: 'emerald',
          amoledBlack: true,
        );
        final theme = VyspotTheme.buildThemeData(
          scheme: scheme,
          fontFamily: 'Montserrat',
        );
        expect(theme.useMaterial3, isTrue);
        expect(theme.scaffoldBackgroundColor, const Color(0xFF000000));
        expect(theme.extension<ExpressiveIconShapeTheme>(), isNotNull);
      },
    );
  });
}
