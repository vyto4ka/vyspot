package com.vyto4ka.vyspot.privilege

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.content.ContextCompat
import com.vyto4ka.vyspot.service.ClientSnapshot
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Binder IPC client for `VyspotHelperBinder` (`UID 2000` / `UID 0`).
 * Implements all 10 transaction codes (`CODE_PING..CODE_GRANT_PERMISSIONS`) matching
 * `VyspotHelperBinder.java` and `HelperProtocol.java` byte-for-byte.
 */
object HelperClient {

    const val DESCRIPTOR = "com.vyto4ka.vyspot.helper.IVyspotHelper"
    const val PROVIDER_AUTHORITY = "com.vyto4ka.vyspot.helper.binder"
    const val METHOD_REGISTER = "register_binder"
    const val EXTRA_BINDER = "binder"
    const val EXTRA_CLIENT_BINDER = "client_binder"
    const val EXTRA_TOKEN = "token"
    const val ACTION_REGISTER_FALLBACK = "com.vyto4ka.vyspot.action.REGISTER_HELPER_BINDER"

    const val PROTOCOL_VERSION = 1

    const val CODE_PING = 1
    const val CODE_PROBE = 2
    const val CODE_SETUP_TEST_TUN = 3
    const val CODE_TEARDOWN_TEST_TUN = 4
    const val CODE_SET_PREFER_TEST = 5
    const val CODE_START_TETHERING = 6
    const val CODE_STOP_TETHERING = 7
    const val CODE_READ_NEIGHBORS = 8
    const val CODE_GET_VPN_OWNER = 9
    const val CODE_GRANT_PERMISSIONS = 10

    const val TETHERING_STOP_ALL = -1
    const val TETHERING_WIFI = 0
    const val TETHERING_USB = 1
    const val TETHERING_ETHERNET = 5

    const val REMOTE_DEX_PATH = "/data/local/tmp/vyspot_helper.dex"
    private const val ASSET_DEX_PATH = "flutter_assets/assets/helper/helper.dex"
    private const val FALLBACK_ASSET_DEX_PATH = "assets/helper/helper.dex"

    /**
     * Strong process-lifetime Binder returned to `VyspotShellMain` for `linkToDeath` liveness tracking.
     */
    val clientLifetimeBinder: Binder = Binder()

    data class PingResult(
        val uid: Int,
        val protocolVersion: Int,
    )

    data class ProbeResult(
        val supported: Boolean,
        val hasTestNetwork: Boolean,
        val hasPreferTestNetworks: Boolean,
        val sdkInt: Int,
        val uid: Int,
        val detail: String,
    )

    data class TunSetupResult(
        val ok: Boolean,
        val ifaceName: String = "",
        val pfd: ParcelFileDescriptor? = null,
        val errorMessage: String = "",
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
    )

    private val lock = Any()
    private val secureRandom = SecureRandom()

    @Volatile
    private var expectedToken: String = ""

    @Volatile
    private var activeToken: String = ""

    @Volatile
    private var helperBinder: IBinder? = null

    @Volatile
    private var registrationLatch: CountDownLatch? = null

    private var fallbackReceiverRegistered = false

    private val fallbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_REGISTER_FALLBACK) return
            val extras = intent.extras ?: return
            val token = extras.getString(EXTRA_TOKEN)
            val binder = extras.getBinder(EXTRA_BINDER) ?: return
            acceptIncomingBinder(token, binder)
        }
    }

    fun ensureFallbackReceiverRegistered(context: Context) {
        synchronized(lock) {
            if (fallbackReceiverRegistered) return
            runCatching {
                ContextCompat.registerReceiver(
                    context.applicationContext,
                    fallbackReceiver,
                    IntentFilter(ACTION_REGISTER_FALLBACK),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                fallbackReceiverRegistered = true
            }
        }
    }

    /**
     * Generates a fresh 256-bit (32-byte -> 64 hex chars) CSPRNG session token and prepares a registration latch.
     */
    fun prepareNewHandshake(context: Context): Pair<String, CountDownLatch> {
        ensureFallbackReceiverRegistered(context)
        val token = generateSessionTokenHex()
        val latch = CountDownLatch(1)
        synchronized(lock) {
            expectedToken = token
            registrationLatch = latch
        }
        return token to latch
    }

    internal fun generateSessionTokenHex(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        val hexChars = "0123456789abcdef"
        return buildString(64) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(hexChars[v ushr 4])
                append(hexChars[v and 0x0F])
            }
        }
    }

    internal fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        var diff = aBytes.size xor bBytes.size
        val len = maxOf(aBytes.size, bBytes.size)
        for (i in 0 until len) {
            val left = if (i < aBytes.size) aBytes[i].toInt() else 0
            val right = if (i < bBytes.size) bBytes[i].toInt() else 0
            diff = diff or (left xor right)
        }
        return diff == 0
    }

    internal fun acceptIncomingBinder(token: String?, binder: IBinder): Boolean {
        synchronized(lock) {
            val pending = expectedToken
            val current = activeToken
            val matchesPending = pending.isNotEmpty() && constantTimeEquals(pending, token)
            val matchesCurrent = current.isNotEmpty() && constantTimeEquals(current, token)
            if (!matchesPending && !matchesCurrent) {
                return false
            }
            val matchedToken = if (matchesPending) pending else current
            activeToken = matchedToken
            helperBinder = binder
            runCatching {
                binder.linkToDeath({
                    synchronized(lock) {
                        if (helperBinder === binder) {
                            helperBinder = null
                        }
                    }
                }, 0)
            }
            registrationLatch?.countDown()
            return true
        }
    }

    fun awaitHandshake(latch: CountDownLatch, timeoutMs: Long = 8_000L): Boolean {
        val registered = runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        return registered && ping() != null
    }

    /**
     * Reads `assets/helper/helper.dex` from APK assets and caches a read-only copy in `context.cacheDir`.
     */
    fun loadHelperDexBytes(context: Context): ByteArray {
        val am = context.assets
        val bytes = runCatching {
            am.open(ASSET_DEX_PATH).use { it.readBytes() }
        }.getOrElse {
            am.open(FALLBACK_ASSET_DEX_PATH).use { it.readBytes() }
        }

        runCatching {
            val cachedFile = File(context.cacheDir, "helper.dex")
            if (cachedFile.exists()) {
                cachedFile.setWritable(true, true)
            }
            cachedFile.writeBytes(bytes)
            cachedFile.setReadable(true, false)
            cachedFile.setWritable(false, false)
        }
        return bytes
    }

    const val ADB_DEX_EOF_SENTINEL = "__VYSPOT_DEX_EOF__"
    const val ADB_SPAWN_ACK_MARKER = "__VYSPOT_SPAWNED__"

    /**
     * Builds the shell command that atomically stages `/data/local/tmp/vyspot_helper.dex` from stdin
     * with mode `0444` (required by Android 14+ `DexPathList`) and spawns `VyspotShellMain` detached via `setsid`.
     * Used when the caller owns an OS pipe with half-close (`su -c`, `Shizuku.newProcess`).
     */
    fun buildStageAndSpawnShellCommand(
        appUid: Int = Process.myUid(),
        sessionToken: String,
        packageName: String = "com.vyto4ka.vyspot",
        remoteDexPath: String = REMOTE_DEX_PATH,
    ): String {
        validateSpawnArguments(appUid, sessionToken, packageName)
        require(!remoteDexPath.contains('\'') && remoteDexPath.startsWith("/")) {
            "Invalid remoteDexPath"
        }
        val tmpDex = "${remoteDexPath}.tmp.$$"
        val appProcessCmd = "\$( command -v app_process64 || command -v app_process || echo /system/bin/app_process )"
        return buildString {
            append("rm -f '$tmpDex' '$remoteDexPath' && ")
            append("cat > '$tmpDex' && ")
            append("chmod 0444 '$tmpDex' && ")
            append("mv -f '$tmpDex' '$remoteDexPath' && ")
            append("(CLASSPATH='$remoteDexPath' ")
            append("setsid $appProcessCmd /system/bin --nice-name=vyspot_helper ")
            append("com.vyto4ka.vyspot.helper.VyspotShellMain ")
            append("--uid $appUid --token $sessionToken --pkg $packageName ")
            append("</dev/null >/dev/null 2>&1 &)")
        }
    }

    /**
     * Encodes `helper.dex` into 76-character ASCII Base64 lines terminated by [ADB_DEX_EOF_SENTINEL]
     * so `AdbStream` (which lacks half-close and uses a PTY on `shell:`) transfers binary DEX bytes
     * without control-byte corruption or blocking on stdin EOF.
     */
    fun encodeAdbBase64Payload(dexBytes: ByteArray): ByteArray {
        val b64 = java.util.Base64.getMimeEncoder(76, "\n".toByteArray(Charsets.US_ASCII))
            .encodeToString(dexBytes)
        return buildString(b64.length + ADB_DEX_EOF_SENTINEL.length + 3) {
            append(b64)
            append('\n')
            append(ADB_DEX_EOF_SENTINEL)
            append('\n')
        }.toByteArray(Charsets.US_ASCII)
    }

    /**
     * Builds the PTY-safe and half-close-free ADB `shell:` command that reads Base64 lines until
     * [ADB_DEX_EOF_SENTINEL], stages `/data/local/tmp/vyspot_helper.dex` (`0444`), detaches
     * `VyspotShellMain` via `setsid`, and emits [ADB_SPAWN_ACK_MARKER] once forked.
     */
    fun buildAdbBase64StageAndSpawnShellCommand(
        appUid: Int = Process.myUid(),
        sessionToken: String,
        packageName: String = "com.vyto4ka.vyspot",
        remoteDexPath: String = REMOTE_DEX_PATH,
    ): String {
        validateSpawnArguments(appUid, sessionToken, packageName)
        require(!remoteDexPath.contains('\'') && remoteDexPath.startsWith("/")) {
            "Invalid remoteDexPath"
        }
        val tmpDex = "${remoteDexPath}.tmp.$$"
        val appProcessCmd = "\$( command -v app_process64 || command -v app_process || echo /system/bin/app_process )"
        return buildString {
            append("(stty -echo 2>/dev/null || true); ")
            append("rm -f '$tmpDex' '$remoteDexPath' && ")
            append("(while IFS= read -r line; do ")
            append("case \"\$line\" in ${ADB_DEX_EOF_SENTINEL}*) break ;; esac; ")
            append("printf '%s\\n' \"\$line\"; ")
            append("done) | tr -d '\\r' | base64 -d > '$tmpDex' && ")
            append("chmod 0444 '$tmpDex' && ")
            append("mv -f '$tmpDex' '$remoteDexPath' && ")
            append("(CLASSPATH='$remoteDexPath' ")
            append("setsid $appProcessCmd /system/bin --nice-name=vyspot_helper ")
            append("com.vyto4ka.vyspot.helper.VyspotShellMain ")
            append("--uid $appUid --token $sessionToken --pkg $packageName ")
            append("</dev/null >/dev/null 2>&1 &) && ")
            append("printf '__VYSPOT_%s__\\n' 'SPAWNED'")
        }
    }

    private fun validateSpawnArguments(appUid: Int, sessionToken: String, packageName: String) {
        require(appUid > 0) { "Invalid appUid: $appUid" }
        require(sessionToken.matches(Regex("^[0-9a-fA-F]{32,128}$"))) { "Invalid sessionToken" }
        require(packageName.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$"))) {
            "Invalid packageName"
        }
    }

    fun isAlive(): Boolean {
        val binder = helperBinder ?: return false
        return binder.isBinderAlive && binder.pingBinder() && ping() != null
    }

    fun ping(): PingResult? = transactOrNull(CODE_PING) { _, reply ->
        val uid = reply.readInt()
        val version = reply.readInt()
        PingResult(uid = uid, protocolVersion = version)
    }

    fun runProbe(): ProbeResult? = transactOrNull(CODE_PROBE) { _, reply ->
        val raw = reply.readString().orEmpty()
        val obj = JSONObject(raw)
        ProbeResult(
            supported = obj.optBoolean("supported", false),
            hasTestNetwork = obj.optBoolean("hasTestNetwork", false),
            hasPreferTestNetworks = obj.optBoolean("hasPreferTestNetworks", false),
            sdkInt = obj.optInt("sdkInt", 0),
            uid = obj.optInt("uid", -1),
            detail = obj.optString("detail", ""),
        )
    }

    fun setupTestTun(mtu: Int, ipv6: Boolean): TunSetupResult {
        val res = transactOrNull(CODE_SETUP_TEST_TUN, writeArgs = { data ->
            data.writeInt(mtu)
            data.writeInt(if (ipv6) 1 else 0)
        }) { _, reply ->
            val ok = reply.readInt() == 1
            if (ok) {
                val ifaceName = reply.readString().orEmpty()
                val pfd = ParcelFileDescriptor.CREATOR.createFromParcel(reply)
                TunSetupResult(ok = true, ifaceName = ifaceName, pfd = pfd)
            } else {
                val err = reply.readString().orEmpty()
                TunSetupResult(ok = false, errorMessage = err.ifEmpty { "setupTestTun failed" })
            }
        }
        return res ?: TunSetupResult(ok = false, errorMessage = "Helper Binder unavailable")
    }

    fun teardownTestTun(): ActionResult = simpleAction(CODE_TEARDOWN_TEST_TUN)

    fun setPreferTestNetworks(prefer: Boolean): ActionResult =
        simpleAction(CODE_SET_PREFER_TEST) { data ->
            data.writeInt(if (prefer) 1 else 0)
        }

    fun startTethering(type: Int): ActionResult =
        simpleAction(CODE_START_TETHERING) { data ->
            data.writeInt(type)
        }

    fun stopTethering(type: Int = TETHERING_STOP_ALL): ActionResult =
        simpleAction(CODE_STOP_TETHERING) { data ->
            data.writeInt(type)
        }

    fun readNeighbors(): List<ClientSnapshot> {
        val raw = transactOrNull(CODE_READ_NEIGHBORS) { _, reply ->
            reply.readString().orEmpty()
        }
        return ClientSnapshot.parseArrayJson(raw)
    }

    fun getVpnOwnerPackage(): String =
        transactOrNull(CODE_GET_VPN_OWNER) { _, reply ->
            reply.readString().orEmpty()
        }.orEmpty()

    fun grantWriteSecureSettings(): ActionResult = simpleAction(CODE_GRANT_PERMISSIONS)

    fun channelToTetheringType(channel: String): Int? = when (channel.trim().lowercase()) {
        "wifi" -> TETHERING_WIFI
        "usb" -> TETHERING_USB
        "ethernet" -> TETHERING_ETHERNET
        else -> null
    }

    private fun simpleAction(
        code: Int,
        writeArgs: ((Parcel) -> Unit)? = null,
    ): ActionResult {
        val res = transactOrNull(code, writeArgs) { _, reply ->
            val ok = reply.readInt() == 1
            val msg = reply.readString().orEmpty()
            ActionResult(ok = ok, message = msg)
        }
        return res ?: ActionResult(ok = false, message = "Helper Binder unavailable")
    }

    private fun <T> transactOrNull(
        code: Int,
        writeArgs: ((Parcel) -> Unit)? = null,
        readReply: (Parcel, Parcel) -> T,
    ): T? {
        val (binder, token) = synchronized(lock) {
            (helperBinder to activeToken)
        }
        if (binder == null || token.isEmpty() || !binder.isBinderAlive) {
            return null
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(token)
            writeArgs?.invoke(data)
            val ok = binder.transact(code, data, reply, 0)
            if (!ok) return null
            reply.readException()
            readReply(data, reply)
        } catch (_: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
