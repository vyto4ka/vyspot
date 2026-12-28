import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:kequi/kequi.dart';

import '../l10n/app_localizations.dart';
import '../models/vyspot_models.dart';
import '../providers/vyspot_providers.dart';
import '../utils/formatters.dart';

class ClientsTab extends ConsumerWidget {
  const ClientsTab({super.key, required this.bottomClearance});

  final double bottomClearance;

  static const List<FontFeature> _tabular = <FontFeature>[
    FontFeature.tabularFigures(),
  ];

  Future<void> _copyText(
    BuildContext context,
    String text,
    AppLocalizations l10n,
  ) async {
    final snack = AppSnack.of(context);
    await Clipboard.setData(ClipboardData(text: text));
    snack.showSnackBar(
      SnackBar(content: Text(l10n.copiedToClipboard)),
      replace: true,
    );
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    final snapshot = ref.watch(appSnapshotProvider);
    final notifier = ref.read(appSnapshotProvider.notifier);
    final isRu = Localizations.localeOf(context).languageCode == 'ru';
    final session = snapshot.session;
    final clients = snapshot.clients;
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    final pacUrl = session.fallbackEndpoint.isNotEmpty
        ? 'http://${session.fallbackEndpoint}/proxy.pac'
        : '';

    return ExpressivePage(
      title: l10n.navClients,
      largeTitle: false,
      padding: EdgeInsets.fromLTRB(
        ExpressiveSpacing.large,
        ExpressiveSpacing.small,
        ExpressiveSpacing.large,
        bottomClearance,
      ),
      children: <Widget>[
        if (session.fallbackEndpoint.isNotEmpty) ...<Widget>[
          _FallbackEndpointCard(
            endpoint: session.fallbackEndpoint,
            pacUrl: pacUrl,
            l10n: l10n,
            tabular: _tabular,
            onCopyEndpoint: () =>
                _copyText(context, session.fallbackEndpoint, l10n),
            onCopyPac: () => _copyText(context, pacUrl, l10n),
          ),
          const SizedBox(height: ExpressiveSpacing.medium),
        ],
        ExpressiveSectionHeader(
          l10n.bridgeSummaryTitle,
          icon: Icons.hub_rounded,
        ),
        ExpressiveCard(
          padding: const EdgeInsets.symmetric(
            horizontal: ExpressiveSpacing.large,
            vertical: ExpressiveSpacing.medium,
          ),
          corner: ExpressiveShape.largeIncreased,
          child: Column(
            children: <Widget>[
              _BridgeRow(
                label: l10n.bridgeInterface,
                value: session.ifaceName.isNotEmpty
                    ? session.ifaceName
                    : l10n.bridgeInterfaceNone,
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeMtu,
                value: '${session.mtu}',
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeIpFamily,
                value: session.ipv6Active ? l10n.stackDual : l10n.stackIpv4Only,
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeDns,
                value: session.dnsTarget,
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeTtl,
                value: 'TTL ${l10n.bridgeTtlValue}',
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeActiveFlows,
                value: l10n.bridgeFlowsValue(
                  session.activeTcp,
                  session.activeUdp,
                ),
                tabular: _tabular,
              ),
              _BridgeRow(
                label: l10n.bridgeTrafficTotal,
                value: '',
                valueWidget: _TrafficSummaryValue(
                  rxText: VyspotFormatters.formatBytes(
                    session.rxBytes,
                    russian: isRu,
                  ),
                  txText: VyspotFormatters.formatBytes(
                    session.txBytes,
                    russian: isRu,
                  ),
                  tabular: _tabular,
                ),
                tabular: _tabular,
                isLast: true,
              ),
            ],
          ),
        ),
        ExpressiveSectionHeader(
          '${l10n.clientsSectionTitle} (${clients.length})',
          icon: Icons.devices_rounded,
          trailing: IconButton(
            tooltip: l10n.actionRefresh,
            style: TvFocus.iconButtonStyle(
              context,
              color: scheme.onSurfaceVariant,
            ),
            icon: const Icon(
              Icons.refresh_rounded,
              size: ExpressiveIconSize.medium,
            ),
            onPressed: notifier.refreshSnapshot,
          ),
        ),
        if (clients.isEmpty)
          ExpressiveCard(
            padding: const EdgeInsets.symmetric(
              horizontal: ExpressiveSpacing.largeIncreased,
              vertical: ExpressiveSpacing.extraLarge,
            ),
            corner: ExpressiveShape.largeIncreased,
            child: Column(
              children: <Widget>[
                Icon(
                  Icons.router_outlined,
                  size: 32,
                  color: scheme.onSurfaceVariant,
                ),
                const SizedBox(height: ExpressiveSpacing.medium),
                Text(
                  l10n.clientsEmptyTitle,
                  textAlign: TextAlign.center,
                  style: theme.textTheme.titleMedium?.copyWith(
                    color: scheme.onSurface,
                  ),
                ),
                const SizedBox(height: ExpressiveSpacing.extraSmall),
                Text(
                  l10n.clientsEmptyBody,
                  textAlign: TextAlign.center,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                    height: 1.35,
                  ),
                ),
              ],
            ),
          )
        else
          ExpressiveGroup(
            children: <Widget>[
              for (final client in clients)
                _ClientTile(
                  client: client,
                  tabular: _tabular,
                  onLongPress: () => _copyText(context, client.ip, l10n),
                ),
            ],
          ),
      ],
    );
  }
}

class _FallbackEndpointCard extends StatelessWidget {
  const _FallbackEndpointCard({
    required this.endpoint,
    required this.pacUrl,
    required this.l10n,
    required this.tabular,
    required this.onCopyEndpoint,
    required this.onCopyPac,
  });

  final String endpoint;
  final String pacUrl;
  final AppLocalizations l10n;
  final List<FontFeature> tabular;
  final VoidCallback onCopyEndpoint;
  final VoidCallback onCopyPac;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    return AccentEdgeCard(
      edgeColor: scheme.primary,
      padding: const EdgeInsets.all(ExpressiveSpacing.large),
      borderRadius: ExpressiveShape.large,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: <Widget>[
          Text(
            l10n.fallbackCardTitle,
            style: theme.textTheme.labelLarge?.copyWith(color: scheme.primary),
          ),
          const SizedBox(height: ExpressiveSpacing.small),
          Row(
            children: <Widget>[
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: <Widget>[
                    Text(
                      l10n.fallbackEndpointLabel,
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      endpoint,
                      style: theme.textTheme.titleLarge?.copyWith(
                        color: scheme.onSurface,
                        fontWeight: FontWeight.w500,
                        fontFeatures: tabular,
                      ),
                    ),
                  ],
                ),
              ),
              IconButton(
                tooltip: l10n.actionCopy,
                style: TvFocus.iconButtonStyle(context, color: scheme.primary),
                onPressed: onCopyEndpoint,
                icon: const Icon(
                  Icons.copy_rounded,
                  size: ExpressiveIconSize.medium,
                ),
              ),
            ],
          ),
          const Divider(height: ExpressiveSpacing.large),
          Row(
            children: <Widget>[
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: <Widget>[
                    Text(
                      l10n.fallbackPacLabel,
                      style: theme.textTheme.bodySmall?.copyWith(
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      pacUrl,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        color: scheme.onSurface,
                        fontFeatures: tabular,
                      ),
                    ),
                  ],
                ),
              ),
              IconButton(
                tooltip: l10n.actionCopy,
                style: TvFocus.iconButtonStyle(context, color: scheme.primary),
                onPressed: onCopyPac,
                icon: const Icon(
                  Icons.copy_rounded,
                  size: ExpressiveIconSize.medium,
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _BridgeRow extends StatelessWidget {
  const _BridgeRow({
    required this.label,
    required this.value,
    required this.tabular,
    this.valueWidget,
    this.isLast = false,
  });

  final String label;
  final String value;
  final Widget? valueWidget;
  final List<FontFeature> tabular;
  final bool isLast;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: <Widget>[
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 8),
          child: Row(
            children: <Widget>[
              Expanded(
                flex: 5,
                child: Text(
                  label,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ),
              const SizedBox(width: ExpressiveSpacing.small),
              Expanded(
                flex: 6,
                child:
                    valueWidget ??
                    Text(
                      value,
                      textAlign: TextAlign.end,
                      style: theme.textTheme.bodyMedium?.copyWith(
                        color: scheme.onSurface,
                        fontWeight: FontWeight.w500,
                        fontFeatures: tabular,
                      ),
                    ),
              ),
            ],
          ),
        ),
        if (!isLast)
          Divider(
            height: 1,
            color: scheme.outlineVariant.withValues(alpha: 0.4),
          ),
      ],
    );
  }
}

class _TrafficSummaryValue extends StatelessWidget {
  const _TrafficSummaryValue({
    required this.rxText,
    required this.txText,
    required this.tabular,
  });

  final String rxText;
  final String txText;
  final List<FontFeature> tabular;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final style = theme.textTheme.bodyMedium?.copyWith(
      color: scheme.onSurface,
      fontWeight: FontWeight.w500,
      fontFeatures: tabular,
    );

    return Wrap(
      alignment: WrapAlignment.end,
      crossAxisAlignment: WrapCrossAlignment.center,
      spacing: 4,
      runSpacing: 2,
      children: <Widget>[
        Icon(Icons.arrow_downward_rounded, size: 14, color: scheme.primary),
        Text(rxText, style: style),
        Text('·', style: style?.copyWith(color: scheme.onSurfaceVariant)),
        Icon(Icons.arrow_upward_rounded, size: 14, color: scheme.secondary),
        Text(txText, style: style),
      ],
    );
  }
}

class _ClientTile extends StatelessWidget {
  const _ClientTile({
    required this.client,
    required this.tabular,
    required this.onLongPress,
  });

  final ClientEntry client;
  final List<FontFeature> tabular;
  final VoidCallback onLongPress;

  IconData _iconForMedium(String medium) => switch (medium) {
    'Wi-Fi' => Icons.wifi_rounded,
    'USB' => Icons.usb_rounded,
    'Ethernet' => Icons.settings_ethernet_rounded,
    _ => Icons.devices_other_rounded,
  };

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final medium = VyspotFormatters.classifyClientMedium(client.iface);
    final ifaceText = VyspotFormatters.formatClientInterface(client.iface);
    final normalizedState = client.state.trim().toUpperCase();
    final reachable = normalizedState == 'REACHABLE';
    final badgeColor = reachable
        ? AppTheme.green(context)
        : scheme.onSurfaceVariant;

    return ExpressiveGroupTile(
      onLongPress: onLongPress,
      child: Row(
        children: <Widget>[
          ExpressiveIconBadge(
            icon: _iconForMedium(medium),
            accent: reachable
                ? ExpressiveAccent.primary
                : ExpressiveAccent.secondary,
          ),
          const SizedBox(width: ExpressiveSpacing.medium),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: <Widget>[
                Text(
                  client.ip,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.titleMedium?.copyWith(
                    color: scheme.onSurface,
                    fontFeatures: tabular,
                  ),
                ),
                const SizedBox(height: 2),
                Text(
                  '${client.mac} · $ifaceText',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: scheme.onSurfaceVariant,
                    fontFeatures: tabular,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(width: ExpressiveSpacing.small),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
            decoration: BoxDecoration(
              color: badgeColor.withValues(alpha: 0.14),
              borderRadius: ExpressiveShape.radius(ExpressiveShape.small),
            ),
            child: Text(
              normalizedState.isEmpty ? 'STALE' : normalizedState,
              style: theme.textTheme.labelSmall?.copyWith(
                color: badgeColor,
                fontFeatures: tabular,
              ),
            ),
          ),
        ],
      ),
    );
  }
}
