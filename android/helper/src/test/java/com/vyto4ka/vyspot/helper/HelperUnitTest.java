package com.vyto4ka.vyspot.helper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Host JVM unit tests for vyspot privileged helper module (pure Java, run with `java -ea`).
 */
public final class HelperUnitTest {

    private static int passedTests = 0;

    private HelperUnitTest() {
    }

    public static void main(String[] args) {
        ensureAssertionsEnabled();

        testProtocolConstants();
        testConstantTimeEquals();
        testJsonEscapeAndProbeJson();
        testCliArgsParserAndUidAuth();
        testPackageNameValidatorAndInjectionDefense();
        testNeighborTableIpNeighAndArpFiltering();
        testDumpsysVpnOwnerParser();
        testValidIfaceNameAndSupportedTetherTypes();
        testShellExecRunAndCapture();
        testTetheringMethodOverloadResolution();
        testShellContextAttributionAndRetryPolicy();
        testTetheringUpstreamAndDownstreamParsing();

        System.out.println("HelperUnitTest: ALL " + passedTests + " test suites passed.");
    }

    private static void ensureAssertionsEnabled() {
        boolean enabled = false;
        assert enabled = true;
        if (!enabled) {
            throw new IllegalStateException("JVM assertions (-ea) must be enabled to run HelperUnitTest");
        }
    }

    private static void testProtocolConstants() {
        assert "com.vyto4ka.vyspot.helper.IVyspotHelper".equals(HelperProtocol.DESCRIPTOR);
        assert "com.vyto4ka.vyspot.helper.binder".equals(HelperProtocol.PROVIDER_AUTHORITY);
        assert "register_binder".equals(HelperProtocol.METHOD_REGISTER);
        assert "binder".equals(HelperProtocol.EXTRA_BINDER);

        assert HelperProtocol.CODE_PING == 1;
        assert HelperProtocol.CODE_PROBE == 2;
        assert HelperProtocol.CODE_SETUP_TEST_TUN == 3;
        assert HelperProtocol.CODE_TEARDOWN_TEST_TUN == 4;
        assert HelperProtocol.CODE_SET_PREFER_TEST == 5;
        assert HelperProtocol.CODE_START_TETHERING == 6;
        assert HelperProtocol.CODE_STOP_TETHERING == 7;
        assert HelperProtocol.CODE_READ_NEIGHBORS == 8;
        assert HelperProtocol.CODE_GET_VPN_OWNER == 9;
        assert HelperProtocol.CODE_GRANT_PERMISSIONS == 10;

        assert TestNetworkController.clampMtu(500) == 1280;
        assert TestNetworkController.clampMtu(1400) == 1400;
        assert TestNetworkController.clampMtu(9000) == 1500;
        passedTests++;
    }

    private static void testConstantTimeEquals() {
        String tokA = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
        String tokB = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
        String tokDiffStart = "8f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
        String tokDiffEnd = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a09";
        String tokPrefix = "9f86d081884c7d659a2feaa0c55ad015";

        assert HelperProtocol.constantTimeEquals(tokA, tokB);
        assert HelperProtocol.constantTimeEquals("", "");
        assert !HelperProtocol.constantTimeEquals(tokA, tokDiffStart);
        assert !HelperProtocol.constantTimeEquals(tokA, tokDiffEnd);
        assert !HelperProtocol.constantTimeEquals(tokA, tokPrefix);
        assert !HelperProtocol.constantTimeEquals(tokPrefix, tokA);
        assert !HelperProtocol.constantTimeEquals(null, tokA);
        assert !HelperProtocol.constantTimeEquals(tokA, null);
        assert !HelperProtocol.constantTimeEquals(null, null);
        passedTests++;
    }

    private static void testJsonEscapeAndProbeJson() {
        assert "".equals(HelperProtocol.jsonEscape(null));
        assert "".equals(HelperProtocol.jsonEscape(""));
        assert "ok".equals(HelperProtocol.jsonEscape("ok"));

        String tricky = "quote\"slash\\tab\tnewline\ncr\rbs\bff\fnull\u0000ctrl\u001fsep\u2028";
        String escaped = HelperProtocol.jsonEscape(tricky);
        assert "quote\\\"slash\\\\tab\\tnewline\\ncr\\rbs\\bff\\fnull\\u0000ctrl\\u001fsep\\u2028".equals(escaped)
                : "Unexpected escaped string: " + escaped;

        String probeJson = ProbeRunner.formatProbeJson(true, true, true, 35, 2000, "ok");
        assert "{\"supported\":true,\"hasTestNetwork\":true,\"hasPreferTestNetworks\":true,\"sdkInt\":35,\"uid\":2000,\"detail\":\"ok\"}"
                .equals(probeJson) : "Unexpected probeJson: " + probeJson;

        String errProbe = ProbeRunner.formatProbeJson(false, true, false, 29, 2000, "missing: \"setPreferTestNetworks\"");
        assert errProbe.contains("\"supported\":false") && errProbe.contains("\\\"setPreferTestNetworks\\\"");
        passedTests++;
    }

    private static void testCliArgsParserAndUidAuth() {
        String validToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

        VyspotShellMain.CliConfig cfg1 = VyspotShellMain.parseArgs(new String[]{
                "--uid", "10248",
                "--token", validToken,
                "--pkg", "com.vyto4ka.vyspot"
        });
        assert cfg1.appUid == 10248;
        assert validToken.equals(cfg1.token);
        assert "com.vyto4ka.vyspot".equals(cfg1.pkg);
        assert "com.vyto4ka.vyspot.helper.binder".equals(cfg1.authority);

        // Default package and `--key=value` syntax.
        VyspotShellMain.CliConfig cfg2 = VyspotShellMain.parseArgs(new String[]{
                "--uid=10311",
                "--token=" + validToken
        });
        assert cfg2.appUid == 10311;
        assert "com.vyto4ka.vyspot".equals(cfg2.pkg);

        expectIllegalArg(() -> VyspotShellMain.parseArgs(null));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--token", validToken}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--uid", "0", "--token", validToken}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--uid", "-5", "--token", validToken}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--uid", "abc", "--token", validToken}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--uid", "10248", "--token", "short"}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{"--uid", "10248", "--token", validToken + ";id"}));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{
                "--uid", "10248", "--token", validToken, "--pkg", "com.vyto4ka.vyspot;reboot"
        }));
        expectIllegalArg(() -> VyspotShellMain.parseArgs(new String[]{
                "--uid", "10248", "--token", validToken, "--unknown", "1"
        }));

        // UID authorization invariant
        assert VyspotHelperBinder.isAuthorizedCallingUid(10248, 10248);
        assert VyspotHelperBinder.isAuthorizedCallingUid(2000, 10248);
        assert VyspotHelperBinder.isAuthorizedCallingUid(0, 10248);
        assert !VyspotHelperBinder.isAuthorizedCallingUid(10249, 10248);
        assert !VyspotHelperBinder.isAuthorizedCallingUid(1000, 10248);
        assert !VyspotHelperBinder.isAuthorizedCallingUid(-1, 10248);
        passedTests++;
    }

    private static void testPackageNameValidatorAndInjectionDefense() {
        assert TetheringController.isValidPackageName("com.vyto4ka.vyspot");
        assert TetheringController.isValidPackageName("com.keqdroid.keqdroid");
        assert TetheringController.isValidPackageName("org.vyspot_test2.client_app9");

        String[] maliciousInputs = {
                null,
                "",
                "singleword",
                ".com.vyto4ka.vyspot",
                "com.vyto4ka.vyspot.",
                "com..vyspot",
                "com.1bad.vyspot",
                "1com.vyto4ka.vyspot",
                "com.vyto4ka.vy-spot",
                "com.vyto4ka.vyspot; id",
                "com.vyto4ka.vyspot && pm grant com.evil.app android.permission.DUMP",
                "com.vyto4ka.vyspot | cat /etc/passwd",
                "$(id).vyto4ka.vyspot",
                "`whoami`.vyto4ka.vyspot",
                "com.vyto4ka.vyspot\nid",
                "../../system/bin/sh"
        };
        TetheringController controller = new TetheringController(null);
        for (String bad : maliciousInputs) {
            assert !TetheringController.isValidPackageName(bad) : "Failed to reject bad package: " + bad;
            TestNetworkController.ActionResult grantRes = controller.grantWriteSecureSettings(bad);
            assert !grantRes.ok : "grantWriteSecureSettings must reject invalid package: " + bad;
        }
        passedTests++;
    }

    private static void testNeighborTableIpNeighAndArpFiltering() {
        String ipNeighSample = String.join("\n",
                "192.168.43.52 dev wlan1 lladdr AA:BB:CC:DD:EE:FF REACHABLE",
                "fe80::a8bb:ccff:fedd:eeff dev wlan1 lladdr aa:bb:cc:dd:ee:ff router STALE",
                "2001:db8:1::52 dev wlan1 lladdr aa:bb:cc:dd:ee:ff ref 1 used 0/0/0 probes 1 STALE",
                "192.168.43.77 dev wlan1 INCOMPLETE",
                "192.168.43.78 dev wlan1 lladdr 00:00:00:00:00:00 REACHABLE",
                "192.168.43.79 dev wlan1 lladdr 12:34:56:78:9a:bc FAILED",
                "fe80::dead:beef dev wlan1 STALE",
                "192.168.42.14 dev rndis0 lladdr 02:11:22:33:44:55 DELAY",
                "fe80::9999%swlan0 dev swlan0 lladdr 06:aa:bb:cc:dd:01 REACHABLE",
                "10.120.34.1 dev rmnet_data0 lladdr 52:54:00:12:34:56 REACHABLE",
                "fe80::1 dev rmnet_data0 lladdr 52:54:00:12:34:56 STALE",
                "172.19.0.2 dev tun0 NOARP",
                "192.0.2.2 dev testtun0 NONE"
        );

        String procArpSample = String.join("\n",
                "IP address       HW type     Flags       HW address            Mask     Device",
                "192.168.43.52    0x1         0x2         aa:bb:cc:dd:ee:ff     *        wlan1",
                "192.168.43.88    0x1         0x2         10:20:30:40:50:60     *        wlan1",
                "192.168.43.89    0x1         0x0         10:20:30:40:50:61     *        wlan1",
                "192.168.43.90    0x1         0x2         00:00:00:00:00:00     *        wlan1",
                "10.120.34.1      0x1         0x2         52:54:00:12:34:56     *        rmnet_data0",
                "192.168.44.10    0x1         0x6         de:ad:be:ef:00:01     *        eth0"
        );

        List<NeighborTableReader.NeighborEntry> neighList = NeighborTableReader.parseIpNeigh(ipNeighSample);
        // Expected from ipNeigh before fe80 merge: 192.168.43.52, fe80::a8bb..., 2001:db8:1::52, 192.168.42.14, fe80::9999
        assert neighList.size() == 5 : "Unexpected parseIpNeigh count: " + neighList.size();
        for (NeighborTableReader.NeighborEntry e : neighList) {
            assert !e.iface.startsWith("rmnet") : "Mobile interface rmnet must be filtered out";
            assert !e.iface.startsWith("tun") && !e.iface.startsWith("testtun");
        }

        List<NeighborTableReader.NeighborEntry> arpList = NeighborTableReader.parseProcArp(procArpSample);
        // Expected from /proc/net/arp: 192.168.43.52 (wlan1), 192.168.43.88 (wlan1), 192.168.44.10 (eth0, PERMANENT)
        assert arpList.size() == 3 : "Unexpected parseProcArp count: " + arpList.size();

        List<NeighborTableReader.NeighborEntry> merged = NeighborTableReader.mergeAndFilter(neighList, arpList);
        // Merged expected (6 entries):
        // 1) 192.168.43.52 (wlan1, aa:bb:cc:dd:ee:ff, REACHABLE)
        //    (its duplicate fe80::a8bb... on same wlan1+MAC is collapsed, while global 2001:db8:1::52 is kept!)
        // 2) 2001:db8:1::52 (wlan1, aa:bb:cc:dd:ee:ff, STALE)
        // 3) 192.168.42.14 (rndis0, 02:11:22:33:44:55, DELAY)
        // 4) fe80::9999 (swlan0, 06:aa:bb:cc:dd:01, REACHABLE) -- kept because it's the sole address for that MAC
        // 5) 192.168.43.88 (wlan1, 10:20:30:40:50:60, REACHABLE) -- added from /proc/net/arp
        // 6) 192.168.44.10 (eth0, de:ad:be:ef:00:01, PERMANENT) -- added from /proc/net/arp
        assert merged.size() == 6 : "Unexpected merged neighbor count: " + merged.size();

        String json = NeighborTableReader.parseAndFormatJson(ipNeighSample, procArpSample);
        assert json.startsWith("[") && json.endsWith("]");
        assert json.contains("{\"ip\":\"192.168.43.52\",\"mac\":\"aa:bb:cc:dd:ee:ff\",\"iface\":\"wlan1\",\"state\":\"REACHABLE\"}");
        assert json.contains("{\"ip\":\"2001:db8:1::52\",\"mac\":\"aa:bb:cc:dd:ee:ff\",\"iface\":\"wlan1\",\"state\":\"STALE\"}");
        assert json.contains("{\"ip\":\"192.168.42.14\",\"mac\":\"02:11:22:33:44:55\",\"iface\":\"rndis0\",\"state\":\"DELAY\"}");
        assert json.contains("{\"ip\":\"fe80::9999\",\"mac\":\"06:aa:bb:cc:dd:01\",\"iface\":\"swlan0\",\"state\":\"REACHABLE\"}");
        assert json.contains("{\"ip\":\"192.168.43.88\",\"mac\":\"10:20:30:40:50:60\",\"iface\":\"wlan1\",\"state\":\"REACHABLE\"}");
        assert json.contains("{\"ip\":\"192.168.44.10\",\"mac\":\"de:ad:be:ef:00:01\",\"iface\":\"eth0\",\"state\":\"PERMANENT\"}");
        assert !json.contains("rmnet");
        assert !json.contains("00:00:00:00:00:00");
        assert !json.contains("fe80::a8bb:ccff:fedd:eeff");
        assert "[]".equals(NeighborTableReader.parseAndFormatJson("", ""));
        passedTests++;
    }

    private static void testDumpsysVpnOwnerParser() {
        // Case 1: Android 14-16 dumpsys connectivity with NetworkAgentInfo + OwnerUid resolved via callback.
        String dumpsysKeqdroidUid = String.join("\n",
                "Current Networks:",
                "  NetworkAgentInfo{network{100} handle{432902426600} ni{WIFI CONNECTED} "
                        + "nc{[ Transports: WIFI Capabilities: INTERNET&VALIDATED ]}}",
                "  NetworkAgentInfo{network{104} handle{446677008397} ni{VPN CONNECTED} "
                        + "nc{[ Transports: VPN Capabilities: NOT_RESTRICTED&TRUSTED OwnerUid: 10247 AdminUids: [10247] ]} "
                        + "lp{{InterfaceName: tun0 LinkAddresses: [ 172.19.0.1/30 ] DnsAddresses: [ /172.19.0.2 ] MTU: 1400}}}"
        );
        String owner1 = TetheringController.parseVpnOwnerFromDumpsys(
                dumpsysKeqdroidUid,
                uid -> uid == 10247 ? "com.keqdroid.keqdroid" : ""
        );
        assert "com.keqdroid.keqdroid".equals(owner1) : "Expected com.keqdroid.keqdroid, got: " + owner1;

        // Case 2: VPN section explicitly listing VpnConfig / package name without needing UID resolver.
        String dumpsysKeqdroidSection = String.join("\n",
                "Active default network: 100",
                "NetworkAgentInfo{network{105} ni{VPN CONNECTED} nc{[ Transports: VPN ]}}",
                "VPNs:",
                "  0: STATE_CONNECTED mPackage=com.keqdroid.keqdroid mInterface=tun0"
        );
        String owner2 = TetheringController.parseVpnOwnerFromDumpsys(dumpsysKeqdroidSection);
        assert "com.keqdroid.keqdroid".equals(owner2) : "Expected com.keqdroid.keqdroid from VPNs section, got: " + owner2;

        // Case 3: Third-party VPN active (WireGuard).
        String dumpsysOtherVpn = String.join("\n",
                "  NetworkAgentInfo{network{112} ni{VPN CONNECTED} "
                        + "nc{[ Transports: VPN OwnerUid: 10355 ]}}",
                "VPNs:",
                "  0: STATE_CONNECTED Current VPN package: com.wireguard.android mInterface=tun0"
        );
        String owner3 = TetheringController.parseVpnOwnerFromDumpsys(
                dumpsysOtherVpn,
                uid -> uid == 10355 ? "com.wireguard.android" : ""
        );
        assert "com.wireguard.android".equals(owner3) : "Expected com.wireguard.android, got: " + owner3;

        // Case 4: No VPN active (only WIFI and CELLULAR) or disconnected VPN.
        String dumpsysNoVpn = String.join("\n",
                "Current Networks:",
                "  NetworkAgentInfo{network{100} ni{WIFI CONNECTED} nc{[ Transports: WIFI ]}}",
                "  NetworkAgentInfo{network{101} ni{MOBILE CONNECTED} nc{[ Transports: CELLULAR ]}}",
                "  NetworkAgentInfo{network{104} ni{VPN DISCONNECTED} nc{[ Transports: VPN OwnerUid: 10247 ]}}",
                "VPNs:",
                "  0: DISCONNECTED mPackage=com.keqdroid.keqdroid mInterface=null"
        );
        String owner4 = TetheringController.parseVpnOwnerFromDumpsys(
                dumpsysNoVpn,
                uid -> "com.keqdroid.keqdroid"
        );
        assert "".equals(owner4) : "Expected empty owner when VPN is disconnected, got: " + owner4;
        assert "".equals(TetheringController.parseVpnOwnerFromDumpsys(""));
        assert "".equals(TetheringController.parseVpnOwnerFromDumpsys(null));
        passedTests++;
    }

    private static void testValidIfaceNameAndSupportedTetherTypes() {
        assert TestNetworkController.isValidIfaceName("testtun0");
        assert TestNetworkController.isValidIfaceName("vyspot_0");
        assert TestNetworkController.isValidIfaceName("eth0.10");
        assert TestNetworkController.isValidIfaceName("rmnet-data0");

        String[] badIfaces = {
                null,
                "",
                "a_very_long_interface_name_exceeding_32_chars",
                "wlan 0",
                "wlan0;id",
                "../eth0",
                "wlan0\nid",
                "tun0$1",
                "eth0/1"
        };
        for (String bad : badIfaces) {
            assert !TestNetworkController.isValidIfaceName(bad) : "Should reject invalid iface: " + bad;
        }

        assert TetheringController.isSupportedTetherType(HelperProtocol.TETHERING_WIFI);
        assert TetheringController.isSupportedTetherType(HelperProtocol.TETHERING_USB);
        assert TetheringController.isSupportedTetherType(HelperProtocol.TETHERING_ETHERNET);

        assert !TetheringController.isSupportedTetherType(HelperProtocol.TETHERING_STOP_ALL);
        assert !TetheringController.isSupportedTetherType(2);
        assert !TetheringController.isSupportedTetherType(3);
        assert !TetheringController.isSupportedTetherType(4);
        assert !TetheringController.isSupportedTetherType(99);
        passedTests++;
    }

    private static void testShellExecRunAndCapture() {
        ShellExec.ExecResult emptyRes = ShellExec.run(1000);
        assert emptyRes.exitCode == -1;
        assert !emptyRes.isSuccess();

        ShellExec.ExecResult okRes = ShellExec.run(
                2000, "sh", "-c", "printf 'hello_out'; printf 'hello_err' >&2"
        );
        assert okRes.exitCode == 0 : "Expected exitCode=0, got " + okRes.exitCode;
        assert okRes.isSuccess();
        assert "hello_out".equals(okRes.stdout) : "Unexpected stdout: " + okRes.stdout;
        assert "hello_err".equals(okRes.stderr) : "Unexpected stderr: " + okRes.stderr;
        assert "hello_err | hello_out".equals(okRes.combinedSummary());

        ShellExec.ExecResult failRes = ShellExec.run(
                2000, "sh", "-c", "printf 'boom' >&2; exit 42"
        );
        assert failRes.exitCode == 42 : "Expected exitCode=42, got " + failRes.exitCode;
        assert !failRes.isSuccess();
        assert "boom".equals(failRes.stderr);
        assert "boom".equals(failRes.combinedSummary());

        ShellExec.ExecResult missingRes = ShellExec.run(
                2000, "/nonexistent/vyspot_missing_binary_12345"
        );
        assert missingRes.exitCode == -4 : "Expected exitCode=-4, got " + missingRes.exitCode;
        assert !missingRes.isSuccess();

        ShellExec.ExecResult timeoutRes = ShellExec.run(
                150, "sh", "-c", "sleep 2"
        );
        assert timeoutRes.exitCode == -2 : "Expected exitCode=-2 on timeout, got " + timeoutRes.exitCode;
        assert !timeoutRes.isSuccess();
        assert timeoutRes.stderr.contains("timeout");
        passedTests++;
    }

    private static final class FakeTetheringRequest {
    }

    private interface FakeStartCallback {
    }

    private interface FakeStopCallback {
    }

    @SuppressWarnings("unused")
    private static final class FakeDualOverloadTetheringManager {
        public void startTethering(int type, Executor executor, FakeStartCallback cb) {
        }

        public void startTethering(FakeTetheringRequest req, Executor executor, FakeStartCallback cb) {
        }

        public void stopTethering(int type) {
        }

        public void stopTethering(FakeTetheringRequest req, Executor executor, FakeStopCallback cb) {
        }
    }

    @SuppressWarnings("unused")
    private static final class FakeIntOnlyTetheringManager {
        public void startTethering(int type, Executor executor, FakeStartCallback cb) {
        }
    }

    private static void testTetheringMethodOverloadResolution() {
        Method reqMethod = TetheringController.findTetheringMethod(
                FakeDualOverloadTetheringManager.class,
                "startTethering",
                FakeTetheringRequest.class,
                FakeStartCallback.class
        );
        assert reqMethod != null : "Expected TetheringRequest overload to be found";
        assert reqMethod.getParameterTypes()[0] == FakeTetheringRequest.class
                : "Expected FakeTetheringRequest param, got " + reqMethod.getParameterTypes()[0];

        Method intFallback = TetheringController.findTetheringMethod(
                FakeIntOnlyTetheringManager.class,
                "startTethering",
                FakeTetheringRequest.class,
                FakeStartCallback.class
        );
        assert intFallback == null : "int overload must not match FakeTetheringRequest";

        Method intMethod = TetheringController.findTetheringMethod(
                FakeIntOnlyTetheringManager.class,
                "startTethering",
                int.class,
                FakeStartCallback.class
        );
        assert intMethod != null : "Expected int overload fallback to be found";
        assert intMethod.getParameterTypes()[0] == int.class;

        Method stopMethod = TetheringController.findTetheringMethod(
                FakeDualOverloadTetheringManager.class,
                "stopTethering",
                FakeTetheringRequest.class,
                FakeStopCallback.class
        );
        assert stopMethod != null : "Expected stopTethering(Request, Executor, Callback) to be found";
        assert stopMethod.getParameterTypes()[0] == FakeTetheringRequest.class;

        passedTests++;
    }

    @SuppressWarnings("unused")
    private static final class FakeAttributionSource {
        final String packageName;

        FakeAttributionSource(String packageName) {
            this.packageName = packageName;
        }

        public FakeAttributionSource withPackageName(String pkg) {
            return new FakeAttributionSource(pkg);
        }
    }

    @SuppressWarnings("unused")
    private static class FakeBaseContextImpl {
        private FakeAttributionSource mAttributionSource = new FakeAttributionSource("android");
        private String mOpPackageName = "android";

        String attributionPkg() {
            return mAttributionSource.packageName;
        }

        String opPkg() {
            return mOpPackageName;
        }
    }

    private static final class FakeSubContextImpl extends FakeBaseContextImpl {
    }

    private static void testShellContextAttributionAndRetryPolicy() {
        FakeSubContextImpl fakeCtx = new FakeSubContextImpl();
        boolean changed = TetheringController.rebaseContextAttribution(fakeCtx, "com.android.shell");
        assert changed : "Expected rebaseContextAttribution to update fields";
        assert "com.android.shell".equals(fakeCtx.attributionPkg())
                : "Expected mAttributionSource.packageName=com.android.shell, got " + fakeCtx.attributionPkg();
        assert "com.android.shell".equals(fakeCtx.opPkg())
                : "Expected mOpPackageName=com.android.shell, got " + fakeCtx.opPkg();
        assert !TetheringController.rebaseContextAttribution(null, "com.android.shell");
        assert !TetheringController.rebaseContextAttribution(fakeCtx, "");

        assert TetheringController.shouldRetryWithoutEntitlement(
                TestNetworkController.ActionResult.err("onTetheringFailed: code=14 (NO_CHANGE_TETHERING_PERMISSION)")
        );
        assert TetheringController.shouldRetryWithoutEntitlement(
                TestNetworkController.ActionResult.err("startTethering error: SecurityException: denied")
        );
        assert !TetheringController.shouldRetryWithoutEntitlement(
                TestNetworkController.ActionResult.ok("ok")
        );
        assert !TetheringController.shouldRetryWithoutEntitlement(
                TestNetworkController.ActionResult.err("startTethering timed out after 6s (type=0)")
        );
        assert TetheringController.isDuplicateTetheringRequest(
                TestNetworkController.ActionResult.err("onTetheringFailed: code=18 (DUPLICATE_REQUEST)")
        );
        assert !TetheringController.isDuplicateTetheringRequest(
                TestNetworkController.ActionResult.err("onTetheringFailed: code=14 (NO_CHANGE_TETHERING_PERMISSION)")
        );

        passedTests++;
    }

    private static void testTetheringUpstreamAndDownstreamParsing() {
        // Real OPPO Find X9 Ultra (ColorOS 17 / Android 17) dumpsys tethering excerpt with raw cellular upstream.
        String oppoCellularDump = String.join("\n",
                "Tethering:",
                "  Tether state:",
                "    wlan2 - TetheredState - lastError = 0",
                "    Upstream wanted: true",
                "    Current upstream interface(s): [rmnet_data3]",
                "  Hardware offload:",
                "    Current upstream: null",
                "    ForwardedStats:",
                "      testtun10: rx:0 tx:0"
        );
        List<String> upstreams1 = TetheringController.parseUpstreamInterfaces(oppoCellularDump);
        assert upstreams1.size() == 1 && "rmnet_data3".equals(upstreams1.get(0))
                : "Expected [rmnet_data3], got " + upstreams1;
        assert !TetheringController.isUpstreamExclusiveTo(upstreams1, "testtun10");

        List<String> tethered1 = TetheringController.parseTetheredInterfaces(oppoCellularDump);
        assert tethered1.size() == 1 && "wlan2".equals(tethered1.get(0))
                : "Expected [wlan2], got " + tethered1;
        assert TetheringController.hasActiveDownstreamForType(tethered1, HelperProtocol.TETHERING_WIFI);
        assert !TetheringController.hasActiveDownstreamForType(tethered1, HelperProtocol.TETHERING_USB);
        assert !TetheringController.hasActiveDownstreamForType(tethered1, HelperProtocol.TETHERING_ETHERNET);

        // Verified testtun10 upstream with Wi-Fi + USB tethered and a stale Hardware offload line.
        String verifiedTestDump = String.join("\n",
                "  Tether state:",
                "    wlan2 - TetheredState - lastError = 0",
                "    rndis0 - TetheredState - lastError = 0",
                "    Upstream wanted: true",
                "    Current upstream interface(s): [testtun10]",
                "  Hardware offload:",
                "    Current upstream: rmnet_data3"
        );
        List<String> upstreams2 = TetheringController.parseUpstreamInterfaces(verifiedTestDump);
        assert upstreams2.size() == 1 && "testtun10".equals(upstreams2.get(0))
                : "Expected [testtun10], got " + upstreams2;
        assert TetheringController.isUpstreamExclusiveTo(upstreams2, "testtun10");
        assert !TetheringController.isUpstreamExclusiveTo(upstreams2, "testtun11");

        List<String> tethered2 = TetheringController.parseTetheredInterfaces(verifiedTestDump);
        assert tethered2.size() == 2;
        assert TetheringController.hasActiveDownstreamForType(tethered2, HelperProtocol.TETHERING_WIFI);
        assert TetheringController.hasActiveDownstreamForType(tethered2, HelperProtocol.TETHERING_USB);

        // Mixed upstream (leak risk) must fail exclusivity check.
        String mixedDump = "    Current upstream interface(s): [testtun10, rmnet_data3]\n";
        List<String> upstreamsMixed = TetheringController.parseUpstreamInterfaces(mixedDump);
        assert upstreamsMixed.size() == 2;
        assert !TetheringController.isUpstreamExclusiveTo(upstreamsMixed, "testtun10");

        // Empty / null handling.
        assert TetheringController.parseUpstreamInterfaces("").isEmpty();
        assert TetheringController.parseUpstreamInterfaces(null).isEmpty();
        assert TetheringController.parseTetheredInterfaces("").isEmpty();
        assert !TetheringController.isUpstreamExclusiveTo(List.of(), "testtun10");
        assert TestNetworkController.resolveTransportTest() == 7;
        assert "192.0.2.2".equals(TestNetworkController.TUN_IPV4_ADDRESS);
        assert TestNetworkController.TUN_IPV4_PREFIX == 24;

        passedTests++;
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException was not thrown");
    }
}
