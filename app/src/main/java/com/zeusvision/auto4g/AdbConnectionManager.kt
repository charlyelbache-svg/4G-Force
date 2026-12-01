package com.zeusvision.auto4g

import android.content.Context
import android.os.Build
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Persistent ADB identity owned by this APK. The private key and certificate
 * are stored only in this application's private files directory.
 */
class AppAdbConnectionManager private constructor(context: Context) : AbsAdbConnectionManager() {
    private val identity: KeyPair
    private val certificate: Certificate

    init {
        val loadedIdentity = loadOrCreateIdentity(context.applicationContext)
        identity = loadedIdentity.first
        certificate = loadedIdentity.second
        setApi(Build.VERSION.SDK_INT)
        setHostAddress("127.0.0.1")
        setTimeout(15, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }

    override fun getPrivateKey(): PrivateKey = identity.private

    override fun getCertificate(): Certificate = certificate

    override fun getDeviceName(): String = "4G-AUTO-OFF"

    private fun loadOrCreateIdentity(context: Context): Pair<KeyPair, Certificate> {
        val directory = File(context.filesDir, "adb_identity")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("No se pudo crear el almacenamiento privado de la identidad ADB.")
        }

        val keyFile = File(directory, "private.pk8")
        val certificateFile = File(directory, "certificate.der")
        if (keyFile.isFile && certificateFile.isFile) {
            try {
                val privateKey = KeyFactory.getInstance("RSA").generatePrivate(
                    java.security.spec.PKCS8EncodedKeySpec(keyFile.readBytes())
                )
                val storedCertificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(certificateFile.readBytes()))
                return KeyPair(storedCertificate.publicKey, privateKey) to storedCertificate
            } catch (_: Exception) {
                keyFile.delete()
                certificateFile.delete()
            }
        }

        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048, SecureRandom())
        val keyPair = generator.generateKeyPair()
        val generatedCertificate = createCertificate(keyPair)

        val tempKey = File(directory, "private.pk8.tmp")
        val tempCertificate = File(directory, "certificate.der.tmp")
        tempKey.writeBytes(keyPair.private.encoded)
        tempCertificate.writeBytes(generatedCertificate.encoded)
        if (!tempKey.renameTo(keyFile) || !tempCertificate.renameTo(certificateFile)) {
            tempKey.delete()
            tempCertificate.delete()
            keyFile.delete()
            certificateFile.delete()
            throw IllegalStateException("No se pudo guardar la identidad ADB.")
        }
        return keyPair to generatedCertificate
    }

    private fun createCertificate(keyPair: KeyPair): Certificate {
        val algorithm = "SHA512withRSA"
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 10L * 365L * 24L * 60L * 60L * 1000L)
        val owner = X500Name("CN=4G AUTO OFF")
        val extensions = CertificateExtensions().apply {
            set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(keyPair.public).getIdentifier()))
            set("PrivateKeyUsage", PrivateKeyUsageExtension(notBefore, notAfter))
        }

        val info = X509CertInfo().apply {
            set(X509CertInfo.VERSION, CertificateVersion(2)) // X.509 v3
            set(X509CertInfo.SERIAL_NUMBER, CertificateSerialNumber(BigInteger.valueOf(now.coerceAtLeast(1L))))
            set(X509CertInfo.SUBJECT, CertificateSubjectName(owner))
            set(X509CertInfo.ISSUER, CertificateIssuerName(owner))
            set(X509CertInfo.VALIDITY, CertificateValidity(notBefore, notAfter))
            set(X509CertInfo.KEY, CertificateX509Key(keyPair.public))
            set(X509CertInfo.ALGORITHM_ID, CertificateAlgorithmId(AlgorithmId.get(algorithm)))
            set("extensions", extensions)
        }

        return X509CertImpl(info).apply { sign(keyPair.private, algorithm) }
    }

    companion object {
        @Volatile
        private var instance: AppAdbConnectionManager? = null

        fun get(context: Context): AppAdbConnectionManager {
            return instance ?: synchronized(this) {
                instance ?: AppAdbConnectionManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
