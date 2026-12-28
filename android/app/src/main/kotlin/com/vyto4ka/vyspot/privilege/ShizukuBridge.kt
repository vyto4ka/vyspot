package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Wrapper around `Shizuku-API` (`dev.rikka.shizuku:api:13.1.5`) compatible with Shizuku,
 * Shizuku-Next, thedjchi/Shizuku, Sui, Stellar, and AxManager.
 */
object ShizukuBridge {

    const val REQUEST_CODE_SHIZUKU_PERMISSION = 4201

    fun isRunning(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isPermissionGranted(): Boolean {
        if (!isRunning()) return false
        return runCatching {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        }.getOrDefault(false)
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE_SHIZUKU_PERMISSION): Boolean {
        if (!isRunning()) return false
        if (isPermissionGranted()) return true
        return runCatching {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.requestPermission(requestCode)
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Stages `assets/helper/helper.dex` to `/data/local/tmp/vyspot_helper.dex` (`0444`) via stdin
     * and spawns `VyspotShellMain` through reflective `Shizuku.newProcess(String[], String[], String)`.
     */
    fun spawnHelper(context: Context): Boolean {
        if (!isPermissionGranted()) return false

        val dexBytes = runCatching { HelperClient.loadHelperDexBytes(context) }.getOrNull()
            ?: return false
        val (token, latch) = HelperClient.prepareNewHandshake(context)
        val cmd = HelperClient.buildStageAndSpawnShellCommand(
            appUid = Process.myUid(),
            sessionToken = token,
            packageName = context.packageName,
        )

        val spawned = runCatching {
            val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply {
                isAccessible = true
            }
            val remoteProc = newProcessMethod.invoke(
                null,
                arrayOf("sh", "-c", cmd),
                null,
                null,
            ) as java.lang.Process

            remoteProc.outputStream.use { out ->
                out.write(dexBytes)
                out.flush()
            }
            runCatching { remoteProc.waitFor(3, TimeUnit.SECONDS) }
            true
        }.getOrDefault(false)

        if (!spawned) return false
        return HelperClient.awaitHandshake(latch, timeoutMs = 8_000L)
    }
}
