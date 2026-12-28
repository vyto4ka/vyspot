import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:vyspot/models/vyspot_models.dart';
import 'package:vyspot/platform/vyspot_platform.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const methodChannel = MethodChannel(VyspotPlatform.methodChannelName);
  const platform = MethodChannelVyspotPlatform();

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(methodChannel, null);
  });

  group('MethodChannelVyspotPlatform success responses', () {
    test('parses getInitialSnapshot, runProbe, and scalar methods', () async {
      final calls = <String>[];
      const expected = AppSnapshot(
        session: SessionState(phase: 'running', ifaceName: 'testtun0'),
        privilege: PrivilegeState(
          activeSource: 'root',
          helperAlive: true,
          helperUid: 0,
          rootAvailable: true,
          rootGranted: true,
          rootDetail: 'su ok',
        ),
        doctor: DoctorState(notificationsGranted: false),
      );

      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(methodChannel, (MethodCall call) async {
            calls.add(call.method);
            return switch (call.method) {
              'getInitialSnapshot' => expected.toJsonString(),
              'runProbe' =>
                expected
                    .copyWith(
                      privilege: expected.privilege.copyWith(
                        probeSupported: true,
                        probeDetail: 'API 35 OK',
                      ),
                    )
                    .toJsonString(),
              'startSession' => <String, Object?>{
                'ok': true,
                'iface': 'testtun0',
              },
              'stopSession' => true,
              'saveSettings' => true,
              'requestShizukuPermission' => true,
              'requestRootPermission' => <String, Object?>{
                'ok': true,
                'detail': 'Magisk UID 0',
              },
              'requestNotificationPermission' => <String, Object?>{
                'granted': false,
                'permanentlyDenied': true,
              },
              'openNotificationSettings' => true,
              'startWirelessAdbPairing' => true,
              'openWirelessDebuggingSettings' => true,
              'openKeqdroid' => true,
              'requestIgnoreBatteryOptimizations' => true,
              'openOemAutostart' => true,
              'clearLogs' => true,
              'setUiVisible' => null,
              'getSystemThemeSeed' => 0xFF1F7A5C,
              'syncWindowSurface' => null,
              _ => null,
            };
          });

      expect(await platform.getInitialSnapshot(), equals(expected));
      final probe = await platform.runProbe();
      expect(probe.privilege.probeSupported, isTrue);
      expect(probe.privilege.probeDetail, 'API 35 OK');

      final startRes = await platform.startSession(
        const VyspotSettings().toJson(),
      );
      expect(startRes['ok'], isTrue);
      expect(await platform.stopSession(), isTrue);
      expect(
        await platform.saveSettings(const VyspotSettings().toJson()),
        isTrue,
      );
      expect(await platform.requestShizukuPermission(), isTrue);
      expect(
        await platform.requestRootPermission(),
        const RootPermissionResult(ok: true, detail: 'Magisk UID 0'),
      );
      expect(
        await platform.requestNotificationPermission(),
        const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: true,
        ),
      );
      expect(await platform.openNotificationSettings(), isTrue);
      expect(await platform.startWirelessAdbPairing(), isTrue);
      expect(await platform.openWirelessDebuggingSettings(), isTrue);
      expect(await platform.openKeqdroid(), isTrue);
      expect(await platform.requestIgnoreBatteryOptimizations(), isTrue);
      expect(await platform.openOemAutostart(), isTrue);
      expect(await platform.clearLogs(), isTrue);
      await platform.setUiVisible(true);
      expect(await platform.getSystemThemeSeed(), 0xFF1F7A5C);
      await platform.syncWindowSurface(0xFF000000);

      expect(
        calls,
        containsAll(<String>[
          'getInitialSnapshot',
          'runProbe',
          'startSession',
          'stopSession',
          'saveSettings',
          'requestRootPermission',
          'requestNotificationPermission',
          'openNotificationSettings',
          'setUiVisible',
          'getSystemThemeSeed',
          'syncWindowSurface',
        ]),
      );
    });
  });

  group('MethodChannelVyspotPlatform error handling', () {
    test('handles PlatformException gracefully across methods', () async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(methodChannel, (MethodCall call) async {
            throw PlatformException(
              code: 'ERR_NATIVE_FAIL',
              message: 'Simulated failure for ${call.method}',
            );
          });

      expect(await platform.getInitialSnapshot(), equals(const AppSnapshot()));
      expect(await platform.runProbe(), equals(const AppSnapshot()));
      expect(await platform.stopSession(), isFalse);
      expect(await platform.openNotificationSettings(), isFalse);
      expect(await platform.getSystemThemeSeed(), isNull);

      final startRes = await platform.startSession(const <String, dynamic>{});
      expect(startRes['ok'], isFalse);
      expect(startRes['errorCode'], 'ERR_NATIVE_FAIL');
      expect(startRes['message'], 'Simulated failure for startSession');

      final rootRes = await platform.requestRootPermission();
      expect(rootRes.ok, isFalse);
      expect(rootRes.detail, 'Simulated failure for requestRootPermission');

      final notifRes = await platform.requestNotificationPermission();
      expect(
        notifRes,
        const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: false,
        ),
      );
    });

    test('handles MissingPluginException gracefully without handler', () async {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(methodChannel, null);

      expect(await platform.getInitialSnapshot(), equals(const AppSnapshot()));
      expect(await platform.stopSession(), isFalse);
      expect(await platform.openNotificationSettings(), isFalse);
      expect(
        await platform.requestNotificationPermission(),
        const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: false,
        ),
      );
      expect(
        await platform.requestRootPermission(),
        const RootPermissionResult(ok: false, detail: ''),
      );
      final startRes = await platform.startSession(const <String, dynamic>{});
      expect(startRes['ok'], isTrue);
    });
  });
}
