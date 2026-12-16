package com.jayveerraj.fileshare.net

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.GregorianCalendar
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * This device's identity: an RSA key and a self-signed certificate, like LocalSend's.
 * Devices recognise each other by the [fingerprint] of the certificate, so no certificate
 * authority is involved.
 */
class Identity(val privateKey: PrivateKey, val certificate: X509Certificate) {

    /** Uppercase hex SHA-256 of the certificate, the format LocalSend uses. */
    val fingerprint: String = fingerprintOf(certificate)

    /** TLS for both the server and the client side. Any peer certificate is accepted; callers pin fingerprints. */
    val sslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply { init(arrayOf(keyManager), arrayOf(AcceptAnyCertificate), SecureRandom()) }
    }

    /**
     * Always presents this identity. The standard key manager only offers a client certificate whose
     * issuer the server lists, and LocalSend servers list only their own certificate, so they would
     * never get ours and reject the connection.
     */
    internal val keyManager: X509ExtendedKeyManager = object : X509ExtendedKeyManager() {
        private val aliases = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = aliases
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = aliases
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = privateKey
    }

    fun save(file: File) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(FILE_VERSION)
            out.writeBlock(privateKey.encoded)
            out.writeBlock(certificate.encoded)
        }
        if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
            tmp.delete()
            error("Can't save the device identity")
        }
    }

    companion object {
        private const val ALIAS = "identity"
        private const val FILE_VERSION = 1

        fun loadOrCreate(file: File): Identity =
            runCatching { load(file) }.getOrNull() ?: generate().also { it.save(file) }

        fun load(file: File): Identity = DataInputStream(file.inputStream().buffered()).use { input ->
            require(input.readInt() == FILE_VERSION)
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(input.readBlock()))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(input.readBlock().inputStream())
            Identity(key, cert as X509Certificate)
        }

        fun generate(random: SecureRandom = SecureRandom()): Identity {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048, random)
            val keyPair = generator.generateKeyPair()

            val signatureAlgorithm = Der.sequence(Der.oid("1.2.840.113549.1.1.11"), Der.nul()) // sha256WithRSAEncryption
            val name = Der.sequence(Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.utf8("FileShare User"))))
            val serial = BigInteger(1, ByteArray(16).also(random::nextBytes))
            val notBefore = Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
            val notAfter = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { clear(); set(2049, 11, 31, 23, 59, 59) }.time
            // basicConstraints with the default cA = false: an end-entity certificate, as TLS libraries expect.
            val extensions = Der.explicit(3, Der.sequence(Der.sequence(Der.oid("2.5.29.19"), Der.octetString(Der.sequence()))))
            val tbs = Der.sequence(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // X.509 v3
                Der.integer(serial),
                signatureAlgorithm,
                name,
                Der.sequence(Der.utcTime(notBefore), Der.utcTime(notAfter)),
                name,
                keyPair.public.encoded,
                extensions,
            )
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(keyPair.private)
                update(tbs)
                sign()
            }
            val der = Der.sequence(tbs, signatureAlgorithm, Der.bitString(signature))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            return Identity(keyPair.private, cert)
        }

        fun fingerprintOf(certificate: java.security.cert.Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).toHex()

        private fun DataOutputStream.writeBlock(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readBlock(): ByteArray {
            val size = readInt()
            require(size in 1..1_000_000)
            return ByteArray(size).also(::readFully)
        }
    }
}

internal fun ByteArray.toHex(): String {
    val digits = "0123456789ABCDEF"
    val out = StringBuilder(size * 2)
    for (b in this) {
        out.append(digits[(b.toInt() shr 4) and 0xF]).append(digits[b.toInt() and 0xF])
    }
    return out.toString()
}

/**
 * Peers use self-signed certificates, so the TLS layer accepts any certificate. The certificate's
 * fingerprint is checked against the expected one by [LocalSendClient] before any data is sent.
 */
private object AcceptAnyCertificate : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
