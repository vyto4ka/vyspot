import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:kequi/kequi.dart';
import 'package:vyspot/app/vyspot_app.dart';
import 'package:vyspot/models/vyspot_models.dart';
import 'package:vyspot/platform/vyspot_platform.dart';
import 'package:vyspot/providers/vyspot_providers.dart';

class FakeVyspotPlatform extends VyspotPlatform {
  FakeVyspotPlatform({AppSnapshot? initial, this.systemSeed = 0xFF0E7C86})
    : snapshot = initial ?? const AppSnapshot();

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
  int requestRootCalls = 0;
  int requestNotificationCalls = 0;
  int openNotificationSettingsCalls = 0;
  int probeCalls = 0;
  int clearLogsCalls = 0;

  NotificationPermissionResult notificationPermissionResponse =
      const NotificationPermissionResult(
        granted: true,
        permanentlyDenied: false,
      );
  RootPermissionResult rootPermissionResponse = const RootPermissionResult(
    ok: true,
    detail: 'UID 0 OK',
  );
  Completer<RootPermissionResult>? rootPermissionCompleter;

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
  Future<RootPermissionResult> requestRootPermission() async {
    requestRootCalls++;
    final result = rootPermissionCompleter != null
        ? await rootPermissionCompleter!.future
        : rootPermissionResponse;
    snapshot = snapshot.copyWith(
      privilege: snapshot.privilege.copyWith(
        activeSource: result.ok ? 'root' : snapshot.privilege.activeSource,
        helperAlive: result.ok ? true : snapshot.privilege.helperAlive,
        helperUid: result.ok ? 0 : snapshot.privilege.helperUid,
        rootAvailable: result.ok ? true : snapshot.privilege.rootAvailable,
        rootGranted: result.ok,
        rootDetail: result.detail,
      ),
    );
    return result;
  }

  @override
  Future<NotificationPermissionResult> requestNotificationPermission() async {
    requestNotificationCalls++;
    if (notificationPermissionResponse.granted) {
      snapshot = snapshot.copyWith(
        doctor: snapshot.doctor.copyWith(notificationsGranted: true),
      );
    }
    return notificationPermissionResponse;
  }

  @override
  Future<bool> openNotificationSettings() async {
    openNotificationSettingsCalls++;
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
    settings: VyspotSettings(localeCode: localeCode),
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
      expect(find.text('http://192.168.43.1:10800/proxy.pac'), findsOneWidget);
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
      final initial = _buildRichSnapshot(localeCode: 'ru', splitExcluded: true)
          .copyWith(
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

      expect(find.textContaining('outside-vpn'), findsOneWidget);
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

  testWidgets(
    'SettingsTab stretches every ExpressiveGroupTile to full ExpressiveGroup width',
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

      await tester.tap(find.byIcon(Icons.tune_rounded).last);
      await tester.pumpAndSettle();

      const targetTitles = <String>[
        'Окно переподключения',
        'Режим MTU',
        'Кастомный DNS',
        'Источник привилегий',
        'Цветовой пресет',
        'AMOLED Pure Black',
        'Шрифт',
        'Язык интерфейса',
      ];

      for (final title in targetTitles) {
        final titleFinder = find.text(title);
        await tester.dragUntilVisible(
          titleFinder,
          find.byType(CustomScrollView),
          const Offset(0, -240),
        );
        await tester.pumpAndSettle();

        final tileFinder = find.ancestor(
          of: titleFinder,
          matching: find.byType(ExpressiveGroupTile),
        );
        final groupFinder = find.ancestor(
          of: tileFinder.first,
          matching: find.byType(ExpressiveGroup),
        );

        final tileWidth = tester.getSize(tileFinder.first).width;
        final groupWidth = tester.getSize(groupFinder.first).width;
        expect(
          tileWidth,
          closeTo(groupWidth, 0.5),
          reason:
              'Tile "$title" width ($tileWidth) must match group ($groupWidth)',
        );
      }

      // Also verify every currently laid out ExpressiveGroupTile matches its parent ExpressiveGroup width
      final groups = find.byType(ExpressiveGroup);
      for (var i = 0; i < tester.widgetList(groups).length; i++) {
        final group = groups.at(i);
        final groupWidth = tester.getSize(group).width;
        final tiles = find.descendant(
          of: group,
          matching: find.byType(ExpressiveGroupTile),
        );
        for (var j = 0; j < tester.widgetList(tiles).length; j++) {
          expect(tester.getSize(tiles.at(j)).width, closeTo(groupWidth, 0.5));
        }
      }
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Notification dialog opens at startup, re-opens on accidental dismissal, handles permanent denial, and auto-closes when granted',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(
          localeCode: 'ru',
        ).copyWith(doctor: const DoctorState(notificationsGranted: false)),
      );
      addTearDown(fake.dispose);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();

      // 1. Auto-opens on startup when native snapshot has notificationsGranted=false
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(find.text('Разрешите уведомления'), findsOneWidget);

      // 2. Accidental dismissal (tap barrier outside AlertDialog) -> re-opens with hint
      await tester.tapAt(const Offset(8, 8));
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(
        find.textContaining('Уведомления всё ещё отключены'),
        findsOneWidget,
      );

      // 3. First denial (not permanent) -> stays open with retry button
      fake.notificationPermissionResponse = const NotificationPermissionResult(
        granted: false,
        permanentlyDenied: false,
      );
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.text('Разрешить'),
        ),
      );
      await tester.pumpAndSettle();
      expect(fake.requestNotificationCalls, 1);
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(find.text('Запросить снова'), findsOneWidget);

      // 4. Permanent denial -> switches to "Открыть настройки" and calls openNotificationSettings()
      fake.notificationPermissionResponse = const NotificationPermissionResult(
        granted: false,
        permanentlyDenied: true,
      );
      await tester.tap(find.text('Запросить снова'));
      await tester.pumpAndSettle();
      expect(fake.requestNotificationCalls, 2);
      expect(find.text('Открыть настройки'), findsOneWidget);

      await tester.tap(find.text('Открыть настройки'));
      await tester.pumpAndSettle();
      expect(fake.openNotificationSettingsCalls, 1);

      // 5. Native snapshot reports notificationsGranted=true -> dialog auto-closes!
      fake.emit(
        fake.snapshot.copyWith(
          doctor: fake.snapshot.doctor.copyWith(notificationsGranted: true),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Deferring notification dialog shows Dashboard banner, blocks Wireless ADB pairing until granted, and re-prompts on resume',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'ru').copyWith(
          privilege: const PrivilegeState(activeSource: 'none'),
          doctor: const DoctorState(notificationsGranted: false),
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

      // Dismiss explicitly with "Позже"
      expect(find.byType(AlertDialog), findsOneWidget);
      await tester.tap(find.text('Позже'));
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsNothing);

      // Banner is visible on Dashboard
      expect(find.textContaining('Уведомления отключены'), findsOneWidget);

      // Attempt Wireless ADB pairing without notifications -> opens dialog; tapping "Позже" does NOT start pairing
      await tester.ensureVisible(
        find.text('Спарить Wireless ADB (6-значный PIN в шторке)'),
      );
      await tester.tap(
        find.text('Спарить Wireless ADB (6-значный PIN в шторке)'),
      );
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsOneWidget);
      await tester.tap(find.text('Позже'));
      await tester.pumpAndSettle();
      expect(fake.pairAdbCalls, 0);

      // Background & resume while still denied -> dialog re-prompts automatically
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      await tester.pump();
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsOneWidget);
      await tester.tap(find.text('Позже'));
      await tester.pumpAndSettle();

      // Attempt Wireless ADB pairing again and grant permission -> pairing starts
      fake.notificationPermissionResponse = const NotificationPermissionResult(
        granted: true,
        permanentlyDenied: false,
      );
      await tester.tap(
        find.text('Спарить Wireless ADB (6-значный PIN в шторке)'),
      );
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsOneWidget);
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.text('Разрешить'),
        ),
      );
      await tester.pumpAndSettle();
      expect(fake.pairAdbCalls, 1);
      expect(find.byType(AlertDialog), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Root UI on Dashboard and Settings calls requestRootPermission, renders rootDetail on failure, and shows Service Doctor notifications row',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'ru').copyWith(
          privilege: const PrivilegeState(
            activeSource: 'none',
            rootAvailable: true,
          ),
          doctor: const DoctorState(notificationsGranted: true),
        ),
      );
      fake.rootPermissionResponse = const RootPermissionResult(
        ok: false,
        detail: 'Magisk отклонил запрос su',
      );
      addTearDown(() {
        LiquidToast.hide();
        fake.dispose();
      });

      await tester.pumpWidget(
        ProviderScope(
          overrides: [vyspotPlatformProvider.overrideWithValue(fake)],
          child: const VyspotApp(),
        ),
      );
      await tester.pumpAndSettle();

      // Dashboard quick card shows "Подключить Root (su)"
      expect(find.text('Подключить Root (su)'), findsOneWidget);
      await tester.tap(find.text('Подключить Root (su)'));
      await tester.pump(const Duration(milliseconds: 300));
      expect(fake.requestRootCalls, 1);
      expect(find.text('Magisk отклонил запрос su'), findsOneWidget);

      // Clear toast before switching tabs
      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));

      // Navigate to Settings -> "Запросить / подключить Root (su)" is always visible
      await tester.tap(find.byIcon(Icons.tune_rounded).last);
      await tester.pumpAndSettle();

      await tester.dragUntilVisible(
        find.text('Запросить / подключить Root (su)'),
        find.byType(CustomScrollView),
        const Offset(0, -250),
      );
      await tester.pumpAndSettle();
      expect(find.text('Запросить / подключить Root (su)'), findsOneWidget);

      // Pending request shows loading indicator, then resolves cleanly
      final completer = Completer<RootPermissionResult>();
      fake.rootPermissionCompleter = completer;
      await tester.tap(find.text('Запросить / подключить Root (su)'));
      await tester.pump();
      expect(find.byType(CircularProgressIndicator), findsOneWidget);

      completer.complete(
        const RootPermissionResult(ok: true, detail: 'Magisk 28 · UID 0'),
      );
      fake.rootPermissionCompleter = null;
      await tester.pump(const Duration(milliseconds: 300));
      expect(fake.requestRootCalls, 2);

      // Scroll to Service Doctor -> Notifications row is present
      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));

      // Also verify switching privilege mode segment to "Root" when not running as UID 0 triggers requestRootPermission
      fake.emit(
        fake.snapshot.copyWith(
          privilege: const PrivilegeState(
            activeSource: 'none',
            helperAlive: false,
            helperUid: -1,
            rootAvailable: false,
            rootGranted: false,
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.dragUntilVisible(
        find.text('Источник привилегий'),
        find.byType(CustomScrollView),
        const Offset(0, 250),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Root'));
      await tester.pump(const Duration(milliseconds: 300));
      expect(fake.requestRootCalls, 3);
      expect(fake.savedSettingsLog.last['privilegeMode'], 'root');

      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));
      await tester.dragUntilVisible(
        find.text('Уведомления'),
        find.byType(CustomScrollView),
        const Offset(0, -250),
      );
      await tester.pumpAndSettle();
      expect(find.text('Уведомления'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Displays session error banner with diagnostic report copy and fallback_only endpoint card',
    (tester) async {
      _setViewport(tester, const Size(360, 800));
      String? copiedText;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(SystemChannels.platform, (call) async {
            if (call.method == 'Clipboard.setData') {
              copiedText = (call.arguments as Map<Object?, Object?>)['text']
                  ?.toString();
            }
            return null;
          });
      addTearDown(() {
        LiquidToast.hide();
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
            .setMockMethodCallHandler(SystemChannels.platform, null);
      });

      final fake = FakeVyspotPlatform(
        initial: _buildRichSnapshot(localeCode: 'ru').copyWith(
          session: const SessionState(
            phase: 'error',
            errorCode: 'ERR_UPSTREAM_DOWN',
            errorMessage: 'VPN tunnel disconnected',
            fallbackEndpoint: '192.168.43.1:10800',
          ),
          settings: const VyspotSettings(
            localeCode: 'ru',
            upstreamMode: 'fallback_only',
            fallbackPort: 10800,
          ),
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

      // Error banner on Dashboard + Copy diagnostic report button
      expect(
        find.text('ERR_UPSTREAM_DOWN: VPN tunnel disconnected'),
        findsOneWidget,
      );
      await tester.tap(find.text('Копировать'));
      await tester.pump(const Duration(milliseconds: 300));
      expect(copiedText, contains('=== vyspot diagnostics ==='));
      expect(copiedText, contains('ERR_UPSTREAM_DOWN'));
      expect(copiedText, contains('rootAvail='));

      // Upstream summary shows fallback_only mode
      expect(find.text('Local Proxy Fallback · порт 10800'), findsOneWidget);

      // Switch to Clients tab -> _FallbackEndpointCard renders endpoint + PAC URL + copy
      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));
      await tester.tap(find.byIcon(Icons.devices_rounded).last);
      await tester.pumpAndSettle();

      expect(find.text('Локальный прокси-сервер'), findsOneWidget);
      expect(find.text('192.168.43.1:10800'), findsOneWidget);
      expect(find.text('http://192.168.43.1:10800/proxy.pac'), findsOneWidget);

      await tester.tap(find.byIcon(Icons.copy_rounded).first);
      await tester.pump(const Duration(milliseconds: 300));
      expect(copiedText, '192.168.43.1:10800');

      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));
      expect(tester.takeException(), isNull);
    },
  );
}
