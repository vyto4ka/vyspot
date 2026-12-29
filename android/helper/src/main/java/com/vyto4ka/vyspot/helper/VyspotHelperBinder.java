package com.vyto4ka.vyspot.helper;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;
import android.os.RemoteException;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Privileged Binder service implementation (`com.vyto4ka.vyspot.helper.IVyspotHelper`) running under UID 2000 / 0.
 * Enforces strict caller UID and constant-time session token verification on every IPC transaction.
 */
public final class VyspotHelperBinder extends Binder {

    private final int expectedAppUid;
    private final String expectedToken;
    private final String appPackage;
    private final Context systemContext;
    private final TestNetworkController testNetworkController;
    private final TetheringController tetheringController;
    private final AtomicBoolean cleanedUp = new AtomicBoolean(false);

    private volatile int lastClientPid = -1;
    private volatile long lastTransactionNanos = 0L;

    public VyspotHelperBinder(
            int expectedAppUid,
            String expectedToken,
            String appPackage,
            Context systemContext
    ) {
        if (expectedAppUid <= 0) {
            throw new IllegalArgumentException("expectedAppUid must be positive");
        }
        if (expectedToken == null || expectedToken.isEmpty()) {
            throw new IllegalArgumentException("expectedToken must not be empty");
        }
        if (!TetheringController.isValidPackageName(appPackage)) {
            throw new IllegalArgumentException("Invalid appPackage");
        }
        this.expectedAppUid = expectedAppUid;
        this.expectedToken = expectedToken;
        this.appPackage = appPackage;
        Context effectiveContext = TetheringController.createShellAttributedContext(systemContext);
        this.systemContext = effectiveContext != null ? effectiveContext : systemContext;
        this.testNetworkController = new TestNetworkController(this.systemContext);
        this.tetheringController = new TetheringController(this.systemContext);
        attachInterface(null, HelperProtocol.DESCRIPTOR);
    }

    public static boolean isAuthorizedCallingUid(int callingUid, int expectedAppUid) {
        return callingUid == expectedAppUid || callingUid == 0 || callingUid == 2000;
    }

    public int getLastClientPid() {
        return lastClientPid;
    }

    public long getLastTransactionNanos() {
        return lastTransactionNanos;
    }

    /**
     * Idempotent emergency/shutdown rollback of tethering, `setPreferTestNetworks(false)`, and `teardownTestNetwork()`.
     */
    public synchronized void cleanupAll() {
        cleanedUp.set(true);
        try {
            tetheringController.stopTethering(HelperProtocol.TETHERING_STOP_ALL);
        } catch (Throwable ignored) {
        }
        try {
            tetheringController.resetPreferTestNetworksSafe();
        } catch (Throwable ignored) {
        }
        try {
            testNetworkController.teardownTestNetwork();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) {
                reply.writeString(HelperProtocol.DESCRIPTOR);
            }
            return true;
        }

        if (code < HelperProtocol.CODE_PING || code > HelperProtocol.CODE_GRANT_PERMISSIONS) {
            return super.onTransact(code, data, reply, flags);
        }

        int callingUid = Binder.getCallingUid();
        if (!isAuthorizedCallingUid(callingUid, expectedAppUid)) {
            throw new SecurityException("Unauthorized calling UID: " + callingUid);
        }
        if (data == null || reply == null) {
            throw new SecurityException("Null Parcel in IVyspotHelper transaction");
        }

        data.enforceInterface(HelperProtocol.DESCRIPTOR);
        String callerToken = data.readString();
        if (!HelperProtocol.constantTimeEquals(expectedToken, callerToken)) {
            throw new SecurityException("Invalid IVyspotHelper session token");
        }

        lastTransactionNanos = System.nanoTime();
        int callingPid = Binder.getCallingPid();
        if (callingUid == expectedAppUid && callingPid > 0) {
            lastClientPid = callingPid;
        }

        switch (code) {
            case HelperProtocol.CODE_PING: {
                reply.writeNoException();
                reply.writeInt(Process.myUid());
                reply.writeInt(HelperProtocol.PROTOCOL_VERSION);
                return true;
            }

            case HelperProtocol.CODE_PROBE: {
                String probeJson = ProbeRunner.runProbe(systemContext);
                reply.writeNoException();
                reply.writeString(probeJson);
                return true;
            }

            case HelperProtocol.CODE_SETUP_TEST_TUN: {
                int mtu = data.readInt();
                boolean ipv6 = (data.readInt() != 0);
                TestNetworkController.TunSetupResult res = testNetworkController.setupTestTun(
                        mtu, ipv6, expectedAppUid
                );
                reply.writeNoException();
                if (res.ok && res.pfd != null) {
                    reply.writeInt(1);
                    reply.writeString(res.ifaceName);
                    res.pfd.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                } else {
                    reply.writeInt(0);
                    reply.writeString(res.errorMessage != null ? res.errorMessage : "setupTestTun failed");
                }
                return true;
            }

            case HelperProtocol.CODE_TEARDOWN_TEST_TUN: {
                TestNetworkController.ActionResult res = testNetworkController.teardownTestNetwork();
                reply.writeNoException();
                reply.writeInt(res.ok ? 1 : 0);
                reply.writeString(res.ok ? "ok" : res.message);
                return true;
            }

            case HelperProtocol.CODE_SET_PREFER_TEST: {
                boolean prefer = (data.readInt() != 0);
                TestNetworkController.ActionResult res = tetheringController.setPreferTestNetworks(prefer);
                reply.writeNoException();
                reply.writeInt(res.ok ? 1 : 0);
                reply.writeString(res.message);
                return true;
            }

            case HelperProtocol.CODE_START_TETHERING: {
                int type = data.readInt();
                String expectedUpstream = testNetworkController.getActiveIfaceName();
                TestNetworkController.ActionResult res = tetheringController.startTethering(type, expectedUpstream);
                reply.writeNoException();
                reply.writeInt(res.ok ? 1 : 0);
                reply.writeString(res.message);
                return true;
            }

            case HelperProtocol.CODE_STOP_TETHERING: {
                int type = data.readInt();
                TestNetworkController.ActionResult res = tetheringController.stopTethering(type);
                reply.writeNoException();
                reply.writeInt(res.ok ? 1 : 0);
                reply.writeString(res.message);
                return true;
            }

            case HelperProtocol.CODE_READ_NEIGHBORS: {
                String clientsJson = NeighborTableReader.readNeighborsJson();
                reply.writeNoException();
                reply.writeString(clientsJson);
                return true;
            }

            case HelperProtocol.CODE_GET_VPN_OWNER: {
                String ownerPkg = tetheringController.getVpnOwnerPackage();
                reply.writeNoException();
                reply.writeString(ownerPkg != null ? ownerPkg : "");
                return true;
            }

            case HelperProtocol.CODE_GRANT_PERMISSIONS: {
                TestNetworkController.ActionResult res = tetheringController.grantWriteSecureSettings(appPackage);
                reply.writeNoException();
                reply.writeInt(res.ok ? 1 : 0);
                reply.writeString(res.message);
                return true;
            }

            default:
                return super.onTransact(code, data, reply, flags);
        }
    }
}
