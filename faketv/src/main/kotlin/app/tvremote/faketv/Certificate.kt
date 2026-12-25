package app.tvremote.faketv

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A certificate that signs itself, made when a test runs, so that no key is ever stored. */
class Certificate(name: String = "simulated-tv") {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val x509: X509Certificate

    init {
        val algorithm = seq(oid(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B), byteArrayOf(5, 0))
        val who = seq(der(0x31, seq(oid(0x55, 0x04, 0x03), der(0x0C, name.toByteArray()))))
        val dates = seq(der(0x17, "250101000000Z".toByteArray()), der(0x17, "450101000000Z".toByteArray()))
        val serial = der(0x02, BigInteger.valueOf(System.nanoTime()).toByteArray())
        val version = der(0xA0, der(0x02, byteArrayOf(2)))
        val body = seq(version, serial, algorithm, who, dates, who, keys.public.encoded)
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(body); sign() }
        val whole = seq(body, algorithm, der(0x03, byteArrayOf(0) + signature))
        x509 = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(whole)) as X509Certificate
    }

    fun serverContext(): SSLContext {
        val none = CharArray(0)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, none) }
        store.setKeyEntry("tv", keys.private, none, arrayOf(x509))
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, none) }
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val size = content.size
        val length = when {
            size < 128 -> byteArrayOf(size.toByte())
            size < 256 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + content
    }
    private fun seq(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { all, part -> all + part })
    private fun oid(vararg bytes: Int) = der(0x06, ByteArray(bytes.size) { bytes[it].toByte() })
}
