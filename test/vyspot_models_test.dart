import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:vyspot/models/vyspot_models.dart';
import 'package:vyspot/platform/vyspot_platform.dart';
import 'package:vyspot/utils/formatters.dart';

const String _kContractSnapshotJson = '''
{
  "session": {
    "phase": "idle",
    "ifaceName": "",
    "activeChannels": [],
    "mtu": 1400,
    "ipv6Active": false,
    "dnsTarget": "172.19.0.2:53",
    "rxBytes": 0,
    "txBytes": 0,
    "rxBps": 0,
    "txBps": 0,
    "activeTcp": 0,
    "activeUdp": 0,
    "uptimeSec": 0,
    "fallbackEndpoint": "",
    "errorCode": "",
    "errorMessage": ""
  },
  "upstream": {
    "keqdroidInstalled": false,
    "keqdroidVersion": "",
    "vpnActive": false,
    "vpnOwnerPackage": "",
    "isKeqdroidTun": false,
    "vpnMtu": 1400,
    "vpnHasIpv6": false,
    "vpnDns": "172.19.0.2",
    "splitExcludedWarning": false,
    "socks5Reachable": false
  },
  "privilege": {
    "activeSource": "none",
    "helperAlive": false,
    "helperUid": -1,
    "shizukuRunning": false,
    "shizukuGranted": false,
    "adbPaired": false,
    "pairingInProgress": false,
    "writeSecureGranted": false,
    "rootAvailable": false,
    "rootGranted": false,
    "rootDetail": "",
    "probeSupported": false,
    "probeDetail": ""
  },
  "doctor": {
    "vyspotBatteryUnrestricted": false,
    "keqdroidBatteryUnrestricted": false,
    "notificationsGranted": true,
    "phantomKillerDisabled": true,
    "oemAutostartAvailable": false,
    "oemManufacturer": ""
  },
  "clients": [
    {
      "ip": "192.168.43.52",
      "mac": "aa:bb:cc:dd:ee:ff",
      "iface": "wlan1",
      "state": "REACHABLE"
    }
  ],
  "settings": {
    "channels": ["wifi"],
    "upstreamMode": "vpn",
    "socks5Host": "127.0.0.1",
    "socks5Port": 1080,
    "socks5User": "",
    "socks5Pass": "",
    "killSwitch": true,
    "graceWindowMs": 3000,
    "mtuMode": "auto",
    "customMtu": 1400,
    "allowIpv6": true,
    "customDns": "",
    "blockDot853": true,
    "udpNatMode": "eim",
    "privilegeMode": "auto",
    "adbTcpPort": 5555,
    "coldStartNoWifi": true,
    "stealthDevOptions": false,
    "fallbackPort": 10800,
    "themePreset": "dynamic",
    "amoledBlack": false,
    "fontFamily": "Rubik",
    "localeCode": "system"
  },
  "logs": [
    "[12:00:00] vyspot initialized"
  ]
}
''';

void main() {
  group('AppSnapshot and VyspotSettings contract serialization', () {
    test('exact round-trip parity with docs/CONTRACTS.md JSON schema', () {
      final expectedMap =
          jsonDecode(_kContractSnapshotJson) as Map<String, dynamic>;
      final parsed = AppSnapshot.fromJsonString(_kContractSnapshotJson);
      final serialized = parsed.toJson();

      expect(serialized.keys.toSet(), expectedMap.keys.toSet());
      expect(
        (serialized['session'] as Map<String, dynamic>).keys.toSet(),
        (expectedMap['session'] as Map<String, dynamic>).keys.toSet(),
      );
      expect(
        (serialized['upstream'] as Map<String, dynamic>).keys.toSet(),
        (expectedMap['upstream'] as Map<String, dynamic>).keys.toSet(),
      );
      expect(
        (serialized['privilege'] as Map<String, dynamic>).keys.toSet(),
        (expectedMap['privilege'] as Map<String, dynamic>).keys.toSet(),
      );
      expect(
        (serialized['doctor'] as Map<String, dynamic>).keys.toSet(),
        (expectedMap['doctor'] as Map<String, dynamic>).keys.toSet(),
      );
      expect(
        (serialized['settings'] as Map<String, dynamic>).keys.toSet(),
        (expectedMap['settings'] as Map<String, dynamic>).keys.toSet(),
      );
      expect(
        ((serialized['clients'] as List<dynamic>).first as Map<String, dynamic>)
            .keys
            .toSet(),
        ((expectedMap['clients'] as List<dynamic>).first
                as Map<String, dynamic>)
            .keys
            .toSet(),
      );

      expect(serialized, equals(expectedMap));
      expect(AppSnapshot.fromJsonString(parsed.toJsonString()), equals(parsed));
    });

    test(
      'default constructors match contract defaults and tolerate missing keys',
      () {
        final emptyParsed = AppSnapshot.fromJson(const <String, dynamic>{});
        const defaults = AppSnapshot();

        expect(emptyParsed, equals(defaults));
        expect(defaults.session.phase, 'idle');
        expect(defaults.session.mtu, 1400);
        expect(defaults.session.dnsTarget, '172.19.0.2:53');
        expect(defaults.upstream.vpnDns, '172.19.0.2');
        expect(defaults.privilege.activeSource, 'none');
        expect(defaults.privilege.helperUid, -1);
        expect(defaults.privilege.rootAvailable, isFalse);
        expect(defaults.privilege.rootGranted, isFalse);
        expect(defaults.privilege.rootDetail, '');
        expect(defaults.doctor.notificationsGranted, isTrue);
        expect(defaults.doctor.phantomKillerDisabled, isTrue);
        expect(defaults.settings.channels, const <String>['wifi']);
        expect(defaults.settings.upstreamMode, 'vpn');
        expect(defaults.settings.socks5Host, '127.0.0.1');
        expect(defaults.settings.socks5Port, 1080);
        expect(defaults.settings.killSwitch, isTrue);
        expect(defaults.settings.graceWindowMs, 3000);
        expect(defaults.settings.customMtu, 1400);
        expect(defaults.settings.blockDot853, isTrue);
        expect(defaults.settings.udpNatMode, 'eim');
        expect(defaults.settings.adbTcpPort, 5555);
        expect(defaults.settings.fallbackPort, 10800);
        expect(defaults.settings.themePreset, 'dynamic');
        expect(defaults.settings.fontFamily, 'Rubik');
        expect(defaults.settings.localeCode, 'system');

        expect(AppSnapshot.fromJsonString('not-valid-json'), equals(defaults));
        expect(AppSnapshot.fromJsonString(''), equals(defaults));
      },
    );

    test('PrivilegeState round-trips rootGranted and rootDetail fields', () {
      const original = PrivilegeState(
        activeSource: 'root',
        helperAlive: true,
        helperUid: 0,
        rootAvailable: true,
        rootGranted: true,
        rootDetail: 'Magisk 28.0 · UID 0',
      );
      final parsed = PrivilegeState.fromJson(original.toJson());
      expect(parsed, equals(original));
      expect(parsed.hashCode, equals(original.hashCode));
      expect(parsed.rootGranted, isTrue);
      expect(parsed.rootDetail, 'Magisk 28.0 · UID 0');

      final denied = original.copyWith(
        rootGranted: false,
        rootDetail: 'Denied by Magisk',
      );
      expect(denied.rootGranted, isFalse);
      expect(denied.rootDetail, 'Denied by Magisk');
      expect(denied == original, isFalse);
    });

    test(
      'NotificationPermissionResult and RootPermissionResult serialize cleanly',
      () {
        const notif = NotificationPermissionResult(
          granted: false,
          permanentlyDenied: true,
        );
        expect(NotificationPermissionResult.fromJson(notif.toJson()), notif);
        expect(
          NotificationPermissionResult.fromJson(notif.toJson()).hashCode,
          notif.hashCode,
        );
        expect(
          NotificationPermissionResult.fromJson(const <String, dynamic>{}),
          const NotificationPermissionResult(
            granted: false,
            permanentlyDenied: false,
          ),
        );

        const root = RootPermissionResult(
          ok: true,
          detail: 'KernelSU allowlist OK',
        );
        expect(RootPermissionResult.fromJson(root.toJson()), root);
        expect(
          RootPermissionResult.fromJson(root.toJson()).hashCode,
          root.hashCode,
        );
        expect(
          RootPermissionResult.fromJson(const <String, dynamic>{}),
          const RootPermissionResult(ok: false, detail: ''),
        );
      },
    );

    test('copyWith updates fields immutably', () {
      const base = VyspotSettings();
      final updated = base.copyWith(
        channels: const <String>['wifi', 'usb'],
        upstreamMode: 'socks5',
        amoledBlack: true,
        localeCode: 'en',
      );

      expect(base.channels, const <String>['wifi']);
      expect(updated.channels, const <String>['wifi', 'usb']);
      expect(updated.upstreamMode, 'socks5');
      expect(updated.amoledBlack, isTrue);
      expect(updated.localeCode, 'en');
      expect(updated == base, isFalse);
    });
  });

  group('VyspotFormatters', () {
    test('formats byte rates in Russian and English', () {
      expect(VyspotFormatters.formatSpeed(0, russian: true), '0 Б/с');
      expect(VyspotFormatters.formatSpeed(512, russian: false), '512 B/s');
      expect(VyspotFormatters.formatSpeed(1536, russian: true), '1.5 КБ/с');
      expect(
        VyspotFormatters.formatSpeed(2 * 1024 * 1024, russian: false),
        '2.0 MB/s',
      );
      expect(
        VyspotFormatters.formatSpeed(150 * 1024 * 1024, russian: true),
        '150 МБ/с',
      );
    });

    test('formats byte totals and uptime with tabular digits', () {
      expect(VyspotFormatters.formatBytes(2048, russian: true), '2.0 КБ');
      expect(
        VyspotFormatters.formatBytes(5 * 1024 * 1024, russian: false),
        '5.0 MB',
      );

      expect(VyspotFormatters.formatUptime(0), '00:00');
      expect(VyspotFormatters.formatUptime(65), '01:05');
      expect(VyspotFormatters.formatUptime(3661), '01:01:01');
    });

    test('classifies physical client interfaces', () {
      expect(VyspotFormatters.formatClientInterface('wlan1'), 'Wi-Fi (wlan1)');
      expect(VyspotFormatters.formatClientInterface('rndis0'), 'USB (rndis0)');
      expect(VyspotFormatters.formatClientInterface('eth0'), 'Ethernet (eth0)');
    });

    test(
      'builds diagnostic report with error, root fields, and logs without leaking secrets',
      () {
        const snap = AppSnapshot(
          session: SessionState(
            phase: 'error',
            errorCode: 'ERR_DATAPLANE_START_FAILED',
            errorMessage: 'AsyncFd::register failed (fd=42)',
          ),
          privilege: PrivilegeState(
            activeSource: 'root',
            helperAlive: true,
            helperUid: 0,
            rootAvailable: true,
            rootGranted: true,
            rootDetail: 'su ok',
          ),
          settings: VyspotSettings(
            socks5User: 'demo-user',
            socks5Pass: 'super-secret-pass',
          ),
          logs: <String>['[00:28:01.123] Step 5/7 nativeStart'],
        );
        final report = VyspotFormatters.buildDiagnosticReport(snap);
        expect(report, contains('ERR_DATAPLANE_START_FAILED'));
        expect(report, contains('AsyncFd::register failed (fd=42)'));
        expect(report, contains('rootAvail=true, rootGranted=true'));
        expect(report, contains('rootDetail=su ok'));
        expect(report, contains('[00:28:01.123] Step 5/7 nativeStart'));
        expect(report, isNot(contains('super-secret-pass')));
      },
    );

    test('omits rootDetail in diagnostic report when empty', () {
      const snap = AppSnapshot(
        privilege: PrivilegeState(
          rootAvailable: false,
          rootGranted: false,
          rootDetail: '',
        ),
      );
      final report = VyspotFormatters.buildDiagnosticReport(snap);
      expect(report, contains('rootAvail=false, rootGranted=false'));
      expect(report, isNot(contains('rootDetail=')));
    });
  });

  group('MethodChannelVyspotPlatform fallback', () {
    test('returns default AppSnapshot when plugin is missing', () async {
      TestWidgetsFlutterBinding.ensureInitialized();
      const platform = MethodChannelVyspotPlatform();
      final initial = await platform.getInitialSnapshot();
      expect(initial, equals(const AppSnapshot()));
      expect(await platform.getSystemThemeSeed(), isNull);
      expect(await platform.stopSession(), isFalse);
      expect(
        await platform.requestNotificationPermission(),
        const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: false,
        ),
      );
      expect(await platform.openNotificationSettings(), isFalse);
      expect(
        await platform.requestRootPermission(),
        const RootPermissionResult(ok: false, detail: ''),
      );
    });
  });
}
