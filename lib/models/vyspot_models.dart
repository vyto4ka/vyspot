import 'dart:convert';

import 'package:flutter/foundation.dart';

String _asString(Object? value, String fallback) {
  if (value is String) return value;
  if (value == null) return fallback;
  return value.toString();
}

int _asInt(Object? value, int fallback) {
  if (value is int) return value;
  if (value is num) return value.toInt();
  if (value is String) return int.tryParse(value) ?? fallback;
  return fallback;
}

bool _asBool(Object? value, bool fallback) {
  if (value is bool) return value;
  if (value is num) return value != 0;
  if (value is String) {
    if (value == 'true' || value == '1') return true;
    if (value == 'false' || value == '0') return false;
  }
  return fallback;
}

List<String> _asStringList(Object? value, List<String> fallback) {
  if (value is List) {
    return List<String>.unmodifiable(
      value.where((e) => e != null).map((e) => e.toString()),
    );
  }
  return fallback;
}

Map<String, dynamic> _asMap(Object? value) {
  if (value is Map<String, dynamic>) return value;
  if (value is Map) {
    return <String, dynamic>{
      for (final entry in value.entries) entry.key.toString(): entry.value,
    };
  }
  return const <String, dynamic>{};
}

@immutable
class SessionState {
  const SessionState({
    this.phase = 'idle',
    this.ifaceName = '',
    this.activeChannels = const <String>[],
    this.mtu = 1400,
    this.ipv6Active = false,
    this.dnsTarget = '172.19.0.2:53',
    this.rxBytes = 0,
    this.txBytes = 0,
    this.rxBps = 0,
    this.txBps = 0,
    this.activeTcp = 0,
    this.activeUdp = 0,
    this.uptimeSec = 0,
    this.fallbackEndpoint = '',
    this.errorCode = '',
    this.errorMessage = '',
  });

  factory SessionState.fromJson(Map<String, dynamic> json) {
    return SessionState(
      phase: _asString(json['phase'], 'idle'),
      ifaceName: _asString(json['ifaceName'], ''),
      activeChannels: _asStringList(json['activeChannels'], const <String>[]),
      mtu: _asInt(json['mtu'], 1400),
      ipv6Active: _asBool(json['ipv6Active'], false),
      dnsTarget: _asString(json['dnsTarget'], '172.19.0.2:53'),
      rxBytes: _asInt(json['rxBytes'], 0),
      txBytes: _asInt(json['txBytes'], 0),
      rxBps: _asInt(json['rxBps'], 0),
      txBps: _asInt(json['txBps'], 0),
      activeTcp: _asInt(json['activeTcp'], 0),
      activeUdp: _asInt(json['activeUdp'], 0),
      uptimeSec: _asInt(json['uptimeSec'], 0),
      fallbackEndpoint: _asString(json['fallbackEndpoint'], ''),
      errorCode: _asString(json['errorCode'], ''),
      errorMessage: _asString(json['errorMessage'], ''),
    );
  }

  final String phase;
  final String ifaceName;
  final List<String> activeChannels;
  final int mtu;
  final bool ipv6Active;
  final String dnsTarget;
  final int rxBytes;
  final int txBytes;
  final int rxBps;
  final int txBps;
  final int activeTcp;
  final int activeUdp;
  final int uptimeSec;
  final String fallbackEndpoint;
  final String errorCode;
  final String errorMessage;

  bool get isActive => phase == 'running' || phase == 'reconnecting';

  bool get isBusy => phase == 'starting' || phase == 'stopping';

  Map<String, dynamic> toJson() => <String, dynamic>{
    'phase': phase,
    'ifaceName': ifaceName,
    'activeChannels': List<String>.of(activeChannels),
    'mtu': mtu,
    'ipv6Active': ipv6Active,
    'dnsTarget': dnsTarget,
    'rxBytes': rxBytes,
    'txBytes': txBytes,
    'rxBps': rxBps,
    'txBps': txBps,
    'activeTcp': activeTcp,
    'activeUdp': activeUdp,
    'uptimeSec': uptimeSec,
    'fallbackEndpoint': fallbackEndpoint,
    'errorCode': errorCode,
    'errorMessage': errorMessage,
  };

  SessionState copyWith({
    String? phase,
    String? ifaceName,
    List<String>? activeChannels,
    int? mtu,
    bool? ipv6Active,
    String? dnsTarget,
    int? rxBytes,
    int? txBytes,
    int? rxBps,
    int? txBps,
    int? activeTcp,
    int? activeUdp,
    int? uptimeSec,
    String? fallbackEndpoint,
    String? errorCode,
    String? errorMessage,
  }) {
    return SessionState(
      phase: phase ?? this.phase,
      ifaceName: ifaceName ?? this.ifaceName,
      activeChannels: activeChannels != null
          ? List<String>.unmodifiable(activeChannels)
          : this.activeChannels,
      mtu: mtu ?? this.mtu,
      ipv6Active: ipv6Active ?? this.ipv6Active,
      dnsTarget: dnsTarget ?? this.dnsTarget,
      rxBytes: rxBytes ?? this.rxBytes,
      txBytes: txBytes ?? this.txBytes,
      rxBps: rxBps ?? this.rxBps,
      txBps: txBps ?? this.txBps,
      activeTcp: activeTcp ?? this.activeTcp,
      activeUdp: activeUdp ?? this.activeUdp,
      uptimeSec: uptimeSec ?? this.uptimeSec,
      fallbackEndpoint: fallbackEndpoint ?? this.fallbackEndpoint,
      errorCode: errorCode ?? this.errorCode,
      errorMessage: errorMessage ?? this.errorMessage,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is SessionState &&
          phase == other.phase &&
          ifaceName == other.ifaceName &&
          listEquals(activeChannels, other.activeChannels) &&
          mtu == other.mtu &&
          ipv6Active == other.ipv6Active &&
          dnsTarget == other.dnsTarget &&
          rxBytes == other.rxBytes &&
          txBytes == other.txBytes &&
          rxBps == other.rxBps &&
          txBps == other.txBps &&
          activeTcp == other.activeTcp &&
          activeUdp == other.activeUdp &&
          uptimeSec == other.uptimeSec &&
          fallbackEndpoint == other.fallbackEndpoint &&
          errorCode == other.errorCode &&
          errorMessage == other.errorMessage;

  @override
  int get hashCode => Object.hash(
    phase,
    ifaceName,
    Object.hashAll(activeChannels),
    mtu,
    ipv6Active,
    dnsTarget,
    rxBytes,
    txBytes,
    rxBps,
    txBps,
    activeTcp,
    activeUdp,
    uptimeSec,
    fallbackEndpoint,
    errorCode,
    errorMessage,
  );
}

@immutable
class UpstreamState {
  const UpstreamState({
    this.keqdroidInstalled = false,
    this.keqdroidVersion = '',
    this.vpnActive = false,
    this.vpnOwnerPackage = '',
    this.isKeqdroidTun = false,
    this.vpnMtu = 1400,
    this.vpnHasIpv6 = false,
    this.vpnDns = '172.19.0.2',
    this.splitExcludedWarning = false,
    this.socks5Reachable = false,
  });

  factory UpstreamState.fromJson(Map<String, dynamic> json) {
    return UpstreamState(
      keqdroidInstalled: _asBool(json['keqdroidInstalled'], false),
      keqdroidVersion: _asString(json['keqdroidVersion'], ''),
      vpnActive: _asBool(json['vpnActive'], false),
      vpnOwnerPackage: _asString(json['vpnOwnerPackage'], ''),
      isKeqdroidTun: _asBool(json['isKeqdroidTun'], false),
      vpnMtu: _asInt(json['vpnMtu'], 1400),
      vpnHasIpv6: _asBool(json['vpnHasIpv6'], false),
      vpnDns: _asString(json['vpnDns'], '172.19.0.2'),
      splitExcludedWarning: _asBool(json['splitExcludedWarning'], false),
      socks5Reachable: _asBool(json['socks5Reachable'], false),
    );
  }

  final bool keqdroidInstalled;
  final String keqdroidVersion;
  final bool vpnActive;
  final String vpnOwnerPackage;
  final bool isKeqdroidTun;
  final int vpnMtu;
  final bool vpnHasIpv6;
  final String vpnDns;
  final bool splitExcludedWarning;
  final bool socks5Reachable;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'keqdroidInstalled': keqdroidInstalled,
    'keqdroidVersion': keqdroidVersion,
    'vpnActive': vpnActive,
    'vpnOwnerPackage': vpnOwnerPackage,
    'isKeqdroidTun': isKeqdroidTun,
    'vpnMtu': vpnMtu,
    'vpnHasIpv6': vpnHasIpv6,
    'vpnDns': vpnDns,
    'splitExcludedWarning': splitExcludedWarning,
    'socks5Reachable': socks5Reachable,
  };

  UpstreamState copyWith({
    bool? keqdroidInstalled,
    String? keqdroidVersion,
    bool? vpnActive,
    String? vpnOwnerPackage,
    bool? isKeqdroidTun,
    int? vpnMtu,
    bool? vpnHasIpv6,
    String? vpnDns,
    bool? splitExcludedWarning,
    bool? socks5Reachable,
  }) {
    return UpstreamState(
      keqdroidInstalled: keqdroidInstalled ?? this.keqdroidInstalled,
      keqdroidVersion: keqdroidVersion ?? this.keqdroidVersion,
      vpnActive: vpnActive ?? this.vpnActive,
      vpnOwnerPackage: vpnOwnerPackage ?? this.vpnOwnerPackage,
      isKeqdroidTun: isKeqdroidTun ?? this.isKeqdroidTun,
      vpnMtu: vpnMtu ?? this.vpnMtu,
      vpnHasIpv6: vpnHasIpv6 ?? this.vpnHasIpv6,
      vpnDns: vpnDns ?? this.vpnDns,
      splitExcludedWarning: splitExcludedWarning ?? this.splitExcludedWarning,
      socks5Reachable: socks5Reachable ?? this.socks5Reachable,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is UpstreamState &&
          keqdroidInstalled == other.keqdroidInstalled &&
          keqdroidVersion == other.keqdroidVersion &&
          vpnActive == other.vpnActive &&
          vpnOwnerPackage == other.vpnOwnerPackage &&
          isKeqdroidTun == other.isKeqdroidTun &&
          vpnMtu == other.vpnMtu &&
          vpnHasIpv6 == other.vpnHasIpv6 &&
          vpnDns == other.vpnDns &&
          splitExcludedWarning == other.splitExcludedWarning &&
          socks5Reachable == other.socks5Reachable;

  @override
  int get hashCode => Object.hash(
    keqdroidInstalled,
    keqdroidVersion,
    vpnActive,
    vpnOwnerPackage,
    isKeqdroidTun,
    vpnMtu,
    vpnHasIpv6,
    vpnDns,
    splitExcludedWarning,
    socks5Reachable,
  );
}

@immutable
class PrivilegeState {
  const PrivilegeState({
    this.activeSource = 'none',
    this.helperAlive = false,
    this.helperUid = -1,
    this.shizukuRunning = false,
    this.shizukuGranted = false,
    this.adbPaired = false,
    this.pairingInProgress = false,
    this.writeSecureGranted = false,
    this.rootAvailable = false,
    this.rootGranted = false,
    this.rootDetail = '',
    this.probeSupported = false,
    this.probeDetail = '',
  });

  factory PrivilegeState.fromJson(Map<String, dynamic> json) {
    return PrivilegeState(
      activeSource: _asString(json['activeSource'], 'none'),
      helperAlive: _asBool(json['helperAlive'], false),
      helperUid: _asInt(json['helperUid'], -1),
      shizukuRunning: _asBool(json['shizukuRunning'], false),
      shizukuGranted: _asBool(json['shizukuGranted'], false),
      adbPaired: _asBool(json['adbPaired'], false),
      pairingInProgress: _asBool(json['pairingInProgress'], false),
      writeSecureGranted: _asBool(json['writeSecureGranted'], false),
      rootAvailable: _asBool(json['rootAvailable'], false),
      rootGranted: _asBool(json['rootGranted'], false),
      rootDetail: _asString(json['rootDetail'], ''),
      probeSupported: _asBool(json['probeSupported'], false),
      probeDetail: _asString(json['probeDetail'], ''),
    );
  }

  final String activeSource;
  final bool helperAlive;
  final int helperUid;
  final bool shizukuRunning;
  final bool shizukuGranted;
  final bool adbPaired;
  final bool pairingInProgress;
  final bool writeSecureGranted;
  final bool rootAvailable;
  final bool rootGranted;
  final String rootDetail;
  final bool probeSupported;
  final String probeDetail;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'activeSource': activeSource,
    'helperAlive': helperAlive,
    'helperUid': helperUid,
    'shizukuRunning': shizukuRunning,
    'shizukuGranted': shizukuGranted,
    'adbPaired': adbPaired,
    'pairingInProgress': pairingInProgress,
    'writeSecureGranted': writeSecureGranted,
    'rootAvailable': rootAvailable,
    'rootGranted': rootGranted,
    'rootDetail': rootDetail,
    'probeSupported': probeSupported,
    'probeDetail': probeDetail,
  };

  PrivilegeState copyWith({
    String? activeSource,
    bool? helperAlive,
    int? helperUid,
    bool? shizukuRunning,
    bool? shizukuGranted,
    bool? adbPaired,
    bool? pairingInProgress,
    bool? writeSecureGranted,
    bool? rootAvailable,
    bool? rootGranted,
    String? rootDetail,
    bool? probeSupported,
    String? probeDetail,
  }) {
    return PrivilegeState(
      activeSource: activeSource ?? this.activeSource,
      helperAlive: helperAlive ?? this.helperAlive,
      helperUid: helperUid ?? this.helperUid,
      shizukuRunning: shizukuRunning ?? this.shizukuRunning,
      shizukuGranted: shizukuGranted ?? this.shizukuGranted,
      adbPaired: adbPaired ?? this.adbPaired,
      pairingInProgress: pairingInProgress ?? this.pairingInProgress,
      writeSecureGranted: writeSecureGranted ?? this.writeSecureGranted,
      rootAvailable: rootAvailable ?? this.rootAvailable,
      rootGranted: rootGranted ?? this.rootGranted,
      rootDetail: rootDetail ?? this.rootDetail,
      probeSupported: probeSupported ?? this.probeSupported,
      probeDetail: probeDetail ?? this.probeDetail,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is PrivilegeState &&
          activeSource == other.activeSource &&
          helperAlive == other.helperAlive &&
          helperUid == other.helperUid &&
          shizukuRunning == other.shizukuRunning &&
          shizukuGranted == other.shizukuGranted &&
          adbPaired == other.adbPaired &&
          pairingInProgress == other.pairingInProgress &&
          writeSecureGranted == other.writeSecureGranted &&
          rootAvailable == other.rootAvailable &&
          rootGranted == other.rootGranted &&
          rootDetail == other.rootDetail &&
          probeSupported == other.probeSupported &&
          probeDetail == other.probeDetail;

  @override
  int get hashCode => Object.hash(
    activeSource,
    helperAlive,
    helperUid,
    shizukuRunning,
    shizukuGranted,
    adbPaired,
    pairingInProgress,
    writeSecureGranted,
    rootAvailable,
    rootGranted,
    rootDetail,
    probeSupported,
    probeDetail,
  );
}

@immutable
class DoctorState {
  const DoctorState({
    this.vyspotBatteryUnrestricted = false,
    this.keqdroidBatteryUnrestricted = false,
    this.notificationsGranted = true,
    this.phantomKillerDisabled = true,
    this.oemAutostartAvailable = false,
    this.oemManufacturer = '',
  });

  factory DoctorState.fromJson(Map<String, dynamic> json) {
    return DoctorState(
      vyspotBatteryUnrestricted: _asBool(
        json['vyspotBatteryUnrestricted'],
        false,
      ),
      keqdroidBatteryUnrestricted: _asBool(
        json['keqdroidBatteryUnrestricted'],
        false,
      ),
      notificationsGranted: _asBool(json['notificationsGranted'], true),
      phantomKillerDisabled: _asBool(json['phantomKillerDisabled'], true),
      oemAutostartAvailable: _asBool(json['oemAutostartAvailable'], false),
      oemManufacturer: _asString(json['oemManufacturer'], ''),
    );
  }

  final bool vyspotBatteryUnrestricted;
  final bool keqdroidBatteryUnrestricted;
  final bool notificationsGranted;
  final bool phantomKillerDisabled;
  final bool oemAutostartAvailable;
  final String oemManufacturer;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'vyspotBatteryUnrestricted': vyspotBatteryUnrestricted,
    'keqdroidBatteryUnrestricted': keqdroidBatteryUnrestricted,
    'notificationsGranted': notificationsGranted,
    'phantomKillerDisabled': phantomKillerDisabled,
    'oemAutostartAvailable': oemAutostartAvailable,
    'oemManufacturer': oemManufacturer,
  };

  DoctorState copyWith({
    bool? vyspotBatteryUnrestricted,
    bool? keqdroidBatteryUnrestricted,
    bool? notificationsGranted,
    bool? phantomKillerDisabled,
    bool? oemAutostartAvailable,
    String? oemManufacturer,
  }) {
    return DoctorState(
      vyspotBatteryUnrestricted:
          vyspotBatteryUnrestricted ?? this.vyspotBatteryUnrestricted,
      keqdroidBatteryUnrestricted:
          keqdroidBatteryUnrestricted ?? this.keqdroidBatteryUnrestricted,
      notificationsGranted: notificationsGranted ?? this.notificationsGranted,
      phantomKillerDisabled:
          phantomKillerDisabled ?? this.phantomKillerDisabled,
      oemAutostartAvailable:
          oemAutostartAvailable ?? this.oemAutostartAvailable,
      oemManufacturer: oemManufacturer ?? this.oemManufacturer,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is DoctorState &&
          vyspotBatteryUnrestricted == other.vyspotBatteryUnrestricted &&
          keqdroidBatteryUnrestricted == other.keqdroidBatteryUnrestricted &&
          notificationsGranted == other.notificationsGranted &&
          phantomKillerDisabled == other.phantomKillerDisabled &&
          oemAutostartAvailable == other.oemAutostartAvailable &&
          oemManufacturer == other.oemManufacturer;

  @override
  int get hashCode => Object.hash(
    vyspotBatteryUnrestricted,
    keqdroidBatteryUnrestricted,
    notificationsGranted,
    phantomKillerDisabled,
    oemAutostartAvailable,
    oemManufacturer,
  );
}

@immutable
class ClientEntry {
  const ClientEntry({
    this.ip = '',
    this.mac = '',
    this.iface = '',
    this.state = '',
  });

  factory ClientEntry.fromJson(Map<String, dynamic> json) {
    return ClientEntry(
      ip: _asString(json['ip'], ''),
      mac: _asString(json['mac'], ''),
      iface: _asString(json['iface'], ''),
      state: _asString(json['state'], ''),
    );
  }

  final String ip;
  final String mac;
  final String iface;
  final String state;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'ip': ip,
    'mac': mac,
    'iface': iface,
    'state': state,
  };

  ClientEntry copyWith({
    String? ip,
    String? mac,
    String? iface,
    String? state,
  }) {
    return ClientEntry(
      ip: ip ?? this.ip,
      mac: mac ?? this.mac,
      iface: iface ?? this.iface,
      state: state ?? this.state,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is ClientEntry &&
          ip == other.ip &&
          mac == other.mac &&
          iface == other.iface &&
          state == other.state;

  @override
  int get hashCode => Object.hash(ip, mac, iface, state);
}

@immutable
class VyspotSettings {
  const VyspotSettings({
    this.channels = const <String>['wifi'],
    this.upstreamMode = 'vpn',
    this.socks5Host = '127.0.0.1',
    this.socks5Port = 1080,
    this.socks5User = '',
    this.socks5Pass = '',
    this.killSwitch = true,
    this.graceWindowMs = 3000,
    this.mtuMode = 'auto',
    this.customMtu = 1400,
    this.allowIpv6 = true,
    this.customDns = '',
    this.blockDot853 = true,
    this.udpNatMode = 'eim',
    this.privilegeMode = 'auto',
    this.adbTcpPort = 5555,
    this.coldStartNoWifi = true,
    this.stealthDevOptions = false,
    this.fallbackPort = 10800,
    this.themePreset = 'dynamic',
    this.amoledBlack = false,
    this.fontFamily = 'Rubik',
    this.localeCode = 'system',
  });

  factory VyspotSettings.fromJson(Map<String, dynamic> json) {
    return VyspotSettings(
      channels: _asStringList(json['channels'], const <String>['wifi']),
      upstreamMode: _asString(json['upstreamMode'], 'vpn'),
      socks5Host: _asString(json['socks5Host'], '127.0.0.1'),
      socks5Port: _asInt(json['socks5Port'], 1080),
      socks5User: _asString(json['socks5User'], ''),
      socks5Pass: _asString(json['socks5Pass'], ''),
      killSwitch: _asBool(json['killSwitch'], true),
      graceWindowMs: _asInt(json['graceWindowMs'], 3000),
      mtuMode: _asString(json['mtuMode'], 'auto'),
      customMtu: _asInt(json['customMtu'], 1400),
      allowIpv6: _asBool(json['allowIpv6'], true),
      customDns: _asString(json['customDns'], ''),
      blockDot853: _asBool(json['blockDot853'], true),
      udpNatMode: _asString(json['udpNatMode'], 'eim'),
      privilegeMode: _asString(json['privilegeMode'], 'auto'),
      adbTcpPort: _asInt(json['adbTcpPort'], 5555),
      coldStartNoWifi: _asBool(json['coldStartNoWifi'], true),
      stealthDevOptions: _asBool(json['stealthDevOptions'], false),
      fallbackPort: _asInt(json['fallbackPort'], 10800),
      themePreset: _asString(json['themePreset'], 'dynamic'),
      amoledBlack: _asBool(json['amoledBlack'], false),
      fontFamily: _asString(json['fontFamily'], 'Rubik'),
      localeCode: _asString(json['localeCode'], 'system'),
    );
  }

  final List<String> channels;
  final String upstreamMode;
  final String socks5Host;
  final int socks5Port;
  final String socks5User;
  final String socks5Pass;
  final bool killSwitch;
  final int graceWindowMs;
  final String mtuMode;
  final int customMtu;
  final bool allowIpv6;
  final String customDns;
  final bool blockDot853;
  final String udpNatMode;
  final String privilegeMode;
  final int adbTcpPort;
  final bool coldStartNoWifi;
  final bool stealthDevOptions;
  final int fallbackPort;
  final String themePreset;
  final bool amoledBlack;
  final String fontFamily;
  final String localeCode;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'channels': List<String>.of(channels),
    'upstreamMode': upstreamMode,
    'socks5Host': socks5Host,
    'socks5Port': socks5Port,
    'socks5User': socks5User,
    'socks5Pass': socks5Pass,
    'killSwitch': killSwitch,
    'graceWindowMs': graceWindowMs,
    'mtuMode': mtuMode,
    'customMtu': customMtu,
    'allowIpv6': allowIpv6,
    'customDns': customDns,
    'blockDot853': blockDot853,
    'udpNatMode': udpNatMode,
    'privilegeMode': privilegeMode,
    'adbTcpPort': adbTcpPort,
    'coldStartNoWifi': coldStartNoWifi,
    'stealthDevOptions': stealthDevOptions,
    'fallbackPort': fallbackPort,
    'themePreset': themePreset,
    'amoledBlack': amoledBlack,
    'fontFamily': fontFamily,
    'localeCode': localeCode,
  };

  VyspotSettings copyWith({
    List<String>? channels,
    String? upstreamMode,
    String? socks5Host,
    int? socks5Port,
    String? socks5User,
    String? socks5Pass,
    bool? killSwitch,
    int? graceWindowMs,
    String? mtuMode,
    int? customMtu,
    bool? allowIpv6,
    String? customDns,
    bool? blockDot853,
    String? udpNatMode,
    String? privilegeMode,
    int? adbTcpPort,
    bool? coldStartNoWifi,
    bool? stealthDevOptions,
    int? fallbackPort,
    String? themePreset,
    bool? amoledBlack,
    String? fontFamily,
    String? localeCode,
  }) {
    return VyspotSettings(
      channels: channels != null
          ? List<String>.unmodifiable(channels)
          : this.channels,
      upstreamMode: upstreamMode ?? this.upstreamMode,
      socks5Host: socks5Host ?? this.socks5Host,
      socks5Port: socks5Port ?? this.socks5Port,
      socks5User: socks5User ?? this.socks5User,
      socks5Pass: socks5Pass ?? this.socks5Pass,
      killSwitch: killSwitch ?? this.killSwitch,
      graceWindowMs: graceWindowMs ?? this.graceWindowMs,
      mtuMode: mtuMode ?? this.mtuMode,
      customMtu: customMtu ?? this.customMtu,
      allowIpv6: allowIpv6 ?? this.allowIpv6,
      customDns: customDns ?? this.customDns,
      blockDot853: blockDot853 ?? this.blockDot853,
      udpNatMode: udpNatMode ?? this.udpNatMode,
      privilegeMode: privilegeMode ?? this.privilegeMode,
      adbTcpPort: adbTcpPort ?? this.adbTcpPort,
      coldStartNoWifi: coldStartNoWifi ?? this.coldStartNoWifi,
      stealthDevOptions: stealthDevOptions ?? this.stealthDevOptions,
      fallbackPort: fallbackPort ?? this.fallbackPort,
      themePreset: themePreset ?? this.themePreset,
      amoledBlack: amoledBlack ?? this.amoledBlack,
      fontFamily: fontFamily ?? this.fontFamily,
      localeCode: localeCode ?? this.localeCode,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is VyspotSettings &&
          listEquals(channels, other.channels) &&
          upstreamMode == other.upstreamMode &&
          socks5Host == other.socks5Host &&
          socks5Port == other.socks5Port &&
          socks5User == other.socks5User &&
          socks5Pass == other.socks5Pass &&
          killSwitch == other.killSwitch &&
          graceWindowMs == other.graceWindowMs &&
          mtuMode == other.mtuMode &&
          customMtu == other.customMtu &&
          allowIpv6 == other.allowIpv6 &&
          customDns == other.customDns &&
          blockDot853 == other.blockDot853 &&
          udpNatMode == other.udpNatMode &&
          privilegeMode == other.privilegeMode &&
          adbTcpPort == other.adbTcpPort &&
          coldStartNoWifi == other.coldStartNoWifi &&
          stealthDevOptions == other.stealthDevOptions &&
          fallbackPort == other.fallbackPort &&
          themePreset == other.themePreset &&
          amoledBlack == other.amoledBlack &&
          fontFamily == other.fontFamily &&
          localeCode == other.localeCode;

  @override
  int get hashCode => Object.hashAll(<Object?>[
    Object.hashAll(channels),
    upstreamMode,
    socks5Host,
    socks5Port,
    socks5User,
    socks5Pass,
    killSwitch,
    graceWindowMs,
    mtuMode,
    customMtu,
    allowIpv6,
    customDns,
    blockDot853,
    udpNatMode,
    privilegeMode,
    adbTcpPort,
    coldStartNoWifi,
    stealthDevOptions,
    fallbackPort,
    themePreset,
    amoledBlack,
    fontFamily,
    localeCode,
  ]);
}

@immutable
class AppSnapshot {
  const AppSnapshot({
    this.session = const SessionState(),
    this.upstream = const UpstreamState(),
    this.privilege = const PrivilegeState(),
    this.doctor = const DoctorState(),
    this.clients = const <ClientEntry>[],
    this.settings = const VyspotSettings(),
    this.logs = const <String>[],
  });

  factory AppSnapshot.fromJson(Map<String, dynamic> json) {
    final rawClients = json['clients'];
    final clients = rawClients is List
        ? List<ClientEntry>.unmodifiable(
            rawClients.map((e) => ClientEntry.fromJson(_asMap(e))),
          )
        : const <ClientEntry>[];

    return AppSnapshot(
      session: SessionState.fromJson(_asMap(json['session'])),
      upstream: UpstreamState.fromJson(_asMap(json['upstream'])),
      privilege: PrivilegeState.fromJson(_asMap(json['privilege'])),
      doctor: DoctorState.fromJson(_asMap(json['doctor'])),
      clients: clients,
      settings: VyspotSettings.fromJson(_asMap(json['settings'])),
      logs: _asStringList(json['logs'], const <String>[]),
    );
  }

  factory AppSnapshot.fromJsonString(String raw) {
    if (raw.trim().isEmpty) return const AppSnapshot();
    try {
      final decoded = jsonDecode(raw);
      return AppSnapshot.fromJson(_asMap(decoded));
    } on FormatException {
      return const AppSnapshot();
    }
  }

  final SessionState session;
  final UpstreamState upstream;
  final PrivilegeState privilege;
  final DoctorState doctor;
  final List<ClientEntry> clients;
  final VyspotSettings settings;
  final List<String> logs;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'session': session.toJson(),
    'upstream': upstream.toJson(),
    'privilege': privilege.toJson(),
    'doctor': doctor.toJson(),
    'clients': <Map<String, dynamic>>[for (final c in clients) c.toJson()],
    'settings': settings.toJson(),
    'logs': List<String>.of(logs),
  };

  String toJsonString() => jsonEncode(toJson());

  AppSnapshot copyWith({
    SessionState? session,
    UpstreamState? upstream,
    PrivilegeState? privilege,
    DoctorState? doctor,
    List<ClientEntry>? clients,
    VyspotSettings? settings,
    List<String>? logs,
  }) {
    return AppSnapshot(
      session: session ?? this.session,
      upstream: upstream ?? this.upstream,
      privilege: privilege ?? this.privilege,
      doctor: doctor ?? this.doctor,
      clients: clients != null
          ? List<ClientEntry>.unmodifiable(clients)
          : this.clients,
      settings: settings ?? this.settings,
      logs: logs != null ? List<String>.unmodifiable(logs) : this.logs,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is AppSnapshot &&
          session == other.session &&
          upstream == other.upstream &&
          privilege == other.privilege &&
          doctor == other.doctor &&
          listEquals(clients, other.clients) &&
          settings == other.settings &&
          listEquals(logs, other.logs);

  @override
  int get hashCode => Object.hash(
    session,
    upstream,
    privilege,
    doctor,
    Object.hashAll(clients),
    settings,
    Object.hashAll(logs),
  );
}

@immutable
class NotificationPermissionResult {
  const NotificationPermissionResult({
    required this.granted,
    required this.permanentlyDenied,
  });

  factory NotificationPermissionResult.fromJson(Map<String, dynamic> json) {
    return NotificationPermissionResult(
      granted: _asBool(json['granted'], false),
      permanentlyDenied: _asBool(json['permanentlyDenied'], false),
    );
  }

  final bool granted;
  final bool permanentlyDenied;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'granted': granted,
    'permanentlyDenied': permanentlyDenied,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationPermissionResult &&
          granted == other.granted &&
          permanentlyDenied == other.permanentlyDenied;

  @override
  int get hashCode => Object.hash(granted, permanentlyDenied);
}

@immutable
class RootPermissionResult {
  const RootPermissionResult({required this.ok, required this.detail});

  factory RootPermissionResult.fromJson(Map<String, dynamic> json) {
    return RootPermissionResult(
      ok: _asBool(json['ok'], false),
      detail: _asString(json['detail'], ''),
    );
  }

  final bool ok;
  final String detail;

  Map<String, dynamic> toJson() => <String, dynamic>{
    'ok': ok,
    'detail': detail,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is RootPermissionResult && ok == other.ok && detail == other.detail;

  @override
  int get hashCode => Object.hash(ok, detail);
}
