package com.vyto4ka.vyspot.helper;

import java.nio.charset.StandardCharsets;

/**
 * Shared Binder IPC constants and zero-dependency protocol utilities for vyspot helper (UID 2000 / 0).
 * Matches docs/CONTRACTS.md Section 2.
 */
public final class HelperProtocol {

    public static final String DESCRIPTOR = "com.vyto4ka.vyspot.helper.IVyspotHelper";
    public static final String DEFAULT_PACKAGE = "com.vyto4ka.vyspot";
    public static final String PROVIDER_SUFFIX = ".helper.binder";
    public static final String PROVIDER_AUTHORITY = "com.vyto4ka.vyspot.helper.binder";
    public static final String METHOD_REGISTER = "register_binder";
    public static final String EXTRA_BINDER = "binder";
    public static final String EXTRA_CLIENT_BINDER = "client_binder";
    public static final String EXTRA_TOKEN = "token";
    public static final String ACTION_REGISTER_FALLBACK = "com.vyto4ka.vyspot.action.REGISTER_HELPER_BINDER";

    public static final int PROTOCOL_VERSION = 1;

    public static final int CODE_PING = 1;
    public static final int CODE_PROBE = 2;
    public static final int CODE_SETUP_TEST_TUN = 3;
    public static final int CODE_TEARDOWN_TEST_TUN = 4;
    public static final int CODE_SET_PREFER_TEST = 5;
    public static final int CODE_START_TETHERING = 6;
    public static final int CODE_STOP_TETHERING = 7;
    public static final int CODE_READ_NEIGHBORS = 8;
    public static final int CODE_GET_VPN_OWNER = 9;
    public static final int CODE_GRANT_PERMISSIONS = 10;

    public static final int TETHERING_STOP_ALL = -1;
    public static final int TETHERING_WIFI = 0;
    public static final int TETHERING_USB = 1;
    public static final int TETHERING_ETHERNET = 5;

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private HelperProtocol() {
    }

    /**
     * Constant-time string comparison to prevent timing side-channels on the 256-bit session token.
     */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] aBytes = a.getBytes(StandardCharsets.UTF_8);
        byte[] bBytes = b.getBytes(StandardCharsets.UTF_8);
        int diff = aBytes.length ^ bBytes.length;
        int len = Math.max(aBytes.length, bBytes.length);
        for (int i = 0; i < len; i++) {
            byte left = (i < aBytes.length) ? aBytes[i] : 0;
            byte right = (i < bBytes.length) ? bBytes[i] : 0;
            diff |= (left ^ right);
        }
        return diff == 0;
    }

    /**
     * Escapes string characters for safe embedding inside double-quoted JSON string literals.
     */
    public static String jsonEscape(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        sb.append("\\u");
                        sb.append(HEX_DIGITS[(c >> 12) & 0xF]);
                        sb.append(HEX_DIGITS[(c >> 8) & 0xF]);
                        sb.append(HEX_DIGITS[(c >> 4) & 0xF]);
                        sb.append(HEX_DIGITS[c & 0xF]);
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }
}
