import 'dart:async';
import 'dart:convert';
import 'dart:ui' show Color;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../models/vyspot_models.dart';
import '../platform/vyspot_platform.dart';

const String kCachedSettingsKey = 'vyspot.settings.v1';

final sharedPreferencesProvider = Provider<SharedPreferences?>((ref) => null);

final vyspotPlatformProvider = Provider<VyspotPlatform>(
  (ref) => const MethodChannelVyspotPlatform(),
);

class UiForegroundNotifier extends Notifier<bool> {
  @override
  bool build() => true;

  void setForeground(bool visible) {
    if (state == visible) return;
    state = visible;
    unawaited(ref.read(vyspotPlatformProvider).setUiVisible(visible));
  }
}

final uiForegroundProvider = NotifierProvider<UiForegroundNotifier, bool>(
  UiForegroundNotifier.new,
);

class SelectedTabNotifier extends Notifier<int> {
  @override
  int build() => 0;

  void select(int index) {
    final clamped = index.clamp(0, 2);
    if (state != clamped) {
      state = clamped;
    }
  }
}

final selectedTabProvider = NotifierProvider<SelectedTabNotifier, int>(
  SelectedTabNotifier.new,
);

class SystemThemeSeedNotifier extends Notifier<Color?> {
  bool _disposed = false;

  @override
  Color? build() {
    _disposed = false;
    ref.onDispose(() => _disposed = true);
    unawaited(Future<void>.microtask(refresh));
    return null;
  }

  Future<void> refresh() async {
    final seed = await ref.read(vyspotPlatformProvider).getSystemThemeSeed();
    if (_disposed || seed == null) return;
    final next = Color(seed);
    if (state != next) {
      state = next;
    }
  }
}

final systemThemeSeedProvider =
    NotifierProvider<SystemThemeSeedNotifier, Color?>(
      SystemThemeSeedNotifier.new,
    );

class HasNativeSnapshotNotifier extends Notifier<bool> {
  @override
  bool build() => false;

  void markLoaded() {
    if (!state) {
      state = true;
    }
  }
}

final hasNativeSnapshotProvider =
    NotifierProvider<HasNativeSnapshotNotifier, bool>(
      HasNativeSnapshotNotifier.new,
    );

class NotificationDialogOpenNotifier extends Notifier<bool> {
  @override
  bool build() => false;

  void setOpen(bool open) {
    if (state != open) {
      state = open;
    }
  }
}

final notificationDialogOpenProvider =
    NotifierProvider<NotificationDialogOpenNotifier, bool>(
      NotificationDialogOpenNotifier.new,
    );

class AppSnapshotNotifier extends Notifier<AppSnapshot> {
  StreamSubscription<AppSnapshot>? _subscription;
  bool _disposed = false;
  bool _localSettingsPinned = false;
  int _revision = 0;

  @override
  AppSnapshot build() {
    _disposed = false;
    _localSettingsPinned = false;
    _revision = 0;

    final platform = ref.watch(vyspotPlatformProvider);
    final prefs = ref.watch(sharedPreferencesProvider);

    VyspotSettings? cachedSettings;
    final rawCached = prefs?.getString(kCachedSettingsKey);
    if (rawCached != null && rawCached.isNotEmpty) {
      try {
        final decoded = jsonDecode(rawCached);
        if (decoded is Map<String, dynamic>) {
          cachedSettings = VyspotSettings.fromJson(decoded);
        } else if (decoded is Map) {
          cachedSettings = VyspotSettings.fromJson(<String, dynamic>{
            for (final entry in decoded.entries)
              entry.key.toString(): entry.value,
          });
        }
      } on FormatException {
        cachedSettings = null;
      }
    }

    if (cachedSettings != null) {
      _localSettingsPinned = true;
    }

    _subscription = platform.snapshots.listen(
      _onNativeSnapshot,
      onError: (Object _) {},
    );

    ref.onDispose(() {
      _disposed = true;
      unawaited(_subscription?.cancel());
      _subscription = null;
    });

    unawaited(
      Future<void>.microtask(() => _bootstrap(platform, cachedSettings)),
    );

    return cachedSettings != null
        ? AppSnapshot(settings: cachedSettings)
        : const AppSnapshot();
  }

  Future<void> _bootstrap(
    VyspotPlatform platform,
    VyspotSettings? cachedSettings,
  ) async {
    if (cachedSettings != null) {
      final saved = await platform.saveSettings(cachedSettings.toJson());
      if (_disposed) return;
      if (saved) {
        _localSettingsPinned = false;
      }
    }
    final initial = await platform.getInitialSnapshot();
    if (_disposed) return;
    _revision++;
    final effectiveSettings = _localSettingsPinned
        ? state.settings
        : initial.settings;
    state = initial.copyWith(settings: effectiveSettings);
    ref.read(hasNativeSnapshotProvider.notifier).markLoaded();
    _persistSettings(effectiveSettings);
  }

  void _onNativeSnapshot(AppSnapshot incoming) {
    if (_disposed) return;
    _revision++;
    final effectiveSettings = _localSettingsPinned
        ? state.settings
        : incoming.settings;
    state = incoming.copyWith(settings: effectiveSettings);
    ref.read(hasNativeSnapshotProvider.notifier).markLoaded();
    if (!_localSettingsPinned) {
      _persistSettings(incoming.settings);
    }
  }

  void _persistSettings(VyspotSettings settings) {
    final prefs = ref.read(sharedPreferencesProvider);
    if (prefs == null) return;
    unawaited(
      prefs.setString(kCachedSettingsKey, jsonEncode(settings.toJson())),
    );
  }

  Future<void> updateSettings(VyspotSettings next) async {
    if (next == state.settings) return;
    _localSettingsPinned = true;
    state = state.copyWith(settings: next);
    _persistSettings(next);
    final accepted = await ref
        .read(vyspotPlatformProvider)
        .saveSettings(next.toJson());
    if (_disposed) return;
    if (accepted && state.settings == next) {
      _localSettingsPinned = false;
    }
  }

  Future<void> toggleChannel(String channel) async {
    final current = List<String>.of(state.settings.channels);
    if (current.contains(channel)) {
      if (current.length <= 1) return;
      current.remove(channel);
    } else {
      current.add(channel);
    }
    await updateSettings(state.settings.copyWith(channels: current));
  }

  Future<void> toggleSession() async {
    if (state.session.isActive || state.session.phase == 'starting') {
      await stopSession();
    } else {
      await startSession();
    }
  }

  Future<void> startSession() async {
    if (state.session.isBusy) return;
    final revBefore = _revision;
    state = state.copyWith(
      session: state.session.copyWith(
        phase: 'starting',
        errorCode: '',
        errorMessage: '',
      ),
    );
    final result = await ref
        .read(vyspotPlatformProvider)
        .startSession(state.settings.toJson());
    if (_disposed) return;
    final ok = result['ok'] == true;
    if (!ok) {
      state = state.copyWith(
        session: state.session.copyWith(
          phase: 'error',
          errorCode: (result['errorCode'] ?? '').toString(),
          errorMessage: (result['message'] ?? 'Start failed').toString(),
        ),
      );
    } else if (_revision == revBefore) {
      final refreshed = await ref
          .read(vyspotPlatformProvider)
          .getInitialSnapshot();
      if (_disposed || _revision != revBefore) return;
      state = refreshed.copyWith(
        settings: _localSettingsPinned ? state.settings : refreshed.settings,
      );
    }
  }

  Future<void> stopSession() async {
    final revBefore = _revision;
    state = state.copyWith(session: state.session.copyWith(phase: 'stopping'));
    final ok = await ref.read(vyspotPlatformProvider).stopSession();
    if (_disposed) return;
    if (ok && _revision == revBefore) {
      state = state.copyWith(
        session: state.session.copyWith(phase: 'idle', rxBps: 0, txBps: 0),
      );
    }
  }

  Future<void> refreshSnapshot() async {
    final incoming = await ref
        .read(vyspotPlatformProvider)
        .getInitialSnapshot();
    if (_disposed) return;
    _revision++;
    state = incoming.copyWith(
      settings: _localSettingsPinned ? state.settings : incoming.settings,
    );
    ref.read(hasNativeSnapshotProvider.notifier).markLoaded();
  }

  Future<void> runProbe() async {
    final incoming = await ref.read(vyspotPlatformProvider).runProbe();
    if (_disposed) return;
    _revision++;
    state = incoming.copyWith(
      settings: _localSettingsPinned ? state.settings : incoming.settings,
    );
  }

  Future<bool> requestShizukuPermission() async {
    final granted = await ref
        .read(vyspotPlatformProvider)
        .requestShizukuPermission();
    if (!_disposed && granted) {
      await refreshSnapshot();
    }
    return granted;
  }

  Future<RootPermissionResult> requestRootPermission() async {
    final revBefore = _revision;
    final result = await ref
        .read(vyspotPlatformProvider)
        .requestRootPermission();
    if (_disposed) return result;
    if (result.ok) {
      state = state.copyWith(
        privilege: state.privilege.copyWith(
          rootAvailable: true,
          rootGranted: true,
          rootDetail: result.detail,
        ),
      );
      if (_revision == revBefore) {
        await refreshSnapshot();
      }
    } else {
      state = state.copyWith(
        privilege: state.privilege.copyWith(
          rootGranted: false,
          rootDetail: result.detail,
        ),
      );
    }
    return result;
  }

  Future<NotificationPermissionResult> requestNotificationPermission() async {
    final result = await ref
        .read(vyspotPlatformProvider)
        .requestNotificationPermission();
    if (!_disposed) {
      state = state.copyWith(
        doctor: state.doctor.copyWith(notificationsGranted: result.granted),
      );
    }
    return result;
  }

  Future<bool> openNotificationSettings() =>
      ref.read(vyspotPlatformProvider).openNotificationSettings();

  Future<bool> startWirelessAdbPairing() async {
    final started = await ref
        .read(vyspotPlatformProvider)
        .startWirelessAdbPairing();
    if (!_disposed && started) {
      state = state.copyWith(
        privilege: state.privilege.copyWith(pairingInProgress: true),
      );
    }
    return started;
  }

  Future<bool> openWirelessDebuggingSettings() =>
      ref.read(vyspotPlatformProvider).openWirelessDebuggingSettings();

  Future<bool> openKeqdroid() =>
      ref.read(vyspotPlatformProvider).openKeqdroid();

  Future<bool> requestIgnoreBatteryOptimizations() async {
    final ok = await ref
        .read(vyspotPlatformProvider)
        .requestIgnoreBatteryOptimizations();
    if (!_disposed && ok) {
      await refreshSnapshot();
    }
    return ok;
  }

  Future<bool> openOemAutostart() =>
      ref.read(vyspotPlatformProvider).openOemAutostart();

  Future<bool> clearLogs() async {
    state = state.copyWith(logs: const <String>[]);
    return ref.read(vyspotPlatformProvider).clearLogs();
  }
}

final appSnapshotProvider = NotifierProvider<AppSnapshotNotifier, AppSnapshot>(
  AppSnapshotNotifier.new,
);
