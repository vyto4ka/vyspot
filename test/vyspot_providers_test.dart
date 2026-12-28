import 'dart:async';
import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:vyspot/models/vyspot_models.dart';
import 'package:vyspot/platform/vyspot_platform.dart';
import 'package:vyspot/providers/vyspot_providers.dart';

class _TestPlatform extends VyspotPlatform {
  _TestPlatform({AppSnapshot? initial})
    : snapshot = initial ?? const AppSnapshot();

  AppSnapshot snapshot;
  final StreamController<AppSnapshot> _controller =
      StreamController<AppSnapshot>.broadcast();

  Completer<bool>? saveSettingsCompleter;
  bool saveSettingsResult = true;
  final List<Map<String, dynamic>> savedSettingsLog = <Map<String, dynamic>>[];

  Map<String, dynamic> startSessionResponse = const <String, dynamic>{
    'ok': true,
  };
  RootPermissionResult rootResponse = const RootPermissionResult(
    ok: true,
    detail: 'UID 0',
  );
  NotificationPermissionResult notificationResponse =
      const NotificationPermissionResult(
        granted: true,
        permanentlyDenied: false,
      );
  int openNotificationSettingsCalls = 0;
  int getInitialSnapshotCalls = 0;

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
  Future<AppSnapshot> getInitialSnapshot() async {
    getInitialSnapshotCalls++;
    return snapshot;
  }

  @override
  Future<Map<String, dynamic>> startSession(
    Map<String, dynamic> settings,
  ) async => startSessionResponse;

  @override
  Future<bool> stopSession() async => true;

  @override
  Future<bool> saveSettings(Map<String, dynamic> settings) async {
    savedSettingsLog.add(settings);
    if (saveSettingsCompleter != null) {
      return saveSettingsCompleter!.future;
    }
    if (saveSettingsResult) {
      snapshot = snapshot.copyWith(settings: VyspotSettings.fromJson(settings));
    }
    return saveSettingsResult;
  }

  @override
  Future<AppSnapshot> runProbe() async => snapshot;

  @override
  Future<bool> requestShizukuPermission() async => true;

  @override
  Future<RootPermissionResult> requestRootPermission() async => rootResponse;

  @override
  Future<NotificationPermissionResult> requestNotificationPermission() async =>
      notificationResponse;

  @override
  Future<bool> openNotificationSettings() async {
    openNotificationSettingsCalls++;
    return true;
  }

  @override
  Future<bool> startWirelessAdbPairing() async => true;

  @override
  Future<bool> openWirelessDebuggingSettings() async => true;

  @override
  Future<bool> openKeqdroid() async => true;

  @override
  Future<bool> requestIgnoreBatteryOptimizations() async => true;

  @override
  Future<bool> openOemAutostart() async => true;

  @override
  Future<bool> clearLogs() async => true;

  @override
  Future<void> setUiVisible(bool visible) async {}

  @override
  Future<int?> getSystemThemeSeed() async => null;

  @override
  Future<void> syncWindowSurface(int argb) async {}
}

Future<void> _flushMicrotasks() async {
  for (var i = 0; i < 6; i++) {
    await Future<void>.delayed(Duration.zero);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('AppSnapshotNotifier', () {
    test(
      'pins local settings while saveSettings is in flight and unpins after acceptance',
      () async {
        final platform = _TestPlatform(
          initial: const AppSnapshot(
            settings: VyspotSettings(themePreset: 'dynamic'),
          ),
        );
        addTearDown(platform.dispose);

        final container = ProviderContainer(
          overrides: [vyspotPlatformProvider.overrideWithValue(platform)],
        );
        addTearDown(container.dispose);

        // Subscribe so auto-bootstrap runs
        container.listen(appSnapshotProvider, (_, _) {});
        expect(container.read(hasNativeSnapshotProvider), isFalse);
        await _flushMicrotasks();
        expect(container.read(hasNativeSnapshotProvider), isTrue);

        final completer = Completer<bool>();
        platform.saveSettingsCompleter = completer;

        final notifier = container.read(appSnapshotProvider.notifier);
        final updateFuture = notifier.updateSettings(
          container
              .read(appSnapshotProvider)
              .settings
              .copyWith(themePreset: 'emerald'),
        );

        // Stale native snapshot arrives before saveSettings finishes -> local settings remain pinned
        platform.emit(
          const AppSnapshot(
            session: SessionState(phase: 'running'),
            settings: VyspotSettings(themePreset: 'dynamic'),
          ),
        );
        await _flushMicrotasks();
        expect(container.read(appSnapshotProvider).session.phase, 'running');
        expect(
          container.read(appSnapshotProvider).settings.themePreset,
          'emerald',
        );

        // Complete saveSettings -> unpins local settings so future native updates apply
        completer.complete(true);
        await updateFuture;
        platform.saveSettingsCompleter = null;

        platform.emit(
          const AppSnapshot(settings: VyspotSettings(themePreset: 'amber')),
        );
        await _flushMicrotasks();
        expect(
          container.read(appSnapshotProvider).settings.themePreset,
          'amber',
        );
      },
    );

    test(
      'restores cached settings from SharedPreferences and syncs them on bootstrap',
      () async {
        const cached = VyspotSettings(
          themePreset: 'ocean',
          amoledBlack: true,
          localeCode: 'en',
          channels: <String>['wifi', 'usb'],
        );
        SharedPreferences.setMockInitialValues(<String, Object>{
          kCachedSettingsKey: jsonEncode(cached.toJson()),
        });
        final prefs = await SharedPreferences.getInstance();

        final platform = _TestPlatform(
          initial: const AppSnapshot(
            settings: VyspotSettings(themePreset: 'dynamic'),
          ),
        );
        addTearDown(platform.dispose);

        final container = ProviderContainer(
          overrides: [
            vyspotPlatformProvider.overrideWithValue(platform),
            sharedPreferencesProvider.overrideWithValue(prefs),
          ],
        );
        addTearDown(container.dispose);

        final initial = container.read(appSnapshotProvider);
        expect(initial.settings.themePreset, 'ocean');
        expect(initial.settings.amoledBlack, isTrue);
        expect(initial.settings.localeCode, 'en');

        await _flushMicrotasks();
        expect(platform.savedSettingsLog, isNotEmpty);
        expect(platform.savedSettingsLog.first['themePreset'], 'ocean');
        expect(
          container.read(appSnapshotProvider).settings.themePreset,
          'ocean',
        );
      },
    );

    test(
      'holds phase == error with errorCode and errorMessage when startSession fails',
      () async {
        final platform = _TestPlatform()
          ..startSessionResponse = const <String, dynamic>{
            'ok': false,
            'errorCode': 'ERR_UPSTREAM_MISSING',
            'message': 'No active VPN upstream detected',
          };
        addTearDown(platform.dispose);

        final container = ProviderContainer(
          overrides: [vyspotPlatformProvider.overrideWithValue(platform)],
        );
        addTearDown(container.dispose);

        container.listen(appSnapshotProvider, (_, _) {});
        await _flushMicrotasks();
        final initialCallsBefore = platform.getInitialSnapshotCalls;

        await container.read(appSnapshotProvider.notifier).startSession();
        final session = container.read(appSnapshotProvider).session;
        expect(session.phase, 'error');
        expect(session.errorCode, 'ERR_UPSTREAM_MISSING');
        expect(session.errorMessage, 'No active VPN upstream detected');
        // Must not immediately overwrite error state via getInitialSnapshot()
        expect(platform.getInitialSnapshotCalls, initialCallsBefore);
      },
    );

    test('toggleChannel prevents disabling the last active channel', () async {
      final platform = _TestPlatform(
        initial: const AppSnapshot(
          settings: VyspotSettings(channels: <String>['wifi']),
        ),
      );
      addTearDown(platform.dispose);

      final container = ProviderContainer(
        overrides: [vyspotPlatformProvider.overrideWithValue(platform)],
      );
      addTearDown(container.dispose);

      container.listen(appSnapshotProvider, (_, _) {});
      await _flushMicrotasks();
      final notifier = container.read(appSnapshotProvider.notifier);

      // Removing sole channel 'wifi' is ignored
      await notifier.toggleChannel('wifi');
      expect(
        container.read(appSnapshotProvider).settings.channels,
        const <String>['wifi'],
      );
      expect(platform.savedSettingsLog, isEmpty);

      // Adding 'usb' succeeds, then removing 'wifi' leaves ['usb']
      await notifier.toggleChannel('usb');
      expect(
        container.read(appSnapshotProvider).settings.channels,
        const <String>['wifi', 'usb'],
      );
      await notifier.toggleChannel('wifi');
      expect(
        container.read(appSnapshotProvider).settings.channels,
        const <String>['usb'],
      );
    });

    test(
      'requestRootPermission updates privilege state on both success and failure',
      () async {
        final platform = _TestPlatform(
          initial: const AppSnapshot(
            privilege: PrivilegeState(activeSource: 'none'),
          ),
        );
        addTearDown(platform.dispose);

        final container = ProviderContainer(
          overrides: [vyspotPlatformProvider.overrideWithValue(platform)],
        );
        addTearDown(container.dispose);

        container.listen(appSnapshotProvider, (_, _) {});
        await _flushMicrotasks();
        final notifier = container.read(appSnapshotProvider.notifier);

        // Denied case
        platform.rootResponse = const RootPermissionResult(
          ok: false,
          detail: 'Denied by Magisk',
        );
        final denied = await notifier.requestRootPermission();
        expect(denied.ok, isFalse);
        expect(denied.detail, 'Denied by Magisk');
        expect(
          container.read(appSnapshotProvider).privilege.rootGranted,
          isFalse,
        );
        expect(
          container.read(appSnapshotProvider).privilege.rootDetail,
          'Denied by Magisk',
        );

        // Granted case refreshes snapshot
        platform.rootResponse = const RootPermissionResult(
          ok: true,
          detail: 'Magisk 28.0 · UID 0',
        );
        platform.snapshot = const AppSnapshot(
          privilege: PrivilegeState(
            activeSource: 'root',
            helperAlive: true,
            helperUid: 0,
            rootAvailable: true,
            rootGranted: true,
            rootDetail: 'Magisk 28.0 · UID 0',
          ),
        );
        final granted = await notifier.requestRootPermission();
        expect(granted.ok, isTrue);
        expect(
          container.read(appSnapshotProvider).privilege.activeSource,
          'root',
        );
        expect(
          container.read(appSnapshotProvider).privilege.rootGranted,
          isTrue,
        );
        expect(
          container.read(appSnapshotProvider).privilege.rootDetail,
          'Magisk 28.0 · UID 0',
        );
      },
    );

    test(
      'requestNotificationPermission and openNotificationSettings update doctor state',
      () async {
        final platform = _TestPlatform(
          initial: const AppSnapshot(
            doctor: DoctorState(notificationsGranted: false),
          ),
        );
        addTearDown(platform.dispose);

        final container = ProviderContainer(
          overrides: [vyspotPlatformProvider.overrideWithValue(platform)],
        );
        addTearDown(container.dispose);

        container.listen(appSnapshotProvider, (_, _) {});
        await _flushMicrotasks();
        final notifier = container.read(appSnapshotProvider.notifier);

        platform.notificationResponse = const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: true,
        );
        final denied = await notifier.requestNotificationPermission();
        expect(denied.granted, isFalse);
        expect(denied.permanentlyDenied, isTrue);
        expect(
          container.read(appSnapshotProvider).doctor.notificationsGranted,
          isFalse,
        );

        expect(await notifier.openNotificationSettings(), isTrue);
        expect(platform.openNotificationSettingsCalls, 1);

        platform.notificationResponse = const NotificationPermissionResult(
          granted: true,
          permanentlyDenied: false,
        );
        final granted = await notifier.requestNotificationPermission();
        expect(granted.granted, isTrue);
        expect(
          container.read(appSnapshotProvider).doctor.notificationsGranted,
          isTrue,
        );
      },
    );
  });
}
