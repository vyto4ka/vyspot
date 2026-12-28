import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';

import '../l10n/app_localizations.dart';
import '../models/vyspot_models.dart';
import '../providers/vyspot_providers.dart';
import '../utils/formatters.dart';
import '../widgets/notification_permission_dialog.dart';

class DashboardTab extends ConsumerStatefulWidget {
  const DashboardTab({super.key, required this.bottomClearance});

  final double bottomClearance;

  @override
  ConsumerState<DashboardTab> createState() => _DashboardTabState();
}

class _DashboardTabState extends ConsumerState<DashboardTab>
    with TickerProviderStateMixin {
  static const LiquidLevels _waveLevels = LiquidLevels(
    idle: 0.14,
    busy: 0.34,
    quiet: 0.40,
    loud: 0.78,
  );

  static const List<FontFeature> _tabular = <FontFeature>[
    FontFeature.tabularFigures(),
  ];

  late final PacedClock _waveClock = PacedClock();
  late final ShapeMorphCycle _morphCycle = ShapeMorphCycle(vsync: this);
  ValueListenable<TickerModeData>? _tickerMode;
  Timer? _waveSettleTimer;
  String _lastPhase = 'idle';
  bool _requestingRoot = false;

  @override
  void initState() {
    super.initState();
    _morphCycle.asleep = true;
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final notifier = TickerMode.getValuesNotifier(context);
    if (notifier != _tickerMode) {
      _tickerMode?.removeListener(_syncTickers);
      _tickerMode = notifier..addListener(_syncTickers);
    }
    _syncTickers();
  }

  @override
  void activate() {
    super.activate();
    _syncTickers();
  }

  @override
  void dispose() {
    _waveSettleTimer?.cancel();
    _tickerMode?.removeListener(_syncTickers);
    _waveClock.dispose();
    _morphCycle.dispose();
    super.dispose();
  }

  bool _isAnimatedPhase(String phase) =>
      phase == 'starting' ||
      phase == 'running' ||
      phase == 'reconnecting' ||
      phase == 'stopping';

  LiquidPhase _liquidPhaseFor(String phase) => switch (phase) {
    'running' => LiquidPhase.active,
    'starting' || 'reconnecting' || 'stopping' => LiquidPhase.busy,
    _ => LiquidPhase.idle,
  };

  void _syncAnimationState({
    required String phase,
    required bool isForeground,
  }) {
    final visible = isForeground && onScreen(_tickerMode);
    final shouldAnimate = visible && _isAnimatedPhase(phase);

    _waveClock.muted = !visible;

    if (!visible) {
      _waveSettleTimer?.cancel();
      _morphCycle.asleep = true;
      return;
    }

    if (shouldAnimate) {
      _waveSettleTimer?.cancel();
      _waveClock.repeat();
      if (_morphCycle.isSettling) {
        _morphCycle.resume();
      }
      _morphCycle.asleep = false;
    } else {
      if (_isAnimatedPhase(_lastPhase) && !_morphCycle.isSettling) {
        _morphCycle.settle(
          onDone: () {
            if (!mounted) return;
            _morphCycle.resume();
            _morphCycle.asleep = true;
          },
        );
        _waveSettleTimer?.cancel();
        _waveSettleTimer = Timer(const Duration(seconds: 2), () {
          if (mounted && !_isAnimatedPhase(_lastPhase)) {
            _waveClock.stop();
          }
        });
      } else if (!_morphCycle.isSettling) {
        _morphCycle.asleep = true;
      }
    }
    _lastPhase = phase;
  }

  void _syncTickers() {
    if (!mounted) return;
    final snapshot = ref.read(appSnapshotProvider);
    final isForeground = ref.read(uiForegroundProvider);
    _syncAnimationState(
      phase: snapshot.session.phase,
      isForeground: isForeground,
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

  Future<void> _handleToggleSession() async {
    final snapshot = ref.read(appSnapshotProvider);
    final notifier = ref.read(appSnapshotProvider.notifier);
    if (snapshot.session.isActive || snapshot.session.phase == 'starting') {
      await notifier.stopSession();
      return;
    }
    if (!snapshot.doctor.notificationsGranted) {
      final l10n = AppLocalizations.of(context);
      await showNotificationPermissionDialog(
        context: context,
        ref: ref,
        contextReason: l10n.notifDialogReasonSession,
      );
      if (!mounted) return;
    }
    await notifier.startSession();
  }

  Future<void> _handleConnectRoot() async {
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

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final snapshot = ref.watch(appSnapshotProvider);
    final isForeground = ref.watch(uiForegroundProvider);
    final notifier = ref.read(appSnapshotProvider.notifier);
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final isRu = Localizations.localeOf(context).languageCode == 'ru';

    final session = snapshot.session;
    final upstream = snapshot.upstream;
    final privilege = snapshot.privilege;
    final doctor = snapshot.doctor;
    final settings = snapshot.settings;

    _syncAnimationState(phase: session.phase, isForeground: isForeground);

    final showNotificationsBanner = !doctor.notificationsGranted;
    final showSplitWarning =
        upstream.splitExcludedWarning ||
        session.errorCode == 'ERR_KEQDROID_SPLIT_EXCLUDED';
    final showPrivilegeSetup =
        privilege.activeSource == 'none' &&
        settings.upstreamMode != 'fallback_only';
    final showSessionError =
        session.errorMessage.isNotEmpty &&
        session.errorCode != 'ERR_KEQDROID_SPLIT_EXCLUDED';

    return ExpressivePage(
      title: l10n.navDashboard,
      largeTitle: false,
      padding: EdgeInsets.fromLTRB(
        ExpressiveSpacing.large,
        ExpressiveSpacing.small,
        ExpressiveSpacing.large,
        widget.bottomClearance,
      ),
      children: <Widget>[
        if (showNotificationsBanner) ...<Widget>[
          ExpressiveNotice(
            color: AppTheme.orange(context),
            outlined: true,
            icon: Icons.notifications_off_outlined,
            text: l10n.noticeNotificationsDisabled,
            action: _CompactNoticeButton(
              label: l10n.actionAllowNotifications,
              onPressed: () => unawaited(
                showNotificationPermissionDialog(context: context, ref: ref),
              ),
            ),
          ),
          const SizedBox(height: ExpressiveSpacing.medium),
        ],
        if (showSplitWarning) ...<Widget>[
          ExpressiveNotice(
            color: AppTheme.orange(context),
            outlined: true,
            icon: Icons.warning_amber_rounded,
            text: l10n.noticeSplitExcluded,
            action: _CompactNoticeButton(
              label: l10n.actionOpenKeqdroid,
              onPressed: notifier.openKeqdroid,
            ),
          ),
          const SizedBox(height: ExpressiveSpacing.medium),
        ],
        if (showPrivilegeSetup) ...<Widget>[
          _PrivilegeQuickCard(
            privilege: privilege,
            settings: settings,
            l10n: l10n,
            requestingRoot: _requestingRoot,
            onConnectShizuku: notifier.requestShizukuPermission,
            onConnectRoot: () => unawaited(_handleConnectRoot()),
            onPairAdb: () => unawaited(_handlePairWirelessAdb()),
            onOpenWirelessDebug: notifier.openWirelessDebuggingSettings,
            onSwitchFallback: () => notifier.updateSettings(
              settings.copyWith(upstreamMode: 'fallback_only'),
            ),
          ),
          const SizedBox(height: ExpressiveSpacing.medium),
        ],
        if (showSessionError) ...<Widget>[
          ExpressiveNotice(
            color: scheme.error,
            outlined: true,
            icon: Icons.error_outline_rounded,
            text: session.errorCode.isNotEmpty
                ? '${session.errorCode}: ${session.errorMessage}'
                : session.errorMessage,
            action: _CompactNoticeButton(
              label: l10n.actionCopy,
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
            ),
          ),
          const SizedBox(height: ExpressiveSpacing.medium),
        ],
        _SessionHeroCard(
          session: session,
          isForeground: isForeground,
          waveClock: _waveClock,
          morphCycle: _morphCycle,
          liquidPhase: _liquidPhaseFor(session.phase),
          levels: _waveLevels,
          l10n: l10n,
          onToggle: () => unawaited(_handleToggleSession()),
        ),
        const SizedBox(height: ExpressiveSpacing.medium),
        StatStrip(
          fill: true,
          metrics: <StatMetric>[
            StatMetric(
              icon: Icons.south_rounded,
              label: l10n.metricDownload,
              value: VyspotFormatters.formatSpeed(session.rxBps, russian: isRu),
              template: isRu ? '999.9 МБ/с' : '999.9 MB/s',
            ),
            StatMetric(
              icon: Icons.north_rounded,
              label: l10n.metricUpload,
              value: VyspotFormatters.formatSpeed(session.txBps, russian: isRu),
              template: isRu ? '999.9 МБ/с' : '999.9 MB/s',
            ),
            StatMetric(
              icon: Icons.devices_rounded,
              label: l10n.metricClients,
              value: '${snapshot.clients.length}',
              template: '99',
            ),
            StatMetric(
              icon: Icons.schedule_rounded,
              label: l10n.metricUptime,
              value: VyspotFormatters.formatUptime(session.uptimeSec),
              template: '00:00:00',
            ),
          ],
        ),
        ExpressiveSectionHeader(
          l10n.sectionChannels,
          icon: Icons.wifi_tethering_rounded,
        ),
        ExpressiveCard(
          padding: const EdgeInsets.all(ExpressiveSpacing.medium),
          corner: ExpressiveShape.large,
          child: Row(
            children: <Widget>[
              Expanded(
                child: ExpressiveToggleButton(
                  selected: settings.channels.contains('wifi'),
                  label: l10n.channelWifi,
                  onPressed: () => notifier.toggleChannel('wifi'),
                ),
              ),
              const SizedBox(width: ExpressiveSpacing.small),
              Expanded(
                child: ExpressiveToggleButton(
                  selected: settings.channels.contains('usb'),
                  label: l10n.channelUsb,
                  onPressed: () => notifier.toggleChannel('usb'),
                ),
              ),
              const SizedBox(width: ExpressiveSpacing.small),
              Expanded(
                child: ExpressiveToggleButton(
                  selected: settings.channels.contains('ethernet'),
                  label: l10n.channelEthernet,
                  onPressed: () => notifier.toggleChannel('ethernet'),
                ),
              ),
            ],
          ),
        ),
        ExpressiveSectionHeader(
          l10n.sectionUpstream,
          icon: Icons.route_rounded,
        ),
        _UpstreamStatusCard(
          session: session,
          upstream: upstream,
          privilege: privilege,
          settings: settings,
          l10n: l10n,
          tabular: _tabular,
          onOpenKeqdroid: notifier.openKeqdroid,
        ),
      ],
    );
  }
}

class _CompactNoticeButton extends StatelessWidget {
  const _CompactNoticeButton({required this.label, required this.onPressed});

  final String label;
  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) {
    final textStyle = Theme.of(context).textTheme.labelMedium;
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 136),
      child: FilledButton.tonal(
        onPressed: onPressed,
        style: FilledButton.styleFrom(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          minimumSize: const Size(44, 34),
          textStyle: textStyle,
          visualDensity: VisualDensity.compact,
        ),
        child: Text(label, maxLines: 1, overflow: TextOverflow.ellipsis),
      ),
    );
  }
}

class _PrivilegeQuickCard extends StatelessWidget {
  const _PrivilegeQuickCard({
    required this.privilege,
    required this.settings,
    required this.l10n,
    required this.requestingRoot,
    required this.onConnectShizuku,
    required this.onConnectRoot,
    required this.onPairAdb,
    required this.onOpenWirelessDebug,
    required this.onSwitchFallback,
  });

  final PrivilegeState privilege;
  final VyspotSettings settings;
  final AppLocalizations l10n;
  final bool requestingRoot;
  final VoidCallback onConnectShizuku;
  final VoidCallback onConnectRoot;
  final VoidCallback onPairAdb;
  final VoidCallback onOpenWirelessDebug;
  final VoidCallback onSwitchFallback;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final showRootButton =
        (settings.privilegeMode == 'root' || privilege.rootAvailable) &&
        !(privilege.helperAlive && privilege.helperUid == 0);
    final rootPrimary =
        showRootButton &&
        (settings.privilegeMode == 'root' || !privilege.shizukuRunning);

    return ExpressiveCard(
      padding: const EdgeInsets.all(ExpressiveSpacing.large),
      corner: ExpressiveShape.largeIncreased,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: <Widget>[
          Row(
            children: <Widget>[
              Icon(
                Icons.admin_panel_settings_outlined,
                size: ExpressiveIconSize.medium,
                color: scheme.primary,
              ),
              const SizedBox(width: ExpressiveSpacing.small),
              Expanded(
                child: Text(
                  l10n.privilegeSetupTitle,
                  style: theme.textTheme.titleSmall?.copyWith(
                    color: scheme.onSurface,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: ExpressiveSpacing.small),
          ExpressiveNotice(
            color: scheme.primary,
            icon: privilege.pairingInProgress
                ? Icons.pin_outlined
                : Icons.info_outline_rounded,
            text: privilege.pairingInProgress
                ? l10n.privilegeSetupPairing
                : l10n.privilegeSetupBody,
          ),
          if (privilege.rootDetail.isNotEmpty) ...<Widget>[
            const SizedBox(height: ExpressiveSpacing.small),
            ExpressiveNotice(
              color: privilege.rootGranted
                  ? AppTheme.green(context)
                  : AppTheme.orange(context),
              outlined: !privilege.rootGranted,
              icon: privilege.rootGranted
                  ? Icons.check_circle_outline_rounded
                  : Icons.warning_amber_rounded,
              text: privilege.rootDetail,
            ),
          ],
          const SizedBox(height: ExpressiveSpacing.medium),
          Wrap(
            spacing: ExpressiveSpacing.small,
            runSpacing: ExpressiveSpacing.small,
            children: <Widget>[
              if (showRootButton)
                _QuickSetupChipButton(
                  icon: Icons.admin_panel_settings_rounded,
                  label: requestingRoot
                      ? l10n.rootRequestingLabel
                      : l10n.actionConnectRoot,
                  primary: rootPrimary,
                  loading: requestingRoot,
                  onPressed: requestingRoot ? null : onConnectRoot,
                ),
              if (privilege.shizukuRunning)
                _QuickSetupChipButton(
                  icon: Icons.bolt_rounded,
                  label: l10n.actionConnectShizuku,
                  primary: !rootPrimary,
                  onPressed: onConnectShizuku,
                ),
              _QuickSetupChipButton(
                icon: Icons.wifi_protected_setup_rounded,
                label: l10n.actionPairWirelessAdb,
                primary: !privilege.shizukuRunning && !rootPrimary,
                onPressed: onPairAdb,
              ),
              _QuickSetupChipButton(
                icon: Icons.developer_mode_rounded,
                label: l10n.actionOpenWirelessDebugging,
                onPressed: onOpenWirelessDebug,
              ),
              _QuickSetupChipButton(
                icon: Icons.lan_outlined,
                label: l10n.actionSwitchFallback,
                onPressed: onSwitchFallback,
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _QuickSetupChipButton extends StatelessWidget {
  const _QuickSetupChipButton({
    required this.icon,
    required this.label,
    required this.onPressed,
    this.primary = false,
    this.loading = false,
  });

  final IconData icon;
  final String label;
  final VoidCallback? onPressed;
  final bool primary;
  final bool loading;

  @override
  Widget build(BuildContext context) {
    final child = Row(
      mainAxisSize: MainAxisSize.min,
      children: <Widget>[
        if (loading)
          const SizedBox.square(
            dimension: ExpressiveIconSize.inline,
            child: CircularProgressIndicator(strokeWidth: 2),
          )
        else
          Icon(icon, size: ExpressiveIconSize.inline),
        const SizedBox(width: ExpressiveSpacing.small),
        Flexible(
          child: Text(label, maxLines: 2, overflow: TextOverflow.ellipsis),
        ),
      ],
    );

    if (primary) {
      return FilledButton.tonal(
        onPressed: onPressed,
        style: FilledButton.styleFrom(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
          minimumSize: const Size(44, 38),
          visualDensity: VisualDensity.compact,
        ),
        child: child,
      );
    }

    return OutlinedButton(
      onPressed: onPressed,
      style: OutlinedButton.styleFrom(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        minimumSize: const Size(44, 38),
        visualDensity: VisualDensity.compact,
      ),
      child: child,
    );
  }
}

class _SessionHeroCard extends StatelessWidget {
  const _SessionHeroCard({
    required this.session,
    required this.isForeground,
    required this.waveClock,
    required this.morphCycle,
    required this.liquidPhase,
    required this.levels,
    required this.l10n,
    required this.onToggle,
  });

  final SessionState session;
  final bool isForeground;
  final PacedClock waveClock;
  final ShapeMorphCycle morphCycle;
  final LiquidPhase liquidPhase;
  final LiquidLevels levels;
  final AppLocalizations l10n;
  final VoidCallback onToggle;

  String _phaseLabel() => switch (session.phase) {
    'starting' => l10n.phaseStarting,
    'running' => l10n.phaseRunning,
    'reconnecting' => l10n.phaseReconnecting,
    'stopping' => l10n.phaseStopping,
    'error' => l10n.phaseError,
    _ => l10n.phaseIdle,
  };

  String _subtitleLabel() {
    if (session.ifaceName.isNotEmpty) {
      return l10n.statusActiveInterface(session.ifaceName);
    }
    if (session.fallbackEndpoint.isNotEmpty) {
      return l10n.statusLocalProxyActive(session.fallbackEndpoint);
    }
    return l10n.statusReadyTtl;
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final activeOrStarting = session.isActive || session.phase == 'starting';
    final waveColor = session.phase == 'error' ? scheme.error : scheme.primary;
    final buttonBg = activeOrStarting
        ? scheme.primary
        : scheme.secondaryContainer;
    final buttonFg = activeOrStarting
        ? scheme.onPrimary
        : scheme.onSecondaryContainer;
    final buttonActionLabel = activeOrStarting
        ? l10n.actionStop
        : l10n.actionStart;

    return ExpressiveCard(
      padding: EdgeInsets.zero,
      corner: ExpressiveShape.extraLarge,
      child: Stack(
        alignment: Alignment.center,
        children: <Widget>[
          Positioned.fill(
            child: TickerMode(
              enabled: isForeground,
              child: LiquidWave(
                clock: waveClock,
                phase: liquidPhase,
                levels: levels,
                load: LiquidWaveSim.loadFor(session.rxBps + session.txBps),
                color: waveColor,
                shapePresets: panelLiquidShapes,
                shapeColor: waveColor,
                lowZoneFree: !session.isActive,
                shapesTop: 18,
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(
              horizontal: ExpressiveSpacing.largeIncreased,
              vertical: ExpressiveSpacing.extraLarge,
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: <Widget>[
                Semantics(
                  button: true,
                  toggled: activeOrStarting,
                  label: buttonActionLabel,
                  child: TvFocusHighlight(
                    radius: BorderRadius.circular(ExpressiveShape.full),
                    child: SizedBox.square(
                      dimension: 88,
                      child: Stack(
                        alignment: Alignment.center,
                        children: <Widget>[
                          Positioned.fill(
                            child: TickerMode(
                              enabled: isForeground,
                              child: RepaintBoundary(
                                child: CustomPaint(
                                  painter: MorphPainter.cycle(
                                    cycle: morphCycle,
                                    scale: 0.92,
                                    color: buttonBg,
                                  ),
                                ),
                              ),
                            ),
                          ),
                          Material(
                            type: MaterialType.transparency,
                            shape: const CircleBorder(),
                            clipBehavior: Clip.antiAlias,
                            child: InkWell(
                              customBorder: const CircleBorder(),
                              onTap: session.phase == 'stopping'
                                  ? null
                                  : onToggle,
                              child: SizedBox.expand(
                                child: Center(
                                  child: Icon(
                                    activeOrStarting
                                        ? Icons.stop_rounded
                                        : Icons.power_settings_new_rounded,
                                    size: 34,
                                    color: buttonFg,
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: ExpressiveSpacing.large),
                Text(
                  _phaseLabel(),
                  textAlign: TextAlign.center,
                  style: theme.textTheme.titleLarge?.copyWith(
                    color: scheme.onSurface,
                    fontWeight: FontWeight.w500,
                  ),
                ),
                const SizedBox(height: ExpressiveSpacing.extraSmall),
                Text(
                  _subtitleLabel(),
                  textAlign: TextAlign.center,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: scheme.onSurfaceVariant,
                    fontFeatures: const <FontFeature>[
                      FontFeature.tabularFigures(),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _UpstreamStatusCard extends StatelessWidget {
  const _UpstreamStatusCard({
    required this.session,
    required this.upstream,
    required this.privilege,
    required this.settings,
    required this.l10n,
    required this.tabular,
    required this.onOpenKeqdroid,
  });

  final SessionState session;
  final UpstreamState upstream;
  final PrivilegeState privilege;
  final VyspotSettings settings;
  final AppLocalizations l10n;
  final List<FontFeature> tabular;
  final VoidCallback onOpenKeqdroid;

  String _headline() {
    switch (settings.upstreamMode) {
      case 'socks5':
        final ep = '${settings.socks5Host}:${settings.socks5Port}';
        return upstream.socks5Reachable
            ? l10n.upstreamKeqdroidSocks(ep)
            : l10n.upstreamSocksOffline(ep);
      case 'fallback_only':
        return l10n.upstreamFallbackSummary(settings.fallbackPort);
      case 'vpn':
      default:
        if (!upstream.vpnActive) {
          return l10n.upstreamNoVpn;
        }
        final isKeq =
            upstream.isKeqdroidTun ||
            upstream.vpnOwnerPackage == 'com.keqdroid.keqdroid';
        if (isKeq) {
          return l10n.upstreamKeqdroidTun(upstream.vpnMtu, upstream.vpnDns);
        }
        return l10n.upstreamSystemVpn(upstream.vpnMtu, upstream.vpnDns);
    }
  }

  String _privilegeLabel() => switch (privilege.activeSource) {
    'helper' => l10n.privHelper,
    'shizuku' => l10n.privShizuku,
    'adb' => l10n.privAdb,
    'root' => l10n.privRoot,
    _ => l10n.privNone,
  };

  Color _edgeColor(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    if (upstream.splitExcludedWarning) {
      return AppTheme.orange(context);
    }
    final ready = switch (settings.upstreamMode) {
      'vpn' => upstream.vpnActive,
      'socks5' => upstream.socks5Reachable,
      'fallback_only' => true,
      _ => false,
    };
    return ready ? AppTheme.green(context) : scheme.outline;
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final dualStack = session.isActive
        ? session.ipv6Active
        : (upstream.vpnHasIpv6 && settings.allowIpv6);
    final stackText = dualStack ? l10n.stackDual : l10n.stackIpv4Only;

    return AccentEdgeCard(
      edgeColor: _edgeColor(context),
      padding: const EdgeInsets.all(ExpressiveSpacing.large),
      borderRadius: ExpressiveShape.large,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: <Widget>[
          Text(
            _headline(),
            style: theme.textTheme.titleMedium?.copyWith(
              color: scheme.onSurface,
              fontFeatures: tabular,
            ),
          ),
          const SizedBox(height: ExpressiveSpacing.extraSmall),
          Text(
            '$stackText · ${_privilegeLabel()}',
            style: theme.textTheme.bodySmall?.copyWith(
              color: scheme.onSurfaceVariant,
              fontFeatures: tabular,
            ),
          ),
          if (upstream.keqdroidInstalled) ...<Widget>[
            const SizedBox(height: ExpressiveSpacing.medium),
            Align(
              alignment: AlignmentDirectional.centerStart,
              child: FilledButton.tonal(
                onPressed: onOpenKeqdroid,
                style: FilledButton.styleFrom(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 14,
                    vertical: 8,
                  ),
                  minimumSize: const Size(44, 36),
                  visualDensity: VisualDensity.compact,
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: <Widget>[
                    const Icon(
                      Icons.open_in_new_rounded,
                      size: ExpressiveIconSize.inline,
                    ),
                    const SizedBox(width: ExpressiveSpacing.small),
                    Flexible(
                      child: Text(
                        l10n.actionOpenKeqdroid,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}
