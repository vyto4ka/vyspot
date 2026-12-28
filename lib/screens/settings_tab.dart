import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';

import '../app/vyspot_theme.dart';
import '../l10n/app_localizations.dart';
import '../models/vyspot_models.dart';
import '../providers/vyspot_providers.dart';
import '../utils/formatters.dart';
import '../widgets/notification_permission_dialog.dart';

class SettingsTab extends ConsumerStatefulWidget {
  const SettingsTab({super.key, required this.bottomClearance});

  final double bottomClearance;

  @override
  ConsumerState<SettingsTab> createState() => _SettingsTabState();
}

class _SettingsTabState extends ConsumerState<SettingsTab> {
  static const List<int> _graceWindows = <int>[0, 1500, 3000, 5000, 10000];
  static const List<FontFeature> _tabular = <FontFeature>[
    FontFeature.tabularFigures(),
  ];

  bool _socks5Expanded = false;
  bool _requestingRoot = false;

  void _openLogsSheet(BuildContext context) {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      builder: (_) => const _DiagnosticsLogSheet(),
    );
  }

  Future<void> _handlePairWirelessAdb() async {
    final l10n = AppLocalizations.of(context);
    final granted = await ensureNotificationPermission(
      context: context,
      ref: ref,
      contextReason: l10n.notifDialogReasonAdb,
    );
    if (!mounted || !granted) return;
    await ref.read(appSnapshotProvider.notifier).startWirelessAdbPairing();
  }

  Future<void> _handleRequestRoot() async {
    if (_requestingRoot) return;
    setState(() => _requestingRoot = true);
    final snack = AppSnack.of(context);
    final l10n = AppLocalizations.of(context);
    final result = await ref
        .read(appSnapshotProvider.notifier)
        .requestRootPermission();
    if (!mounted) return;
    setState(() => _requestingRoot = false);
    final message = result.ok
        ? (result.detail.isNotEmpty
              ? l10n.rootGrantedToast(result.detail)
              : l10n.rootGrantedShort)
        : (result.detail.isNotEmpty
              ? l10n.rootDeniedToast(result.detail)
              : l10n.rootDeniedShort);
    snack.showSnackBar(SnackBar(content: Text(message)), replace: true);
  }

  String _rootTileSubtitle(PrivilegeState privilege, AppLocalizations l10n) {
    if (_requestingRoot) {
      return l10n.rootRequestingLabel;
    }
    if (privilege.rootDetail.isNotEmpty) {
      return privilege.rootDetail;
    }
    if (privilege.rootGranted) {
      return l10n.rootStatusGranted;
    }
    if (privilege.rootAvailable) {
      return l10n.rootStatusAvailable;
    }
    return l10n.requestRootTileSubtitle;
  }

  String _themeLabel(String id, AppLocalizations l10n) => switch (id) {
    'ocean' => l10n.themeOcean,
    'emerald' => l10n.themeEmerald,
    'amber' => l10n.themeAmber,
    'graphite' => l10n.themeGraphite,
    _ => l10n.themeDynamic,
  };

  String _probeSubtitle(PrivilegeState privilege, AppLocalizations l10n) {
    if (privilege.probeDetail.isEmpty) {
      return l10n.probeNotRunSubtitle;
    }
    return privilege.probeSupported
        ? l10n.probeSupportedSubtitle(privilege.probeDetail)
        : l10n.probeUnsupportedSubtitle(privilege.probeDetail);
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final snapshot = ref.watch(appSnapshotProvider);
    final notifier = ref.read(appSnapshotProvider.notifier);
    final settings = snapshot.settings;
    final upstream = snapshot.upstream;
    final privilege = snapshot.privilege;
    final doctor = snapshot.doctor;
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    final showSocks5Fields =
        settings.upstreamMode == 'socks5' || _socks5Expanded;
    final isManualMtu = settings.mtuMode != 'auto';
    final clampedMtu = settings.customMtu.clamp(1280, 1500);

    return ExpressivePage(
      title: l10n.navSettings,
      largeTitle: false,
      padding: EdgeInsets.fromLTRB(
        ExpressiveSpacing.large,
        ExpressiveSpacing.small,
        ExpressiveSpacing.large,
        widget.bottomClearance,
      ),
      children: <Widget>[
        // 1. Upstream and protection
        ExpressiveSectionHeader(
          l10n.settingsUpstreamSection,
          icon: Icons.shield_outlined,
        ),
        ExpressiveGroup(
          children: <Widget>[
            ExpressiveActionTile(
              icon: Icons.vpn_lock_rounded,
              title: l10n.upstreamModeVpn,
              selected: settings.upstreamMode == 'vpn',
              onTap: () => notifier.updateSettings(
                settings.copyWith(upstreamMode: 'vpn'),
              ),
            ),
            ExpressiveActionTile(
              icon: Icons.hub_outlined,
              title: l10n.upstreamModeSocks5,
              subtitle: '${settings.socks5Host}:${settings.socks5Port}',
              selected: settings.upstreamMode == 'socks5',
              onTap: () => notifier.updateSettings(
                settings.copyWith(upstreamMode: 'socks5'),
              ),
            ),
            ExpressiveActionTile(
              icon: Icons.lan_outlined,
              title: l10n.upstreamModeFallback,
              subtitle: '0.0.0.0:${settings.fallbackPort}',
              selected: settings.upstreamMode == 'fallback_only',
              onTap: () => notifier.updateSettings(
                settings.copyWith(upstreamMode: 'fallback_only'),
              ),
            ),
            if (settings.upstreamMode != 'socks5')
              ExpressiveActionTile(
                icon: Icons.tune_rounded,
                title: l10n.socks5ConfigTitle,
                subtitle: settings.socks5User.isEmpty
                    ? '${settings.socks5Host}:${settings.socks5Port} · ${l10n.socks5AuthNone}'
                    : '${settings.socks5Host}:${settings.socks5Port} · '
                          '${l10n.socks5AuthConfigured(settings.socks5User)}',
                onTap: () => setState(() => _socks5Expanded = !_socks5Expanded),
              ),
            if (showSocks5Fields)
              ExpressiveGroupTile(
                child: _Socks5FieldsEditor(
                  settings: settings,
                  l10n: l10n,
                  onChanged: notifier.updateSettings,
                ),
              ),
            ExpressiveSwitchTile(
              icon: Icons.gpp_good_outlined,
              title: l10n.killSwitchTitle,
              subtitle: l10n.killSwitchSubtitle,
              value: settings.killSwitch,
              onChanged: (value) =>
                  notifier.updateSettings(settings.copyWith(killSwitch: value)),
            ),
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.graceWindowTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  Wrap(
                    spacing: ExpressiveSpacing.small,
                    runSpacing: ExpressiveSpacing.small,
                    children: <Widget>[
                      for (final ms in _graceWindows)
                        ExpressiveToggleButton(
                          selected: settings.graceWindowMs == ms,
                          label: l10n.graceWindowMsValue(ms),
                          onPressed: () => notifier.updateSettings(
                            settings.copyWith(graceWindowMs: ms),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.mtuModeTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  ExpressiveConnectedButtons<String>(
                    selected: isManualMtu ? 'custom' : 'auto',
                    segments: <ExpressiveSegment<String>>[
                      ExpressiveSegment<String>(
                        value: 'auto',
                        label: l10n.mtuModeAuto,
                      ),
                      ExpressiveSegment<String>(
                        value: 'custom',
                        label: l10n.mtuModeManual,
                      ),
                    ],
                    onChanged: (mode) => notifier.updateSettings(
                      settings.copyWith(mtuMode: mode),
                    ),
                  ),
                  if (isManualMtu) ...<Widget>[
                    const SizedBox(height: ExpressiveSpacing.medium),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: <Widget>[
                        Flexible(
                          child: Text(
                            l10n.customMtuTitle(clampedMtu),
                            style: theme.textTheme.bodyMedium?.copyWith(
                              color: scheme.onSurfaceVariant,
                              fontFeatures: _tabular,
                            ),
                          ),
                        ),
                        Text(
                          '1280–1500',
                          style: theme.textTheme.labelSmall?.copyWith(
                            color: scheme.onSurfaceVariant,
                            fontFeatures: _tabular,
                          ),
                        ),
                      ],
                    ),
                    TvFocus.slider(
                      Slider(
                        min: 1280,
                        max: 1500,
                        divisions: 220,
                        value: clampedMtu.toDouble(),
                        label: '$clampedMtu',
                        onChanged: (v) => notifier.updateSettings(
                          settings.copyWith(customMtu: v.round()),
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
            ExpressiveSwitchTile(
              icon: Icons.language_rounded,
              title: l10n.allowIpv6Title,
              subtitle: l10n.allowIpv6Subtitle,
              value: settings.allowIpv6,
              onChanged: (value) =>
                  notifier.updateSettings(settings.copyWith(allowIpv6: value)),
            ),
            ExpressiveGroupTile(
              child: _InlineNumberSetting(
                icon: Icons.settings_input_component_rounded,
                title: l10n.fallbackPortTitle,
                value: settings.fallbackPort,
                min: 1024,
                max: 65535,
                onSubmitted: (port) => notifier.updateSettings(
                  settings.copyWith(fallbackPort: port),
                ),
              ),
            ),
          ],
        ),

        // 2. DNS and UDP NAT
        ExpressiveSectionHeader(
          l10n.settingsDnsNatSection,
          icon: Icons.dns_outlined,
        ),
        ExpressiveGroup(
          children: <Widget>[
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.customDnsTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    l10n.customDnsAutoSubtitle(upstream.vpnDns),
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: scheme.onSurfaceVariant,
                      fontFeatures: _tabular,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  _SyncedTextField(
                    value: settings.customDns,
                    hintText: l10n.customDnsHint,
                    keyboardType: TextInputType.url,
                    onCommitted: (dns) => notifier.updateSettings(
                      settings.copyWith(customDns: dns.trim()),
                    ),
                  ),
                ],
              ),
            ),
            ExpressiveSwitchTile(
              icon: Icons.lock_reset_rounded,
              title: l10n.blockDotTitle,
              subtitle: l10n.blockDotSubtitle,
              value: settings.blockDot853,
              onChanged: (value) => notifier.updateSettings(
                settings.copyWith(blockDot853: value),
              ),
            ),
            ExpressiveActionTile(
              icon: Icons.sports_esports_outlined,
              title: l10n.udpNatEim,
              subtitle: l10n.udpNatModeTitle,
              selected: settings.udpNatMode == 'eim',
              onTap: () =>
                  notifier.updateSettings(settings.copyWith(udpNatMode: 'eim')),
            ),
            ExpressiveActionTile(
              icon: Icons.filter_alt_outlined,
              title: l10n.udpNatPerDst,
              subtitle: l10n.udpNatModeTitle,
              selected: settings.udpNatMode == 'per_dst',
              onTap: () => notifier.updateSettings(
                settings.copyWith(udpNatMode: 'per_dst'),
              ),
            ),
          ],
        ),

        // 3. Privileges and built-in ADB
        ExpressiveSectionHeader(
          l10n.settingsPrivilegeSection,
          icon: Icons.terminal_rounded,
        ),
        ExpressiveGroup(
          children: <Widget>[
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.privilegeModeTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  ExpressiveConnectedButtons<String>(
                    selected: settings.privilegeMode,
                    segments: <ExpressiveSegment<String>>[
                      ExpressiveSegment<String>(
                        value: 'auto',
                        label: l10n.privilegeModeAuto,
                      ),
                      ExpressiveSegment<String>(
                        value: 'shizuku',
                        label: l10n.privilegeModeShizuku,
                      ),
                      ExpressiveSegment<String>(
                        value: 'adb',
                        label: l10n.privilegeModeAdb,
                      ),
                      ExpressiveSegment<String>(
                        value: 'root',
                        label: l10n.privilegeModeRoot,
                      ),
                    ],
                    onChanged: (mode) {
                      unawaited(
                        notifier.updateSettings(
                          settings.copyWith(privilegeMode: mode),
                        ),
                      );
                      if (mode == 'root' &&
                          !(privilege.helperAlive &&
                              privilege.helperUid == 0)) {
                        unawaited(_handleRequestRoot());
                      }
                    },
                  ),
                ],
              ),
            ),
            if (_requestingRoot)
              ExpressiveGroupTile(
                child: Row(
                  children: <Widget>[
                    const ExpressiveIconBadge(
                      icon: Icons.admin_panel_settings_rounded,
                      accent: ExpressiveAccent.primary,
                    ),
                    const SizedBox(width: ExpressiveSpacing.large),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: <Widget>[
                          Text(
                            l10n.requestRootTileTitle,
                            style: theme.textTheme.titleMedium?.copyWith(
                              color: scheme.onSurface,
                            ),
                          ),
                          Text(
                            l10n.rootRequestingLabel,
                            style: theme.textTheme.bodyMedium?.copyWith(
                              color: scheme.onSurfaceVariant,
                            ),
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(width: ExpressiveSpacing.small),
                    const SizedBox.square(
                      dimension: 20,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    ),
                  ],
                ),
              )
            else
              ExpressiveActionTile(
                icon: Icons.admin_panel_settings_rounded,
                title: l10n.requestRootTileTitle,
                subtitle: _rootTileSubtitle(privilege, l10n),
                selected: privilege.rootGranted,
                onTap: () => unawaited(_handleRequestRoot()),
              ),
            ExpressiveActionTile(
              icon: Icons.wifi_protected_setup_rounded,
              title: l10n.pairAdbTileTitle,
              subtitle: privilege.pairingInProgress
                  ? l10n.privilegeSetupPairing
                  : l10n.pairAdbTileSubtitle,
              onTap: () => unawaited(_handlePairWirelessAdb()),
            ),
            ExpressiveActionTile(
              icon: Icons.developer_mode_rounded,
              title: l10n.wirelessDebugTileTitle,
              subtitle: l10n.wirelessDebugTileSubtitle,
              onTap: notifier.openWirelessDebuggingSettings,
            ),
            ExpressiveActionTile(
              icon: Icons.fact_check_outlined,
              title: l10n.probeTileTitle,
              subtitle: _probeSubtitle(privilege, l10n),
              onTap: notifier.runProbe,
            ),
            ExpressiveGroupTile(
              child: _InlineNumberSetting(
                icon: Icons.electrical_services_rounded,
                title: l10n.adbTcpPortTitle,
                value: settings.adbTcpPort,
                min: 1024,
                max: 65535,
                onSubmitted: (port) => notifier.updateSettings(
                  settings.copyWith(adbTcpPort: port),
                ),
              ),
            ),
            ExpressiveSwitchTile(
              icon: Icons.flash_on_outlined,
              title: l10n.coldStartTitle,
              subtitle: l10n.coldStartSubtitle,
              value: settings.coldStartNoWifi,
              onChanged: (value) => notifier.updateSettings(
                settings.copyWith(coldStartNoWifi: value),
              ),
            ),
            ExpressiveSwitchTile(
              icon: Icons.visibility_off_outlined,
              title: l10n.stealthDevTitle,
              subtitle: l10n.stealthDevSubtitle,
              value: settings.stealthDevOptions,
              onChanged: (value) => notifier.updateSettings(
                settings.copyWith(stealthDevOptions: value),
              ),
            ),
          ],
        ),

        // 4. Service Doctor
        ExpressiveSectionHeader(
          l10n.settingsDoctorSection,
          icon: Icons.monitor_heart_outlined,
        ),
        ExpressiveGroup(
          children: <Widget>[
            _DoctorRowTile(
              icon: Icons.notifications_outlined,
              title: l10n.doctorNotifications,
              ok: doctor.notificationsGranted,
              statusText: doctor.notificationsGranted
                  ? l10n.doctorOk
                  : l10n.doctorNeedsAttention,
              fixLabel: l10n.actionAllowNotifications,
              onFix: doctor.notificationsGranted
                  ? null
                  : () => unawaited(
                      showNotificationPermissionDialog(
                        context: context,
                        ref: ref,
                      ),
                    ),
            ),
            _DoctorRowTile(
              icon: Icons.battery_charging_full_rounded,
              title: l10n.doctorVyspotBattery,
              ok: doctor.vyspotBatteryUnrestricted,
              statusText: doctor.vyspotBatteryUnrestricted
                  ? l10n.doctorOk
                  : l10n.doctorNeedsAttention,
              fixLabel: l10n.actionFix,
              onFix: doctor.vyspotBatteryUnrestricted
                  ? null
                  : notifier.requestIgnoreBatteryOptimizations,
            ),
            _DoctorRowTile(
              icon: Icons.battery_saver_rounded,
              title: l10n.doctorKeqdroidBattery,
              ok:
                  !upstream.keqdroidInstalled ||
                  doctor.keqdroidBatteryUnrestricted,
              statusText: !upstream.keqdroidInstalled
                  ? l10n.doctorKeqdroidMissing
                  : (doctor.keqdroidBatteryUnrestricted
                        ? l10n.doctorOk
                        : l10n.doctorNeedsAttention),
              fixLabel: l10n.actionFix,
              onFix:
                  upstream.keqdroidInstalled &&
                      !doctor.keqdroidBatteryUnrestricted
                  ? notifier.openKeqdroid
                  : null,
            ),
            _DoctorRowTile(
              icon: Icons.memory_rounded,
              title: l10n.doctorPhantomKiller,
              ok: doctor.phantomKillerDisabled,
              statusText: doctor.phantomKillerDisabled
                  ? l10n.doctorOk
                  : l10n.doctorNeedsAttention,
              fixLabel: l10n.actionFix,
              onFix: doctor.phantomKillerDisabled
                  ? null
                  : notifier.openWirelessDebuggingSettings,
            ),
            if (doctor.oemAutostartAvailable)
              _DoctorRowTile(
                icon: Icons.autorenew_rounded,
                title: doctor.oemManufacturer.isNotEmpty
                    ? '${l10n.doctorOemAutostart} (${doctor.oemManufacturer})'
                    : l10n.doctorOemAutostart,
                ok: false,
                statusText: l10n.doctorNeedsAttention,
                fixLabel: l10n.actionFix,
                onFix: notifier.openOemAutostart,
              ),
          ],
        ),

        // 5. Appearance and diagnostics
        ExpressiveSectionHeader(
          l10n.settingsAppearanceSection,
          icon: Icons.palette_outlined,
        ),
        ExpressiveGroup(
          children: <Widget>[
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.themePresetTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  Wrap(
                    spacing: ExpressiveSpacing.small,
                    runSpacing: ExpressiveSpacing.small,
                    children: <Widget>[
                      for (final preset in kThemePresets)
                        _ThemePresetChip(
                          label: _themeLabel(preset.id, l10n),
                          color: preset.seed ?? scheme.primary,
                          selected: settings.themePreset == preset.id,
                          onTap: () => notifier.updateSettings(
                            settings.copyWith(themePreset: preset.id),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
            ExpressiveSwitchTile(
              icon: Icons.contrast_rounded,
              title: l10n.amoledBlackTitle,
              subtitle: l10n.amoledBlackSubtitle,
              value: settings.amoledBlack,
              onChanged: (value) => notifier.updateSettings(
                settings.copyWith(amoledBlack: value),
              ),
            ),
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.fontFamilyTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  Wrap(
                    spacing: ExpressiveSpacing.small,
                    runSpacing: ExpressiveSpacing.small,
                    children: <Widget>[
                      for (final font in kSupportedFonts)
                        ExpressiveToggleButton(
                          selected: settings.fontFamily == font,
                          label: font == 'System' ? l10n.fontSystem : font,
                          onPressed: () => notifier.updateSettings(
                            settings.copyWith(fontFamily: font),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
            ExpressiveGroupTile(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: <Widget>[
                  Text(
                    l10n.languageTitle,
                    style: theme.textTheme.titleMedium?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                  const SizedBox(height: ExpressiveSpacing.medium),
                  ExpressiveConnectedButtons<String>(
                    selected: settings.localeCode,
                    segments: <ExpressiveSegment<String>>[
                      ExpressiveSegment<String>(
                        value: 'system',
                        label: l10n.languageSystem,
                      ),
                      ExpressiveSegment<String>(
                        value: 'ru',
                        label: l10n.languageRussian,
                      ),
                      ExpressiveSegment<String>(
                        value: 'en',
                        label: l10n.languageEnglish,
                      ),
                    ],
                    onChanged: (code) => notifier.updateSettings(
                      settings.copyWith(localeCode: code),
                    ),
                  ),
                ],
              ),
            ),
            ExpressiveActionTile(
              icon: Icons.article_outlined,
              title: l10n.diagnosticLogTitle,
              subtitle: l10n.diagnosticLogSubtitle(snapshot.logs.length),
              onTap: () => _openLogsSheet(context),
            ),
          ],
        ),
      ],
    );
  }
}

class _Socks5FieldsEditor extends StatelessWidget {
  const _Socks5FieldsEditor({
    required this.settings,
    required this.l10n,
    required this.onChanged,
  });

  final VyspotSettings settings;
  final AppLocalizations l10n;
  final ValueChanged<VyspotSettings> onChanged;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: <Widget>[
        _SyncedTextField(
          value: settings.socks5Host,
          labelText: l10n.socks5HostLabel,
          keyboardType: TextInputType.url,
          onCommitted: (v) {
            final clean = v.trim();
            if (clean.isNotEmpty) {
              onChanged(settings.copyWith(socks5Host: clean));
            }
          },
        ),
        const SizedBox(height: ExpressiveSpacing.medium),
        _SyncedTextField(
          value: '${settings.socks5Port}',
          labelText: l10n.socks5PortLabel,
          keyboardType: TextInputType.number,
          inputFormatters: <TextInputFormatter>[
            FilteringTextInputFormatter.digitsOnly,
          ],
          onCommitted: (v) {
            final parsed = int.tryParse(v.trim());
            if (parsed != null && parsed >= 1 && parsed <= 65535) {
              onChanged(settings.copyWith(socks5Port: parsed));
            }
          },
        ),
        const SizedBox(height: ExpressiveSpacing.medium),
        _SyncedTextField(
          value: settings.socks5User,
          labelText: l10n.socks5UserLabel,
          onCommitted: (v) =>
              onChanged(settings.copyWith(socks5User: v.trim())),
        ),
        const SizedBox(height: ExpressiveSpacing.medium),
        _SyncedTextField(
          value: settings.socks5Pass,
          labelText: l10n.socks5PassLabel,
          obscureText: true,
          onCommitted: (v) => onChanged(settings.copyWith(socks5Pass: v)),
        ),
      ],
    );
  }
}

class _InlineNumberSetting extends StatelessWidget {
  const _InlineNumberSetting({
    required this.icon,
    required this.title,
    required this.value,
    required this.min,
    required this.max,
    required this.onSubmitted,
  });

  final IconData icon;
  final String title;
  final int value;
  final int min;
  final int max;
  final ValueChanged<int> onSubmitted;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    return Row(
      children: <Widget>[
        ExpressiveIconBadge(icon: icon, accent: ExpressiveAccent.secondary),
        const SizedBox(width: ExpressiveSpacing.medium),
        Expanded(
          child: Text(
            title,
            style: theme.textTheme.titleMedium?.copyWith(
              color: scheme.onSurface,
            ),
          ),
        ),
        const SizedBox(width: ExpressiveSpacing.small),
        SizedBox(
          width: 96,
          child: _SyncedTextField(
            value: '$value',
            textAlign: TextAlign.end,
            keyboardType: TextInputType.number,
            inputFormatters: <TextInputFormatter>[
              FilteringTextInputFormatter.digitsOnly,
            ],
            onCommitted: (raw) {
              final parsed = int.tryParse(raw.trim());
              if (parsed != null && parsed >= min && parsed <= max) {
                onSubmitted(parsed);
              }
            },
          ),
        ),
      ],
    );
  }
}

class _SyncedTextField extends StatefulWidget {
  const _SyncedTextField({
    required this.value,
    required this.onCommitted,
    this.labelText,
    this.hintText,
    this.keyboardType,
    this.inputFormatters,
    this.obscureText = false,
    this.textAlign = TextAlign.start,
  });

  final String value;
  final ValueChanged<String> onCommitted;
  final String? labelText;
  final String? hintText;
  final TextInputType? keyboardType;
  final List<TextInputFormatter>? inputFormatters;
  final bool obscureText;
  final TextAlign textAlign;

  @override
  State<_SyncedTextField> createState() => _SyncedTextFieldState();
}

class _SyncedTextFieldState extends State<_SyncedTextField> {
  late final TextEditingController _controller = TextEditingController(
    text: widget.value,
  );
  late final FocusNode _focusNode = FocusNode()..addListener(_onFocusChange);

  @override
  void didUpdateWidget(covariant _SyncedTextField oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!_focusNode.hasFocus && _controller.text != widget.value) {
      _controller.text = widget.value;
    }
  }

  void _onFocusChange() {
    if (!_focusNode.hasFocus) {
      widget.onCommitted(_controller.text);
    }
  }

  @override
  void dispose() {
    _focusNode
      ..removeListener(_onFocusChange)
      ..dispose();
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return TvTextField(
      builder: (context, canRequestFocus) => TextField(
        controller: _controller,
        focusNode: _focusNode,
        canRequestFocus: canRequestFocus,
        keyboardType: widget.keyboardType,
        inputFormatters: widget.inputFormatters,
        obscureText: widget.obscureText,
        textAlign: widget.textAlign,
        style: Theme.of(context).textTheme.bodyMedium?.copyWith(
          fontFeatures: const <FontFeature>[FontFeature.tabularFigures()],
        ),
        decoration: InputDecoration(
          isDense: true,
          labelText: widget.labelText,
          hintText: widget.hintText,
          contentPadding: const EdgeInsets.symmetric(
            horizontal: 12,
            vertical: 12,
          ),
        ),
        onChanged: widget.onCommitted,
        onSubmitted: widget.onCommitted,
      ),
    );
  }
}

class _DoctorRowTile extends StatelessWidget {
  const _DoctorRowTile({
    required this.icon,
    required this.title,
    required this.ok,
    required this.statusText,
    required this.fixLabel,
    this.onFix,
  });

  final IconData icon;
  final String title;
  final bool ok;
  final String statusText;
  final String fixLabel;
  final VoidCallback? onFix;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final statusColor = ok ? AppTheme.green(context) : AppTheme.orange(context);

    return ExpressiveGroupTile(
      onTap: onFix,
      child: Row(
        children: <Widget>[
          ExpressiveIconBadge(
            icon: icon,
            background: statusColor.withValues(alpha: 0.14),
            foreground: statusColor,
          ),
          const SizedBox(width: ExpressiveSpacing.medium),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: <Widget>[
                Text(
                  title,
                  style: theme.textTheme.titleMedium?.copyWith(
                    color: scheme.onSurface,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  statusText,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: statusColor,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(width: ExpressiveSpacing.small),
          if (onFix != null)
            FilledButton.tonal(
              onPressed: onFix,
              style: FilledButton.styleFrom(
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 8,
                ),
                minimumSize: const Size(44, 34),
                visualDensity: VisualDensity.compact,
              ),
              child: Text(fixLabel),
            )
          else
            Icon(
              Icons.check_circle_outline_rounded,
              size: ExpressiveIconSize.medium,
              color: statusColor,
            ),
        ],
      ),
    );
  }
}

class _ThemePresetChip extends StatelessWidget {
  const _ThemePresetChip({
    required this.label,
    required this.color,
    required this.selected,
    required this.onTap,
  });

  final String label;
  final Color color;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final bg = selected
        ? scheme.secondaryContainer
        : scheme.surfaceContainerHighest;
    final fg = selected ? scheme.onSecondaryContainer : scheme.onSurfaceVariant;

    return Material(
      color: bg,
      shape: ExpressiveShape.border(
        selected ? ExpressiveShape.medium : ExpressiveShape.full,
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: <Widget>[
              Container(
                width: 12,
                height: 12,
                decoration: BoxDecoration(color: color, shape: BoxShape.circle),
              ),
              const SizedBox(width: ExpressiveSpacing.small),
              Flexible(
                child: Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.labelLarge?.copyWith(color: fg),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _DiagnosticsLogSheet extends ConsumerWidget {
  const _DiagnosticsLogSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    final snapshot = ref.watch(appSnapshotProvider);
    final notifier = ref.read(appSnapshotProvider.notifier);
    final logs = snapshot.logs;
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    return ConstrainedBox(
      constraints: BoxConstraints(
        maxHeight: MediaQuery.sizeOf(context).height * 0.78,
      ),
      child: Padding(
        padding: EdgeInsets.fromLTRB(
          ExpressiveSpacing.large,
          ExpressiveSpacing.large,
          ExpressiveSpacing.large,
          MediaQuery.viewPaddingOf(context).bottom + ExpressiveSpacing.large,
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: <Widget>[
            Row(
              children: <Widget>[
                Expanded(
                  child: Text(
                    l10n.diagnosticLogTitle,
                    style: theme.textTheme.titleLarge?.copyWith(
                      color: scheme.onSurface,
                    ),
                  ),
                ),
                IconButton(
                  tooltip: l10n.actionClose,
                  onPressed: () => Navigator.of(context).pop(),
                  icon: const Icon(Icons.close_rounded),
                ),
              ],
            ),
            const SizedBox(height: ExpressiveSpacing.medium),
            Flexible(
              child: Container(
                padding: const EdgeInsets.all(ExpressiveSpacing.medium),
                decoration: BoxDecoration(
                  color: scheme.surfaceContainerLowest,
                  borderRadius: ExpressiveShape.radius(ExpressiveShape.large),
                  border: Border.all(
                    color: scheme.outlineVariant.withValues(alpha: 0.5),
                  ),
                ),
                child: logs.isEmpty
                    ? Center(
                        child: Padding(
                          padding: const EdgeInsets.all(
                            ExpressiveSpacing.extraLarge,
                          ),
                          child: Text(
                            l10n.logsEmpty,
                            style: theme.textTheme.bodyMedium?.copyWith(
                              color: scheme.onSurfaceVariant,
                            ),
                          ),
                        ),
                      )
                    : ListView.separated(
                        shrinkWrap: true,
                        itemCount: logs.length,
                        separatorBuilder: (_, _) => const SizedBox(height: 4),
                        itemBuilder: (context, index) => Text(
                          logs[index],
                          style: theme.textTheme.bodySmall?.copyWith(
                            color: scheme.onSurface,
                            fontFeatures: const <FontFeature>[
                              FontFeature.tabularFigures(),
                            ],
                            height: 1.35,
                          ),
                        ),
                      ),
              ),
            ),
            const SizedBox(height: ExpressiveSpacing.medium),
            Wrap(
              spacing: ExpressiveSpacing.small,
              runSpacing: ExpressiveSpacing.small,
              alignment: WrapAlignment.end,
              children: <Widget>[
                OutlinedButton(
                  onPressed: logs.isEmpty ? null : notifier.clearLogs,
                  style: OutlinedButton.styleFrom(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 10,
                    ),
                    minimumSize: const Size(44, 40),
                  ),
                  child: Text(l10n.actionClear),
                ),
                FilledButton.tonal(
                  onPressed: () async {
                    final snack = AppSnack.of(context);
                    await Clipboard.setData(
                      ClipboardData(
                        text: VyspotFormatters.buildDiagnosticReport(snapshot),
                      ),
                    );
                    snack.showSnackBar(
                      SnackBar(content: Text(l10n.copiedToClipboard)),
                      replace: true,
                    );
                  },
                  style: FilledButton.styleFrom(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 10,
                    ),
                    minimumSize: const Size(44, 40),
                  ),
                  child: Text(l10n.actionCopy),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
