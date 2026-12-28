import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'app/vyspot_app.dart';
import 'providers/vyspot_providers.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  await Future.wait<void>(<Future<void>>[
    SmoothFade.load(),
    FloatingBar.load(),
    LiquidWave.loadShaders(),
    LiquidBud.load(),
  ]);

  SharedPreferences? prefs;
  try {
    prefs = await SharedPreferences.getInstance();
  } on Object {
    prefs = null;
  }

  runApp(
    ProviderScope(
      overrides: [
        if (prefs != null) sharedPreferencesProvider.overrideWithValue(prefs),
      ],
      child: const VyspotApp(),
    ),
  );
}
