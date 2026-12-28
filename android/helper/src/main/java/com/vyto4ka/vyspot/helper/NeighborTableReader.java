package com.vyto4ka.vyspot.helper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and filters downstream tethering neighbor entries from `ip neigh show` and `/proc/net/arp`.
 */
public final class NeighborTableReader {

    private static final String[] CLIENT_IFACE_PREFIXES = {
            "wlan",
            "ap",
            "swlan",
            "softap",
            "p2p",
            "rndis",
            "ncm",
            "usb",
            "eth"
    };

    private static final Pattern MAC_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}$"
    );

    public static final class NeighborEntry {
        public final String ip;
        public final String mac;
        public final String iface;
        public final String state;

        public NeighborEntry(String ip, String mac, String iface, String state) {
            this.ip = ip;
            this.mac = mac;
            this.iface = iface;
            this.state = state;
        }

        public boolean isIpv6LinkLocal() {
            String lower = ip.toLowerCase(Locale.ROOT);
            return lower.startsWith("fe80:");
        }
    }

    private NeighborTableReader() {
    }

    /**
     * Reads live neighbors from `ip neigh show` and `/proc/net/arp` on the device and returns JSON array.
     */
    public static String readNeighborsJson() {
        String ipNeighOut = "";
        ShellExec.ExecResult res = ShellExec.run(3000, "ip", "neigh", "show");
        if (res.isSuccess() && !res.stdout.isEmpty()) {
            ipNeighOut = res.stdout;
        } else {
            ShellExec.ExecResult fallback = ShellExec.run(3000, "/system/bin/ip", "neigh", "show");
            if (fallback.isSuccess()) {
                ipNeighOut = fallback.stdout;
            }
        }

        String procArpOut = "";
        File arpFile = new File("/proc/net/arp");
        if (arpFile.isFile() && arpFile.canRead()) {
            try {
                byte[] bytes = Files.readAllBytes(arpFile.toPath());
                procArpOut = new String(bytes, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }

        return parseAndFormatJson(ipNeighOut, procArpOut);
    }

    /**
     * Pure pipeline combining `ip neigh show` and `/proc/net/arp` outputs into contract JSON array.
     */
    public static String parseAndFormatJson(String ipNeighOutput, String procArpOutput) {
        List<NeighborEntry> fromIpNeigh = parseIpNeigh(ipNeighOutput);
        List<NeighborEntry> fromProcArp = parseProcArp(procArpOutput);
        List<NeighborEntry> merged = mergeAndFilter(fromIpNeigh, fromProcArp);
        return toJsonArray(merged);
    }

    /**
     * Pure parser for `ip neigh show` output lines.
     */
    public static List<NeighborEntry> parseIpNeigh(String output) {
        List<NeighborEntry> entries = new ArrayList<>();
        if (output == null || output.isEmpty()) {
            return entries;
        }
        String[] lines = output.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] tokens = line.split("\\s+");
            if (tokens.length < 4) {
                continue;
            }

            String ip = stripScopeZone(tokens[0]);
            if (!isPlausibleIp(ip)) {
                continue;
            }

            String iface = null;
            String mac = null;
            for (int i = 1; i < tokens.length - 1; i++) {
                if ("dev".equals(tokens[i]) && iface == null) {
                    iface = tokens[i + 1];
                    i++;
                } else if ("lladdr".equals(tokens[i]) && mac == null) {
                    mac = tokens[i + 1];
                    i++;
                }
            }

            String state = tokens[tokens.length - 1].toUpperCase(Locale.ROOT);
            if (!isAllowedState(state)) {
                continue;
            }
            if (!isTetherClientInterface(iface)) {
                continue;
            }
            String normalizedMac = normalizeValidMac(mac);
            if (normalizedMac == null) {
                continue;
            }

            entries.add(new NeighborEntry(ip, normalizedMac, iface, state));
        }
        return entries;
    }

    /**
     * Pure parser for `/proc/net/arp` contents.
     */
    public static List<NeighborEntry> parseProcArp(String output) {
        List<NeighborEntry> entries = new ArrayList<>();
        if (output == null || output.isEmpty()) {
            return entries;
        }
        String[] lines = output.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("IP ")) {
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length < 6) {
                continue;
            }

            String ip = stripScopeZone(cols[0]);
            String flagsRaw = cols[2];
            String macRaw = cols[3];
            String iface = cols[5];

            if (!isPlausibleIp(ip) || !isTetherClientInterface(iface)) {
                continue;
            }

            int flags = parseHexFlags(flagsRaw);
            // ATF_COM == 0x2; 0x0 means incomplete ARP entry.
            if ((flags & 0x2) == 0) {
                continue;
            }

            String normalizedMac = normalizeValidMac(macRaw);
            if (normalizedMac == null) {
                continue;
            }

            String state = ((flags & 0x4) != 0) ? "PERMANENT" : "REACHABLE";
            entries.add(new NeighborEntry(ip, normalizedMac, iface, state));
        }
        return entries;
    }

    /**
     * Deduplicates entries by (iface, ip) preferring `ip neigh` state and collapses redundant fe80:: entries
     * when the same (iface, mac) already has a global IPv4/IPv6 address.
     */
    public static List<NeighborEntry> mergeAndFilter(
            List<NeighborEntry> ipNeighEntries,
            List<NeighborEntry> procArpEntries
    ) {
        Map<String, NeighborEntry> byIfaceAndIp = new LinkedHashMap<>();
        if (ipNeighEntries != null) {
            for (NeighborEntry e : ipNeighEntries) {
                byIfaceAndIp.putIfAbsent(e.iface + "|" + e.ip, e);
            }
        }
        if (procArpEntries != null) {
            for (NeighborEntry e : procArpEntries) {
                byIfaceAndIp.putIfAbsent(e.iface + "|" + e.ip, e);
            }
        }

        Set<String> macsWithNonLinkLocal = new HashSet<>();
        for (NeighborEntry e : byIfaceAndIp.values()) {
            if (!e.isIpv6LinkLocal()) {
                macsWithNonLinkLocal.add(e.iface + "|" + e.mac);
            }
        }

        List<NeighborEntry> result = new ArrayList<>(byIfaceAndIp.size());
        Set<String> seenLinkLocalPerMac = new HashSet<>();
        for (NeighborEntry e : byIfaceAndIp.values()) {
            if (e.isIpv6LinkLocal()) {
                String hostKey = e.iface + "|" + e.mac;
                if (macsWithNonLinkLocal.contains(hostKey) || !seenLinkLocalPerMac.add(hostKey)) {
                    continue;
                }
            }
            result.add(e);
        }
        return result;
    }

    public static String toJsonArray(List<NeighborEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(entries.size() * 80 + 2);
        sb.append('[');
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            NeighborEntry e = entries.get(i);
            sb.append("{\"ip\":\"").append(HelperProtocol.jsonEscape(e.ip))
                    .append("\",\"mac\":\"").append(HelperProtocol.jsonEscape(e.mac))
                    .append("\",\"iface\":\"").append(HelperProtocol.jsonEscape(e.iface))
                    .append("\",\"state\":\"").append(HelperProtocol.jsonEscape(e.state))
                    .append("\"}");
        }
        sb.append(']');
        return sb.toString();
    }

    public static boolean isTetherClientInterface(String iface) {
        if (iface == null || iface.isEmpty()) {
            return false;
        }
        String lower = iface.toLowerCase(Locale.ROOT);
        for (String prefix : CLIENT_IFACE_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    static String normalizeValidMac(String mac) {
        if (mac == null || !MAC_PATTERN.matcher(mac).matches()) {
            return null;
        }
        String lower = mac.toLowerCase(Locale.ROOT);
        if ("00:00:00:00:00:00".equals(lower) || "ff:ff:ff:ff:ff:ff".equals(lower)) {
            return null;
        }
        return lower;
    }

    private static boolean isAllowedState(String upperState) {
        if (upperState == null || upperState.isEmpty()) {
            return false;
        }
        switch (upperState) {
            case "REACHABLE":
            case "STALE":
            case "DELAY":
            case "PROBE":
            case "PERMANENT":
                return true;
            case "FAILED":
            case "INCOMPLETE":
            case "NOARP":
            case "NONE":
            default:
                return false;
        }
    }

    private static String stripScopeZone(String ipToken) {
        if (ipToken == null) {
            return "";
        }
        int pct = ipToken.indexOf('%');
        return pct > 0 ? ipToken.substring(0, pct) : ipToken;
    }

    private static boolean isPlausibleIp(String ip) {
        if (ip == null || ip.length() < 3 || ip.length() > 64) {
            return false;
        }
        return ip.indexOf('.') > 0 || ip.indexOf(':') >= 0;
    }

    private static int parseHexFlags(String raw) {
        if (raw == null || raw.isEmpty()) {
            return 0;
        }
        String clean = (raw.startsWith("0x") || raw.startsWith("0X")) ? raw.substring(2) : raw;
        try {
            return Integer.parseInt(clean, 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
