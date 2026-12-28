package com.vyto4ka.vyspot.helper;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Entry point spawned via `app_process` under UID 2000 (shell) or UID 0 (root):
 * `CLASSPATH=<helper.dex> setsid app_process /system/bin --nice-name=vyspot_helper
 *  com.vyto4ka.vyspot.helper.VyspotShellMain --uid <appUid> --token <hexToken> --pkg com.vyto4ka.vyspot`
 */
public final class VyspotShellMain {

    private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,256}$");
    private static final long WATCHDOG_INTERVAL_MS = 4000L;
    private static final long INITIAL_HANDSHAKE_GRACE_NANOS = 30_000_000_000L;
    private static final int PROCESS_STATE_NONEXISTENT = 20;

    public static final class CliConfig {
        public final int appUid;
        public final String token;
        public final String pkg;
        public final String authority;

        public CliConfig(int appUid, String token, String pkg) {
            this.appUid = appUid;
            this.token = token;
            this.pkg = pkg;
            this.authority = pkg + HelperProtocol.PROVIDER_SUFFIX;
        }
    }

    private static final AtomicBoolean SHUTTING_DOWN = new AtomicBoolean(false);
    private static final AtomicReference<IBinder> LINKED_CLIENT_BINDER = new AtomicReference<>();

    private VyspotShellMain() {
    }

    public static boolean isValidSessionToken(String token) {
        return token != null && SESSION_TOKEN_PATTERN.matcher(token).matches();
    }

    /**
     * Pure CLI parser for `--uid`, `--token`, and `--pkg` flags.
     */
    public static CliConfig parseArgs(String[] args) {
        if (args == null || args.length == 0) {
            throw new IllegalArgumentException("Missing required CLI arguments (--uid, --token)");
        }

        Integer uid = null;
        String token = null;
        String pkg = HelperProtocol.DEFAULT_PACKAGE;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || arg.isEmpty()) {
                continue;
            }
            if ("--uid".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value after --uid");
                }
                uid = parsePositiveUid(args[++i]);
            } else if (arg.startsWith("--uid=")) {
                uid = parsePositiveUid(arg.substring("--uid=".length()));
            } else if ("--token".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value after --token");
                }
                token = args[++i];
            } else if (arg.startsWith("--token=")) {
                token = arg.substring("--token=".length());
            } else if ("--pkg".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value after --pkg");
                }
                pkg = args[++i];
            } else if (arg.startsWith("--pkg=")) {
                pkg = arg.substring("--pkg=".length());
            } else {
                throw new IllegalArgumentException("Unknown CLI argument: " + arg);
            }
        }

        if (uid == null || uid <= 0) {
            throw new IllegalArgumentException("--uid is required and must be > 0");
        }
        if (!isValidSessionToken(token)) {
            throw new IllegalArgumentException("--token is required and must be 16..256 safe ASCII chars");
        }
        if (!TetheringController.isValidPackageName(pkg)) {
            throw new IllegalArgumentException("--pkg contains an invalid Android package name");
        }

        return new CliConfig(uid, token, pkg);
    }

    private static int parsePositiveUid(String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("Empty --uid value");
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed <= 0) {
                throw new IllegalArgumentException("--uid must be > 0");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for --uid: " + raw);
        }
    }

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        final CliConfig cfg;
        try {
            cfg = parseArgs(args);
        } catch (IllegalArgumentException e) {
            System.err.println("VyspotShellMain argument error: " + e.getMessage());
            System.exit(2);
            return;
        }

        setProcessNiceName("vyspot_helper");

        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }

        Context systemContext = createSystemContext();
        final VyspotHelperBinder helperBinder = new VyspotHelperBinder(
                cfg.appUid, cfg.token, cfg.pkg, systemContext
        );

        Runtime.getRuntime().addShutdownHook(new Thread(helperBinder::cleanupAll, "vyspot-shutdown-hook"));
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                helperBinder.cleanupAll();
            } finally {
                System.exit(1);
            }
        });

        final IBinder.DeathRecipient deathRecipient = () -> triggerShutdown(helperBinder);

        boolean registered = registerBinderWithRetry(cfg, systemContext, helperBinder, deathRecipient);
        if (!registered) {
            System.err.println("VyspotShellMain: failed to deliver IBinder to " + cfg.authority);
            helperBinder.cleanupAll();
            System.exit(3);
            return;
        }

        startLivenessWatchdog(cfg, helperBinder);

        try {
            Looper.loop();
        } finally {
            helperBinder.cleanupAll();
        }
    }

    private static void triggerShutdown(VyspotHelperBinder helperBinder) {
        if (!SHUTTING_DOWN.compareAndSet(false, true)) {
            return;
        }
        try {
            helperBinder.cleanupAll();
        } catch (Throwable ignored) {
        }
        try {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null) {
                mainLooper.quitSafely();
            }
        } catch (Throwable ignored) {
        }
        System.exit(0);
    }

    private static void startLivenessWatchdog(final CliConfig cfg, final VyspotHelperBinder helperBinder) {
        final long startedNanos = System.nanoTime();
        Thread watchdog = new Thread(() -> {
            while (!SHUTTING_DOWN.get()) {
                try {
                    Thread.sleep(WATCHDOG_INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }

                IBinder clientBinder = LINKED_CLIENT_BINDER.get();
                if (clientBinder != null) {
                    if (!clientBinder.isBinderAlive() || !clientBinder.pingBinder()) {
                        triggerShutdown(helperBinder);
                        return;
                    }
                    continue;
                }

                int clientPid = helperBinder.getLastClientPid();
                if (clientPid > 0) {
                    if (!isClientPidOwnedByAppUid(clientPid, cfg.appUid) && !isAppUidRunningInAms(cfg.appUid)) {
                        triggerShutdown(helperBinder);
                        return;
                    }
                    continue;
                }

                long elapsedNanos = System.nanoTime() - startedNanos;
                if (elapsedNanos > INITIAL_HANDSHAKE_GRACE_NANOS
                        && helperBinder.getLastTransactionNanos() == 0L
                        && !isAppUidRunningInAms(cfg.appUid)) {
                    triggerShutdown(helperBinder);
                    return;
                }
            }
        }, "vyspot-helper-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static boolean registerBinderWithRetry(
            CliConfig cfg,
            Context systemContext,
            VyspotHelperBinder helperBinder,
            IBinder.DeathRecipient deathRecipient
    ) {
        Bundle extras = new Bundle();
        extras.putBinder(HelperProtocol.EXTRA_BINDER, helperBinder);

        for (int attempt = 0; attempt < 6; attempt++) {
            if (deliverViaActivityManager(cfg, extras, deathRecipient)) {
                return true;
            }
            if (deliverViaContentResolver(cfg, systemContext, extras, deathRecipient)) {
                return true;
            }
            if (attempt == 5 && deliverViaExplicitBroadcast(cfg, systemContext, helperBinder)) {
                return true;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }

    private static boolean deliverViaActivityManager(
            CliConfig cfg,
            Bundle extras,
            IBinder.DeathRecipient deathRecipient
    ) {
        Object am = getActivityManagerService();
        if (am == null) {
            return false;
        }

        IBinder holderToken = new Binder();
        Object holder = null;
        try {
            holder = acquireContentProviderExternal(am, cfg.authority, holderToken);
            if (holder == null) {
                return false;
            }
            Field providerField = holder.getClass().getField("provider");
            Object provider = providerField.get(holder);
            if (provider == null) {
                return false;
            }

            IBinder providerBinder = extractBinderFromInterface(provider);
            Bundle reply = invokeContentProviderCall(provider, cfg.authority, cfg.token, extras);

            IBinder explicitClientBinder = (reply != null)
                    ? reply.getBinder(HelperProtocol.EXTRA_CLIENT_BINDER)
                    : null;
            IBinder targetDeathBinder = (explicitClientBinder != null) ? explicitClientBinder : providerBinder;
            attachDeathRecipient(targetDeathBinder, deathRecipient);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (holder != null) {
                releaseContentProviderExternal(am, cfg.authority, holderToken);
            }
        }
    }

    private static boolean deliverViaContentResolver(
            CliConfig cfg,
            Context systemContext,
            Bundle extras,
            IBinder.DeathRecipient deathRecipient
    ) {
        if (systemContext == null) {
            return false;
        }
        try {
            ContentResolver resolver = systemContext.getContentResolver();
            if (resolver == null) {
                return false;
            }
            Uri uri = Uri.parse("content://" + cfg.authority);
            Bundle reply = resolver.call(uri, HelperProtocol.METHOD_REGISTER, cfg.token, extras);
            if (reply != null) {
                IBinder clientBinder = reply.getBinder(HelperProtocol.EXTRA_CLIENT_BINDER);
                attachDeathRecipient(clientBinder, deathRecipient);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean deliverViaExplicitBroadcast(
            CliConfig cfg,
            Context systemContext,
            VyspotHelperBinder helperBinder
    ) {
        if (systemContext == null) {
            return false;
        }
        try {
            Intent intent = new Intent(HelperProtocol.ACTION_REGISTER_FALLBACK);
            intent.setPackage(cfg.pkg);
            Bundle bundle = new Bundle();
            bundle.putBinder(HelperProtocol.EXTRA_BINDER, helperBinder);
            bundle.putString(HelperProtocol.EXTRA_TOKEN, cfg.token);
            intent.putExtras(bundle);
            systemContext.sendBroadcast(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void attachDeathRecipient(IBinder targetBinder, IBinder.DeathRecipient deathRecipient) {
        if (targetBinder == null) {
            return;
        }
        try {
            targetBinder.linkToDeath(deathRecipient, 0);
            LINKED_CLIENT_BINDER.compareAndSet(null, targetBinder);
        } catch (Throwable ignored) {
        }
    }

    private static Bundle invokeContentProviderCall(
            Object provider,
            String authority,
            String tokenArg,
            Bundle extras
    ) throws Exception {
        String callingPkg = resolveCallingPackageName();
        List<Method> methods = ProbeRunner.getAllMethods(provider.getClass());

        // 1. Android 12..17 (API 31..37): call(AttributionSource, String authority, String method, String arg, Bundle extras)
        for (Method m : methods) {
            if (!"call".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 5
                    && "android.content.AttributionSource".equals(p[0].getName())
                    && p[1] == String.class
                    && p[2] == String.class
                    && p[3] == String.class
                    && Bundle.class.isAssignableFrom(p[4])) {
                Object attrSource = buildAttributionSource(callingPkg);
                if (attrSource != null) {
                    m.setAccessible(true);
                    return (Bundle) m.invoke(provider, attrSource, authority, HelperProtocol.METHOD_REGISTER, tokenArg, extras);
                }
            }
        }

        // 2. Android 11 (API 30): call(String callingPkg, String featureId, String authority, String method, String arg, Bundle extras)
        for (Method m : methods) {
            if (!"call".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 6
                    && p[0] == String.class
                    && p[1] == String.class
                    && p[2] == String.class
                    && p[3] == String.class
                    && p[4] == String.class
                    && Bundle.class.isAssignableFrom(p[5])) {
                m.setAccessible(true);
                return (Bundle) m.invoke(provider, callingPkg, null, authority, HelperProtocol.METHOD_REGISTER, tokenArg, extras);
            }
        }

        // 3. Android 10 (API 29): call(String callingPkg, String authority, String method, String arg, Bundle extras)
        for (Method m : methods) {
            if (!"call".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 5
                    && p[0] == String.class
                    && p[1] == String.class
                    && p[2] == String.class
                    && p[3] == String.class
                    && Bundle.class.isAssignableFrom(p[4])) {
                m.setAccessible(true);
                return (Bundle) m.invoke(provider, callingPkg, authority, HelperProtocol.METHOD_REGISTER, tokenArg, extras);
            }
        }

        // 4. Android 8.0..9 (API 26..28): call(String callingPkg, String method, String arg, Bundle extras)
        for (Method m : methods) {
            if (!"call".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 4
                    && p[0] == String.class
                    && p[1] == String.class
                    && p[2] == String.class
                    && Bundle.class.isAssignableFrom(p[3])) {
                m.setAccessible(true);
                return (Bundle) m.invoke(provider, callingPkg, HelperProtocol.METHOD_REGISTER, tokenArg, extras);
            }
        }

        throw new NoSuchMethodException("No supported IContentProvider.call signature found");
    }

    private static Object buildAttributionSource(String callingPkg) {
        try {
            Class<?> builderClass = Class.forName("android.content.AttributionSource$Builder");
            Constructor<?> ctor = builderClass.getConstructor(int.class);
            Object builder = ctor.newInstance(Process.myUid());
            try {
                Method setPkg = builderClass.getMethod("setPackageName", String.class);
                setPkg.invoke(builder, callingPkg);
            } catch (Throwable ignored) {
            }
            Method build = builderClass.getMethod("build");
            return build.invoke(builder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object acquireContentProviderExternal(Object am, String authority, IBinder token) throws Exception {
        for (Method m : ProbeRunner.getAllMethods(am.getClass())) {
            if (!"getContentProviderExternal".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 4
                    && p[0] == String.class
                    && p[1] == int.class
                    && IBinder.class.isAssignableFrom(p[2])
                    && p[3] == String.class) {
                m.setAccessible(true);
                return m.invoke(am, authority, 0, token, "*vyspot*");
            }
        }
        for (Method m : ProbeRunner.getAllMethods(am.getClass())) {
            if (!"getContentProviderExternal".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3
                    && p[0] == String.class
                    && p[1] == int.class
                    && IBinder.class.isAssignableFrom(p[2])) {
                m.setAccessible(true);
                return m.invoke(am, authority, 0, token);
            }
        }
        return null;
    }

    private static void releaseContentProviderExternal(Object am, String authority, IBinder token) {
        for (Method m : ProbeRunner.getAllMethods(am.getClass())) {
            String name = m.getName();
            Class<?>[] p = m.getParameterTypes();
            try {
                if ("removeContentProviderExternalAsUser".equals(name)
                        && p.length == 3
                        && p[0] == String.class
                        && IBinder.class.isAssignableFrom(p[1])
                        && p[2] == int.class) {
                    m.setAccessible(true);
                    m.invoke(am, authority, token, 0);
                    return;
                }
                if ("removeContentProviderExternal".equals(name)
                        && p.length == 2
                        && p[0] == String.class
                        && IBinder.class.isAssignableFrom(p[1])) {
                    m.setAccessible(true);
                    m.invoke(am, authority, token);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object getActivityManagerService() {
        try {
            Class<?> amClass = Class.forName("android.app.ActivityManager");
            Method getService = amClass.getMethod("getService");
            Object svc = getService.invoke(null);
            if (svc != null) {
                return svc;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> amNative = Class.forName("android.app.ActivityManagerNative");
            Method getDefault = amNative.getMethod("getDefault");
            return getDefault.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static IBinder extractBinderFromInterface(Object iInterface) {
        if (iInterface instanceof IBinder) {
            return (IBinder) iInterface;
        }
        try {
            Method asBinder = iInterface.getClass().getMethod("asBinder");
            return (IBinder) asBinder.invoke(iInterface);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Context createSystemContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method systemMain = atClass.getMethod("systemMain");
            Object activityThread = systemMain.invoke(null);
            if (activityThread != null) {
                Method getSystemContext = atClass.getMethod("getSystemContext");
                return (Context) getSystemContext.invoke(activityThread);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void setProcessNiceName(String niceName) {
        try {
            Method setArgV0 = Process.class.getMethod("setArgV0", String.class);
            setArgV0.invoke(null, niceName);
        } catch (Throwable ignored) {
        }
    }

    private static String resolveCallingPackageName() {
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

    private static boolean isClientPidOwnedByAppUid(int pid, int expectedUid) {
        if (pid <= 0) {
            return false;
        }
        File statusFile = new File("/proc/" + pid + "/status");
        if (!statusFile.isFile() || !statusFile.canRead()) {
            return false;
        }
        try {
            List<String> lines = Files.readAllLines(statusFile.toPath(), StandardCharsets.UTF_8);
            for (String line : lines) {
                if (line.startsWith("Uid:")) {
                    String[] parts = line.substring(4).trim().split("\\s+");
                    if (parts.length > 0) {
                        return Integer.parseInt(parts[0]) == expectedUid;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return statusFile.exists();
        }
    }

    private static boolean isAppUidRunningInAms(int appUid) {
        Object am = getActivityManagerService();
        if (am == null) {
            return true;
        }
        String callingPkg = resolveCallingPackageName();
        for (Method m : ProbeRunner.getAllMethods(am.getClass())) {
            if ("getUidProcessState".equals(m.getName())) {
                Class<?>[] p = m.getParameterTypes();
                try {
                    if (p.length == 2 && p[0] == int.class && p[1] == String.class) {
                        m.setAccessible(true);
                        int state = (Integer) m.invoke(am, appUid, callingPkg);
                        return state >= 0 && state < PROCESS_STATE_NONEXISTENT;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return true;
    }
}
