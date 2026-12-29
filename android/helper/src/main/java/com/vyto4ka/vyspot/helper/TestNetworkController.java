package com.vyto4ka.vyspot.helper;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Manages creation, MTU configuration, registration, and idempotent teardown of Android TestNetwork (`testtunN`).
 */
public final class TestNetworkController {

    public static final String TUN_IPV4_ADDRESS = "192.0.2.2";
    public static final int TUN_IPV4_PREFIX = 24;
    public static final String TUN_IPV6_ADDRESS = "2001:db8::2";
    public static final int TUN_IPV6_PREFIX = 64;

    public static final String TUN_DNS_IPV4 = "8.8.8.8";
    public static final String TUN_DNS_IPV6 = "2001:4860:4860::8888";

    public static final int MIN_MTU = 1280;
    public static final int MAX_MTU = 1500;

    private static final int TRANSPORT_TEST_FALLBACK = 7;
    private static final long NETWORK_AVAILABILITY_TIMEOUT_MS = 8_000L;
    private static final long NETWORK_POLL_INTERVAL_MS = 100L;
    private static final Pattern IFACE_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_.-]{1,32}$");

    public static final class TunSetupResult {
        public final boolean ok;
        public final String ifaceName;
        public final ParcelFileDescriptor pfd;
        public final String errorMessage;

        private TunSetupResult(boolean ok, String ifaceName, ParcelFileDescriptor pfd, String errorMessage) {
            this.ok = ok;
            this.ifaceName = ifaceName;
            this.pfd = pfd;
            this.errorMessage = errorMessage;
        }

        public static TunSetupResult success(String ifaceName, ParcelFileDescriptor pfd) {
            return new TunSetupResult(true, ifaceName, pfd, null);
        }

        public static TunSetupResult failure(String errorMessage) {
            return new TunSetupResult(false, "", null, errorMessage);
        }
    }

    public static final class ActionResult {
        public final boolean ok;
        public final String message;

        public ActionResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message != null ? message : "";
        }

        public static ActionResult ok(String message) {
            return new ActionResult(true, message);
        }

        public static ActionResult err(String message) {
            return new ActionResult(false, message);
        }
    }

    private final Context systemContext;
    private volatile Context shellContext;

    private Object activeTestNetworkManager;
    private IBinder activeLifecycleBinder;
    private String activeIfaceName;
    private Network activeNetwork;
    private int activeNetId = -1;
    private ConnectivityManager.NetworkCallback activeNetworkCallback;

    public TestNetworkController(Context systemContext) {
        this.systemContext = systemContext;
    }

    public synchronized String getActiveIfaceName() {
        return activeIfaceName != null ? activeIfaceName : "";
    }

    public static int clampMtu(int mtu) {
        if (mtu < MIN_MTU) {
            return MIN_MTU;
        }
        if (mtu > MAX_MTU) {
            return MAX_MTU;
        }
        return mtu;
    }

    public static boolean isValidIfaceName(String ifaceName) {
        return ifaceName != null && IFACE_NAME_PATTERN.matcher(ifaceName).matches();
    }

    static int resolveTransportTest() {
        try {
            return NetworkCapabilities.class.getField("TRANSPORT_TEST").getInt(null);
        } catch (Throwable ignored) {
            return TRANSPORT_TEST_FALLBACK;
        }
    }

    public synchronized TunSetupResult setupTestTun(int requestedMtu, boolean ipv6, int appUid) {
        if (activeIfaceName != null || activeNetwork != null || activeNetworkCallback != null) {
            teardownTestNetwork();
        }

        int clampedMtu = clampMtu(requestedMtu);
        ParcelFileDescriptor pfd = null;
        ConnectivityManager cm = getConnectivityManager();
        ConnectivityManager.NetworkCallback keepAliveCallback = null;
        try {
            if (cm == null) {
                return TunSetupResult.failure("Unable to obtain ConnectivityManager");
            }

            Object tnm = obtainTestNetworkManager();
            if (tnm == null) {
                return TunSetupResult.failure("Unable to obtain TestNetworkManager");
            }

            List<LinkAddress> addressList = buildTunLinkAddresses(ipv6);
            Object tunResult = invokeCreateTunInterface(tnm, addressList);
            if (tunResult == null) {
                return TunSetupResult.failure("createTunInterface returned null");
            }

            String ifaceName;
            if (tunResult instanceof ParcelFileDescriptor) {
                pfd = (ParcelFileDescriptor) tunResult;
                ifaceName = extractInterfaceNameFallback(pfd);
            } else {
                ifaceName = (String) tunResult.getClass().getMethod("getInterfaceName").invoke(tunResult);
                pfd = (ParcelFileDescriptor) tunResult.getClass().getMethod("getFileDescriptor").invoke(tunResult);
            }

            if (!isValidIfaceName(ifaceName) || pfd == null) {
                closeQuietly(pfd);
                return TunSetupResult.failure("Invalid TestNetworkInterface result: iface=" + ifaceName);
            }

            applyInterfaceMtu(ifaceName, clampedMtu);

            // Track partial state early so teardownTestNetwork() cleans up if any subsequent step fails.
            this.activeTestNetworkManager = tnm;
            this.activeIfaceName = ifaceName;

            // Register TRANSPORT_TEST keep-alive on the shell-attributed ConnectivityManager BEFORE
            // setupTestNetwork so ConnectivityService already has a matching request when the
            // TestNetworkAgent comes up and never lingers/tears it down.
            keepAliveCallback = requestTestNetworkKeepAlive(cm);
            this.activeNetworkCallback = keepAliveCallback;

            IBinder lifecycleBinder = new Binder();
            this.activeLifecycleBinder = lifecycleBinder;

            invokeSetupTestNetwork(tnm, ifaceName, ipv6, clampedMtu, appUid, lifecycleBinder);

            // Re-apply MTU after setupTestNetwork in case the NetworkAgent reset link MTU to 1500.
            applyInterfaceMtu(ifaceName, clampedMtu);

            Network resolvedNet = waitForTestNetwork(cm, ifaceName, NETWORK_AVAILABILITY_TIMEOUT_MS);
            if (resolvedNet == null) {
                throw new IllegalStateException(
                        "Test network '" + ifaceName + "' did not appear in ConnectivityManager within "
                                + NETWORK_AVAILABILITY_TIMEOUT_MS + "ms"
                );
            }
            this.activeNetwork = resolvedNet;
            this.activeNetId = extractNetId(resolvedNet);

            return TunSetupResult.success(ifaceName, pfd);
        } catch (Throwable t) {
            if (keepAliveCallback != null && cm != null && activeNetworkCallback == null) {
                try {
                    cm.unregisterNetworkCallback(keepAliveCallback);
                } catch (Throwable ignored) {
                }
            }
            closeQuietly(pfd);
            teardownTestNetwork();
            Throwable cause = unwrapThrowable(t);
            String msg = cause.getClass().getSimpleName()
                    + (cause.getMessage() != null ? (": " + cause.getMessage()) : "");
            return TunSetupResult.failure(msg);
        }
    }

    public synchronized ActionResult teardownTestNetwork() {
        ConnectivityManager cm = getConnectivityManager();
        if (activeNetworkCallback != null && cm != null) {
            try {
                cm.unregisterNetworkCallback(activeNetworkCallback);
            } catch (Throwable ignored) {
            }
        }
        activeNetworkCallback = null;

        Object tnm = activeTestNetworkManager;
        if (tnm == null && (activeNetwork != null || activeIfaceName != null || activeNetId >= 0)) {
            try {
                tnm = obtainTestNetworkManager();
            } catch (Throwable ignored) {
            }
        }

        Network targetNetwork = activeNetwork;
        if (targetNetwork == null && cm != null && activeIfaceName != null) {
            targetNetwork = findNetworkByInterface(cm, activeIfaceName);
        }

        if (tnm != null) {
            if (targetNetwork != null) {
                invokeTeardownOnManager(tnm, targetNetwork, extractNetId(targetNetwork));
            } else if (activeNetId >= 0) {
                invokeTeardownOnManager(tnm, null, activeNetId);
            }
        }

        if (activeIfaceName != null && isValidIfaceName(activeIfaceName)) {
            ShellExec.run(1500, "ip", "link", "set", "dev", activeIfaceName, "down");
        }

        activeTestNetworkManager = null;
        activeLifecycleBinder = null;
        activeIfaceName = null;
        activeNetwork = null;
        activeNetId = -1;
        return ActionResult.ok("ok");
    }

    private Context getShellAttributedContext() {
        if (systemContext == null) {
            return null;
        }
        Context cached = shellContext;
        if (cached != null) {
            return cached;
        }
        Context rebased = TetheringController.createShellAttributedContext(systemContext);
        shellContext = rebased != null ? rebased : systemContext;
        return shellContext;
    }

    private Object obtainTestNetworkManager() throws Exception {
        Class<?> tnmClass = Class.forName("android.net.TestNetworkManager");
        Context preferred = getShellAttributedContext();
        Object mgr = fetchTestNetworkManagerFromContext(preferred, tnmClass);
        if (mgr != null) {
            return mgr;
        }
        if (systemContext != null && systemContext != preferred) {
            mgr = fetchTestNetworkManagerFromContext(systemContext, tnmClass);
            if (mgr != null) {
                return mgr;
            }
        }

        ConnectivityManager cm = getConnectivityManager();
        if (cm != null) {
            try {
                Method startOrGet = cm.getClass().getDeclaredMethod("startOrGetTestNetworkManager");
                startOrGet.setAccessible(true);
                Object cmMgr = startOrGet.invoke(cm);
                if (cmMgr != null) {
                    return cmMgr;
                }
            } catch (Throwable ignored) {
            }
        }

        IBinder cmBinder = getSystemServiceBinder("connectivity");
        if (cmBinder != null) {
            Class<?> icmStub = Class.forName("android.net.IConnectivityManager$Stub");
            Object icm = icmStub.getMethod("asInterface", IBinder.class).invoke(null, cmBinder);
            if (icm != null) {
                Method getService = icm.getClass().getMethod("startOrGetTestNetworkService");
                IBinder testNetBinder = (IBinder) getService.invoke(icm);
                if (testNetBinder != null) {
                    Class<?> itnmStub = Class.forName("android.net.ITestNetworkManager$Stub");
                    Object itnm = itnmStub.getMethod("asInterface", IBinder.class).invoke(null, testNetBinder);
                    for (Constructor<?> ctor : tnmClass.getDeclaredConstructors()) {
                        if (ctor.getParameterTypes().length == 1
                                && ctor.getParameterTypes()[0].isInstance(itnm)) {
                            ctor.setAccessible(true);
                            return ctor.newInstance(itnm);
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Object fetchTestNetworkManagerFromContext(Context ctx, Class<?> tnmClass) {
        if (ctx == null) {
            return null;
        }
        try {
            Object byName = ctx.getSystemService("test_network");
            if (byName != null && tnmClass.isInstance(byName)) {
                return byName;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object byClass = ctx.getSystemService(tnmClass);
            if (byClass != null) {
                return byClass;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static List<LinkAddress> buildTunLinkAddresses(boolean ipv6) throws Exception {
        List<LinkAddress> list = new ArrayList<>(ipv6 ? 2 : 1);
        list.add(createLinkAddress(TUN_IPV4_ADDRESS, TUN_IPV4_PREFIX));
        if (ipv6) {
            list.add(createLinkAddress(TUN_IPV6_ADDRESS, TUN_IPV6_PREFIX));
        }
        return list;
    }

    private static LinkAddress createLinkAddress(String ip, int prefixLength) throws Exception {
        InetAddress inet = InetAddress.getByName(ip);
        try {
            Constructor<LinkAddress> ctor = LinkAddress.class.getDeclaredConstructor(InetAddress.class, int.class);
            ctor.setAccessible(true);
            return ctor.newInstance(inet, prefixLength);
        } catch (NoSuchMethodException ignored) {
        }
        try {
            Constructor<LinkAddress> ctor = LinkAddress.class.getDeclaredConstructor(String.class);
            ctor.setAccessible(true);
            return ctor.newInstance(ip + "/" + prefixLength);
        } catch (NoSuchMethodException ignored) {
        }
        Constructor<LinkAddress> ctor = LinkAddress.class.getDeclaredConstructor(
                InetAddress.class, int.class, int.class, int.class
        );
        ctor.setAccessible(true);
        return ctor.newInstance(inet, prefixLength, 0, 0);
    }

    private static Object invokeCreateTunInterface(Object tnm, List<LinkAddress> addresses) throws Exception {
        List<Method> methods = ProbeRunner.getAllMethods(tnm.getClass());
        LinkAddress[] addrArray = addresses.toArray(new LinkAddress[0]);

        // 1. Prefer Collection<LinkAddress> overload (Android 12+ / Mainline APEX).
        for (Method m : methods) {
            if ("createTunInterface".equals(m.getName()) && m.getParameterTypes().length == 1) {
                if (Collection.class.isAssignableFrom(m.getParameterTypes()[0])) {
                    m.setAccessible(true);
                    return m.invoke(tnm, addresses);
                }
            }
        }

        // 2. LinkAddress[] overload (Android 11 / API 30).
        for (Method m : methods) {
            if ("createTunInterface".equals(m.getName()) && m.getParameterTypes().length == 1) {
                Class<?> param = m.getParameterTypes()[0];
                if (param.isArray() && LinkAddress.class.isAssignableFrom(param.getComponentType())) {
                    m.setAccessible(true);
                    Object typedArray = Array.newInstance(param.getComponentType(), addrArray.length);
                    for (int i = 0; i < addrArray.length; i++) {
                        Array.set(typedArray, i, addrArray[i]);
                    }
                    return m.invoke(tnm, typedArray);
                }
            }
        }

        // 3. Multi-arg or no-arg fallback signatures on custom OEM builds.
        for (Method m : methods) {
            if (!"createTunInterface".equals(m.getName())) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 0) {
                m.setAccessible(true);
                return m.invoke(tnm);
            }
            if (params.length == 2) {
                if (params[0] == String.class && Collection.class.isAssignableFrom(params[1])) {
                    m.setAccessible(true);
                    return m.invoke(tnm, "vyspot0", addresses);
                }
                if (params[0] == String.class && params[1].isArray()) {
                    m.setAccessible(true);
                    return m.invoke(tnm, "vyspot0", addrArray);
                }
                if (params[0] == boolean.class && Collection.class.isAssignableFrom(params[1])) {
                    m.setAccessible(true);
                    return m.invoke(tnm, true, addresses);
                }
            }
        }

        throw new NoSuchMethodException("No compatible TestNetworkManager.createTunInterface overload found");
    }

    private static LinkProperties buildSetupLinkProperties(String ifaceName, boolean ipv6) {
        LinkProperties lp = new LinkProperties();
        lp.setInterfaceName(ifaceName);
        // Advertise public DNS IP(s) that are NOT in Android Tethering's exempt prefixes
        // (e.g. 172.19.0.0/30). Tethering forwards client DNS queries into testtunN, where
        // vyspot's Rust DnsHijacker intercepts all *:53 traffic and forwards it to keqdroid's DNS.
        addDnsServerReflective(lp, TUN_DNS_IPV4);
        if (ipv6) {
            addDnsServerReflective(lp, TUN_DNS_IPV6);
        }
        return lp;
    }

    private static void addDnsServerReflective(LinkProperties lp, String ipLiteral) {
        try {
            InetAddress addr = InetAddress.getByName(ipLiteral);
            Method addDns = LinkProperties.class.getMethod("addDnsServer", InetAddress.class);
            addDns.invoke(lp, addr);
        } catch (Throwable ignored) {
        }
    }

    private static void invokeSetupTestNetwork(
            Object tnm,
            String ifaceName,
            boolean ipv6,
            int mtu,
            int appUid,
            IBinder binder
    ) throws Exception {
        List<Method> methods = ProbeRunner.getAllMethods(tnm.getClass());
        LinkProperties lp = buildSetupLinkProperties(ifaceName, ipv6);

        // 1. Prefer 3-arg LinkProperties signature (Android 12-17 / Mainline Connectivity):
        //    setupTestNetwork(LinkProperties, boolean isMetered, IBinder)
        //    Let TestNetworkService populate addresses/routes from the kernel TUN while carrying our DNS.
        for (Method m : methods) {
            if (!"setupTestNetwork".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3
                    && LinkProperties.class.isAssignableFrom(p[0])
                    && p[1] == boolean.class
                    && IBinder.class.isAssignableFrom(p[2])) {
                m.setAccessible(true);
                try {
                    m.invoke(tnm, lp, true, binder);
                    return;
                } catch (Throwable ignored) {
                }
            }
        }

        // 2. Standard 2-arg signature: setupTestNetwork(String, IBinder)
        for (Method m : methods) {
            if (!"setupTestNetwork".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 2
                    && p[0] == String.class
                    && IBinder.class.isAssignableFrom(p[1])) {
                m.setAccessible(true);
                m.invoke(tnm, ifaceName, binder);
                return;
            }
        }

        // 3. Fallback 5-arg signature: setupTestNetwork(String, LinkProperties, boolean, int[], IBinder)
        int myUid = Process.myUid();
        int[] adminUids = (appUid > 0 && appUid != myUid) ? new int[]{myUid, appUid} : new int[]{myUid};
        for (Method m : methods) {
            if (!"setupTestNetwork".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 5
                    && p[0] == String.class
                    && LinkProperties.class.isAssignableFrom(p[1])
                    && p[2] == boolean.class
                    && p[3] == int[].class
                    && IBinder.class.isAssignableFrom(p[4])) {
                m.setAccessible(true);
                try {
                    m.invoke(tnm, ifaceName, lp, true, new int[0], binder);
                    return;
                } catch (InvocationTargetException e) {
                    m.invoke(tnm, ifaceName, lp, true, adminUids, binder);
                    return;
                }
            }
        }

        throw new NoSuchMethodException("No compatible TestNetworkManager.setupTestNetwork overload found");
    }

    private static boolean applyInterfaceMtu(String ifaceName, int mtu) {
        if (!isValidIfaceName(ifaceName)) {
            return false;
        }
        String mtuStr = Integer.toString(mtu);

        // Primary: ip link set dev <ifaceName> mtu <mtu>
        ShellExec.ExecResult ipRes = ShellExec.run(2500, "ip", "link", "set", "dev", ifaceName, "mtu", mtuStr);
        if (ipRes.isSuccess()) {
            return true;
        }

        // Fallback 1: absolute path /system/bin/ip
        ShellExec.ExecResult sysIpRes = ShellExec.run(
                2500, "/system/bin/ip", "link", "set", "dev", ifaceName, "mtu", mtuStr
        );
        if (sysIpRes.isSuccess()) {
            return true;
        }

        // Fallback 2: /system/bin/ifconfig <ifaceName> mtu <mtu>
        ShellExec.ExecResult ifconfigRes = ShellExec.run(
                2500, "/system/bin/ifconfig", ifaceName, "mtu", mtuStr
        );
        if (ifconfigRes.isSuccess()) {
            return true;
        }

        // Fallback 3: direct sysfs write (effective under UID 0).
        File sysfsMtu = new File("/sys/class/net/" + ifaceName + "/mtu");
        if (sysfsMtu.isFile() && sysfsMtu.canWrite()) {
            try {
                Files.write(sysfsMtu.toPath(), (mtuStr + "\n").getBytes(StandardCharsets.US_ASCII));
                return true;
            } catch (IOException ignored) {
            }
        }

        // Fallback 4: INetd.interfaceSetMtu Binder call.
        try {
            IBinder netdBinder = getSystemServiceBinder("netd");
            if (netdBinder != null) {
                Class<?> stubClass = Class.forName("android.net.INetd$Stub");
                Object netd = stubClass.getMethod("asInterface", IBinder.class).invoke(null, netdBinder);
                if (netd != null) {
                    Method setMtu = netd.getClass().getMethod("interfaceSetMtu", String.class, int.class);
                    setMtu.invoke(netd, ifaceName, mtu);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }

        return false;
    }

    private static ConnectivityManager.NetworkCallback requestTestNetworkKeepAlive(ConnectivityManager cm) {
        NetworkRequest.Builder builder = new NetworkRequest.Builder();
        clearBuilderCapabilitiesReflective(builder);
        builder.addTransportType(resolveTransportTest());
        NetworkRequest request = builder.build();

        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {};
        try {
            cm.requestNetwork(request, cb);
            return cb;
        } catch (Throwable t) {
            Throwable cause = unwrapThrowable(t);
            throw new IllegalStateException(
                    "requestNetwork(TRANSPORT_TEST) failed (test network would be torn down): "
                            + cause.getClass().getSimpleName()
                            + (cause.getMessage() != null ? (": " + cause.getMessage()) : ""),
                    cause
            );
        }
    }

    private static void clearBuilderCapabilitiesReflective(NetworkRequest.Builder builder) {
        try {
            Method clear = builder.getClass().getMethod("clearCapabilities");
            clear.invoke(builder);
            return;
        } catch (Throwable ignored) {
        }
        int[] defaultsToRemove = {
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_TRUSTED,
                NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED,
                NetworkCapabilities.NET_CAPABILITY_NOT_VPN
        };
        for (int cap : defaultsToRemove) {
            try {
                builder.removeCapability(cap);
            } catch (Throwable ignored) {
            }
        }
    }

    private static Network waitForTestNetwork(
            ConnectivityManager cm,
            String ifaceName,
            long timeoutMs
    ) {
        if (cm == null) {
            return null;
        }
        long deadline = System.currentTimeMillis() + Math.max(500L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            Network found = findNetworkByInterface(cm, ifaceName);
            if (found != null) {
                return found;
            }
            try {
                Thread.sleep(NETWORK_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return findNetworkByInterface(cm, ifaceName);
    }

    @SuppressWarnings("deprecation")
    private static Network findNetworkByInterface(ConnectivityManager cm, String ifaceName) {
        if (cm == null || ifaceName == null) {
            return null;
        }
        try {
            Network[] networks = cm.getAllNetworks();
            if (networks == null) {
                return null;
            }
            for (Network net : networks) {
                if (net == null) {
                    continue;
                }
                LinkProperties lp = cm.getLinkProperties(net);
                if (lp != null && ifaceName.equals(lp.getInterfaceName())) {
                    return net;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void invokeTeardownOnManager(Object tnm, Network network, int netId) {
        for (Method m : ProbeRunner.getAllMethods(tnm.getClass())) {
            if (!"teardownTestNetwork".equals(m.getName()) || m.getParameterTypes().length != 1) {
                continue;
            }
            Class<?> param = m.getParameterTypes()[0];
            try {
                m.setAccessible(true);
                if (network != null && param.isAssignableFrom(Network.class)) {
                    m.invoke(tnm, network);
                    return;
                }
                if (netId >= 0 && param == int.class) {
                    m.invoke(tnm, netId);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static int extractNetId(Network network) {
        if (network == null) {
            return -1;
        }
        try {
            Method getNetId = network.getClass().getDeclaredMethod("getNetId");
            getNetId.setAccessible(true);
            Object val = getNetId.invoke(network);
            if (val instanceof Integer) {
                return (Integer) val;
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Field field = network.getClass().getDeclaredField("netId");
            field.setAccessible(true);
            return field.getInt(network);
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static String extractInterfaceNameFallback(ParcelFileDescriptor pfd) {
        if (pfd == null) {
            return "";
        }
        try {
            int fd = pfd.getFd();
            File fdInfo = new File("/proc/self/fdinfo/" + fd);
            if (fdInfo.isFile() && fdInfo.canRead()) {
                for (String line : Files.readAllLines(fdInfo.toPath(), StandardCharsets.UTF_8)) {
                    if (line.startsWith("iff:")) {
                        return line.substring(4).trim();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "testtun0";
    }

    private ConnectivityManager getConnectivityManager() {
        Context ctx = getShellAttributedContext();
        if (ctx != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    return cm;
                }
            } catch (Throwable ignored) {
            }
        }
        if (systemContext == null || systemContext == ctx) {
            return null;
        }
        try {
            return (ConnectivityManager) systemContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    static IBinder getSystemServiceBinder(String serviceName) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getMethod("getService", String.class);
            return (IBinder) getService.invoke(null, serviceName);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (IOException ignored) {
            }
        }
    }

    static Throwable unwrapThrowable(Throwable t) {
        Throwable cur = t;
        while (cur instanceof InvocationTargetException && ((InvocationTargetException) cur).getTargetException() != null) {
            cur = ((InvocationTargetException) cur).getTargetException();
        }
        return cur;
    }
}
