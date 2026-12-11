package ch.broillet.veloce.protocol

import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

object PemIdentity {
    fun read(certificate: ByteArray, key: String): KeyStore = read(certificate, key.toByteArray(Charsets.US_ASCII))

    fun read(certificate: ByteArray, key: ByteArray): KeyStore {
        val chain = CertificateFactory.getInstance("X.509").generateCertificates(certificate.inputStream()).toTypedArray()
        val cert = chain.firstOrNull() ?: error("No X.509 certificate was found")
        val pem = key.toString(Charsets.US_ASCII).trim()
        val decoded = if (pem.startsWith("-----BEGIN ")) {
            require(pem.startsWith("-----BEGIN PRIVATE KEY-----") || pem.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
                "Use an unencrypted PKCS#8 or RSA PEM key, or import a password-protected PKCS#12 file instead"
            }
            Base64.getMimeDecoder().decode(pem.lineSequence().filterNot { it.startsWith("-----") }.joinToString(""))
        } else key
        val pkcs8 = if (pem.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
            val rsaAlgorithm = byteArrayOf(0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(),
                0xf7.toByte(), 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00)
            der(0x30, byteArrayOf(2, 1, 0) + rsaAlgorithm + der(4, decoded))
        } else decoded
        val privateKey = KeyFactory.getInstance(cert.publicKey.algorithm).generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        return verified(privateKey, chain)
    }

    fun verified(privateKey: PrivateKey, chain: Array<out java.security.cert.Certificate>): KeyStore {
        val cert = chain.first() as? java.security.cert.X509Certificate ?: error("Expected an X.509 certificate")
        val algorithm = when (cert.publicKey.algorithm) {
            "RSA" -> "SHA256withRSA"
            "EC" -> "SHA256withECDSA"
            else -> error("Use an RSA or EC projection certificate")
        }
        val challenge = "Veloce identity verification".toByteArray()
        val signature = Signature.getInstance(algorithm).apply { initSign(privateKey); update(challenge) }.sign()
        check(Signature.getInstance(algorithm).apply { initVerify(cert.publicKey); update(challenge) }.verify(signature)) {
            "The certificate and private key do not match"
        }
        return KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("projection", privateKey, charArrayOf(), chain)
        }
    }

    private fun der(tag: Int, body: ByteArray): ByteArray {
        val length = if (body.size < 128) byteArrayOf(body.size.toByte()) else {
            val size = if (body.size <= 255) 1 else 2
            byteArrayOf((0x80 or size).toByte()) + ByteArray(size) { (body.size ushr ((size - it - 1) * 8)).toByte() }
        }
        return byteArrayOf(tag.toByte()) + length + body
    }
}
