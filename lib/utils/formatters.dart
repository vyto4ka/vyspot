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
}
