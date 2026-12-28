package com.vyto4ka.vyspot.privilege

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Generates and persists an RSA-2048 private key and self-signed X.509v3 certificate
 * for `io.github.muntashirakon.adb.AbsAdbConnectionManager` (Wireless ADB TLS 1.3 + SPAKE2+).
 */
object AdbKeyStore {

    private const val DIR_NAME = "adb_keys"
    private const val KEY_FILE = "adb_rsa2048.pk8"
    private const val CERT_FILE = "adb_cert.der"
    private const val DEVICE_NAME = "vyspot@android"

    private val lock = Any()

    @Volatile
    private var cachedMaterial: KeyMaterial? = null

    @Volatile
    private var cachedManager: AbsAdbConnectionManager? = null

    data class KeyMaterial(
        val privateKey: PrivateKey,
        val certificate: Certificate,
    )

    fun getOrCreateKeyMaterial(context: Context): KeyMaterial {
        cachedMaterial?.let { return it }
        synchronized(lock) {
            cachedMaterial?.let { return it }
            val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
            val keyFile = File(dir, KEY_FILE)
            val certFile = File(dir, CERT_FILE)

            val loaded = if (keyFile.isFile && certFile.isFile) {
                runCatching { loadExisting(keyFile, certFile) }.getOrNull()
            } else {
                null
            }

            val material = loaded ?: generateAndPersist(keyFile, certFile)
            cachedMaterial = material
            return material
        }
    }

    fun getConnectionManager(context: Context): AbsAdbConnectionManager {
        cachedManager?.let { return it }
        synchronized(lock) {
            cachedManager?.let { return it }
            val appCtx = context.applicationContext
            val material = getOrCreateKeyMaterial(appCtx)
            val manager = object : AbsAdbConnectionManager() {
                override fun getPrivateKey(): PrivateKey = material.privateKey
                override fun getCertificate(): Certificate = material.certificate
                override fun getDeviceName(): String = DEVICE_NAME
            }.apply {
                setApi(Build.VERSION.SDK_INT)
                setTimeout(10, TimeUnit.SECONDS)
                setThrowOnUnauthorised(false)
            }
            cachedManager = manager
            return manager
        }
    }

    private fun loadExisting(keyFile: File, certFile: File): KeyMaterial {
        val keyBytes = keyFile.readBytes()
        val certBytes = certFile.readBytes()
        val kf = KeyFactory.getInstance("RSA")
        val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val cf = CertificateFactory.getInstance("X.509")
        val certificate = ByteArrayInputStream(certBytes).use { cf.generateCertificate(it) }
        return KeyMaterial(privateKey = privateKey, certificate = certificate)
    }

    internal fun generateFreshKeyMaterial(): KeyMaterial {
        val secureRandom = SecureRandom()
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, secureRandom)
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - TimeUnit.DAYS.toMillis(1))
        val notAfter = Date(now + TimeUnit.DAYS.toMillis(365L * 20L))
        val subject = X500Name("CN=vyspot, O=vyto4ka")
        val serial = BigInteger(128, secureRandom).abs().max(BigInteger.ONE)

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val holder = certBuilder.build(signer)
        val certificate = JcaX509CertificateConverter().getCertificate(holder)
        return KeyMaterial(privateKey = keyPair.private, certificate = certificate)
    }

    private fun generateAndPersist(keyFile: File, certFile: File): KeyMaterial {
        val material = generateFreshKeyMaterial()
        keyFile.writeBytes(material.privateKey.encoded)
        restrictOwnerOnly(keyFile)
        certFile.writeBytes(material.certificate.encoded)
        restrictOwnerOnly(certFile)
        return material
    }

    private fun restrictOwnerOnly(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
    }
}
