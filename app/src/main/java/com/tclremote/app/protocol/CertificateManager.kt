package com.tclremote.app.protocol

import android.content.Context
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Generates and persists a self-signed RSA-2048 client certificate for mutual TLS
 * pairing and remote control over the Android TV Remote Protocol v2.
 */
class CertificateManager(private val certFile: File, private val keyFile: File) {

    constructor(context: Context) : this(
        certFile = File(context.filesDir, "atv_client_cert.der"),
        keyFile = File(context.filesDir, "atv_client_key.pk8")
    )

    data class ClientIdentity(
        val certificate: X509Certificate,
        val privateKey: PrivateKey
    )

    data class SslBundle(
        val sslContext: SSLContext,
        val serverCertificateRef: AtomicReference<X509Certificate?>
    )

    private val lock = Any()
    private var cachedIdentity: ClientIdentity? = null

    fun getOrCreateIdentity(): ClientIdentity = synchronized(lock) {
        cachedIdentity?.let { return it }

        if (certFile.exists() && keyFile.exists()) {
            try {
                val certBytes = certFile.readBytes()
                val keyBytes = keyFile.readBytes()
                val cf = CertificateFactory.getInstance("X.509")
                val cert = cf.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
                val kf = KeyFactory.getInstance("RSA")
                val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                return ClientIdentity(cert, privateKey).also { cachedIdentity = it }
            } catch (_: Exception) {
                // Regenerate cleanly if persisted files are corrupt
            }
        }

        val generated = generateIdentity("TCL Remote")
        certFile.parentFile?.mkdirs()
        certFile.writeBytes(generated.certificate.encoded)
        keyFile.writeBytes(generated.privateKey.encoded)
        cachedIdentity = generated
        return generated
    }

    fun createSslBundle(): SslBundle {
        val identity = getOrCreateIdentity()
        val serverCertRef = AtomicReference<X509Certificate?>(null)

        val keyManager = object : X509ExtendedKeyManager() {
            private val alias = "atvremote"

            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String> =
                arrayOf(alias)

            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out java.security.Principal>?,
                socket: Socket?
            ): String = alias

            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out java.security.Principal>?,
                socket: Socket?
            ): String? = null

            override fun getCertificateChain(alias: String?): Array<X509Certificate> =
                arrayOf(identity.certificate)

            override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
        }

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (!chain.isNullOrEmpty()) {
                    serverCertRef.set(chain[0])
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(arrayOf<KeyManager>(keyManager), arrayOf<TrustManager>(trustManager), SecureRandom())
        return SslBundle(sslContext, serverCertRef)
    }

    companion object {
        private val bcProvider = BouncyCastleProvider()

        fun generateIdentity(commonName: String): ClientIdentity {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val keyPair = kpg.generateKeyPair()

            val now = System.currentTimeMillis()
            val notBefore = Date(now - 24L * 60 * 60 * 1000)
            val notAfter = Date(now + 20L * 365 * 24 * 60 * 60 * 1000)
            val serial = BigInteger(128, SecureRandom()).abs().max(BigInteger.ONE)
            val subject = X500Name("CN=$commonName, O=TCLRemote, C=PK")

            val certBuilder = JcaX509v3CertificateBuilder(
                subject,
                serial,
                notBefore,
                notAfter,
                subject,
                keyPair.public
            )
            val signer = JcaContentSignerBuilder("SHA256withRSA")
                .setProvider(bcProvider)
                .build(keyPair.private)
            val cert = JcaX509CertificateConverter()
                .setProvider(bcProvider)
                .getCertificate(certBuilder.build(signer))

            return ClientIdentity(cert, keyPair.private)
        }

        /**
         * Matches Python's `val.to_bytes((val.bit_length() + 7) // 8, "big")` (unsigned big-endian,
         * stripping any leading 0x00 sign byte emitted by Java's BigInteger.toByteArray()).
         */
        fun unsignedBigEndianBytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            return if (raw.size > 1 && raw[0] == 0.toByte()) {
                raw.copyOfRange(1, raw.size)
            } else {
                raw
            }
        }

        fun hexToBytes(hex: String): ByteArray {
            require(hex.length % 2 == 0) { "Hex string must have even length" }
            return ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }

        /**
         * Computes the Android TV Remote v2 pairing challenge SHA-256 hash and verifies its
         * leading check byte against the first two hex characters shown on the TV screen.
         */
        fun computePairingSecret(
            clientCert: X509Certificate,
            serverCert: X509Certificate,
            pairingCodeHex: String
        ): ByteArray {
            val code = pairingCodeHex.trim().uppercase()
            if (code.length != 6 || !code.all { it in '0'..'9' || it in 'A'..'F' }) {
                throw IllegalArgumentException("Pairing code must be exactly 6 hex characters (0-9, A-F)")
            }

            val clientKey = clientCert.publicKey as? RSAPublicKey
                ?: throw IllegalStateException("Client certificate must use RSA")
            val serverKey = serverCert.publicKey as? RSAPublicKey
                ?: throw IllegalStateException("TV certificate must use RSA")

            val md = MessageDigest.getInstance("SHA-256")
            md.update(unsignedBigEndianBytes(clientKey.modulus))
            md.update(unsignedBigEndianBytes(clientKey.publicExponent))
            md.update(unsignedBigEndianBytes(serverKey.modulus))
            md.update(unsignedBigEndianBytes(serverKey.publicExponent))
            md.update(hexToBytes(code.substring(2, 6)))
            val digest = md.digest()

            val expectedFirstByte = code.substring(0, 2).toInt(16).toByte()
            if (digest[0] != expectedFirstByte) {
                throw SecurityException("Code ghalat hai — TV screen par jo 6-character code dikh raha hai woh dobara check karein")
            }
            return digest
        }
    }
}
