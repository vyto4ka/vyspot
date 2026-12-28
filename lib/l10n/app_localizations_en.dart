// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for English (`en`).
class AppLocalizationsEn extends AppLocalizations {
  AppLocalizationsEn([String locale = 'en']) : super(locale);

  @override
  String get appTitle => 'vyspot';

  @override
  String get navDashboard => 'Hotspot';

  @override
  String get navClients => 'Clients';

  @override
  String get navSettings => 'Settings';

  @override
  String get noticeSplitExcluded =>
      'vyspot is excluded from keqdroid split tunneling (outside-vpn rule). Add vyspot to routed apps or switch upstream to SOCKS5';

  @override
  String get actionOpenKeqdroid => 'Open keqdroid';

  @override
  String get privilegeSetupTitle => 'UID 2000 access required';

  @override
  String get privilegeSetupBody =>
      'Connect Shizuku or pair Wireless ADB once to enable transparent rootless routing';

  @override
  String get privilegeSetupPairing =>
      'Waiting for 6-digit pairing PIN in notification';

  @override
  String get actionConnectShizuku => 'Connect Shizuku';

  @override
  String get actionPairWirelessAdb =>
      'Pair Wireless ADB (6-digit PIN in shade)';

  @override
  String get actionOpenWirelessDebugging => 'Open wireless debugging';

  @override
  String get actionSwitchFallback => 'Local Proxy Fallback';

  @override
  String get phaseIdle => 'Stopped';

  @override
  String get phaseStarting => 'Starting network bridge';

  @override
  String get phaseRunning => 'Hotspot active';

  @override
  String get phaseReconnecting => 'Reconnecting upstream';

  @override
  String get phaseStopping => 'Stopping';

  @override
  String get phaseError => 'Session error';

  @override
  String get actionStart => 'Start hotspot';

  @override
  String get actionStop => 'Stop hotspot';

  @override
  String get statusReadyTtl => 'Ready · TTL 64';

  @override
  String statusActiveInterface(String iface) {
    return '$iface · TTL 64';
  }

  @override
  String statusLocalProxyActive(String endpoint) {
    return 'Local proxy · $endpoint';
  }

  @override
  String get metricDownload => 'Download';

  @override
  String get metricUpload => 'Upload';

  @override
  String get metricClients => 'Clients';

  @override
  String get metricUptime => 'Uptime';

  @override
  String get sectionChannels => 'Tethering channels';

  @override
  String get channelWifi => 'Wi-Fi';

  @override
  String get channelUsb => 'USB';

  @override
  String get channelEthernet => 'Ethernet';

  @override
  String get sectionUpstream => 'Upstream';

  @override
  String upstreamKeqdroidTun(int mtu, String dns) {
    return 'keqdroid · TUN · MTU $mtu · $dns';
  }

  @override
  String upstreamSystemVpn(int mtu, String dns) {
    return 'System VPN · MTU $mtu · $dns';
  }

  @override
  String get upstreamNoVpn => 'System VPN inactive';

  @override
  String upstreamKeqdroidSocks(String endpoint) {
    return 'keqdroid · SOCKS5 $endpoint';
  }

  @override
  String upstreamSocksOffline(String endpoint) {
    return 'SOCKS5 $endpoint · standby';
  }

  @override
  String upstreamFallbackSummary(int port) {
    return 'Local Proxy Fallback · port $port';
  }

  @override
  String get stackDual => 'IPv4 + IPv6 Dual-Stack';

  @override
  String get stackIpv4Only => 'IPv4 only';

  @override
  String get privNone => 'UID 2000 inactive';

  @override
  String get privHelper => 'UID 2000 · Helper';

  @override
  String get privShizuku => 'UID 2000 · Shizuku';

  @override
  String get privAdb => 'UID 2000 · Wireless ADB';

  @override
  String get privRoot => 'UID 0 · Native Root';

  @override
  String get bridgeSummaryTitle => 'Network bridge parameters';

  @override
  String get bridgeInterface => 'Interface';

  @override
  String get bridgeInterfaceNone => 'Inactive';

  @override
  String get bridgeMtu => 'MTU';

  @override
  String get bridgeIpFamily => 'IP family';

  @override
  String get bridgeDns => 'DNS';

  @override
  String get bridgeTtl => 'TTL normalization';

  @override
  String get bridgeTtlValue => '64';

  @override
  String get bridgeActiveFlows => 'Active flows';

  @override
  String bridgeFlowsValue(int tcp, int udp) {
    return 'TCP $tcp · UDP $udp';
  }

  @override
  String get bridgeTrafficTotal => 'Session traffic';

  @override
  String get fallbackCardTitle => 'Local proxy server';

  @override
  String get fallbackEndpointLabel => 'Proxy address (SOCKS5 / HTTP)';

  @override
  String get fallbackPacLabel => 'PAC auto-config URL';

  @override
  String get actionCopy => 'Copy';

  @override
  String get copiedToClipboard => 'Copied to clipboard';

  @override
  String get clientsSectionTitle => 'Connected clients (ARP / NDP)';

  @override
  String get actionRefresh => 'Refresh';

  @override
  String get clientsEmptyTitle => 'No connected devices';

  @override
  String get clientsEmptyBody =>
      'Connect a client device via Wi-Fi hotspot, USB cable, or Ethernet';

  @override
  String get settingsUpstreamSection => 'Upstream and protection';

  @override
  String get upstreamModeTitle => 'Upstream mode';

  @override
  String get upstreamModeVpn => 'System VPN / keqdroid TUN';

  @override
  String get upstreamModeSocks5 => 'keqdroid SOCKS5 proxy';

  @override
  String get upstreamModeFallback => 'Local proxy without ADB';

  @override
  String get socks5ConfigTitle => 'SOCKS5 proxy parameters';

  @override
  String get socks5HostLabel => 'SOCKS5 host';

  @override
  String get socks5PortLabel => 'SOCKS5 port';

  @override
  String get socks5UserLabel => 'Username';

  @override
  String get socks5PassLabel => 'Password';

  @override
  String get socks5AuthNone => 'No authentication';

  @override
  String socks5AuthConfigured(String user) {
    return 'User: $user';
  }

  @override
  String get killSwitchTitle => 'Kill Switch';

  @override
  String get killSwitchSubtitle =>
      'Close EgressGate immediately when VPN drops';

  @override
  String get graceWindowTitle => 'Reconnect grace window';

  @override
  String graceWindowMsValue(int ms) {
    return '$ms ms';
  }

  @override
  String get mtuModeTitle => 'MTU mode';

  @override
  String get mtuModeAuto => 'Auto from VPN';

  @override
  String get mtuModeManual => 'Manual';

  @override
  String customMtuTitle(int mtu) {
    return 'MTU value ($mtu)';
  }

  @override
  String get allowIpv6Title => 'Allow IPv6 when present in VPN';

  @override
  String get allowIpv6Subtitle =>
      'Enable Dual-Stack on testtun only when ::/0 route exists';

  @override
  String get fallbackPortTitle => 'Local Proxy Fallback port';

  @override
  String get settingsDnsNatSection => 'DNS and UDP NAT';

  @override
  String get customDnsTitle => 'Custom DNS';

  @override
  String customDnsAutoSubtitle(String dns) {
    return 'Auto from VPN ($dns)';
  }

  @override
  String get customDnsHint => 'Empty — auto 172.19.0.2 from VPN';

  @override
  String get blockDotTitle => 'Block client DoT (:853)';

  @override
  String get blockDotSubtitle =>
      'Preserves keqdroid FakeIP and domain routing rules';

  @override
  String get udpNatModeTitle => 'UDP NAT mode';

  @override
  String get udpNatEim => 'Endpoint-Independent (games and calls)';

  @override
  String get udpNatPerDst => 'Per-Destination (strict IP rules)';

  @override
  String get settingsPrivilegeSection => 'Privileges and built-in ADB';

  @override
  String get privilegeModeTitle => 'Privilege source';

  @override
  String get privilegeModeAuto => 'Auto';

  @override
  String get privilegeModeShizuku => 'Shizuku';

  @override
  String get privilegeModeAdb => 'ADB';

  @override
  String get privilegeModeRoot => 'Root';

  @override
  String get pairAdbTileTitle =>
      'Pair Wireless ADB (enter PIN in notification)';

  @override
  String get pairAdbTileSubtitle =>
      'NSD discovery and 6-digit code entry in notification shade';

  @override
  String get wirelessDebugTileTitle => 'Wireless debugging settings';

  @override
  String get wirelessDebugTileSubtitle =>
      'Open system screen to view pairing code';

  @override
  String get probeTileTitle => 'Check compatibility (ProbeRunner)';

  @override
  String get probeNotRunSubtitle =>
      'Verify TestNetworkManager and setPreferTestNetworks availability';

  @override
  String probeSupportedSubtitle(String detail) {
    return 'Supported · $detail';
  }

  @override
  String probeUnsupportedSubtitle(String detail) {
    return 'Unconfirmed · $detail';
  }

  @override
  String get adbTcpPortTitle => 'ADB TCP port';

  @override
  String get coldStartTitle => 'Cold start without Wi-Fi (Android 11–16)';

  @override
  String get coldStartSubtitle =>
      'Temporary LocalOnlyHotspot to start helper after reboot';

  @override
  String get stealthDevTitle =>
      'Stealth developer options hiding for banking apps';

  @override
  String get stealthDevSubtitle =>
      'Clear debugging flags right after helper startup';

  @override
  String get settingsDoctorSection => 'Service Doctor';

  @override
  String get doctorVyspotBattery => 'vyspot unrestricted battery';

  @override
  String get doctorKeqdroidBattery => 'keqdroid battery';

  @override
  String get doctorPhantomKiller => 'Phantom Process Killer';

  @override
  String get doctorOemAutostart => 'OEM autostart';

  @override
  String get doctorOk => 'Configured';

  @override
  String get doctorNeedsAttention => 'Needs setup';

  @override
  String get doctorKeqdroidMissing => 'keqdroid not installed';

  @override
  String get actionFix => 'Fix';

  @override
  String get settingsAppearanceSection => 'Appearance and diagnostics';

  @override
  String get themePresetTitle => 'Theme preset';

  @override
  String get themeDynamic => 'System Material You';

  @override
  String get themeOcean => 'Ocean';

  @override
  String get themeEmerald => 'Emerald';

  @override
  String get themeAmber => 'Amber';

  @override
  String get themeGraphite => 'Graphite';

  @override
  String get amoledBlackTitle => 'AMOLED Pure Black';

  @override
  String get amoledBlackSubtitle =>
      'Pure #000000 dark background for OLED displays';

  @override
  String get fontFamilyTitle => 'Font';

  @override
  String get fontSystem => 'System';

  @override
  String get languageTitle => 'Interface language';

  @override
  String get languageSystem => 'System';

  @override
  String get languageRussian => 'Русский';

  @override
  String get languageEnglish => 'English';

  @override
  String get diagnosticLogTitle => 'Diagnostic log';

  @override
  String diagnosticLogSubtitle(int count) {
    return 'Buffered entries: $count';
  }

  @override
  String get logsEmpty => 'Diagnostic log is empty';

  @override
  String get actionClear => 'Clear';

  @override
  String get actionSave => 'Save';

  @override
  String get actionCancel => 'Cancel';

  @override
  String get actionClose => 'Close';

  @override
  String get notifDialogTitle => 'Allow notifications';

  @override
  String get notifDialogBody =>
      'Notifications are required for reliable background operation and quick hotspot controls.';

  @override
  String get notifDialogBulletAdb =>
      'Enter the 6-digit Wireless ADB pairing PIN directly in the notification shade';

  @override
  String get notifDialogBulletService =>
      'Persistent active hotspot status and quick stop button';

  @override
  String get notifDialogReasonAdb =>
      'Wireless ADB pairing requires notification permission to display the 6-digit PIN input in the notification shade.';

  @override
  String get notifDialogReasonSession =>
      'Allow notifications to show the active hotspot status and keep the background service protected.';

  @override
  String get notifDialogDismissedHint =>
      'Notifications are still disabled — PIN entry and hotspot status will not appear without them. Tap \"Later\" to postpone.';

  @override
  String get notifDialogDeniedHint =>
      'Permission was not granted. Tap \"Request again\" to allow notifications.';

  @override
  String get notifDialogPermanentlyDeniedHint =>
      'System notification prompt is blocked. Open app settings and enable notifications for vyspot.';

  @override
  String get notifDialogAllow => 'Allow';

  @override
  String get notifDialogRetry => 'Request again';

  @override
  String get notifDialogOpenSettings => 'Open settings';

  @override
  String get notifDialogLater => 'Later';

  @override
  String get noticeNotificationsDisabled =>
      'Notifications are disabled — Wireless ADB 6-digit PIN entry and active hotspot status will not appear';

  @override
  String get actionAllowNotifications => 'Allow';

  @override
  String get doctorNotifications => 'Notifications';

  @override
  String get actionConnectRoot => 'Connect Root (su)';

  @override
  String get requestRootTileTitle => 'Request / connect Root (su)';

  @override
  String get requestRootTileSubtitle =>
      'Request su via Magisk, KernelSU, or APatch (works even when su is hidden)';

  @override
  String get rootRequestingLabel => 'Requesting Root (su)…';

  @override
  String get rootStatusGranted => 'Root access active (UID 0)';

  @override
  String get rootStatusAvailable =>
      'su binary found — tap to request permission';

  @override
  String get rootGrantedShort => 'Root access (UID 0) granted';

  @override
  String rootGrantedToast(String detail) {
    return 'Root connected: $detail';
  }

  @override
  String get rootDeniedShort => 'Root access denied';

  @override
  String rootDeniedToast(String detail) {
    return 'Root unavailable: $detail';
  }
}
