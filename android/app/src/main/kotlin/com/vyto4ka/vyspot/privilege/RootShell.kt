package com.vyto4ka.vyspot.privilege

import android.content.Context
import com.vyto4ka.vyspot.service.VyspotStateStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Root (`su`) discovery, safe non-spamming probe, and file-staged helper launcher
 * compatible with Magisk (Official/Alpha/Delta/Kitsune), KernelSU / KernelSU-Next / SukiSU / RKSU,
 * APatch, SuperSU, and LineageOS `su`.
 */
object RootShell {

    const val ROOT_REMOTE_DEX_PATH = "/data/local/tmp/vyspot_helper_root.dex"
    const val DEFAULT_PROBE_TIMEOUT_MS = 30_000L
    const val DEFAULT_LAUNCH_TIMEOUT_MS = 10_000L

    private const val MAX_CAPTURE_BYTES = 64 * 1024

    private val SAFE_ABS_PATH_REGEX = Regex("^/[a-zA-Z0-9._/@+-]+$")
    private val SESSION_TOKEN_REGEX = Regex("^[0-9a-fA-F]{32,128}$")
    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    private val KNOWN_SU_PATHS: List<String> = listOf(
        "/debug_ramdisk/su",
        "/sbin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/su/bin/su",
        "/vendor/bin/su",
        "/product/bin/su",
        "/system_ext/bin/su",
        "/odm/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
    )

    internal val SU_ARG_PROFILES: List<List<String>> = listOf(
        listOf("--mount-master", "-c"),
        listOf("-mm", "-c"),
        listOf("-c"),
        listOf("0", "sh", "-c"),
    )

    data class ExecResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false,
        val notFound: Boolean = false,
    )

    interface CommandExecutor {
        fun exec(command: List<String>, timeoutMs: Long): ExecResult
    }

    object ProcessCommandExecutor : CommandExecutor {
        override fun exec(command: List<String>, timeoutMs: Long): ExecResult {
            if (command.isEmpty()) {
                return ExecResult(exitCode = -1, stdout = "", stderr = "empty command")
            }
            var proc: Process? = null
            return try {
                proc = ProcessBuilder(command).start()
                // Close stdin immediately so `su` never blocks waiting for interactive input.
                runCatching { proc.outputStream.close() }

                val outCollector = StreamCollector(proc.inputStream)
                val errCollector = StreamCollector(proc.errorStream)
                val outThread = Thread(outCollector, "vyspot-su-out").apply { isDaemon = true }
                val errThread = Thread(errCollector, "vyspot-su-err").apply { isDaemon = true }
                outThread.start()
                errThread.start()

                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    runCatching { outThread.join(200) }
                    runCatching { errThread.join(200) }
                    ExecResult(
                        exitCode = -2,
                        stdout = outCollector.text(),
                        stderr = errCollector.text().ifBlank { "timeout after ${timeoutMs}ms" },
                        timedOut = true,
                    )
                } else {
                    runCatching { outThread.join(500) }
                    runCatching { errThread.join(500) }
                    ExecResult(
                        exitCode = proc.exitValue(),
                        stdout = outCollector.text(),
                        stderr = errCollector.text(),
                    )
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                proc?.destroyForcibly()
                ExecResult(exitCode = -3, stdout = "", stderr = "interrupted: ${e.message.orEmpty()}")
            } catch (e: IOException) {
                val msg = e.message.orEmpty()
                val lower = msg.lowercase()
                val isPermissionDenied = lower.contains("error=13") ||
                    lower.contains("permission denied") ||
                    lower.contains("eacces")
                if (isPermissionDenied) {
                    ExecResult(exitCode = 13, stdout = "", stderr = msg, notFound = false)
                } else {
                    ExecResult(exitCode = 127, stdout = "", stderr = msg, notFound = true)
                }
            } catch (t: Throwable) {
                ExecResult(exitCode = -4, stdout = "", stderr = t.message ?: t.javaClass.simpleName)
            }
        }

        private class StreamCollector(private val input: InputStream) : Runnable {
            private val buffer = ByteArrayOutputStream(1024)

            override fun run() {
                val chunk = ByteArray(4096)
                var total = 0
                try {
                    input.use { stream ->
                        while (true) {
                            val read = stream.read(chunk)
                            if (read < 0) break
                            if (read > 0 && total < MAX_CAPTURE_BYTES) {
                                val allowed = minOf(read, MAX_CAPTURE_BYTES - total)
                                buffer.write(chunk, 0, allowed)
                                total += allowed
                            }
                        }
                    }
                } catch (_: IOException) {
                }
            }

            fun text(): String = String(buffer.toByteArray(), Charsets.UTF_8)
        }
    }

    sealed class RootProbeResult {
        data class Granted(
            val suBinary: String,
            val prefixArgs: List<String>,
            val idOutput: String,
        ) : RootProbeResult()

        data class Denied(
            val exitCode: Int,
            val detail: String,
        ) : RootProbeResult()

        data class NotFound(
            val detail: String,
        ) : RootProbeResult()

        data class Timeout(
            val detail: String,
        ) : RootProbeResult()
    }

    /**
     * Returns deduplicated `su` candidates starting with bare `"su"` (required for KernelSU / APatch
     * kernel `execve` hooks and `$PATH`), followed by `<dir>/su` from [pathEnv], followed by common
     * Android root manager paths.
     */
    fun discoverSuCandidates(pathEnv: String? = System.getenv("PATH")): List<String> {
        val result = LinkedHashSet<String>()
        result.add("su")

        if (!pathEnv.isNullOrBlank()) {
            for (rawDir in pathEnv.split(File.pathSeparatorChar, ':')) {
                val trimmed = rawDir.trim()
                if (trimmed.isEmpty()) continue
                val normalized = trimmed.trimEnd('/')
                val candidate = if (normalized.isEmpty()) "/su" else "$normalized/su"
                result.add(candidate)
            }
        }

        for (known in KNOWN_SU_PATHS) {
            result.add(known)
        }
        return result.toList()
    }

    /**
     * Fast non-exec hint for UI indication (`rootAvailable`).
     * Never used to block explicit root requests or `privilegeMode == "root"`, because KernelSU and
     * APatch hide `su` from `stat`/`File.exists()` until `execve("su", ...)` is invoked.
     */
    fun hasSuBinaryHint(pathEnv: String? = System.getenv("PATH")): Boolean =
        discoverSuCandidates(pathEnv)
            .asSequence()
            .filter { it.startsWith("/") }
            .any { path -> runCatching { File(path).exists() }.getOrDefault(false) }

    /**
     * Probes root access using a cascade of argument profiles (`--mount-master -c`, `-mm -c`, `-c`,
     * `0 sh -c`).
     *
     * Anti-spam invariant: if `su` executes and explicitly denies access (without indicating an
     * unsupported CLI option), returns [RootProbeResult.Denied] immediately without retrying
     * remaining profiles or binaries, preventing duplicate Magisk prompts.
     */
    fun probeRootAccess(
        timeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
        executor: CommandExecutor = ProcessCommandExecutor,
        pathEnv: String? = System.getenv("PATH"),
        fileExists: (String) -> Boolean = { path -> runCatching { File(path).exists() }.getOrDefault(false) },
    ): RootProbeResult {
        val allCandidates = discoverSuCandidates(pathEnv)
        val candidatesToTry = buildList {
            add("su")
            for (path in allCandidates) {
                if (path != "su" && fileExists(path)) {
                    add(path)
                }
            }
        }

        var lastNotFoundDetail = "su binary not found"

        for (suBinary in candidatesToTry) {
            var binaryNotFound = false
            var lastFlagExitCode = 1
            var lastFlagDetail = "su rejected all argument profiles ($suBinary)"

            for (profile in SU_ARG_PROFILES) {
                val cmd = buildList(profile.size + 2) {
                    add(suBinary)
                    addAll(profile)
                    add("id")
                }
                val res = executor.exec(cmd, timeoutMs)

                if (res.timedOut) {
                    return RootProbeResult.Timeout(
                        "su timed out after ${timeoutMs}ms ($suBinary)",
                    )
                }

                if (res.notFound || (res.exitCode == 127 && isNotFoundDetail(res.stderr, res.stdout))) {
                    lastNotFoundDetail = formatExecDetail(suBinary, res)
                    binaryNotFound = true
                    break
                }

                if (res.exitCode == 0 && res.stdout.contains("uid=0")) {
                    return RootProbeResult.Granted(
                        suBinary = suBinary,
                        prefixArgs = profile,
                        idOutput = res.stdout.trim(),
                    )
                }

                if (res.exitCode != 0 && !isExplicitDenial(res) && isFlagUsageError(res.stderr, res.stdout)) {
                    lastFlagExitCode = res.exitCode
                    lastFlagDetail = formatExecDetail(suBinary, res)
                    continue
                }

                // Explicit denial (or uid!=0): stop immediately to avoid triggering another Magisk prompt.
                return RootProbeResult.Denied(
                    exitCode = res.exitCode,
                    detail = formatExecDetail(suBinary, res),
                )
            }

            if (!binaryNotFound) {
                return RootProbeResult.Denied(
                    exitCode = lastFlagExitCode,
                    detail = lastFlagDetail,
                )
            }
        }

        return RootProbeResult.NotFound(lastNotFoundDetail)
    }

    /**
     * Builds the file-staged root helper launch command without streaming binary bytes over `stdin`.
     * Copies [cacheDexPath] into [remoteDexPath] (`/data/local/tmp/vyspot_helper_root.dex`),
     * marks it `0444` (Android 14+ read-only DEX requirement), and detaches `VyspotShellMain` via
     * `setsid` using `/system/bin/app_process64` (with fallback to `app_process`).
     */
    fun buildRootHelperLaunchCommand(
        cacheDexPath: String,
        remoteDexPath: String = ROOT_REMOTE_DEX_PATH,
        appUid: Int,
        packageName: String,
        sessionToken: String,
    ): String {
        validateSafePath("cacheDexPath", cacheDexPath)
        validateSafePath("remoteDexPath", remoteDexPath)
        require(appUid > 0) { "Invalid appUid: $appUid" }
        require(SESSION_TOKEN_REGEX.matches(sessionToken)) { "Invalid sessionToken" }
        require(PACKAGE_NAME_REGEX.matches(packageName)) { "Invalid packageName" }

        val tmpDex = "${remoteDexPath}.tmp.$$"
        val appProcessCmd = "\$( [ -x /system/bin/app_process64 ] && echo /system/bin/app_process64 || " +
            "( [ -x /system/bin/app_process ] && echo /system/bin/app_process || " +
            "command -v app_process64 || command -v app_process || echo /system/bin/app_process ) )"

        return buildString {
            append("rm -f '$tmpDex' '$remoteDexPath' && ")
            append("cat '$cacheDexPath' > '$tmpDex' && ")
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
     * Probes root first (giving the user up to 30 s to confirm the Magisk dialog) and then launches
     * `VyspotShellMain` from the cached DEX file using the verified `suBinary` + `prefixArgs`.
     */
    @Suppress("UNUSED_PARAMETER")
    fun spawnHelper(
        context: Context,
        cacheDexPath: String,
        appUid: Int,
        packageName: String,
        sessionToken: String,
        executor: CommandExecutor = ProcessCommandExecutor,
    ): Pair<Boolean, String> {
        val launchCmd = runCatching {
            buildRootHelperLaunchCommand(
                cacheDexPath = cacheDexPath,
                remoteDexPath = ROOT_REMOTE_DEX_PATH,
                appUid = appUid,
                packageName = packageName,
                sessionToken = sessionToken,
            )
        }.getOrElse { err ->
            val msg = err.message ?: "Invalid root helper launch arguments"
            VyspotStateStore.log("Root helper argument validation failed: $msg", notify = false)
            return false to msg
        }

        return when (val probe = probeRootAccess(timeoutMs = DEFAULT_PROBE_TIMEOUT_MS, executor = executor)) {
            is RootProbeResult.Granted -> {
                val cmd = buildList(probe.prefixArgs.size + 2) {
                    add(probe.suBinary)
                    addAll(probe.prefixArgs)
                    add(launchCmd)
                }
                val execRes = executor.exec(cmd, DEFAULT_LAUNCH_TIMEOUT_MS)
                if (!execRes.timedOut && !execRes.notFound && execRes.exitCode == 0) {
                    true to "ok"
                } else {
                    val detail = formatExecDetail(probe.suBinary, execRes)
                    VyspotStateStore.log("Root helper launch failed: $detail", notify = false)
                    false to "Root helper launch failed ($detail)"
                }
            }

            is RootProbeResult.Denied -> {
                val msg = "Root access denied (${probe.detail}). " +
                    "Check Magisk (Superuser / DenyList) or grant Superuser to vyspot manually in KernelSU / SukiSU / APatch."
                VyspotStateStore.log(msg, notify = false)
                false to msg
            }

            is RootProbeResult.NotFound -> {
                val msg = "Root (su) not found (${probe.detail}). " +
                    "In Magisk check DenyList / Superuser; in KernelSU / SukiSU / APatch enable Superuser for vyspot manually in the manager."
                VyspotStateStore.log(msg, notify = false)
                false to msg
            }

            is RootProbeResult.Timeout -> {
                val msg = "Root request timed out (${probe.detail}). " +
                    "Confirm the Superuser prompt in Magisk or enable Superuser for vyspot in KernelSU / SukiSU / APatch."
                VyspotStateStore.log(msg, notify = false)
                false to msg
            }
        }
    }

    private fun validateSafePath(name: String, path: String) {
        require(path.isNotBlank() && !path.contains("..") && SAFE_ABS_PATH_REGEX.matches(path)) {
            "Invalid $name"
        }
    }

    private fun isExplicitDenial(res: ExecResult): Boolean {
        if (res.exitCode == 13) return true
        val combined = "${res.stderr}\n${res.stdout}".lowercase()
        return combined.contains("permission denied") ||
            combined.contains("not allowed") ||
            combined.contains("eacces") ||
            combined.contains("denied") ||
            combined.contains("rejected")
    }

    private fun isFlagUsageError(stderr: String, stdout: String): Boolean {
        val combined = "$stderr\n$stdout".lowercase()
        return combined.contains("unknown option") ||
            combined.contains("invalid option") ||
            combined.contains("unrecognized") ||
            combined.contains("illegal option") ||
            combined.contains("bad option") ||
            combined.contains("usage:") ||
            combined.contains("unknown user") ||
            combined.contains("unknown id") ||
            combined.contains("invalid uid")
    }

    private fun isNotFoundDetail(stderr: String, stdout: String): Boolean {
        val combined = "$stderr\n$stdout".lowercase()
        return combined.contains("not found") ||
            combined.contains("no such file") ||
            combined.contains("enoent") ||
            combined.contains("error=2")
    }

    private fun formatExecDetail(suBinary: String, res: ExecResult): String {
        val err = res.stderr.trim()
        val out = res.stdout.trim()
        val body = when {
            err.isNotEmpty() && out.isNotEmpty() -> "$err | $out"
            err.isNotEmpty() -> err
            out.isNotEmpty() -> out
            res.timedOut -> "timeout"
            else -> "exit=${res.exitCode}"
        }
        return "$suBinary: $body"
    }
}
