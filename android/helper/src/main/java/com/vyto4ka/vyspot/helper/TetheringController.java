package com.vyto4ka.vyspot.helper;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.ResultReceiver;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Controls Android system tethering (`setPreferTestNetworks`, `startTethering`, `stopTethering`),
 * resolves active `TRANSPORT_VPN` owner package, and grants `WRITE_SECURE_SETTINGS`.
 */
public final class TetheringController {

    public static final String KEQDROID_PACKAGE = "com.keqdroid.keqdroid";
    public static final String PERMISSION_WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS";

    private static final long TETHERING_CALLBACK_TIMEOUT_SECONDS = 6L;
    private static final long DOWNSTREAM_STOP_WAIT_MS = 3_500L;
    private static final long DOWNSTREAM_STOP_SETTLE_MS = 400L;
    private static final long UPSTREAM_VERIFY_TIMEOUT_MS = 8_000L;
    private static final long UPSTREAM_RETRY_VERIFY_TIMEOUT_MS = 6_000L;
    private static final long DUMPSYS_POLL_INTERVAL_MS = 350L;
    private static final int CONNECTIVITY_SCOPE_GLOBAL = 1;

    private static final Pattern PACKAGE_NAME_PATTERN = Pattern.compile(
            "^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$"
    );

    private static final Pattern OWNER_UID_PATTERN = Pattern.compile(
            "(?:OwnerUid|ownerUid|mOwnerUID)\\s*[:=]\\s*(-?\\d+)"
    );

    private static final Pattern ADMIN_UIDS_PATTERN = Pattern.compile(
            "AdminUids\\s*[:=]\\s*\\[\\s*(\\d+)"
    );

    private static final Pattern VPN_PACKAGE_KV_PATTERN = Pattern.compile(
            "(?:Current VPN package|mPackage|Package|package|user)\\s*[:=]\\s*([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+)"
    );

    private static final Pattern UID_PACKAGE_MAP_PATTERN = Pattern.compile(
            "package:([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+)\\s+uid:(\\d+)"
    );

    private static final Pattern TETHERED_STATE_PATTERN = Pattern.compile(
            "^\\s*([a-zA-Z0-9_.-]+)\\s+-\\s+TetheredState\\s+-"
    );

    private static final Pattern UPSTREAM_IFACE_PATTERN = Pattern.compile(
            "\\b(testtun\\d+|wlan\\d+|rmnet[a-z_]*\\d*|ccmni\\d*|eth\\d+|ap\\d+|swlan\\d+|tun\\d+)\\b"
    );

    private static final String[] UPSTREAM_LINE_PREFIXES = {
            "current upstream interface(s):",
            "current upstream:",
            "selected upstream:",
            "upstream network:",
            "mcurrentupstream"
    };

    private final Context systemContext;
    private volatile Context shellContext;
    private final Set<Integer> activeSessionTypes = new LinkedHashSet<>();
    private volatile boolean preferTestActive = false;
    private volatile boolean startedViaWifiManager = false;

    public TetheringController(Context systemContext) {
        this.systemContext = systemContext;
    }

    public static boolean isValidPackageName(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255) {
            return false;
        }
        return PACKAGE_NAME_PATTERN.matcher(pkg).matches();
    }

    public static boolean isSupportedTetherType(int type) {
        return type == HelperProtocol.TETHERING_WIFI
                || type == HelperProtocol.TETHERING_USB
                || type == HelperProtocol.TETHERING_ETHERNET;
    }

    public synchronized TestNetworkController.ActionResult setPreferTestNetworks(boolean prefer) {
        Object tm = getTetheringManager();
        if (tm == null) {
            return TestNetworkController.ActionResult.err("TetheringManager service unavailable");
        }

        if (prefer) {
            // Clear any stale preferTestNetworks=true flag before setting true so AOSP Tethering
            // does not treat it as a no-op and properly re-evaluates TRANSPORT_TEST upstreams.
            invokePreferTestNetworksRaw(tm, false);
        }

        TestNetworkController.ActionResult res = invokePreferTestNetworksRaw(tm, prefer);
        if (res.ok) {
            preferTestActive = prefer;
        }
        return res;
    }

    private TestNetworkController.ActionResult invokePreferTestNetworksRaw(Object tm, boolean prefer) {
        // 1. Direct method on TetheringManager instance (Android 12L/13+ & Mainline Tethering APEX).
        for (Method m : ProbeRunner.getAllMethods(tm.getClass())) {
            if ("setPreferTestNetworks".equals(m.getName())
                    && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == boolean.class) {
                try {
                    m.setAccessible(true);
                    m.invoke(tm, prefer);
                    return TestNetworkController.ActionResult.ok("ok");
                } catch (Throwable t) {
                    Throwable cause = TestNetworkController.unwrapThrowable(t);
                    return TestNetworkController.ActionResult.err(
                            "setPreferTestNetworks failed: " + formatError(cause)
                    );
                }
            }
        }

        // 2. Fallback: internal ITetheringConnector field/getter on TetheringManager.
        try {
            Object connector = extractInternalConnector(tm);
            if (connector != null && invokeConnectorPreferTestNetworks(connector, prefer)) {
                return TestNetworkController.ActionResult.ok("ok");
            }
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err(
                    "connector.setPreferTestNetworks failed: " + formatError(cause)
            );
        }

        return TestNetworkController.ActionResult.err("setPreferTestNetworks API not found on TetheringManager");
    }

    public synchronized void resetPreferTestNetworksSafe() {
        try {
            if (preferTestActive || getTetheringManager() != null) {
                setPreferTestNetworks(false);
            }
        } catch (Throwable ignored) {
        } finally {
            preferTestActive = false;
        }
    }

    static boolean shouldRetryWithoutEntitlement(TestNetworkController.ActionResult res) {
        if (res == null || res.ok || res.message == null) {
            return false;
        }
        return res.message.contains("SecurityException")
                || res.message.contains("NO_CHANGE_TETHERING_PERMISSION")
                || res.message.contains("code=14");
    }

    static boolean isDuplicateTetheringRequest(TestNetworkController.ActionResult res) {
        if (res == null || res.ok || res.message == null) {
            return false;
        }
        return res.message.contains("DUPLICATE_REQUEST") || res.message.contains("code=18");
    }

    public synchronized TestNetworkController.ActionResult startTethering(int type) {
        return startTethering(type, null);
    }

    public synchronized TestNetworkController.ActionResult startTethering(
            int type,
            String expectedUpstreamIface
    ) {
        if (!isSupportedTetherType(type)) {
            return TestNetworkController.ActionResult.err("Unsupported tethering type: " + type);
        }

        boolean verifyTestUpstream = preferTestActive
                && expectedUpstreamIface != null
                && !expectedUpstreamIface.isEmpty();

        // If this downstream is already tethered (e.g. hotspot already running on cellular rmnet_data),
        // stop it first so AOSP Tethering re-runs upstream selection onto testtunN.
        if (verifyTestUpstream) {
            String preDump = readTetheringDump();
            if (hasActiveDownstreamForType(parseTetheredInterfaces(preDump), type)) {
                stopDownstreamAndWait(type);
            }
        }

        TestNetworkController.ActionResult startRes = startTetheringOnce(type);
        if (isDuplicateTetheringRequest(startRes)) {
            stopDownstreamAndWait(type);
            startRes = startTetheringOnce(type);
        }
        if (!startRes.ok) {
            return startRes;
        }

        if (!verifyTestUpstream) {
            return startRes;
        }

        UpstreamCheckResult check = awaitExpectedUpstream(expectedUpstreamIface, type, UPSTREAM_VERIFY_TIMEOUT_MS);
        if (check.verified) {
            return TestNetworkController.ActionResult.ok("ok (upstream=" + expectedUpstreamIface + ")");
        }

        // If tethering kept an old upstream (e.g. rmnet_data3) or hasn't bound to testtunN yet,
        // perform one clean restart cycle with preferTestNetworks refreshed.
        if (type == HelperProtocol.TETHERING_WIFI || !check.liveUpstreams.isEmpty()) {
            stopDownstreamAndWait(type);
            setPreferTestNetworks(true);
            TestNetworkController.ActionResult retryStart = startTetheringOnce(type);
            if (!retryStart.ok) {
                return retryStart;
            }
            check = awaitExpectedUpstream(expectedUpstreamIface, type, UPSTREAM_RETRY_VERIFY_TIMEOUT_MS);
            if (check.verified) {
                return TestNetworkController.ActionResult.ok("ok (upstream=" + expectedUpstreamIface + ", restarted)");
            }
        }

        // For wired channels (USB/Ethernet) with no cable/link yet, allow startup to continue
        // as long as no non-test upstream is actively selected.
        if (type != HelperProtocol.TETHERING_WIFI
                && check.liveUpstreams.isEmpty()
                && !hasActiveDownstreamForType(check.tetheredIfaces, type)) {
            return TestNetworkController.ActionResult.ok("ok (awaiting downstream link)");
        }

        // Refuse to leave tethering running on a raw non-test upstream (would leak traffic outside VPN).
        stopDownstreamAndWait(type);
        activeSessionTypes.remove(type);
        return TestNetworkController.ActionResult.err(
                "Upstream did not switch to " + expectedUpstreamIface
                        + " (tethering reports: " + check.liveUpstreams
                        + ", tethered: " + check.tetheredIfaces + ")"
        );
    }

    private TestNetworkController.ActionResult startTetheringOnce(int type) {
        Object tm = getTetheringManager();
        if (tm != null) {
            TestNetworkController.ActionResult res = startViaTetheringManager(tm, type, true);
            if (shouldRetryWithoutEntitlement(res)) {
                // Retry without setExemptFromEntitlementCheck / setConnectivityScope
                // in case OEM shell lacks TETHER_PRIVILEGED and relies on WRITE_SETTINGS.
                res = startViaTetheringManager(tm, type, false);
            }
            if (res.ok) {
                startedViaWifiManager = false;
                activeSessionTypes.add(type);
                return res;
            }
            if (type == HelperProtocol.TETHERING_WIFI && shouldRetryWithoutEntitlement(res)) {
                TestNetworkController.ActionResult wifiRes = startViaWifiManagerSoftAp();
                if (wifiRes.ok) {
                    startedViaWifiManager = true;
                    activeSessionTypes.add(type);
                    return wifiRes;
                }
                return TestNetworkController.ActionResult.err(
                        res.message + "; WifiManager fallback failed: " + wifiRes.message
                );
            }
            return res;
        }

        if (type == HelperProtocol.TETHERING_WIFI) {
            TestNetworkController.ActionResult wifiRes = startViaWifiManagerSoftAp();
            if (wifiRes.ok) {
                startedViaWifiManager = true;
                activeSessionTypes.add(type);
                return wifiRes;
            }
        }

        // Fallback for API 26-29: ConnectivityManager / IConnectivityManager.
        TestNetworkController.ActionResult legacyRes = startViaLegacyConnectivityManager(type);
        if (legacyRes.ok) {
            activeSessionTypes.add(type);
        }
        return legacyRes;
    }

    private void stopDownstreamAndWait(int type) {
        stopSingleTetheringType(type);
        if (waitUntilDownstreamInactive(type, 1_800L)) {
            sleepQuietly(DOWNSTREAM_STOP_SETTLE_MS);
            return;
        }
        if (type == HelperProtocol.TETHERING_WIFI) {
            // TetheringManager.stopTethering(int) is fire-and-forget void and can be ignored on OEM ROMs;
            // explicitly stop SoftAP via WifiManager as well.
            stopViaWifiManagerSoftAp();
            waitUntilDownstreamInactive(type, DOWNSTREAM_STOP_WAIT_MS);
            sleepQuietly(DOWNSTREAM_STOP_SETTLE_MS);
        }
    }

    private boolean waitUntilDownstreamInactive(int type, long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(300L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            String dump = readTetheringDump();
            if (!dump.isEmpty() && !hasActiveDownstreamForType(parseTetheredInterfaces(dump), type)) {
                return true;
            }
            sleepQuietly(DUMPSYS_POLL_INTERVAL_MS);
        }
        String finalDump = readTetheringDump();
        return !finalDump.isEmpty() && !hasActiveDownstreamForType(parseTetheredInterfaces(finalDump), type);
    }

    private static final class UpstreamCheckResult {
        final boolean verified;
        final List<String> liveUpstreams;
        final List<String> tetheredIfaces;

        UpstreamCheckResult(boolean verified, List<String> liveUpstreams, List<String> tetheredIfaces) {
            this.verified = verified;
            this.liveUpstreams = liveUpstreams;
            this.tetheredIfaces = tetheredIfaces;
        }
    }

    private UpstreamCheckResult awaitExpectedUpstream(String expectedIface, int type, long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(1_000L, timeoutMs);
        List<String> lastUpstreams = Collections.emptyList();
        List<String> lastTethered = Collections.emptyList();

        while (System.currentTimeMillis() < deadline) {
            String dump = readTetheringDump();
            if (!dump.isEmpty()) {
                lastTethered = parseTetheredInterfaces(dump);
                List<String> parsedUpstreams = parseUpstreamInterfaces(dump);
                lastUpstreams = filterLiveInterfaces(parsedUpstreams, expectedIface);
                if (isUpstreamExclusiveTo(lastUpstreams, expectedIface)) {
                    return new UpstreamCheckResult(true, lastUpstreams, lastTethered);
                }
            }
            sleepQuietly(DUMPSYS_POLL_INTERVAL_MS);
        }
        return new UpstreamCheckResult(false, lastUpstreams, lastTethered);
    }

    private static List<String> filterLiveInterfaces(List<String> ifaces, String ownedIface) {
        if (ifaces == null || ifaces.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> live = new ArrayList<>(ifaces.size());
        for (String iface : ifaces) {
            if (iface.equals(ownedIface) || interfaceExistsInSysfs(iface)) {
                live.add(iface);
            }
        }
        return live;
    }

    private static boolean interfaceExistsInSysfs(String iface) {
        try {
            File netDir = new File("/sys/class/net");
            if (!netDir.isDirectory()) {
                return true;
            }
            return new File(netDir, iface).exists();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String readTetheringDump() {
        ShellExec.ExecResult res = ShellExec.run(3000, "dumpsys", "tethering");
        return res.stdout != null ? res.stdout : "";
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static List<String> parseUpstreamInterfaces(String dumpsys) {
        if (dumpsys == null || dumpsys.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> primary = new LinkedHashSet<>();
        Set<String> fallback = new LinkedHashSet<>();
        boolean sawPrimaryLine = false;

        String[] lines = dumpsys.split("\\r?\\n");
        for (String raw : lines) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String lower = trimmed.toLowerCase(Locale.US);
            if (lower.startsWith("current upstream interface(s):")) {
                sawPrimaryLine = true;
                Matcher m = UPSTREAM_IFACE_PATTERN.matcher(trimmed);
                while (m.find()) {
                    primary.add(m.group(1));
                }
                continue;
            }
            boolean matchesFallback = false;
            for (int i = 1; i < UPSTREAM_LINE_PREFIXES.length; i++) {
                if (lower.startsWith(UPSTREAM_LINE_PREFIXES[i])) {
                    matchesFallback = true;
                    break;
                }
            }
            if (!matchesFallback) {
                continue;
            }
            Matcher m = UPSTREAM_IFACE_PATTERN.matcher(trimmed);
            while (m.find()) {
                fallback.add(m.group(1));
            }
        }
        return new ArrayList<>(sawPrimaryLine ? primary : fallback);
    }

    static List<String> parseTetheredInterfaces(String dumpsys) {
        if (dumpsys == null || dumpsys.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> found = new LinkedHashSet<>();
        String[] lines = dumpsys.split("\\r?\\n");
        for (String line : lines) {
            Matcher m = TETHERED_STATE_PATTERN.matcher(line);
            if (m.find()) {
                found.add(m.group(1));
            }
        }
        return new ArrayList<>(found);
    }

    static boolean hasActiveDownstreamForType(List<String> tetheredIfaces, int type) {
        if (tetheredIfaces == null || tetheredIfaces.isEmpty()) {
            return false;
        }
        for (String iface : tetheredIfaces) {
            if (iface == null) {
                continue;
            }
            String lower = iface.toLowerCase(Locale.US);
            switch (type) {
                case HelperProtocol.TETHERING_WIFI:
                    if (lower.startsWith("wlan")
                            || lower.startsWith("swlan")
                            || lower.startsWith("softap")
                            || lower.startsWith("ap")
                            || lower.startsWith("sap")) {
                        return true;
                    }
                    break;
                case HelperProtocol.TETHERING_USB:
                    if (lower.startsWith("rndis")
                            || lower.startsWith("usb")
                            || lower.startsWith("ncm")) {
                        return true;
                    }
                    break;
                case HelperProtocol.TETHERING_ETHERNET:
                    if (lower.startsWith("eth") || lower.startsWith("en")) {
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }
        return false;
    }

    static boolean isUpstreamExclusiveTo(List<String> observedUpstreams, String expectedIface) {
        if (observedUpstreams == null || observedUpstreams.isEmpty()
                || expectedIface == null || expectedIface.isEmpty()) {
            return false;
        }
        for (String iface : observedUpstreams) {
            if (!expectedIface.equals(iface)) {
                return false;
            }
        }
        return true;
    }

    public synchronized TestNetworkController.ActionResult stopTethering(int type) {
        if (type == HelperProtocol.TETHERING_STOP_ALL) {
            if (activeSessionTypes.isEmpty()) {
                return TestNetworkController.ActionResult.ok("ok");
            }
            List<Integer> toStop = new ArrayList<>(activeSessionTypes);
            List<String> errors = new ArrayList<>();
            for (int activeType : toStop) {
                TestNetworkController.ActionResult res = stopSingleTetheringType(activeType);
                if (activeType == HelperProtocol.TETHERING_WIFI) {
                    String dump = readTetheringDump();
                    if (hasActiveDownstreamForType(parseTetheredInterfaces(dump), activeType)) {
                        stopViaWifiManagerSoftAp();
                    }
                }
                if (res.ok) {
                    activeSessionTypes.remove(activeType);
                } else {
                    errors.add("type=" + activeType + ": " + res.message);
                }
            }
            if (!errors.isEmpty()) {
                return TestNetworkController.ActionResult.err(String.join("; ", errors));
            }
            return TestNetworkController.ActionResult.ok("ok");
        }

        if (!isSupportedTetherType(type)) {
            return TestNetworkController.ActionResult.err("Unsupported tethering type: " + type);
        }

        TestNetworkController.ActionResult res = stopSingleTetheringType(type);
        if (type == HelperProtocol.TETHERING_WIFI) {
            String dump = readTetheringDump();
            if (hasActiveDownstreamForType(parseTetheredInterfaces(dump), type)) {
                stopViaWifiManagerSoftAp();
            }
        }
        if (res.ok) {
            activeSessionTypes.remove(type);
        }
        return res;
    }

    private TestNetworkController.ActionResult startViaTetheringManager(
            Object tm,
            int type,
            boolean tryExemptEntitlement
    ) {
        try {
            Object request = buildTetheringRequest(type, tryExemptEntitlement);
            Class<?> callbackIface = Class.forName("android.net.TetheringManager$StartTetheringCallback");

            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicBoolean started = new AtomicBoolean(false);
            final AtomicInteger errorCode = new AtomicInteger(0);

            Object callbackProxy = Proxy.newProxyInstance(
                    callbackIface.getClassLoader(),
                    new Class<?>[]{callbackIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("onTetheringStarted".equals(name)) {
                                started.set(true);
                                latch.countDown();
                                return null;
                            }
                            if ("onTetheringFailed".equals(name)) {
                                int code = (args != null && args.length > 0 && args[0] instanceof Integer)
                                        ? (Integer) args[0]
                                        : -1;
                                errorCode.set(code);
                                latch.countDown();
                                return null;
                            }
                            if ("equals".equals(name)) {
                                return proxy == (args != null && args.length > 0 ? args[0] : null);
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            if ("toString".equals(name)) {
                                return "VyspotStartTetheringCallback";
                            }
                            return null;
                        }
                    }
            );

            Executor directExecutor = Runnable::run;
            Method startMethod = findTetheringMethod(
                    tm.getClass(), "startTethering", request.getClass(), callbackIface
            );
            Object firstArg = request;
            if (startMethod == null) {
                startMethod = findTetheringMethod(
                        tm.getClass(), "startTethering", int.class, callbackIface
                );
                firstArg = type;
            }
            if (startMethod == null) {
                return TestNetworkController.ActionResult.err("TetheringManager.startTethering method not found");
            }
            startMethod.setAccessible(true);
            startMethod.invoke(tm, firstArg, directExecutor, callbackProxy);

            boolean completed = latch.await(TETHERING_CALLBACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!completed) {
                return TestNetworkController.ActionResult.err(
                        "startTethering timed out after " + TETHERING_CALLBACK_TIMEOUT_SECONDS + "s (type=" + type + ")"
                );
            }
            if (started.get()) {
                return TestNetworkController.ActionResult.ok("ok");
            }
            int code = errorCode.get();
            return TestNetworkController.ActionResult.err(
                    "onTetheringFailed: code=" + code + " (" + describeTetherError(code) + ")"
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestNetworkController.ActionResult.err("startTethering interrupted");
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err("startTethering error: " + formatError(cause));
        }
    }

    private TestNetworkController.ActionResult stopSingleTetheringType(int type) {
        if (type == HelperProtocol.TETHERING_WIFI && startedViaWifiManager) {
            TestNetworkController.ActionResult wifiStop = stopViaWifiManagerSoftAp();
            if (wifiStop.ok) {
                startedViaWifiManager = false;
                return wifiStop;
            }
        }

        Object tm = getTetheringManager();
        if (tm != null) {
            // 1. Classic stopTethering(int type) on TetheringManager.
            for (Method m : ProbeRunner.getAllMethods(tm.getClass())) {
                if ("stopTethering".equals(m.getName())
                        && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == int.class) {
                    try {
                        m.setAccessible(true);
                        m.invoke(tm, type);
                        return TestNetworkController.ActionResult.ok("ok");
                    } catch (Throwable t) {
                        Throwable cause = TestNetworkController.unwrapThrowable(t);
                        if (type == HelperProtocol.TETHERING_WIFI) {
                            TestNetworkController.ActionResult wifiStop = stopViaWifiManagerSoftAp();
                            if (wifiStop.ok) {
                                startedViaWifiManager = false;
                                return wifiStop;
                            }
                        }
                        return TestNetworkController.ActionResult.err("stopTethering failed: " + formatError(cause));
                    }
                }
            }

            // 2. Android 16+ stopTethering(TetheringRequest, Executor, StopTetheringCallback).
            try {
                Object request = buildTetheringRequest(type, false);
                Class<?> stopCbIface = Class.forName("android.net.TetheringManager$StopTetheringCallback");
                Method stopReqMethod = findTetheringMethod(
                        tm.getClass(), "stopTethering", request.getClass(), stopCbIface
                );
                if (stopReqMethod != null) {
                    final CountDownLatch latch = new CountDownLatch(1);
                    final AtomicInteger failCode = new AtomicInteger(0);
                    Object cbProxy = Proxy.newProxyInstance(
                            stopCbIface.getClassLoader(),
                            new Class<?>[]{stopCbIface},
                            (proxy, method, args) -> {
                                String name = method.getName();
                                if ("onStopTetheringSucceeded".equals(name)) {
                                    latch.countDown();
                                    return null;
                                }
                                if ("onStopTetheringFailed".equals(name)) {
                                    int c = (args != null && args.length > 0 && args[0] instanceof Integer)
                                            ? (Integer) args[0]
                                            : -1;
                                    failCode.set(c);
                                    latch.countDown();
                                    return null;
                                }
                                if ("equals".equals(name)) {
                                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                                }
                                if ("hashCode".equals(name)) {
                                    return System.identityHashCode(proxy);
                                }
                                if ("toString".equals(name)) {
                                    return "VyspotStopTetheringCallback";
                                }
                                return null;
                            }
                    );
                    Executor directExecutor = Runnable::run;
                    stopReqMethod.setAccessible(true);
                    stopReqMethod.invoke(tm, request, directExecutor, cbProxy);
                    latch.await(TETHERING_CALLBACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    if (failCode.get() != 0) {
                        if (type == HelperProtocol.TETHERING_WIFI) {
                            TestNetworkController.ActionResult wifiStop = stopViaWifiManagerSoftAp();
                            if (wifiStop.ok) {
                                startedViaWifiManager = false;
                                return wifiStop;
                            }
                        }
                        return TestNetworkController.ActionResult.err(
                                "onStopTetheringFailed: code=" + failCode.get()
                        );
                    }
                    return TestNetworkController.ActionResult.ok("ok");
                }
            } catch (Throwable t) {
                Throwable cause = TestNetworkController.unwrapThrowable(t);
                if (type == HelperProtocol.TETHERING_WIFI) {
                    TestNetworkController.ActionResult wifiStop = stopViaWifiManagerSoftAp();
                    if (wifiStop.ok) {
                        startedViaWifiManager = false;
                        return wifiStop;
                    }
                }
                return TestNetworkController.ActionResult.err("stopTethering error: " + formatError(cause));
            }
        }

        return stopViaLegacyConnectivityManager(type);
    }

    private static Object buildTetheringRequest(int type, boolean tryExemptEntitlement) throws Exception {
        Class<?> builderClass = Class.forName("android.net.TetheringManager$TetheringRequest$Builder");
        Constructor<?> ctor = builderClass.getConstructor(int.class);
        Object builder = ctor.newInstance(type);

        invokeBooleanBuilderSetterIfPresent(builder, "setShouldShowEntitlementUi", false);
        if (tryExemptEntitlement) {
            invokeBooleanBuilderSetterIfPresent(builder, "setExemptFromEntitlementCheck", true);
            try {
                Method setScope = builder.getClass().getMethod("setConnectivityScope", int.class);
                setScope.invoke(builder, CONNECTIVITY_SCOPE_GLOBAL);
            } catch (Throwable ignored) {
            }
        }

        Method buildMethod = builderClass.getMethod("build");
        return buildMethod.invoke(builder);
    }

    private static void invokeBooleanBuilderSetterIfPresent(Object builder, String methodName, boolean value) {
        for (Method m : ProbeRunner.getAllMethods(builder.getClass())) {
            if (methodName.equals(m.getName())
                    && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == boolean.class) {
                try {
                    m.setAccessible(true);
                    m.invoke(builder, value);
                } catch (Throwable ignored) {
                }
                return;
            }
        }
    }

    private TestNetworkController.ActionResult startViaLegacyConnectivityManager(int type) {
        try {
            IBinder cmBinder = TestNetworkController.getSystemServiceBinder("connectivity");
            if (cmBinder == null) {
                return TestNetworkController.ActionResult.err("IConnectivityManager unavailable");
            }
            Class<?> icmStub = Class.forName("android.net.IConnectivityManager$Stub");
            Object icm = icmStub.getMethod("asInterface", IBinder.class).invoke(null, cmBinder);
            if (icm == null) {
                return TestNetworkController.ActionResult.err("IConnectivityManager.asInterface returned null");
            }

            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicInteger resultCode = new AtomicInteger(-1);
            ResultReceiver receiver = new ResultReceiver(null) {
                @Override
                protected void onReceiveResult(int code, Bundle resultData) {
                    resultCode.set(code);
                    latch.countDown();
                }
            };

            String callerPkg = resolveCallerPackage();
            for (Method m : ProbeRunner.getAllMethods(icm.getClass())) {
                if (!"startTethering".equals(m.getName())) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 4
                        && p[0] == int.class
                        && ResultReceiver.class.isAssignableFrom(p[1])
                        && p[2] == boolean.class
                        && p[3] == String.class) {
                    m.invoke(icm, type, receiver, false, callerPkg);
                    boolean done = latch.await(TETHERING_CALLBACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    if (!done) {
                        return TestNetworkController.ActionResult.err("legacy startTethering timeout");
                    }
                    return resultCode.get() == 0
                            ? TestNetworkController.ActionResult.ok("ok")
                            : TestNetworkController.ActionResult.err("legacy startTethering code=" + resultCode.get());
                }
                if (p.length == 3
                        && p[0] == int.class
                        && ResultReceiver.class.isAssignableFrom(p[1])
                        && p[2] == boolean.class) {
                    m.invoke(icm, type, receiver, false);
                    boolean done = latch.await(TETHERING_CALLBACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    if (!done) {
                        return TestNetworkController.ActionResult.err("legacy startTethering timeout");
                    }
                    return resultCode.get() == 0
                            ? TestNetworkController.ActionResult.ok("ok")
                            : TestNetworkController.ActionResult.err("legacy startTethering code=" + resultCode.get());
                }
            }

            if (type == HelperProtocol.TETHERING_USB) {
                for (Method m : ProbeRunner.getAllMethods(icm.getClass())) {
                    if ("setUsbTethering".equals(m.getName())) {
                        Class<?>[] p = m.getParameterTypes();
                        if (p.length == 2 && p[0] == boolean.class && p[1] == String.class) {
                            int rc = (Integer) m.invoke(icm, true, callerPkg);
                            return rc == 0
                                    ? TestNetworkController.ActionResult.ok("ok")
                                    : TestNetworkController.ActionResult.err("setUsbTethering rc=" + rc);
                        }
                        if (p.length == 1 && p[0] == boolean.class) {
                            int rc = (Integer) m.invoke(icm, true);
                            return rc == 0
                                    ? TestNetworkController.ActionResult.ok("ok")
                                    : TestNetworkController.ActionResult.err("setUsbTethering rc=" + rc);
                        }
                    }
                }
            }
            return TestNetworkController.ActionResult.err("No legacy startTethering signature found");
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err("legacy startTethering error: " + formatError(cause));
        }
    }

    private TestNetworkController.ActionResult stopViaLegacyConnectivityManager(int type) {
        try {
            if (systemContext != null) {
                ConnectivityManager cm = (ConnectivityManager) systemContext.getSystemService(
                        Context.CONNECTIVITY_SERVICE
                );
                if (cm != null) {
                    for (Method m : ProbeRunner.getAllMethods(cm.getClass())) {
                        if ("stopTethering".equals(m.getName())
                                && m.getParameterTypes().length == 1
                                && m.getParameterTypes()[0] == int.class) {
                            m.setAccessible(true);
                            m.invoke(cm, type);
                            return TestNetworkController.ActionResult.ok("ok");
                        }
                    }
                }
            }

            IBinder cmBinder = TestNetworkController.getSystemServiceBinder("connectivity");
            if (cmBinder != null) {
                Class<?> icmStub = Class.forName("android.net.IConnectivityManager$Stub");
                Object icm = icmStub.getMethod("asInterface", IBinder.class).invoke(null, cmBinder);
                if (icm != null) {
                    String callerPkg = resolveCallerPackage();
                    for (Method m : ProbeRunner.getAllMethods(icm.getClass())) {
                        if ("stopTethering".equals(m.getName())) {
                            Class<?>[] p = m.getParameterTypes();
                            if (p.length == 2 && p[0] == int.class && p[1] == String.class) {
                                m.invoke(icm, type, callerPkg);
                                return TestNetworkController.ActionResult.ok("ok");
                            }
                            if (p.length == 1 && p[0] == int.class) {
                                m.invoke(icm, type);
                                return TestNetworkController.ActionResult.ok("ok");
                            }
                        }
                    }
                }
            }
            return TestNetworkController.ActionResult.err("No legacy stopTethering signature found");
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err("legacy stopTethering error: " + formatError(cause));
        }
    }

    /**
     * Resolves the package name owning the currently active `TRANSPORT_VPN` network, or `""` if none.
     */
    @SuppressWarnings("deprecation")
    public String getVpnOwnerPackage() {
        // 1. Live ConnectivityManager + NetworkCapabilities.getOwnerUid() + PackageManager.
        if (systemContext != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) systemContext.getSystemService(
                        Context.CONNECTIVITY_SERVICE
                );
                if (cm != null) {
                    Network[] networks = cm.getAllNetworks();
                    if (networks != null) {
                        for (Network net : networks) {
                            if (net == null) {
                                continue;
                            }
                            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                                int ownerUid = extractOwnerUid(caps);
                                if (ownerUid > 0) {
                                    String pkg = resolvePackageForUid(ownerUid);
                                    if (!pkg.isEmpty()) {
                                        return pkg;
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. IConnectivityManager.getVpnConfig(userId) -> VpnConfig.user.
        try {
            IBinder cmBinder = TestNetworkController.getSystemServiceBinder("connectivity");
            if (cmBinder != null) {
                Class<?> icmStub = Class.forName("android.net.IConnectivityManager$Stub");
                Object icm = icmStub.getMethod("asInterface", IBinder.class).invoke(null, cmBinder);
                if (icm != null) {
                    for (Method m : ProbeRunner.getAllMethods(icm.getClass())) {
                        if ("getVpnConfig".equals(m.getName())
                                && m.getParameterTypes().length == 1
                                && m.getParameterTypes()[0] == int.class) {
                            Object vpnCfg = m.invoke(icm, 0);
                            if (vpnCfg != null) {
                                Field userField = vpnCfg.getClass().getField("user");
                                Object val = userField.get(vpnCfg);
                                if (val instanceof String && isValidPackageName((String) val)) {
                                    return (String) val;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. Fallback: parse `dumpsys connectivity`.
        ShellExec.ExecResult dump = ShellExec.run(4000, "dumpsys", "connectivity");
        if (!dump.stdout.isEmpty()) {
            return parseVpnOwnerFromDumpsys(dump.stdout, this::resolvePackageForUid);
        }
        return "";
    }

    /**
     * Pure parser extracting active `TRANSPORT_VPN` owner package from `dumpsys connectivity` text.
     */
    public static String parseVpnOwnerFromDumpsys(String dumpsys) {
        return parseVpnOwnerFromDumpsys(dumpsys, null);
    }

    /**
     * Pure parser extracting active `TRANSPORT_VPN` owner package or resolving `OwnerUid` via callback.
     */
    public static String parseVpnOwnerFromDumpsys(String dumpsys, IntFunction<String> uidToPackageResolver) {
        if (dumpsys == null || dumpsys.isEmpty()) {
            return "";
        }

        Map<Integer, String> inlineUidMap = parseInlineUidPackages(dumpsys);
        String[] lines = dumpsys.split("\\r?\\n");

        boolean hasConnectedVpnAgent = false;
        int detectedVpnUid = -1;
        String detectedAgentPackage = "";

        // Pass 1: inspect NetworkAgentInfo lines / blocks carrying Transports: VPN.
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!containsVpnTransport(line)) {
                continue;
            }

            StringBuilder block = new StringBuilder(line);
            int start = Math.max(0, i - 2);
            int end = Math.min(lines.length - 1, i + 8);
            for (int j = start; j <= end; j++) {
                if (j != i) {
                    block.append('\n').append(lines[j]);
                }
            }
            String window = block.toString();
            if (isExplicitlyDisconnectedVpn(line) && !line.contains("CONNECTED")) {
                continue;
            }
            if (window.contains("DISCONNECTED") && !window.contains(" VPN CONNECTED")
                    && !window.contains("state: CONNECTED") && !window.contains("CONNECTED/CONNECTED")) {
                continue;
            }

            hasConnectedVpnAgent = true;

            String pkgInAgent = extractPackageFromText(line);
            if (pkgInAgent.isEmpty()) {
                pkgInAgent = extractPackageFromText(window);
            }
            if (!pkgInAgent.isEmpty()) {
                detectedAgentPackage = pkgInAgent;
                if (KEQDROID_PACKAGE.equals(pkgInAgent)) {
                    return pkgInAgent;
                }
            }

            int uid = extractUidFromText(line);
            if (uid <= 0) {
                uid = extractUidFromText(window);
            }
            if (uid > 0) {
                detectedVpnUid = uid;
            }
        }

        // Pass 2: inspect Vpn / VPNs dump section for active VPN package name.
        String vpnSectionPackage = parseVpnDumpSection(lines, hasConnectedVpnAgent);
        if (KEQDROID_PACKAGE.equals(vpnSectionPackage)) {
            return vpnSectionPackage;
        }
        if (!detectedAgentPackage.isEmpty()) {
            return detectedAgentPackage;
        }
        if (!vpnSectionPackage.isEmpty()) {
            return vpnSectionPackage;
        }

        // Pass 3: resolve numeric OwnerUid if we found a connected VPN NetworkAgent.
        if (hasConnectedVpnAgent && detectedVpnUid > 0) {
            if (inlineUidMap.containsKey(detectedVpnUid)) {
                return inlineUidMap.get(detectedVpnUid);
            }
            if (uidToPackageResolver != null) {
                String resolved = uidToPackageResolver.apply(detectedVpnUid);
                if (isValidPackageName(resolved)) {
                    return resolved;
                }
            }
        }

        return "";
    }

    /**
     * Strictly validates `pkg` and grants `android.permission.WRITE_SECURE_SETTINGS` via `cmd package` or `pm`.
     */
    public TestNetworkController.ActionResult grantWriteSecureSettings(String pkg) {
        if (!isValidPackageName(pkg)) {
            return TestNetworkController.ActionResult.err("Invalid package name rejected");
        }

        ShellExec.ExecResult cmdRes = ShellExec.run(
                4000, "cmd", "package", "grant", pkg, PERMISSION_WRITE_SECURE_SETTINGS
        );
        if (cmdRes.isSuccess()) {
            return TestNetworkController.ActionResult.ok("ok");
        }

        ShellExec.ExecResult pmRes = ShellExec.run(
                4000, "pm", "grant", pkg, PERMISSION_WRITE_SECURE_SETTINGS
        );
        if (pmRes.isSuccess()) {
            return TestNetworkController.ActionResult.ok("ok");
        }

        ShellExec.ExecResult sysCmdRes = ShellExec.run(
                4000, "/system/bin/cmd", "package", "grant", pkg, PERMISSION_WRITE_SECURE_SETTINGS
        );
        if (sysCmdRes.isSuccess()) {
            return TestNetworkController.ActionResult.ok("ok");
        }

        ShellExec.ExecResult sysPmRes = ShellExec.run(
                4000, "/system/bin/pm", "grant", pkg, PERMISSION_WRITE_SECURE_SETTINGS
        );
        if (sysPmRes.isSuccess()) {
            return TestNetworkController.ActionResult.ok("ok");
        }

        return TestNetworkController.ActionResult.err("pm grant failed: " + pmRes.combinedSummary());
    }

    /**
     * Rebases `mAttributionSource` (Android 12+) and `mOpPackageName` (Android 8-11) onto
     * `com.android.shell` so AppOps / TetheringService see a caller package matching UID 2000
     * instead of `"android"` from `ActivityThread.systemMain().getSystemContext()`.
     */
    static boolean rebaseContextAttribution(Object targetContext, String targetPackage) {
        if (targetContext == null || targetPackage == null || targetPackage.isEmpty()) {
            return false;
        }
        boolean updated = false;

        Field attrField = findDeclaredFieldInHierarchy(targetContext.getClass(), "mAttributionSource");
        if (attrField != null) {
            try {
                attrField.setAccessible(true);
                Object current = attrField.get(targetContext);
                if (current != null) {
                    Method withPkg = current.getClass().getMethod("withPackageName", String.class);
                    Object rebased = withPkg.invoke(current, targetPackage);
                    if (rebased != null) {
                        attrField.set(targetContext, rebased);
                        updated = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        Field opPkgField = findDeclaredFieldInHierarchy(targetContext.getClass(), "mOpPackageName");
        if (opPkgField != null) {
            try {
                opPkgField.setAccessible(true);
                opPkgField.set(targetContext, targetPackage);
                updated = true;
            } catch (Throwable ignored) {
            }
        }

        return updated;
    }

    private static Field findDeclaredFieldInHierarchy(Class<?> clazz, String fieldName) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    static Context createShellAttributedContext(Context baseContext) {
        if (baseContext == null) {
            return null;
        }
        String callerPkg = resolveCallerPackage();
        if (!"com.android.shell".equals(callerPkg)) {
            return baseContext;
        }

        Context rebased = null;
        try {
            if (callerPkg.equals(baseContext.getPackageName())) {
                rebased = baseContext;
            }
        } catch (Throwable ignored) {
        }
        if (rebased == null) {
            try {
                rebased = baseContext.createPackageContext(callerPkg, Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable ignored) {
            }
        }
        if (rebased == null) {
            try {
                rebased = baseContext.createPackageContext(callerPkg, 0);
            } catch (Throwable ignored) {
            }
        }
        if (rebased == null) {
            rebased = baseContext;
        }
        rebaseContextAttribution(rebased, callerPkg);
        return rebased;
    }

    private Context getShellAttributedContext() {
        if (systemContext == null) {
            return null;
        }
        Context cached = shellContext;
        if (cached != null) {
            return cached;
        }
        Context rebased = createShellAttributedContext(systemContext);
        shellContext = rebased != null ? rebased : systemContext;
        return shellContext;
    }

    private Object getTetheringManager() {
        Context ctx = getShellAttributedContext();
        if (ctx != null) {
            Object tm = fetchTetheringManagerFromContext(ctx);
            if (tm != null) {
                return tm;
            }
        }
        return fetchTetheringManagerFromContext(systemContext);
    }

    private static Object fetchTetheringManagerFromContext(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            Object byName = ctx.getSystemService("tethering");
            if (byName != null) {
                return byName;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> tmClass = Class.forName("android.net.TetheringManager");
            return ctx.getSystemService(tmClass);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private TestNetworkController.ActionResult startViaWifiManagerSoftAp() {
        try {
            Context ctx = getShellAttributedContext();
            if (ctx == null) {
                return TestNetworkController.ActionResult.err("Context unavailable for WifiManager");
            }
            Object wm = ctx.getSystemService("wifi");
            if (wm == null && systemContext != null && systemContext != ctx) {
                wm = systemContext.getSystemService("wifi");
            }
            if (wm == null) {
                return TestNetworkController.ActionResult.err("WifiManager service unavailable");
            }
            for (Method m : ProbeRunner.getAllMethods(wm.getClass())) {
                if ("startTetheredHotspot".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    m.setAccessible(true);
                    Object result = m.invoke(wm, new Object[]{null});
                    if (Boolean.TRUE.equals(result)) {
                        return TestNetworkController.ActionResult.ok("ok (WifiManager.startTetheredHotspot)");
                    }
                    return TestNetworkController.ActionResult.err(
                            "WifiManager.startTetheredHotspot returned " + result
                    );
                }
            }
            return TestNetworkController.ActionResult.err("WifiManager.startTetheredHotspot method not found");
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err(formatError(cause));
        }
    }

    private TestNetworkController.ActionResult stopViaWifiManagerSoftAp() {
        try {
            Context ctx = getShellAttributedContext();
            if (ctx == null) {
                return TestNetworkController.ActionResult.err("Context unavailable for WifiManager");
            }
            Object wm = ctx.getSystemService("wifi");
            if (wm == null && systemContext != null && systemContext != ctx) {
                wm = systemContext.getSystemService("wifi");
            }
            if (wm == null) {
                return TestNetworkController.ActionResult.err("WifiManager service unavailable");
            }
            for (Method m : ProbeRunner.getAllMethods(wm.getClass())) {
                if ("stopSoftAp".equals(m.getName()) && m.getParameterTypes().length == 0) {
                    m.setAccessible(true);
                    Object result = m.invoke(wm);
                    if (Boolean.TRUE.equals(result)) {
                        return TestNetworkController.ActionResult.ok("ok");
                    }
                    return TestNetworkController.ActionResult.err("WifiManager.stopSoftAp returned " + result);
                }
            }
            return TestNetworkController.ActionResult.err("WifiManager.stopSoftAp method not found");
        } catch (Throwable t) {
            Throwable cause = TestNetworkController.unwrapThrowable(t);
            return TestNetworkController.ActionResult.err(formatError(cause));
        }
    }

    private static Object extractInternalConnector(Object tm) {
        for (Method m : ProbeRunner.getAllMethods(tm.getClass())) {
            if ("getConnector".equals(m.getName()) && m.getParameterTypes().length == 0) {
                try {
                    m.setAccessible(true);
                    Object val = m.invoke(tm);
                    if (val != null) {
                        return val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        Class<?> cur = tm.getClass();
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                if (f.getName().toLowerCase().contains("connector")) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(tm);
                        if (val != null) {
                            return val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private boolean invokeConnectorPreferTestNetworks(Object connector, boolean prefer) throws Exception {
        for (Method m : ProbeRunner.getAllMethods(connector.getClass())) {
            if (!"setPreferTestNetworks".equals(m.getName())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1 && params[0] == boolean.class) {
                m.setAccessible(true);
                m.invoke(connector, prefer);
                return true;
            }
            if (params.length == 2 && params[0] == boolean.class && params[1].isInterface()) {
                final CountDownLatch latch = new CountDownLatch(1);
                final AtomicInteger rc = new AtomicInteger(0);
                Object listener = Proxy.newProxyInstance(
                        params[1].getClassLoader(),
                        new Class<?>[]{params[1]},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("onResult".equals(name)) {
                                if (args != null && args.length > 0 && args[0] instanceof Integer) {
                                    rc.set((Integer) args[0]);
                                }
                                latch.countDown();
                                return null;
                            }
                            if ("asBinder".equals(name)) {
                                return null;
                            }
                            if ("equals".equals(name)) {
                                return proxy == (args != null && args.length > 0 ? args[0] : null);
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            return "VyspotIntResultListener";
                        }
                );
                m.setAccessible(true);
                m.invoke(connector, prefer, listener);
                latch.await(3, TimeUnit.SECONDS);
                if (rc.get() != 0) {
                    throw new IllegalStateException("IIntResultListener error=" + rc.get());
                }
                return true;
            }
        }
        return false;
    }

    private static int extractOwnerUid(NetworkCapabilities caps) {
        try {
            Method m = caps.getClass().getMethod("getOwnerUid");
            Object val = m.invoke(caps);
            if (val instanceof Integer) {
                return (Integer) val;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private String resolvePackageForUid(int uid) {
        if (uid <= 0) {
            return "";
        }
        if (systemContext != null) {
            try {
                PackageManager pm = systemContext.getPackageManager();
                if (pm != null) {
                    String[] pkgs = pm.getPackagesForUid(uid);
                    if (pkgs != null && pkgs.length > 0) {
                        for (String p : pkgs) {
                            if (KEQDROID_PACKAGE.equals(p)) {
                                return p;
                            }
                        }
                        for (String p : pkgs) {
                            if (isValidPackageName(p)) {
                                return p;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        ShellExec.ExecResult res = ShellExec.run(3000, "cmd", "package", "list", "packages", "-U", "--uid", Integer.toString(uid));
        if (res.isSuccess() && !res.stdout.isEmpty()) {
            Map<Integer, String> map = parseInlineUidPackages(res.stdout);
            if (map.containsKey(uid)) {
                return map.get(uid);
            }
        }
        return "";
    }

    private static boolean containsVpnTransport(String line) {
        return line.contains("Transports: VPN")
                || line.contains("Transports: WIFI|VPN")
                || line.contains("Transports: CELLULAR|VPN")
                || line.contains("Transports: ETHERNET|VPN")
                || line.contains("TRANSPORT_VPN")
                || line.contains("ni{VPN ");
    }

    private static boolean isExplicitlyDisconnectedVpn(String line) {
        return line.contains("ni{VPN DISCONNECTED") || line.contains("VPN DISCONNECTED");
    }

    private static int extractUidFromText(String text) {
        Matcher ownerMatcher = OWNER_UID_PATTERN.matcher(text);
        while (ownerMatcher.find()) {
            try {
                int uid = Integer.parseInt(ownerMatcher.group(1));
                if (uid > 0) {
                    return uid;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher adminMatcher = ADMIN_UIDS_PATTERN.matcher(text);
        while (adminMatcher.find()) {
            try {
                int uid = Integer.parseInt(adminMatcher.group(1));
                if (uid >= 10000) {
                    return uid;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private static String extractPackageFromText(String text) {
        Matcher m = VPN_PACKAGE_KV_PATTERN.matcher(text);
        String firstValid = "";
        while (m.find()) {
            String candidate = m.group(1);
            if (!isValidPackageName(candidate) || isSystemNonVpnPackage(candidate)) {
                continue;
            }
            if (KEQDROID_PACKAGE.equals(candidate)) {
                return candidate;
            }
            if (firstValid.isEmpty()) {
                firstValid = candidate;
            }
        }
        return firstValid;
    }

    private static String parseVpnDumpSection(String[] lines, boolean hasConnectedVpnAgent) {
        boolean inVpnSection = false;
        int sectionLinesLeft = 0;
        String candidatePkg = "";
        boolean sectionExplicitlyActive = hasConnectedVpnAgent;

        for (String raw : lines) {
            String trimmed = raw.trim();
            if (trimmed.equals("VPNs:") || trimmed.equals("Vpn:") || trimmed.startsWith("VPNs:")
                    || trimmed.startsWith("Current VPN") || trimmed.startsWith("VpnConfig{")) {
                inVpnSection = true;
                sectionLinesLeft = 25;
            }
            if (!inVpnSection) {
                continue;
            }
            if (sectionLinesLeft-- <= 0) {
                inVpnSection = false;
                continue;
            }
            if (trimmed.contains("STATE_CONNECTED") || trimmed.contains("CONNECTED")
                    || trimmed.contains("mInterface=tun") || trimmed.contains("interface=tun")
                    || trimmed.contains("UnderlyingNetworks")) {
                sectionExplicitlyActive = true;
            }
            if (trimmed.contains("DISCONNECTED") || trimmed.contains("mInterface=null")) {
                if (!hasConnectedVpnAgent) {
                    sectionExplicitlyActive = false;
                    candidatePkg = "";
                }
            }

            String pkg = extractPackageFromText(trimmed);
            if (!pkg.isEmpty()) {
                candidatePkg = pkg;
                if (sectionExplicitlyActive && KEQDROID_PACKAGE.equals(pkg)) {
                    return pkg;
                }
            }
        }
        return sectionExplicitlyActive ? candidatePkg : "";
    }

    private static Map<Integer, String> parseInlineUidPackages(String text) {
        Map<Integer, String> map = new HashMap<>();
        Matcher m = UID_PACKAGE_MAP_PATTERN.matcher(text);
        while (m.find()) {
            String pkg = m.group(1);
            try {
                int uid = Integer.parseInt(m.group(2));
                if (isValidPackageName(pkg)) {
                    if (!map.containsKey(uid) || KEQDROID_PACKAGE.equals(pkg)) {
                        map.put(uid, pkg);
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    private static boolean isSystemNonVpnPackage(String pkg) {
        return "android.net.ConnectivityManager".equals(pkg)
                || "com.android.shell".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || pkg.startsWith("android.net.");
    }

    static Method findTetheringMethod(
            Class<?> clazz,
            String name,
            Class<?> firstParamType,
            Class<?> callbackIface
    ) {
        for (Method m : ProbeRunner.getAllMethods(clazz)) {
            if (!name.equals(m.getName())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length != 3) {
                continue;
            }
            boolean firstMatches = (firstParamType == int.class)
                    ? (params[0] == int.class)
                    : (params[0] != int.class && params[0].isAssignableFrom(firstParamType));
            if (firstMatches
                    && Executor.class.isAssignableFrom(params[1])
                    && params[2].isAssignableFrom(callbackIface)) {
                return m;
            }
        }
        return null;
    }

    private static String resolveCallerPackage() {
        try {
            int uid = Process.myUid();
            if (uid == 2000) {
                return "com.android.shell";
            }
            if (uid == 0) {
                return "root";
            }
        } catch (Throwable ignored) {
        }
        return "com.android.shell";
    }

    private static String describeTetherError(int code) {
        switch (code) {
            case 0:
                return "NO_ERROR";
            case 1:
                return "UNKNOWN_IFACE";
            case 2:
                return "SERVICE_UNAVAIL";
            case 3:
                return "UNSUPPORTED";
            case 4:
                return "UNAVAIL_IFACE";
            case 5:
                return "INTERNAL_ERROR";
            case 6:
                return "TETHER_IFACE_ERROR";
            case 7:
                return "UNTETHER_IFACE_ERROR";
            case 8:
                return "ENABLE_FORWARDING_ERROR";
            case 9:
                return "DISABLE_FORWARDING_ERROR";
            case 10:
                return "IFACE_CFG_ERROR";
            case 11:
                return "PROVISIONING_FAILED";
            case 12:
                return "DHCPSERVER_ERROR";
            case 13:
                return "ENTITLEMENT_UNKNOWN";
            case 14:
                return "NO_CHANGE_TETHERING_PERMISSION";
            case 15:
                return "NO_ACCESS_TETHERING_PERMISSION";
            case 16:
                return "UNKNOWN_TYPE";
            case 17:
                return "UNKNOWN_REQUEST";
            case 18:
                return "DUPLICATE_REQUEST";
            default:
                return "ERROR_" + code;
        }
    }

    private static String formatError(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String msg = t.getMessage();
        return (msg == null || msg.isEmpty())
                ? t.getClass().getSimpleName()
                : (t.getClass().getSimpleName() + ": " + msg);
    }
}
