package com.vyto4ka.vyspot.helper;

import android.content.Context;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Reflective compatibility probe for TestNetworkManager and TetheringManager.setPreferTestNetworks.
 */
public final class ProbeRunner {

    private ProbeRunner() {
    }

    public static String runProbe(Context systemContext) {
        int sdkInt = getSdkIntSafe();
        int uid = getMyUidSafe();
        List<String> missing = new ArrayList<>();

        boolean hasTestNetwork = probeTestNetworkManager(missing);
        boolean hasPreferTestNetworks = probeTetheringManager(systemContext, missing);

        if (sdkInt < 30) {
            missing.add("sdkInt<30(" + sdkInt + ")");
        }

        boolean supported = (sdkInt >= 30) && hasTestNetwork && hasPreferTestNetworks;
        String detail = supported ? "ok" : ("missing: " + String.join(", ", missing));
        return formatProbeJson(supported, hasTestNetwork, hasPreferTestNetworks, sdkInt, uid, detail);
    }

    public static String formatProbeJson(
            boolean supported,
            boolean hasTestNetwork,
            boolean hasPreferTestNetworks,
            int sdkInt,
            int uid,
            String detail
    ) {
        String safeDetail = HelperProtocol.jsonEscape(detail != null ? detail : "");
        return "{\"supported\":" + supported
                + ",\"hasTestNetwork\":" + hasTestNetwork
                + ",\"hasPreferTestNetworks\":" + hasPreferTestNetworks
                + ",\"sdkInt\":" + sdkInt
                + ",\"uid\":" + uid
                + ",\"detail\":\"" + safeDetail + "\"}";
    }

    private static boolean probeTestNetworkManager(List<String> missing) {
        Class<?> tnmClass;
        try {
            tnmClass = Class.forName("android.net.TestNetworkManager");
        } catch (Throwable t) {
            missing.add("TestNetworkManager");
            return false;
        }

        boolean hasCreateTun = false;
        boolean hasSetup = false;
        boolean hasTeardown = false;

        for (Method m : getAllMethods(tnmClass)) {
            String name = m.getName();
            Class<?>[] params = m.getParameterTypes();
            if ("createTunInterface".equals(name)) {
                if (params.length == 0
                        || hasParamAssignable(params, Collection.class)
                        || hasArrayParam(params, "android.net.LinkAddress")
                        || hasParamAssignable(params, String.class)) {
                    hasCreateTun = true;
                }
            } else if ("setupTestNetwork".equals(name)) {
                if (hasParamAssignable(params, IBinder.class)
                        && (hasParamAssignable(params, String.class)
                        || hasParamNamed(params, "android.net.LinkProperties"))) {
                    hasSetup = true;
                }
            } else if ("teardownTestNetwork".equals(name)) {
                if (params.length == 1
                        && (params[0] == int.class || "android.net.Network".equals(params[0].getName()))) {
                    hasTeardown = true;
                }
            }
        }

        if (!hasCreateTun) {
            missing.add("TestNetworkManager.createTunInterface");
        }
        if (!hasSetup) {
            missing.add("TestNetworkManager.setupTestNetwork");
        }
        if (!hasTeardown) {
            missing.add("TestNetworkManager.teardownTestNetwork");
        }
        return hasCreateTun && hasSetup && hasTeardown;
    }

    private static boolean probeTetheringManager(Context systemContext, List<String> missing) {
        Class<?> tmClass;
        try {
            tmClass = Class.forName("android.net.TetheringManager");
        } catch (Throwable t) {
            missing.add("TetheringManager");
            return false;
        }

        boolean hasStart = false;
        boolean hasStop = false;
        boolean hasPrefer = false;

        for (Method m : getAllMethods(tmClass)) {
            String name = m.getName();
            Class<?>[] params = m.getParameterTypes();
            if ("startTethering".equals(name) && params.length >= 2) {
                hasStart = true;
            } else if ("stopTethering".equals(name) && params.length >= 1) {
                hasStop = true;
            } else if ("setPreferTestNetworks".equals(name)
                    && params.length >= 1
                    && params[0] == boolean.class) {
                hasPrefer = true;
            }
        }

        if (!hasPrefer && systemContext != null) {
            try {
                Object tmInstance = systemContext.getSystemService("tethering");
                if (tmInstance != null) {
                    for (Method m : getAllMethods(tmInstance.getClass())) {
                        if ("setPreferTestNetworks".equals(m.getName())
                                && m.getParameterTypes().length >= 1
                                && m.getParameterTypes()[0] == boolean.class) {
                            hasPrefer = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (!hasPrefer) {
            try {
                Class<?> connectorClass = Class.forName("android.net.ITetheringConnector");
                for (Method m : getAllMethods(connectorClass)) {
                    if ("setPreferTestNetworks".equals(m.getName())
                            && m.getParameterTypes().length >= 1
                            && m.getParameterTypes()[0] == boolean.class) {
                        hasPrefer = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (!hasStart) {
            missing.add("TetheringManager.startTethering");
        }
        if (!hasStop) {
            missing.add("TetheringManager.stopTethering");
        }
        if (!hasPrefer) {
            missing.add("TetheringManager.setPreferTestNetworks");
        }
        return hasStart && hasStop && hasPrefer;
    }

    static List<Method> getAllMethods(Class<?> clazz) {
        List<Method> result = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                for (Method m : current.getDeclaredMethods()) {
                    result.add(m);
                }
            } catch (Throwable ignored) {
            }
            try {
                for (Method m : current.getMethods()) {
                    if (!result.contains(m)) {
                        result.add(m);
                    }
                }
            } catch (Throwable ignored) {
            }
            current = current.getSuperclass();
        }
        return result;
    }

    private static boolean hasParamAssignable(Class<?>[] params, Class<?> target) {
        for (Class<?> p : params) {
            if (target.isAssignableFrom(p)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasParamNamed(Class<?>[] params, String className) {
        for (Class<?> p : params) {
            if (className.equals(p.getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasArrayParam(Class<?>[] params, String componentClassName) {
        for (Class<?> p : params) {
            if (p.isArray() && componentClassName.equals(p.getComponentType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static int getSdkIntSafe() {
        try {
            return Build.VERSION.SDK_INT;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int getMyUidSafe() {
        try {
            return Process.myUid();
        } catch (Throwable t) {
            return -1;
        }
    }
}
