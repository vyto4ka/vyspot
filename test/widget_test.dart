import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:kequi/kequi.dart';
import 'package:vyspot/app/vyspot_app.dart';
import 'package:vyspot/models/vyspot_models.dart';
import 'package:vyspot/platform/vyspot_platform.dart';
import 'package:vyspot/providers/vyspot_providers.dart';

class FakeVyspotPlatform extends VyspotPlatform {
  FakeVyspotPlatform({
    AppSnapshot? initial,
    this.systemSeed = 0xFF0E7C86,
  }) : snapshot = initial ?? const AppSnapshot();

  AppSnapshot snapshot;
  int? systemSeed;
  final StreamController<AppSnapshot> _controller =
      StreamController<AppSnapshot>.broadcast();

  final List<Map<String, dynamic>> savedSettingsLog = <Map<String, dynamic>>[];
  final List<bool> uiVisibleLog = <bool>[];
  final List<int> syncedSurfaceLog = <int>[];
  int startSessionCalls = 0;
  int stopSessionCalls = 0;
  int openKeqdroidCalls = 0;
  int pairAdbCalls = 0;
  int requestShizukuCalls = 0;
  int probeCalls = 0;
  int clearLogsCalls = 0;

  void emit(AppSnapshot next) {
    snapshot = next;
    _controller.add(next);
  }

  void dispose() {
    unawaited(_controller.close());
  }

  @override
  Stream<AppSnapshot> get snapshots => _controller.stream;

  @override
  Future<AppSnapshot> getInitialSnapshot() async => snapshot;

  @override
  Future<Map<String, dynamic>> startSession(
    Map<String, dynamic> settings,
  ) async {
    startSessionCalls++;
    final parsed = VyspotSettings.fromJson(settings);
    snapshot = snapshot.copyWith(
      settings: parsed,
      session: snapshot.session.copyWith(
        phase: 'running',
        ifaceName: 'testtun0',
        activeChannels: parsed.channels,
      ),
    );
    _controller.add(snapshot);
    return const <String, dynamic>{'ok': true};
  }

  @override
  Future<bool> stopSession() async {
    stopSessionCalls++;
    snapshot = snapshot.copyWith(
      session: snapshot.session.copyWith(
        phase: 'idle',
        ifaceName: '',
        rxBps: 0,
        txBps: 0,
      ),
    );
    _controller.add(snapshot);
    return true;
  }

  @override
  Future<bool> saveSettings(Map<String, dynamic> settings) async {
    savedSettingsLog.add(settings);
    snapshot = snapshot.copyWith(settings: VyspotSettings.fromJson(settings));
    return true;
  }

  @override
  Future<AppSnapshot> runProbe() async {
    probeCalls++;
    snapshot = snapshot.copyWith(
      privilege: snapshot.privilege.copyWith(
        probeSupported: true,
        probeDetail: 'API 35 · TestNetworkManager OK',
      ),
    );
    return snapshot;
  }

  @override
  Future<bool> requestShizukuPermission() async {
    requestShizukuCalls++;
    return true;
  }

  @override
  Future<bool> startWirelessAdbPairing() async {
    pairAdbCalls++;
    return true;
  }

  @override
  Future<bool> openWirelessDebuggingSettings() async => true;

  @override
  Future<bool> openKeqdroid() async {
    openKeqdroidCalls++;
    return true;
  }

  @override
  Future<bool> requestIgnoreBatteryOptimizations() async => true;

  @override
  Future<bool> openOemAutostart() async => true;

  @override
  Future<bool> clearLogs() async {
    clearLogsCalls++;
    snapshot = snapshot.copyWith(logs: const <String>[]);
    return true;
  }

  @override
  Future<void> setUiVisible(bool visible) async {
    uiVisibleLog.add(visible);
  }

  @override
  Future<int?> getSystemThemeSeed() async => systemSeed;

  @override
  Future<void> syncWindowSurface(int argb) async {
    syncedSurfaceLog.add(argb);
  }
}

AppSnapshot _buildRichSnapshot({
  required String localeCode,
  bool splitExcluded = false,
}) {
  return AppSnapshot(
    session: const SessionState(
      phase: 'idle',
      ifaceName: 'testtun0',
      activeChannels: <String>['wifi'],
      mtu: 1400,
      ipv6Active: false,
      dnsTarget: '172.19.0.2:53',
      rxBytes: 1048576,
      txBytes: 524288,
      rxBps: 262144,
      txBps: 65536,
      activeTcp: 12,
      activeUdp: 4,
      uptimeSec: 125,
      fallbackEndpoint: '192.168.43.1:10800',
    ),
    upstream: UpstreamState(
      keqdroidInstalled: true,
      keqdroidVersion: '1.4.2',
      vpnActive: true,
      vpnOwnerPackage: 'com.keqdroid.keqdroid',
      isKeqdroidTun: true,
      vpnMtu: 1400,
      vpnHasIpv6: false,
      vpnDns: '172.19.0.2',
      splitExcludedWarning: splitExcluded,
      socks5Reachable: true,
    ),
    privilege: const PrivilegeState(
      activeSource: 'shizuku',
      helperAlive: true,
      helperUid: 2000,
      shizukuRunning: true,
      shizukuGranted: true,
    ),
    doctor: const DoctorState(
      vyspotBatteryUnrestricted: false,
      keqdroidBatteryUnrestricted: true,
      phantomKillerDisabled: true,
      oemAutostartAvailable: true,
      oemManufacturer: 'Xiaomi',
    ),
    clients: const <ClientEntry>[
      ClientEntry(
        ip: '192.168.43.52',
        mac: 'aa:bb:cc:dd:ee:ff',
        iface: 'wlan1',
        state: 'REACHABLE',
      ),
      ClientEntry(
        ip: '192.168.42.18',
        mac: '11:22:33:44:55:66',
        iface: 'rndis0',
        state: 'STALE',
      ),
    ],
    settings: VyspotSettings(
      localeCode: localeCode,
    ),
    logs: const <String>[
      '[12:00:00] vyspot initialized',
      '[12:00:02] testtun0 configured MTU=1400',
    ],
  );
}

void _setViewport(WidgetTester tester, Size size) {
  tester.view.devicePixelRatio = 1.0;
  tester.view.physicalSize = size;
  addTearDown(() {
    tester.view.resetPhysicalSize();
    tester.view.resetDevicePixelRatio();
  });
}

void main() {
  setUpAll(() async {
    await SmoothFade.load();
    await FloatingBar.load();
    await LiquidWave.loadShaders();
    await LiquidBud.load();
  });

  testWidgets(
    'Russian locale renders all 3 tabs on narrow 360x800 screen without overflow',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'ru'),
      );
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      // Tab 1: Раздача
      expect(find.byType(KequiLiquidBottomNav), findsOneWidget);
      expect(find.text('Остановлено'), findsOneWidget);
      expect(find.text('testtun0 · TTL 64'), findsOneWidget);
      expect(
        find.text('keqdroid · TUN · MTU 1400 · 172.19.0.2'),
        findsOneWidget,
      );
      expect(find.text('Wi-Fi'), findsOneWidget);
      expect(find.text('USB'), findsOneWidget);
      expect(find.text('Ethernet'), findsOneWidget);

      // Switch to Tab 2: Клиенты
      await tester.tap(find.byIcon(Icons.devices_rounded).last);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      expect(find.text('192.168.43.1:10800'), findsOneWidget);
      expect(
        find.text('http://192.168.43.1:10800/proxy.pac'),
        findsOneWidget,
      );
      await tester.dragUntilVisible(
        find.text('192.168.43.52'),
        find.byType(CustomScrollView),
        const Offset(0, -200),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('192.168.43.52'), findsOneWidget);
      expect(find.text('REACHABLE'), findsOneWidget);

      // Switch to Tab 3: Настройки and scroll all sections
      await tester.tap(find.byIcon(Icons.tune_rounded).last);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      expect(find.text('Апстрим и защита'), findsOneWidget);

      await tester.dragUntilVisible(
        find.text('Журнал диагностики'),
        find.byType(CustomScrollView),
        const Offset(0, -300),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      expect(find.text('Журнал диагностики'), findsOneWidget);
      await tester.tap(find.text('Журнал диагностики'));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('[12:00:00] vyspot initialized'), findsOneWidget);

      await tester.tap(find.text('Очистить'));
      await tester.pumpAndSettle();
      expect(fake.clearLogsCalls, 1);
      expect(find.text('Журнал диагностики пуст'), findsOneWidget);
    },
  );

  testWidgets(
    'English locale renders all 3 tabs on 360x800 and switches to KequiNavRail on wide screen',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'en'),
      );
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      expect(find.text('Stopped'), findsOneWidget);
      expect(find.text('Tethering channels'), findsOneWidget);

      // Clients tab in English
      await tester.tap(find.byIcon(Icons.devices_rounded).last);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('Network bridge parameters'), findsOneWidget);

      // Settings tab in English
      await tester.tap(find.byIcon(Icons.tune_rounded).last);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.text('Upstream and protection'), findsOneWidget);

      // Switch to wide screen (1024x768) -> KequiNavRail
      tester.view.physicalSize = const Size(1024, 768);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.byType(KequiNavRail), findsOneWidget);
      expect(find.byType(KequiLiquidBottomNav), findsNothing);
    },
  );

  testWidgets(
    'Displays splitExcludedWarning notice, quick UID 2000 setup card, and handles actions',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final initial = _buildRichSnapshot(
        localeCode: 'ru',
        splitExcluded: true,
      ).copyWith(
        privilege: const PrivilegeState(
          activeSource: 'none',
          shizukuRunning: true,
        ),
      );
      final fake = FakeVyspotPlatform(initial: initial);
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);

      expect(
        find.textContaining('outside-vpn'),
        findsOneWidget,
      );
      expect(find.text('Требуется доступ UID 2000'), findsOneWidget);
      expect(find.text('Подключить Shizuku'), findsOneWidget);

      await tester.tap(find.text('Открыть keqdroid').first);
      await tester.pumpAndSettle();
      expect(fake.openKeqdroidCalls, 1);

      await tester.ensureVisible(find.text('Подключить Shizuku'));
      await tester.tap(find.text('Подключить Shizuku'));
      await tester.pumpAndSettle();
      expect(fake.requestShizukuCalls, 1);
    },
  );

  testWidgets(
    'Updates channels, modifies settings, syncs AMOLED surface, and pauses on background lifecycle',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'ru'),
      );
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();

      // Toggle USB channel on Dashboard
      await tester.ensureVisible(find.text('USB'));
      await tester.tap(find.text('USB'));
      await tester.pumpAndSettle();
      expect(
        fake.savedSettingsLog.last['channels'],
        equals(<String>['wifi', 'usb']),
      );

      // Navigate to Settings and change upstreamMode to socks5 + toggle Kill Switch
      await tester.tap(find.byIcon(Icons.tune_rounded).last);
      await tester.pumpAndSettle();

      await tester.tap(find.text('SOCKS5 прокси keqdroid'));
      await tester.pumpAndSettle();
      expect(fake.savedSettingsLog.last['upstreamMode'], 'socks5');
      expect(find.text('Хост SOCKS5'), findsOneWidget);

      await tester.ensureVisible(find.text('Kill Switch'));
      await tester.tap(find.text('Kill Switch'));
      await tester.pumpAndSettle();
      expect(fake.savedSettingsLog.last['killSwitch'], isFalse);

      // Scroll to ProbeRunner and run compatibility probe
      await tester.dragUntilVisible(
        find.text('Проверить совместимость (ProbeRunner)'),
        find.byType(CustomScrollView),
        const Offset(0, -250),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Проверить совместимость (ProbeRunner)'));
      await tester.pumpAndSettle();
      expect(fake.probeCalls, 1);
      expect(
        find.textContaining('API 35 · TestNetworkManager OK'),
        findsOneWidget,
      );

      // Scroll to AMOLED Pure Black and toggle it
      await tester.dragUntilVisible(
        find.text('AMOLED Pure Black'),
        find.byType(CustomScrollView),
        const Offset(0, -250),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('AMOLED Pure Black'));
      await tester.pumpAndSettle();
      expect(fake.savedSettingsLog.last['amoledBlack'], isTrue);
      expect(fake.syncedSurfaceLog, isNotEmpty);

      // Simulate app moving to background -> pauses UI telemetry and animations
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      await tester.pump();
      expect(fake.uiVisibleLog, contains(false));

      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pump();
      expect(fake.uiVisibleLog.last, isTrue);
    },
  );

  testWidgets(
    'Starts and stops hotspot session with LiquidWave/ShapeMorphCycle and shows empty clients state',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: const AppSnapshot(
          privilege: PrivilegeState(activeSource: 'shizuku', helperAlive: true),
          settings: VyspotSettings(localeCode: 'ru'),
        ),
      );
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();

      // Start session
      await tester.tap(find.byIcon(Icons.power_settings_new_rounded));
      await tester.pump();
      for (var i = 0; i < 5; i++) {
        await tester.pump(const Duration(milliseconds: 100));
      }
      expect(fake.startSessionCalls, 1);
      expect(find.text('Раздача активна'), findsOneWidget);
      expect(tester.takeException(), isNull);

      // Stop session and allow 2s wave settle timer to complete
      await tester.tap(find.byIcon(Icons.stop_rounded));
      await tester.pump(const Duration(milliseconds: 400));
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      expect(fake.stopSessionCalls, 1);
      expect(find.text('Остановлено'), findsOneWidget);

      // Check empty state on Clients tab
      await tester.tap(find.byIcon(Icons.devices_rounded).last);
      await tester.pumpAndSettle();
      expect(find.text('Нет подключённых устройств'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );
}
