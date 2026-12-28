import '../models/vyspot_models.dart';

class VyspotFormatters {
  const VyspotFormatters._();

  static String formatSpeed(int bytesPerSec, {bool russian = false}) {
    final safe = bytesPerSec < 0 ? 0 : bytesPerSec;
    final unitB = russian ? 'Б/с' : 'B/s';
    final unitKb = russian ? 'КБ/с' : 'KB/s';
    final unitMb = russian ? 'МБ/с' : 'MB/s';
    final unitGb = russian ? 'ГБ/с' : 'GB/s';

    if (safe < 1024) {
      return '$safe $unitB';
    }
    final kb = safe / 1024.0;
    if (kb < 1024) {
      return kb >= 100
          ? '${kb.toStringAsFixed(0)} $unitKb'
          : '${kb.toStringAsFixed(1)} $unitKb';
    }
    final mb = kb / 1024.0;
    if (mb < 1024) {
      return mb >= 100
          ? '${mb.toStringAsFixed(0)} $unitMb'
          : '${mb.toStringAsFixed(1)} $unitMb';
    }
    final gb = mb / 1024.0;
    return '${gb.toStringAsFixed(2)} $unitGb';
  }

  static String formatBytes(int bytes, {bool russian = false}) {
    final safe = bytes < 0 ? 0 : bytes;
    final unitB = russian ? 'Б' : 'B';
    final unitKb = russian ? 'КБ' : 'KB';
    final unitMb = russian ? 'МБ' : 'MB';
    final unitGb = russian ? 'ГБ' : 'GB';

    if (safe < 1024) {
      return '$safe $unitB';
    }
    final kb = safe / 1024.0;
    if (kb < 1024) {
      return '${kb.toStringAsFixed(1)} $unitKb';
    }
    final mb = kb / 1024.0;
    if (mb < 1024) {
      return '${mb.toStringAsFixed(1)} $unitMb';
    }
    final gb = mb / 1024.0;
    return '${gb.toStringAsFixed(2)} $unitGb';
  }

  static String formatUptime(int seconds) {
    final safe = seconds < 0 ? 0 : seconds;
    final hours = safe ~/ 3600;
    final minutes = (safe % 3600) ~/ 60;
    final secs = safe % 60;
    final mm = minutes.toString().padLeft(2, '0');
    final ss = secs.toString().padLeft(2, '0');
    if (hours > 0) {
      final hh = hours.toString().padLeft(2, '0');
      return '$hh:$mm:$ss';
    }
    return '$mm:$ss';
  }

  static String classifyClientMedium(String iface) {
    final lower = iface.trim().toLowerCase();
    if (lower.startsWith('wlan') ||
        lower.startsWith('ap') ||
        lower.startsWith('swlan') ||
        lower.startsWith('softap') ||
        lower.startsWith('p2p')) {
      return 'Wi-Fi';
    }
    if (lower.startsWith('rndis') ||
        lower.startsWith('ncm') ||
        lower.startsWith('usb')) {
      return 'USB';
    }
    if (lower.startsWith('eth')) {
      return 'Ethernet';
    }
    return iface.isEmpty ? 'LAN' : iface;
  }

  static String formatClientInterface(String iface) {
    final medium = classifyClientMedium(iface);
    if (iface.isEmpty || medium == iface) {
      return medium;
    }
    return '$medium ($iface)';
  }

  static String buildDiagnosticReport(AppSnapshot snapshot) {
    final s = snapshot.session;
    final p = snapshot.privilege;
    final u = snapshot.upstream;
    final d = snapshot.doctor;
    final cfg = snapshot.settings;

    final buf = StringBuffer()
      ..writeln('=== vyspot diagnostics ===')
      ..writeln(
        'session: phase=${s.phase}, iface=${s.ifaceName}, mtu=${s.mtu}, '
        'ipv6=${s.ipv6Active}, dns=${s.dnsTarget}, channels=${s.activeChannels.join(",")}',
      );
    if (s.errorCode.isNotEmpty || s.errorMessage.isNotEmpty) {
      buf.writeln('error: [${s.errorCode}] ${s.errorMessage}');
    }
    final rootDetailPart = p.rootDetail.isNotEmpty
        ? ', rootDetail=${p.rootDetail}'
        : '';
    buf
      ..writeln(
        'privilege: source=${p.activeSource}, helperAlive=${p.helperAlive}, '
        'uid=${p.helperUid}, shizuku=${p.shizukuRunning}/${p.shizukuGranted}, '
        'adbPaired=${p.adbPaired}, writeSecure=${p.writeSecureGranted}, '
        'rootAvail=${p.rootAvailable}, rootGranted=${p.rootGranted}$rootDetailPart, '
        'probe=${p.probeSupported} (${p.probeDetail})',
      )
      ..writeln(
        'upstream: mode=${cfg.upstreamMode}, keqdroid=${u.keqdroidInstalled} '
        '(${u.keqdroidVersion}), vpnActive=${u.vpnActive}, owner=${u.vpnOwnerPackage}, '
        'vpnMtu=${u.vpnMtu}, vpnIpv6=${u.vpnHasIpv6}, vpnDns=${u.vpnDns}, '
        'splitExcluded=${u.splitExcludedWarning}, socks5Ok=${u.socks5Reachable}',
      )
      ..writeln(
        'settings: channels=${cfg.channels.join(",")}, privMode=${cfg.privilegeMode}, '
        'mtuMode=${cfg.mtuMode}/${cfg.customMtu}, allowIpv6=${cfg.allowIpv6}, '
        'killSwitch=${cfg.killSwitch}, udpNat=${cfg.udpNatMode}',
      )
      ..writeln(
        'doctor: oem=${d.oemManufacturer}, vyspotBat=${d.vyspotBatteryUnrestricted}, '
        'keqdroidBat=${d.keqdroidBatteryUnrestricted}, notif=${d.notificationsGranted}, '
        'phantomDisabled=${d.phantomKillerDisabled}',
      )
      ..writeln('--- logs (${snapshot.logs.length}) ---');
    for (final line in snapshot.logs) {
      buf.writeln(line);
    }
    return buf.toString().trimRight();
  }
}
