import 'dart:async';

import 'package:flutter/services.dart';

import '../models/vyspot_models.dart';

abstract class VyspotPlatform {
  const VyspotPlatform();

  static const String methodChannelName = 'com.vyto4ka.vyspot/methods';
  static const String eventChannelName = 'com.vyto4ka.vyspot/events';

  Stream<AppSnapshot> get snapshots;

  Future<AppSnapshot> getInitialSnapshot();

  Future<Map<String, dynamic>> startSession(Map<String, dynamic> settings);

  Future<bool> stopSession();

  Future<bool> saveSettings(Map<String, dynamic> settings);

  Future<AppSnapshot> runProbe();

  Future<bool> requestShizukuPermission();

  Future<RootPermissionResult> requestRootPermission();

  Future<NotificationPermissionResult> requestNotificationPermission();

  Future<bool> openNotificationSettings();

  Future<bool> startWirelessAdbPairing();

  Future<bool> openWirelessDebuggingSettings();

  Future<bool> openKeqdroid();

  Future<bool> requestIgnoreBatteryOptimizations();

  Future<bool> openOemAutostart();

  Future<bool> clearLogs();

  Future<void> setUiVisible(bool visible);

  Future<int?> getSystemThemeSeed();

  Future<void> syncWindowSurface(int argb);
}

class MethodChannelVyspotPlatform extends VyspotPlatform {
  const MethodChannelVyspotPlatform({
    MethodChannel methodChannel = const MethodChannel(
      VyspotPlatform.methodChannelName,
    ),
    EventChannel eventChannel = const EventChannel(
      VyspotPlatform.eventChannelName,
    ),
  }) : _methods = methodChannel,
       _events = eventChannel;

  final MethodChannel _methods;
  final EventChannel _events;

  @override
  Stream<AppSnapshot> get snapshots {
    late final StreamController<AppSnapshot> controller;
    StreamSubscription<Object?>? subscription;

    controller = StreamController<AppSnapshot>.broadcast(
      onListen: () {
        try {
          subscription = _events.receiveBroadcastStream().listen(
            (Object? event) {
              if (event is String) {
                controller.add(AppSnapshot.fromJsonString(event));
              } else if (event is Map) {
                controller.add(
                  AppSnapshot.fromJson(<String, dynamic>{
                    for (final entry in event.entries)
                      entry.key.toString(): entry.value,
                  }),
                );
              }
            },
            onError: (Object error) {
              if (error is MissingPluginException ||
                  error is PlatformException) {
                return;
              }
            },
          );
        } on MissingPluginException {
          // Running outside Android host or in unit tests without channel mock.
        } on PlatformException {
          // Native stream unavailable.
        }
      },
      onCancel: () async {
        try {
          await subscription?.cancel();
        } on MissingPluginException {
          // Ignore missing handler during teardown.
        } on PlatformException {
          // Ignore platform teardown errors.
        }
      },
    );

    return controller.stream;
  }

  @override
  Future<AppSnapshot> getInitialSnapshot() async {
    try {
      final raw = await _methods.invokeMethod<String>('getInitialSnapshot');
      if (raw == null || raw.isEmpty) {
        return const AppSnapshot();
      }
      return AppSnapshot.fromJsonString(raw);
    } on MissingPluginException {
      return const AppSnapshot();
    } on PlatformException {
      return const AppSnapshot();
    }
  }

  @override
  Future<Map<String, dynamic>> startSession(
    Map<String, dynamic> settings,
  ) async {
    try {
      final raw = await _methods.invokeMethod<Map<Object?, Object?>>(
        'startSession',
        settings,
      );
      if (raw == null) {
        return const <String, dynamic>{'ok': true};
      }
      return <String, dynamic>{
        for (final entry in raw.entries) entry.key.toString(): entry.value,
      };
    } on MissingPluginException {
      return const <String, dynamic>{'ok': true};
    } on PlatformException catch (e) {
      return <String, dynamic>{
        'ok': false,
        'errorCode': e.code,
        'message': e.message ?? 'Failed to start hotspot session',
      };
    }
  }

  @override
  Future<bool> stopSession() => _invokeBool('stopSession');

  @override
  Future<bool> saveSettings(Map<String, dynamic> settings) =>
      _invokeBool('saveSettings', settings);

  @override
  Future<AppSnapshot> runProbe() async {
    try {
      final raw = await _methods.invokeMethod<String>('runProbe');
      if (raw == null || raw.isEmpty) {
        return const AppSnapshot();
      }
      return AppSnapshot.fromJsonString(raw);
    } on MissingPluginException {
      return const AppSnapshot();
    } on PlatformException {
      return const AppSnapshot();
    }
  }

  @override
  Future<bool> requestShizukuPermission() =>
      _invokeBool('requestShizukuPermission');

  @override
  Future<RootPermissionResult> requestRootPermission() async {
    try {
      final raw = await _methods.invokeMethod<Map<Object?, Object?>>(
        'requestRootPermission',
      );
      if (raw == null) {
        return const RootPermissionResult(ok: false, detail: '');
      }
      return RootPermissionResult.fromJson(<String, dynamic>{
        for (final entry in raw.entries) entry.key.toString(): entry.value,
      });
    } on MissingPluginException {
      return const RootPermissionResult(ok: false, detail: '');
    } on PlatformException catch (e) {
      return RootPermissionResult(ok: false, detail: e.message ?? e.code);
    }
  }

  @override
  Future<NotificationPermissionResult> requestNotificationPermission() async {
    try {
      final raw = await _methods.invokeMethod<Map<Object?, Object?>>(
        'requestNotificationPermission',
      );
      if (raw == null) {
        return const NotificationPermissionResult(
          granted: false,
          permanentlyDenied: false,
        );
      }
      return NotificationPermissionResult.fromJson(<String, dynamic>{
        for (final entry in raw.entries) entry.key.toString(): entry.value,
      });
    } on MissingPluginException {
      return const NotificationPermissionResult(
        granted: false,
        permanentlyDenied: false,
      );
    } on PlatformException {
      return const NotificationPermissionResult(
        granted: false,
        permanentlyDenied: false,
      );
    }
  }

  @override
  Future<bool> openNotificationSettings() =>
      _invokeBool('openNotificationSettings');

  @override
  Future<bool> startWirelessAdbPairing() =>
      _invokeBool('startWirelessAdbPairing');

  @override
  Future<bool> openWirelessDebuggingSettings() =>
      _invokeBool('openWirelessDebuggingSettings');

  @override
  Future<bool> openKeqdroid() => _invokeBool('openKeqdroid');

  @override
  Future<bool> requestIgnoreBatteryOptimizations() =>
      _invokeBool('requestIgnoreBatteryOptimizations');

  @override
  Future<bool> openOemAutostart() => _invokeBool('openOemAutostart');

  @override
  Future<bool> clearLogs() => _invokeBool('clearLogs');

  @override
  Future<void> setUiVisible(bool visible) async {
    try {
      await _methods.invokeMethod<void>('setUiVisible', visible);
    } on MissingPluginException {
      // No-op outside Android.
    } on PlatformException {
      // Ignore visibility sync errors.
    }
  }

  @override
  Future<int?> getSystemThemeSeed() async {
    try {
      return await _methods.invokeMethod<int>('getSystemThemeSeed');
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return null;
    }
  }

  @override
  Future<void> syncWindowSurface(int argb) async {
    try {
      await _methods.invokeMethod<void>('syncWindowSurface', argb);
    } on MissingPluginException {
      // No-op outside Android.
    } on PlatformException {
      // Ignore surface sync errors.
    }
  }

  Future<bool> _invokeBool(String method, [Object? arguments]) async {
    try {
      final result = await _methods.invokeMethod<bool>(method, arguments);
      return result ?? false;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }
}
