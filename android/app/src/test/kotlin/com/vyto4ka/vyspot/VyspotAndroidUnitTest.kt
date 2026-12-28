package com.vyto4ka.vyspot

import com.vyto4ka.vyspot.doctor.OemAutostart
import com.vyto4ka.vyspot.privilege.AdbKeyStore
import com.vyto4ka.vyspot.privilege.BuiltinAdbStarter
import com.vyto4ka.vyspot.privilege.ForcedWirelessAdb
import com.vyto4ka.vyspot.privilege.HelperBinderProvider
import com.vyto4ka.vyspot.privilege.HelperClient
import com.vyto4ka.vyspot.privilege.PrivilegeCoordinator
import com.vyto4ka.vyspot.service.AppSnapshotData
import com.vyto4ka.vyspot.service.ClientSnapshot
import com.vyto4ka.vyspot.service.DoctorSnapshot
import com.vyto4ka.vyspot.service.PrivilegeSnapshot
import com.vyto4ka.vyspot.service.SessionSnapshot
import com.vyto4ka.vyspot.service.SessionStateMachine
import com.vyto4ka.vyspot.service.UpstreamMonitor
import com.vyto4ka.vyspot.service.UpstreamSnapshot
import com.vyto4ka.vyspot.service.VyspotSettingsData
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class VyspotAndroidUnitTest {

    private fun JSONObject.keyNames(): Set<String> = buildSet {
        val iter = keys()
        while (iter.hasNext()) {
            add(iter.next())
        }
    }

    @Test
    fun appSnapshotAndVyspotSettingsMatchContractsSchema100Percent() {
        val snapshot = AppSnapshotData(
            session = SessionSnapshot(
                phase = "running",
                ifaceName = "testtun0",
                activeChannels = listOf("wifi", "usb"),
                mtu = 1400,
                ipv6Active = false,
                dnsTarget = "172.19.0.2:53",
                rxBytes = 1048576L,
                txBytes = 524288L,
                rxBps = 65536L,
                txBps = 32768L,
                activeTcp = 12,
                activeUdp = 4,
                uptimeSec = 95L,
                fallbackEndpoint = "",
                errorCode = "",
                errorMessage = "",
            ),
            upstream = UpstreamSnapshot(
                keqdroidInstalled = true,
                keqdroidVersion = "0.45.2",
                vpnActive = true,
                vpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidTun = true,
                vpnMtu = 1400,
                vpnHasIpv6 = false,
                vpnDns = "172.19.0.2",
                splitExcludedWarning = false,
                socks5Reachable = true,
            ),
            privilege = PrivilegeSnapshot(
                activeSource = "shizuku",
                helperAlive = true,
                helperUid = 2000,
                shizukuRunning = true,
                shizukuGranted = true,
                adbPaired = false,
                pairingInProgress = false,
                writeSecureGranted = true,
                rootAvailable = false,
                rootGranted = false,
                rootDetail = "",
                probeSupported = true,
                probeDetail = "ok",
            ),
            doctor = DoctorSnapshot(
                vyspotBatteryUnrestricted = true,
                keqdroidBatteryUnrestricted = true,
                notificationsGranted = true,
                phantomKillerDisabled = true,
                oemAutostartAvailable = true,
                oemManufacturer = "Xiaomi",
            ),
            clients = listOf(
                ClientSnapshot(
                    ip = "192.168.43.52",
                    mac = "aa:bb:cc:dd:ee:ff",
                    iface = "wlan1",
                    state = "REACHABLE",
                ),
            ),
            settings = VyspotSettingsData(),
            logs = listOf("[12:00:00] vyspot initialized"),
        )

        val root = JSONObject(snapshot.toJsonString())
        assertEquals(
            setOf("session", "upstream", "privilege", "doctor", "clients", "settings", "logs"),
            root.keyNames(),
        )

        val expectedSessionKeys = setOf(
            "phase",
            "ifaceName",
            "activeChannels",
            "mtu",
            "ipv6Active",
            "dnsTarget",
            "rxBytes",
            "txBytes",
            "rxBps",
            "txBps",
            "activeTcp",
            "activeUdp",
            "uptimeSec",
            "fallbackEndpoint",
            "errorCode",
            "errorMessage",
        )
        assertEquals(expectedSessionKeys, root.getJSONObject("session").keyNames())

        val expectedUpstreamKeys = setOf(
            "keqdroidInstalled",
            "keqdroidVersion",
            "vpnActive",
            "vpnOwnerPackage",
            "isKeqdroidTun",
            "vpnMtu",
            "vpnHasIpv6",
            "vpnDns",
            "splitExcludedWarning",
            "socks5Reachable",
        )
        assertEquals(expectedUpstreamKeys, root.getJSONObject("upstream").keyNames())

        val expectedPrivilegeKeys = setOf(
            "activeSource",
            "helperAlive",
            "helperUid",
            "shizukuRunning",
            "shizukuGranted",
            "adbPaired",
            "pairingInProgress",
            "writeSecureGranted",
            "rootAvailable",
            "rootGranted",
            "rootDetail",
            "probeSupported",
            "probeDetail",
        )
        assertEquals(expectedPrivilegeKeys, root.getJSONObject("privilege").keyNames())

        val expectedDoctorKeys = setOf(
            "vyspotBatteryUnrestricted",
            "keqdroidBatteryUnrestricted",
            "notificationsGranted",
            "phantomKillerDisabled",
            "oemAutostartAvailable",
            "oemManufacturer",
        )
        assertEquals(expectedDoctorKeys, root.getJSONObject("doctor").keyNames())

        val clientObj = root.getJSONArray("clients").getJSONObject(0)
        assertEquals(setOf("ip", "mac", "iface", "state"), clientObj.keyNames())
        assertEquals("192.168.43.52", clientObj.getString("ip"))

        val expectedSettingsKeys = setOf(
            "channels",
            "upstreamMode",
            "socks5Host",
            "socks5Port",
            "socks5User",
            "socks5Pass",
            "killSwitch",
            "graceWindowMs",
            "mtuMode",
            "customMtu",
            "allowIpv6",
            "customDns",
            "blockDot853",
            "udpNatMode",
            "privilegeMode",
            "adbTcpPort",
            "coldStartNoWifi",
            "stealthDevOptions",
            "fallbackPort",
            "themePreset",
            "amoledBlack",
            "fontFamily",
            "localeCode",
        )
        val settingsJson = root.getJSONObject("settings")
        assertEquals(expectedSettingsKeys, settingsJson.keyNames())

        // Round-trip VyspotSettings parsing with custom overrides
        val customInput = mapOf(
            "channels" to listOf("wifi", "ethernet"),
            "upstreamMode" to "socks5",
            "socks5Host" to "127.0.0.1",
            "socks5Port" to 1082,
            "socks5User" to "lanuser",
            "socks5Pass" to "lanpass",
            "killSwitch" to false,
            "graceWindowMs" to 5000,
            "mtuMode" to "manual",
            "customMtu" to 1380,
            "allowIpv6" to false,
            "customDns" to "1.1.1.1",
            "blockDot853" to false,
            "udpNatMode" to "per_dst",
            "privilegeMode" to "shizuku",
            "adbTcpPort" to 5556,
            "coldStartNoWifi" to false,
            "stealthDevOptions" to true,
            "fallbackPort" to 10888,
            "themePreset" to "emerald",
            "amoledBlack" to true,
            "fontFamily" to "Montserrat",
            "localeCode" to "ru",
        )
        val parsedSettings = VyspotSettingsData.fromMap(customInput)
        assertEquals(listOf("wifi", "ethernet"), parsedSettings.channels)
        assertEquals("socks5", parsedSettings.upstreamMode)
        assertEquals(1082, parsedSettings.socks5Port)
        assertEquals("per_dst", parsedSettings.udpNatMode)
        assertEquals("shizuku", parsedSettings.privilegeMode)
        assertEquals(1380, parsedSettings.customMtu)
        assertTrue(parsedSettings.stealthDevOptions)
        assertTrue(parsedSettings.amoledBlack)
        assertEquals(expectedSettingsKeys, parsedSettings.toJson().keyNames())

        // DataplaneConfig JNI JSON contract check (Section 1 of CONTRACTS.md)
        val dpJson = JSONObject(
            SessionStateMachine.buildDataplaneConfigJson(
                tunFd = 42,
                mtu = 1400,
                ipv6Enabled = false,
                upstreamMode = "vpn",
                vpnNetHandle = 432902426637L,
                dnsTarget = "172.19.0.2:53",
                settings = VyspotSettingsData(),
                fallbackEnabled = false,
            ),
        )
        val expectedDataplaneKeys = setOf(
            "tunFd",
            "mtu",
            "ipv6Enabled",
            "upstreamMode",
            "vpnNetHandle",
            "dnsTarget",
            "blockDot853",
            "udpNatMode",
            "egressGateOpen",
            "socks5Addr",
            "socks5User",
            "socks5Pass",
            "fallbackEnabled",
            "fallbackListenAddr",
        )
        assertEquals(expectedDataplaneKeys, dpJson.keyNames())
        assertEquals(42, dpJson.getInt("tunFd"))
        assertEquals(432902426637L, dpJson.getLong("vpnNetHandle"))
    }

    @Test
    fun twoStepSelfProbeClassifiesKeqdroidSplitExclusionAccurately() {
        // Step 1: App UID does NOT see TRANSPORT_VPN while UID 2000 sees active com.keqdroid.keqdroid -> SplitExcluded
        assertEquals(
            UpstreamMonitor.SelfProbeResult.SplitExcluded,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = false,
                helperVpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidSignature = false,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Skipped,
                tcpElapsedMs = 0L,
            ),
        )

        // Step 1b: Neither App UID nor UID 2000 sees keqdroid VPN -> VpnInactive
        assertEquals(
            UpstreamMonitor.SelfProbeResult.VpnInactive,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = false,
                helperVpnOwnerPackage = "",
                isKeqdroidSignature = false,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Skipped,
                tcpElapsedMs = 0L,
            ),
        )

        // Step 2a: Instant local ECONNREFUSED (< 20 ms) from keqdroid RejectTCPBeforeHandshake -> SplitExcluded
        assertEquals(
            UpstreamMonitor.SelfProbeResult.SplitExcluded,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidSignature = true,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Refused,
                tcpElapsedMs = 4L,
            ),
        )
        assertEquals(
            UpstreamMonitor.SelfProbeResult.SplitExcluded,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = "",
                isKeqdroidSignature = true,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Refused,
                tcpElapsedMs = 19L,
            ),
        )

        // Step 2b: Slow remote TCP RST (>= 20 ms) is NOT local OwnerGuard rejection -> Allowed
        assertEquals(
            UpstreamMonitor.SelfProbeResult.Allowed,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidSignature = true,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Refused,
                tcpElapsedMs = 45L,
            ),
        )

        // Step 2c: Ordinary network timeout (750 ms) or TCP Connected -> Allowed
        assertEquals(
            UpstreamMonitor.SelfProbeResult.Allowed,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidSignature = true,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.TimedOut,
                tcpElapsedMs = 750L,
            ),
        )
        assertEquals(
            UpstreamMonitor.SelfProbeResult.Allowed,
            UpstreamMonitor.classifySelfProbe(
                appSeesVpnTransport = true,
                helperVpnOwnerPackage = "com.keqdroid.keqdroid",
                isKeqdroidSignature = true,
                tcpOutcome = UpstreamMonitor.TcpProbeOutcome.Connected,
                tcpElapsedMs = 38L,
            ),
        )
    }

    @Test
    fun privilegeCoordinatorNeverSelectsAdbTcpipWhenShizukuIsRunningAndEnforcesColdStartSdkBounds() {
        // 1. Live helper always takes precedence
        val existingPlan = PrivilegeCoordinator.selectPrivilegePlan(
            privilegeMode = "auto",
            helperAlive = true,
            shizukuRunning = true,
            shizukuGranted = true,
            rootAvailable = true,
            writeSecureGranted = true,
            wifiConnected = false,
            coldStartSetting = true,
            sdkInt = 35,
        )
        assertEquals(PrivilegeCoordinator.PrivilegePlan.UseExistingHelper, existingPlan)

        // 2. When shizukuRunning == true, BuiltinAdb (adb tcpip) is NEVER chosen in ANY privilegeMode!
        for (mode in listOf("auto", "shizuku", "adb")) {
            for (granted in listOf(true, false)) {
                val plan = PrivilegeCoordinator.selectPrivilegePlan(
                    privilegeMode = mode,
                    helperAlive = false,
                    shizukuRunning = true,
                    shizukuGranted = granted,
                    rootAvailable = false,
                    writeSecureGranted = true,
                    wifiConnected = false,
                    coldStartSetting = true,
                    sdkInt = 35,
                )
                assertFalse(
                    "BuiltinAdb must NEVER be selected when shizukuRunning=true (mode=$mode, granted=$granted)",
                    plan is PrivilegeCoordinator.PrivilegePlan.SpawnViaBuiltinAdb,
                )
                if (granted) {
                    assertEquals(PrivilegeCoordinator.PrivilegePlan.SpawnViaShizuku, plan)
                } else {
                    assertEquals(PrivilegeCoordinator.PrivilegePlan.RequestShizukuPermission, plan)
                }
            }
        }

        // 3. Cold start without Wi-Fi is allowed strictly on API 30..36 and forbidden on API < 30 and API >= 37
        assertFalse(ForcedWirelessAdb.isColdStartSupportedForSdk(29))
        for (sdk in listOf(30, 31, 33, 34, 35, 36)) {
            assertTrue(ForcedWirelessAdb.isColdStartSupportedForSdk(sdk))
            val plan = PrivilegeCoordinator.selectPrivilegePlan(
                privilegeMode = "auto",
                helperAlive = false,
                shizukuRunning = false,
                shizukuGranted = false,
                rootAvailable = false,
                writeSecureGranted = true,
                wifiConnected = false,
                coldStartSetting = true,
                sdkInt = sdk,
            ) as PrivilegeCoordinator.PrivilegePlan.SpawnViaBuiltinAdb
            assertTrue("Cold start should be allowed on SDK $sdk", plan.allowColdStartNoWifi)
        }

        for (sdk in listOf(29, 37, 38)) {
            assertFalse(ForcedWirelessAdb.isColdStartSupportedForSdk(sdk))
            val plan = PrivilegeCoordinator.selectPrivilegePlan(
                privilegeMode = "auto",
                helperAlive = false,
                shizukuRunning = false,
                shizukuGranted = false,
                rootAvailable = false,
                writeSecureGranted = true,
                wifiConnected = false,
                coldStartSetting = true,
                sdkInt = sdk,
            ) as PrivilegeCoordinator.PrivilegePlan.SpawnViaBuiltinAdb
            assertFalse("Cold start must be disabled on SDK $sdk", plan.allowColdStartNoWifi)
        }
    }

    @Test
    fun oemAutostartResolvesKnownVendorsAndReturnsNullForPixel() {
        val xiaomi = OemAutostart.screensFor("POCO", "Xiaomi")
        assertNotNull(xiaomi)
        assertTrue(xiaomi!!.any { it.first == "com.miui.securitycenter" })

        val realme = OemAutostart.screensFor("realme", "realme")
        assertNotNull(realme)
        assertTrue(realme!!.any { it.first == "com.coloros.safecenter" })

        val oneplus = OemAutostart.screensFor("OnePlus", "OnePlus")
        assertNotNull(oneplus)
        assertTrue(oneplus!!.any { it.first == "com.oneplus.security" })

        val vivo = OemAutostart.screensFor("vivo", "vivo")
        assertNotNull(vivo)
        assertTrue(vivo!!.any { it.first == "com.vivo.permissionmanager" })

        val honor = OemAutostart.screensFor("HONOR", "QUALCOMM")
        assertNotNull(honor)
        assertTrue(honor!!.any { it.first == "com.huawei.systemmanager" })

        val huawei = OemAutostart.screensFor("HUAWEI", "HUAWEI")
        assertNotNull(huawei)

        val asus = OemAutostart.screensFor("asus", "asus")
        assertNotNull(asus)
        assertEquals("com.asus.mobilemanager", asus!!.first().first)

        // Google Pixel has no OEM autostart lock screen -> null
        assertNull(OemAutostart.screensFor("google", "Google"))
        assertFalse(OemAutostart.isAvailableForDevice("google", "Google"))
    }

    @Test
    fun helperSecurityAdbKeyStoreSocks5ProbeAndThemeHexWork() {
        // 1. Helper 256-bit token, constant-time compare, UID check, and 0444 read-only DEX stage command
        val tokenA = HelperClient.generateSessionTokenHex()
        val tokenB = HelperClient.generateSessionTokenHex()
        assertEquals(64, tokenA.length)
        assertTrue(HelperClient.constantTimeEquals(tokenA, tokenA))
        assertFalse(HelperClient.constantTimeEquals(tokenA, tokenB))
        assertTrue(HelperBinderProvider.isAuthorizedHelperCallerUid(2000, 10245))
        assertTrue(HelperBinderProvider.isAuthorizedHelperCallerUid(0, 10245))
        assertTrue(HelperBinderProvider.isAuthorizedHelperCallerUid(10245, 10245))
        assertFalse(HelperBinderProvider.isAuthorizedHelperCallerUid(10246, 10245))

        val spawnCmd = HelperClient.buildStageAndSpawnShellCommand(
            appUid = 10245,
            sessionToken = tokenA,
            packageName = "com.vyto4ka.vyspot",
        )
        assertTrue(spawnCmd.contains("chmod 0444"))
        assertTrue(spawnCmd.contains("setsid"))
        assertTrue(spawnCmd.contains("com.vyto4ka.vyspot.helper.VyspotShellMain"))

        // 2. RSA-2048 + BouncyCastle self-signed X.509 certificate generation
        val keyMaterial = AdbKeyStore.generateFreshKeyMaterial()
        val rsaPub = keyMaterial.certificate.publicKey as RSAPublicKey
        assertEquals(2048, rsaPub.modulus.bitLength())
        keyMaterial.certificate.verify(rsaPub)

        // 3. SOCKS5 0x05 greeting probe vs non-SOCKS5 port
        ServerSocket(0).use { server ->
            val port = server.localPort
            val worker = thread {
                server.accept().use { client ->
                    val greeting = ByteArray(4)
                    val n = client.getInputStream().read(greeting)
                    assertTrue(n >= 3)
                    assertEquals(0x05.toByte(), greeting[0])
                    client.getOutputStream().write(byteArrayOf(0x05, 0x00))
                    client.getOutputStream().flush()
                }
            }
            assertTrue(UpstreamMonitor.probeSocks5("127.0.0.1", port, timeoutMs = 1_000))
            worker.join(1_000)
        }

        // 4. Theme hex parser
        assertEquals(0xFF6750A4.toInt(), MainActivity.parseThemeHex("#6750a4"))
        assertEquals(0x806750A4.toInt(), MainActivity.parseThemeHex("806750A4"))
        assertNull(MainActivity.parseThemeHex("invalid"))
    }

    @Test
    fun conscryptSpake2ReflectionAdbBase64StagingAndNsdHostValidationWork() {
        val loader = javaClass.classLoader

        // 1. Bundled Conscrypt classes required reflectively by libadb-android SslUtils & PairingConnectionCtx
        val providerClass = Class.forName("org.conscrypt.OpenSSLProvider", false, loader)
        assertNotNull(providerClass.getDeclaredConstructor())

        val conscryptClass = Class.forName("org.conscrypt.Conscrypt", false, loader)
        val exportMethod = conscryptClass.getMethod(
            "exportKeyingMaterial",
            SSLSocket::class.java,
            String::class.java,
            ByteArray::class.java,
            Int::class.javaPrimitiveType,
        )
        assertTrue(Modifier.isPublic(exportMethod.modifiers) && Modifier.isStatic(exportMethod.modifiers))
        assertEquals(ByteArray::class.java, exportMethod.returnType)

        // 2. PTY-safe, half-close-free ADB Base64 DEX staging (even with CRLF & control bytes & open stdin!)
        val rawDex = ByteArray(18_437) { idx ->
            when (idx % 11) {
                0 -> 0x00.toByte()
                1 -> 0x03.toByte() // ^C (SIGINT on raw PTY)
                2 -> 0x04.toByte() // ^D (EOF on raw PTY)
                3 -> 0x0A.toByte() // LF
                4 -> 0x0D.toByte() // CR
                5 -> 0x1A.toByte() // ^Z (SIGTSTP on raw PTY)
                else -> ((idx * 37) and 0xFF).toByte()
            }
        }
        val tempDir = Files.createTempDirectory("vyspot-adb-b64-test")
        try {
            val stagedDex = tempDir.resolve("vyspot_helper.dex").toFile()
            val token = HelperClient.generateSessionTokenHex()
            val adbCmd = HelperClient.buildAdbBase64StageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = token,
                packageName = "com.vyto4ka.vyspot",
                remoteDexPath = stagedDex.absolutePath,
            )
            // Verify the literal ACK string is NOT present in the command text itself (anti-PTY-echo false positive)
            assertFalse(adbCmd.contains(HelperClient.ADB_SPAWN_ACK_MARKER))

            val encodedAscii = String(HelperClient.encodeAdbBase64Payload(rawDex), Charsets.US_ASCII)
            // Simulate PTY CRLF line translation
            val crlfBytes = encodedAscii.replace("\n", "\r\n").toByteArray(Charsets.US_ASCII)

            val proc = ProcessBuilder("sh", "-c", adbCmd).start()
            val ackLatch = CountDownLatch(1)
            val reader = thread(isDaemon = true) {
                val buf = ByteArray(256)
                val outText = StringBuilder()
                val ins = proc.inputStream
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        outText.append(String(buf, 0, n, Charsets.UTF_8))
                        if (outText.indexOf(HelperClient.ADB_SPAWN_ACK_MARKER) >= 0) {
                            ackLatch.countDown()
                            break
                        }
                    }
                }
            }

            // Write payload WITHOUT closing proc.outputStream (simulating AdbOutputStream.close() only calling flush()).
            // Because sh exits in <1 ms once the final chunk containing __VYSPOT_DEX_EOF__ arrives,
            // flush() on the final chunk may race with ProcessImpl closing child stdin on exit.
            var off = 0
            while (off < crlfBytes.size) {
                val chunk = minOf(2048, crlfBytes.size - off)
                proc.outputStream.write(crlfBytes, off, chunk)
                off += chunk
                try {
                    proc.outputStream.flush()
                } catch (ioe: java.io.IOException) {
                    if (off < crlfBytes.size) throw ioe
                }
            }

            // Command MUST complete staging & emit __VYSPOT_SPAWNED__ without waiting for stdin close!
            assertTrue(
                "ADB Base64 stage command must finish without stdin half-close",
                ackLatch.await(4, TimeUnit.SECONDS),
            )
            runCatching { proc.outputStream.close() }
            reader.join(1_000)
            proc.waitFor(2, TimeUnit.SECONDS)

            assertTrue(stagedDex.isFile)
            assertArrayEquals(rawDex, stagedDex.readBytes())
            assertFalse("Staged DEX must be read-only (0444)", stagedDex.canWrite())

            // Also verify pipe-based buildStageAndSpawnShellCommand (Shizuku / Root) executes cleanly in POSIX sh
            val pipeStagedDex = tempDir.resolve("vyspot_helper_pipe.dex").toFile()
            val pipeCmd = HelperClient.buildStageAndSpawnShellCommand(
                appUid = 10245,
                sessionToken = token,
                packageName = "com.vyto4ka.vyspot",
                remoteDexPath = pipeStagedDex.absolutePath,
            )
            assertFalse("Must never contain POSIX arithmetic expansion \$((", pipeCmd.contains("\$(("))
            val pipeProc = ProcessBuilder("sh", "-c", pipeCmd).start()
            pipeProc.outputStream.use { out ->
                out.write(rawDex)
                out.flush()
            }
            assertTrue(pipeProc.waitFor(4, TimeUnit.SECONDS))
            assertEquals(0, pipeProc.exitValue())
            assertTrue(pipeStagedDex.isFile)
            assertArrayEquals(rawDex, pipeStagedDex.readBytes())
            assertFalse(pipeStagedDex.canWrite())
        } finally {
            tempDir.toFile().deleteRecursively()
        }

        // 3. NSD local interface validation & host normalization
        assertTrue(BuiltinAdbStarter.isLocalInterfaceAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(BuiltinAdbStarter.isLocalInterfaceAddress(InetAddress.getByName("8.8.8.8")))
        assertEquals("127.0.0.1", BuiltinAdbStarter.normalizeHostAddress(null))
        assertEquals("127.0.0.1", BuiltinAdbStarter.normalizeHostAddress(InetAddress.getByName("127.0.0.1")))
        assertEquals("127.0.0.1", BuiltinAdbStarter.normalizeHostAddress(InetAddress.getByName("fe80::1")))
        assertEquals("172.19.0.1", BuiltinAdbStarter.normalizeHostAddress(InetAddress.getByName("172.19.0.1")))
    }
}
