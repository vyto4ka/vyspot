package com.vyto4ka.vyspot

import com.vyto4ka.vyspot.doctor.ServiceDoctor
import com.vyto4ka.vyspot.privilege.HelperClient
import com.vyto4ka.vyspot.privilege.PrivilegeCoordinator
import com.vyto4ka.vyspot.privilege.RootShell
import com.vyto4ka.vyspot.service.ClientSnapshot
import com.vyto4ka.vyspot.service.UpstreamMonitor
import com.vyto4ka.vyspot.service.VyspotSettingsData
import com.vyto4ka.vyspot.service.VyspotStateStore
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

class RootAndDoctorUnitTest {

    private class FakeCommandExecutor(
        private val handler: (List<String>, Long) -> RootShell.ExecResult,
    ) : RootShell.CommandExecutor {
        val calls = mutableListOf<List<String>>()
        val timeouts = mutableListOf<Long>()

        override fun exec(command: List<String>, timeoutMs: Long): RootShell.ExecResult {
            calls.add(command)
            timeouts.add(timeoutMs)
            return handler(command, timeoutMs)
        }
    }

    @Test
    fun discoverSuCandidatesStartsWithBareSuParsesPathAndIncludesSuBinSu() {
        val candidates = RootShell.discoverSuCandidates(
            pathEnv = "/custom/bin/:/system/bin:/sbin:/custom/bin",
        )

        assertEquals("su", candidates.first())
        assertEquals("/custom/bin/su", candidates[1])
        assertTrue(candidates.contains("/su/bin/su"))
        assertTrue(candidates.contains("/debug_ramdisk/su"))
        assertTrue(candidates.contains("/sbin/su"))
        assertTrue(candidates.contains("/system/bin/su"))
        assertTrue(candidates.contains("/system/xbin/su"))
        assertTrue(candidates.contains("/vendor/bin/su"))
        assertTrue(candidates.contains("/product/bin/su"))
        assertTrue(candidates.contains("/system_ext/bin/su"))
        assertTrue(candidates.contains("/odm/bin/su"))
        assertTrue(candidates.contains("/data/adb/ksu/bin/su"))
        assertTrue(candidates.contains("/data/adb/ap/bin/su"))
        assertEquals("Candidates must be deduplicated", candidates.size, candidates.toSet().size)
    }

    @Test
    fun probeRootAccessSupportsMagiskSuperSuLineageOsAndPreventsDialogSpam() {
        // 1. Magisk --mount-master -> Granted on first call
        val magiskExec = FakeCommandExecutor { cmd, _ ->
            if (cmd == listOf("su", "--mount-master", "-c", "id")) {
                RootShell.ExecResult(0, "uid=0(root) gid=0(root) context=u:r:magisk:s0\n", "")
            } else {
                RootShell.ExecResult(1, "", "unexpected call")
            }
        }
        val magiskRes = RootShell.probeRootAccess(
            timeoutMs = 30_000L,
            executor = magiskExec,
            fileExists = { false },
        )
        assertTrue(magiskRes is RootShell.RootProbeResult.Granted)
        magiskRes as RootShell.RootProbeResult.Granted
        assertEquals("su", magiskRes.suBinary)
        assertEquals(listOf("--mount-master", "-c"), magiskRes.prefixArgs)
        assertTrue(magiskRes.idOutput.contains("uid=0"))
        assertEquals(1, magiskExec.calls.size)
        assertEquals(30_000L, magiskExec.timeouts.single())

        // 2. SuperSU: unknown option --mount-master / invalid option -mm -> fallback to -c -> Granted
        val supersuExec = FakeCommandExecutor { cmd, _ ->
            when (cmd) {
                listOf("su", "--mount-master", "-c", "id") ->
                    RootShell.ExecResult(1, "", "su: unknown option --mount-master")
                listOf("su", "-mm", "-c", "id") ->
                    RootShell.ExecResult(1, "", "su: invalid option -- m")
                listOf("su", "-c", "id") ->
                    RootShell.ExecResult(0, "uid=0(root) gid=0(root)\n", "")
                else -> RootShell.ExecResult(1, "", "unexpected")
            }
        }
        val supersuRes = RootShell.probeRootAccess(
            executor = supersuExec,
            fileExists = { false },
        )
        assertTrue(supersuRes is RootShell.RootProbeResult.Granted)
        supersuRes as RootShell.RootProbeResult.Granted
        assertEquals(listOf("-c"), supersuRes.prefixArgs)
        assertEquals(3, supersuExec.calls.size)

        // 3. LineageOS su: usage errors on flag profiles -> fallback to `0 sh -c` -> Granted
        val lineageExec = FakeCommandExecutor { cmd, _ ->
            when (cmd) {
                listOf("su", "--mount-master", "-c", "id"),
                listOf("su", "-mm", "-c", "id"),
                listOf("su", "-c", "id") ->
                    RootShell.ExecResult(1, "", "usage: su [UID[,GID,...]] [COMMAND [ARG...]]")
                listOf("su", "0", "sh", "-c", "id") ->
                    RootShell.ExecResult(0, "uid=0(root) gid=0(root)\n", "")
                else -> RootShell.ExecResult(1, "", "unexpected")
            }
        }
        val lineageRes = RootShell.probeRootAccess(
            executor = lineageExec,
            fileExists = { false },
        )
        assertTrue(lineageRes is RootShell.RootProbeResult.Granted)
        lineageRes as RootShell.RootProbeResult.Granted
        assertEquals(listOf("0", "sh", "-c"), lineageRes.prefixArgs)
        assertEquals(4, lineageExec.calls.size)

        // 4. Magisk Denied -> MUST stop after exactly 1 call (zero dialog spam!)
        for (deniedResult in listOf(
            RootShell.ExecResult(1, "", "Permission denied"),
            RootShell.ExecResult(13, "", ""),
            RootShell.ExecResult(1, "", ""),
        )) {
            val deniedExec = FakeCommandExecutor { _, _ -> deniedResult }
            val res = RootShell.probeRootAccess(
                executor = deniedExec,
                fileExists = { it == "/sbin/su" },
            )
            assertTrue("Expected Denied for $deniedResult, got $res", res is RootShell.RootProbeResult.Denied)
            assertEquals(
                "Must make exactly 1 su call on denial to avoid Magisk dialog spam",
                1,
                deniedExec.calls.size,
            )
        }

        // 5. KernelSU without allowlist -> su ENOENT and no visible absolute binary -> NotFound
        val notFoundExec = FakeCommandExecutor { _, _ ->
            RootShell.ExecResult(127, "", "Cannot run program \"su\": error=2, No such file or directory", notFound = true)
        }
        val notFoundRes = RootShell.probeRootAccess(
            executor = notFoundExec,
            fileExists = { false },
        )
        assertTrue(notFoundRes is RootShell.RootProbeResult.NotFound)
        assertEquals(1, notFoundExec.calls.size)

        // 6. Absolute path fallback when bare "su" returns NotFound but /su/bin/su exists
        val absFallbackExec = FakeCommandExecutor { cmd, _ ->
            when (cmd.first()) {
                "su" -> RootShell.ExecResult(127, "", "ENOENT", notFound = true)
                "/su/bin/su" -> RootShell.ExecResult(0, "uid=0(root)", "")
                else -> RootShell.ExecResult(127, "", "ENOENT", notFound = true)
            }
        }
        val absRes = RootShell.probeRootAccess(
            executor = absFallbackExec,
            pathEnv = "/system/bin",
            fileExists = { it == "/su/bin/su" },
        )
        assertTrue(absRes is RootShell.RootProbeResult.Granted)
        assertEquals("/su/bin/su", (absRes as RootShell.RootProbeResult.Granted).suBinary)

        // 7. Timeout -> returns Timeout immediately on first call
        val timeoutExec = FakeCommandExecutor { _, _ ->
            RootShell.ExecResult(-2, "", "timeout after 30000ms", timedOut = true)
        }
        val timeoutRes = RootShell.probeRootAccess(
            executor = timeoutExec,
            fileExists = { false },
        )
        assertTrue(timeoutRes is RootShell.RootProbeResult.Timeout)
        assertEquals(1, timeoutExec.calls.size)
    }

    @Test
    fun buildRootHelperLaunchCommandValidatesInputsAndStagesFileReadOnly() {
        val validToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val cmd = RootShell.buildRootHelperLaunchCommand(
            cacheDexPath = "/data/user/0/com.vyto4ka.vyspot/cache/helper.dex",
            remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
            appUid = 10245,
            packageName = "com.vyto4ka.vyspot",
            sessionToken = validToken,
        )
        assertTrue(cmd.contains("cat '/data/user/0/com.vyto4ka.vyspot/cache/helper.dex'"))
        assertTrue(cmd.contains("chmod 0444"))
        assertTrue(cmd.contains(RootShell.ROOT_REMOTE_DEX_PATH))
        assertTrue(cmd.contains("setsid"))
        assertTrue(cmd.contains("/system/bin/app_process64"))
        assertTrue(cmd.contains("com.vyto4ka.vyspot.helper.VyspotShellMain"))
        assertTrue(cmd.contains("--uid 10245 --token $validToken --pkg com.vyto4ka.vyspot"))
        assertFalse(cmd.contains("\$(("))

        // Negative shell-injection defense tests
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/tmp/a';id;'",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "relative/helper.dex",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/data/cache/../evil.dex",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/data/cache/helper.dex",
                remoteDexPath = "/data/local/tmp/foo\$(id).dex",
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/data/cache/helper.dex",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 0,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/data/cache/helper.dex",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot;reboot",
                sessionToken = validToken,
            )
        }
        expectIllegalArgument {
            RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = "/data/cache/helper.dex",
                remoteDexPath = RootShell.ROOT_REMOTE_DEX_PATH,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = "not-hex;id",
            )
        }

        // Verify the file-copy staging pipeline executes cleanly in POSIX sh without stdin piping
        val tempDir = Files.createTempDirectory("vyspot-root-stage-test")
        try {
            val srcDex = tempDir.resolve("helper.dex").toFile()
            val dstDex = tempDir.resolve("vyspot_helper_root.dex").toFile()
            val payload = ByteArray(4096) { i -> ((i * 31) and 0xFF).toByte() }
            srcDex.writeBytes(payload)

            val shCmd = RootShell.buildRootHelperLaunchCommand(
                cacheDexPath = srcDex.absolutePath,
                remoteDexPath = dstDex.absolutePath,
                appUid = 10245,
                packageName = "com.vyto4ka.vyspot",
                sessionToken = validToken,
            )
            val res = RootShell.ProcessCommandExecutor.exec(listOf("sh", "-c", shCmd), 4_000L)
            assertEquals("Expected clean exit from root staging shell command: ${res.stderr}", 0, res.exitCode)
            assertTrue(dstDex.isFile)
            assertArrayEquals(payload, dstDex.readBytes())
            assertFalse("Staged root DEX must be read-only (0444)", dstDex.canWrite())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun privilegeCoordinatorAlwaysSelectsRootWhenModeIsRootAndPreservesShizukuInvariant() {
        // mode == "root" MUST select SpawnViaRoot even when rootAvailable == false (KernelSU / APatch hidden su)
        val rootWhenHidden = PrivilegeCoordinator.selectPrivilegePlan(
            privilegeMode = "root",
            helperAlive = false,
            shizukuRunning = false,
            shizukuGranted = false,
            rootAvailable = false,
            writeSecureGranted = false,
            wifiConnected = true,
            coldStartSetting = false,
            sdkInt = 35,
        )
        assertEquals(PrivilegeCoordinator.PrivilegePlan.SpawnViaRoot, rootWhenHidden)

        val rootWithShizukuRunning = PrivilegeCoordinator.selectPrivilegePlan(
            privilegeMode = "root",
            helperAlive = false,
            shizukuRunning = true,
            shizukuGranted = true,
            rootAvailable = false,
            writeSecureGranted = true,
            wifiConnected = false,
            coldStartSetting = true,
            sdkInt = 35,
        )
        assertEquals(PrivilegeCoordinator.PrivilegePlan.SpawnViaRoot, rootWithShizukuRunning)

        // mode == "auto" with Shizuku running + not granted + rootAvailable -> SpawnViaRoot (never BuiltinAdb)
        val autoRootOverUnauthedShizuku = PrivilegeCoordinator.selectPrivilegePlan(
            privilegeMode = "auto",
            helperAlive = false,
            shizukuRunning = true,
            shizukuGranted = false,
            rootAvailable = true,
            writeSecureGranted = true,
            wifiConnected = false,
            coldStartSetting = true,
            sdkInt = 35,
        )
        assertEquals(PrivilegeCoordinator.PrivilegePlan.SpawnViaRoot, autoRootOverUnauthedShizuku)

        // mode == "auto" with Shizuku running + granted -> SpawnViaShizuku (never BuiltinAdb)
        val autoShizukuGranted = PrivilegeCoordinator.selectPrivilegePlan(
            privilegeMode = "auto",
            helperAlive = false,
            shizukuRunning = true,
            shizukuGranted = true,
            rootAvailable = true,
            writeSecureGranted = true,
            wifiConnected = false,
            coldStartSetting = true,
            sdkInt = 35,
        )
        assertEquals(PrivilegeCoordinator.PrivilegePlan.SpawnViaShizuku, autoShizukuGranted)
    }

    @Test
    fun serviceDoctorClassifyPhantomMonitorFlagCoversAllApiTiers() {
        // API < 31: always disabled/safe regardless of raw flag
        for (sdk in listOf(26, 29, 30)) {
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag(null, sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("true", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("1", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("false", sdk))
        }

        // API 31..33: unset/blank means active (false); only "false"/"0" means disabled (true)
        for (sdk in listOf(31, 32, 33)) {
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag(null, sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("", sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("   ", sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("true", sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("1", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("false", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag(" FALSE ", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("0", sdk))
        }

        // API 34+: unset/blank defaults to safe (true); explicit "true"/"1" means active (false)
        for (sdk in listOf(34, 35, 36)) {
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag(null, sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("false", sdk))
            assertTrue(ServiceDoctor.classifyPhantomMonitorFlag("0", sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("true", sdk))
            assertFalse(ServiceDoctor.classifyPhantomMonitorFlag("1", sdk))
        }
    }

    @Test
    fun upstreamMonitorResolveDnsTargetHandlesIpv4Ipv6PortsAndFallbacks() {
        val activeVpnV4 = UpstreamMonitor.ActiveVpnDetails(
            network = null,
            networkHandle = 123L,
            vpnActive = true,
            vpnMtu = 1400,
            vpnHasIpv6 = false,
            vpnDns = "10.0.0.2",
            hasKeqdroidSignature = false,
        )
        val activeVpnV6 = activeVpnV4.copy(vpnDns = "fd00::2", vpnHasIpv6 = true)
        val inactiveVpn = activeVpnV4.copy(vpnActive = false, vpnDns = "10.0.0.2")

        // Custom IPv4 without port
        assertEquals(
            "1.1.1.1:53",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(customDns = "1.1.1.1"), activeVpnV4),
        )
        // Custom IPv4 with port
        assertEquals(
            "8.8.8.8:5353",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(customDns = "8.8.8.8:5353"), activeVpnV4),
        )
        // Custom bare IPv6
        assertEquals(
            "[2606:4700:4700::1111]:53",
            UpstreamMonitor.resolveDnsTarget(
                VyspotSettingsData(customDns = "2606:4700:4700::1111"),
                activeVpnV4,
            ),
        )
        // Custom bracketed IPv6 without port
        assertEquals(
            "[2606:4700:4700::1111]:53",
            UpstreamMonitor.resolveDnsTarget(
                VyspotSettingsData(customDns = "[2606:4700:4700::1111]"),
                activeVpnV4,
            ),
        )
        // Custom bracketed IPv6 with explicit port
        assertEquals(
            "[2606:4700:4700::1111]:853",
            UpstreamMonitor.resolveDnsTarget(
                VyspotSettingsData(customDns = "[2606:4700:4700::1111]:853"),
                activeVpnV4,
            ),
        )
        // Fallback to active VPN DNS (IPv4 and IPv6)
        assertEquals(
            "10.0.0.2:53",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(upstreamMode = "vpn", customDns = ""), activeVpnV4),
        )
        assertEquals(
            "[fd00::2]:53",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(upstreamMode = "vpn", customDns = ""), activeVpnV6),
        )
        // Fallback to keqdroid default DNS when VPN inactive or SOCKS5 mode
        assertEquals(
            "172.19.0.2:53",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(upstreamMode = "vpn", customDns = ""), inactiveVpn),
        )
        assertEquals(
            "172.19.0.2:53",
            UpstreamMonitor.resolveDnsTarget(VyspotSettingsData(upstreamMode = "socks5", customDns = ""), activeVpnV4),
        )
    }

    @Test
    fun vyspotStateStoreRingBufferClientParsingAndSettingsClampingWork() {
        // 1. Log ring buffer strictly capped at MAX_LOG_LINES = 500
        VyspotStateStore.clearLogs(notify = false)
        for (i in 1..550) {
            VyspotStateStore.log("entry-$i", notify = false)
        }
        val logs = VyspotStateStore.snapshotData().logs
        assertEquals(VyspotStateStore.MAX_LOG_LINES, logs.size)
        assertTrue(logs.first().endsWith("entry-51"))
        assertTrue(logs.last().endsWith("entry-550"))

        // 2. ClientSnapshot.parseArrayJson edge cases (broken JSON, blank IP, valid rows)
        assertTrue(ClientSnapshot.parseArrayJson(null).isEmpty())
        assertTrue(ClientSnapshot.parseArrayJson("   ").isEmpty())
        assertTrue(ClientSnapshot.parseArrayJson("{not valid json").isEmpty())
        val parsedClients = ClientSnapshot.parseArrayJson(
            """[
                {"ip": "", "mac": "aa:bb:cc:dd:ee:01", "iface": "wlan1", "state": "REACHABLE"},
                {"ip": "   ", "mac": "aa:bb:cc:dd:ee:02", "iface": "wlan1", "state": "REACHABLE"},
                "not-an-object",
                {"ip": " 192.168.43.10 ", "mac": "aa:bb:cc:dd:ee:ff", "iface": "wlan1", "state": "REACHABLE"}
            ]""",
        )
        assertEquals(1, parsedClients.size)
        assertEquals("192.168.43.10", parsedClients[0].ip)
        assertEquals("aa:bb:cc:dd:ee:ff", parsedClients[0].mac)

        // 3. VyspotSettingsData.fromJson clamping and invalid enum fallback
        val clampedLow = VyspotSettingsData.fromJson(
            JSONObject(
                mapOf(
                    "channels" to listOf("invalid", "bluetooth"),
                    "upstreamMode" to "bogus",
                    "socks5Host" to "   ",
                    "socks5Port" to -5,
                    "graceWindowMs" to -100,
                    "customMtu" to 500,
                    "udpNatMode" to "bogus",
                    "privilegeMode" to "bogus",
                    "adbTcpPort" to 80,
                    "fallbackPort" to 10,
                ),
            ),
        )
        assertEquals(listOf("wifi"), clampedLow.channels)
        assertEquals("vpn", clampedLow.upstreamMode)
        assertEquals("127.0.0.1", clampedLow.socks5Host)
        assertEquals(1, clampedLow.socks5Port)
        assertEquals(0, clampedLow.graceWindowMs)
        assertEquals(1280, clampedLow.customMtu)
        assertEquals("eim", clampedLow.udpNatMode)
        assertEquals("auto", clampedLow.privilegeMode)
        assertEquals(1024, clampedLow.adbTcpPort)
        assertEquals(1024, clampedLow.fallbackPort)

        val clampedHigh = VyspotSettingsData.fromJson(
            JSONObject(
                mapOf(
                    "socks5Port" to 99999,
                    "graceWindowMs" to 999_999,
                    "customMtu" to 9000,
                    "adbTcpPort" to 70000,
                    "fallbackPort" to 70000,
                ),
            ),
        )
        assertEquals(65535, clampedHigh.socks5Port)
        assertEquals(30_000, clampedHigh.graceWindowMs)
        assertEquals(1500, clampedHigh.customMtu)
        assertEquals(65535, clampedHigh.adbTcpPort)
        assertEquals(65535, clampedHigh.fallbackPort)
    }

    @Test
    fun helperClientRejectsShellInjectionAndMapsChannels() {
        val validToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        // Shell injection rejection on both pipe and ADB Base64 builders
        expectIllegalArgument {
            HelperClient.buildStageAndSpawnShellCommand(
                appUid = 0,
                sessionToken = validToken,
                packageName = "com.vyto4ka.vyspot",
            )
        }
        expectIllegalArgument {
            HelperClient.buildStageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = "$validToken;id",
                packageName = "com.vyto4ka.vyspot",
            )
        }
        expectIllegalArgument {
            HelperClient.buildStageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = validToken,
                packageName = "com.vyto4ka.vyspot && whoami",
            )
        }
        expectIllegalArgument {
            HelperClient.buildStageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = validToken,
                packageName = "com.vyto4ka.vyspot",
                remoteDexPath = "/data/local/tmp/x';id;'",
            )
        }
        expectIllegalArgument {
            HelperClient.buildAdbBase64StageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = validToken,
                packageName = "com.vyto4ka.vyspot",
                remoteDexPath = "relative.dex",
            )
        }
        expectIllegalArgument {
            HelperClient.buildAdbBase64StageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = "short",
                packageName = "com.vyto4ka.vyspot",
            )
        }

        // channelToTetheringType mapping
        assertEquals(HelperClient.TETHERING_WIFI, HelperClient.channelToTetheringType("wifi"))
        assertEquals(HelperClient.TETHERING_WIFI, HelperClient.channelToTetheringType(" WIFI "))
        assertEquals(HelperClient.TETHERING_USB, HelperClient.channelToTetheringType("usb"))
        assertEquals(HelperClient.TETHERING_ETHERNET, HelperClient.channelToTetheringType("Ethernet"))
        assertNull(HelperClient.channelToTetheringType("bluetooth"))
        assertNull(HelperClient.channelToTetheringType(""))
    }

    private fun expectIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException was not thrown")
    }
}
