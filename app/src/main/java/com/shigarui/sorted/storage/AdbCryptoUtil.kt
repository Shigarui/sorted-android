package com.shigarui.sorted.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin RSA-2048 keypair + DER X.509 v3 self-signed certificate generator for built-in Wireless ADB.
 * Avoids BouncyCastle / hidden sun.security dependencies and runs identically on Android and JVM tests.
 */
object AdbCryptoUtil {

    data class AdbCredentials(
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
    )

    fun generateCredentials(commonName: String = "Sorted"): AdbCredentials {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()
        val cert = generateSelfSignedCert(pair, commonName)
        return AdbCredentials(pair.private, cert)
    }

    fun encodePrivateKey(key: PrivateKey): String =
        Base64.getEncoder().encodeToString(key.encoded)

    fun encodeCertificate(cert: X509Certificate): String =
        Base64.getEncoder().encodeToString(cert.encoded)

    fun decodeCredentials(privKeyB64: String, certB64: String): AdbCredentials? {
        if (privKeyB64.isBlank() || certB64.isBlank()) return null
        return runCatching {
            val keyBytes = Base64.getDecoder().decode(privKeyB64)
            val certBytes = Base64.getDecoder().decode(certB64)
            val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
            AdbCredentials(priv, cert)
        }.getOrNull()
    }

    fun generateRandomToken(byteLength: Int = 32): String {
        val bytes = ByteArray(byteLength)
        SecureRandom().nextBytes(bytes)
        val sb = StringBuilder(byteLength * 2)
        for (b in bytes) {
            sb.append(HEX[(b.toInt() ushr 4) and 0xF])
            sb.append(HEX[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    /**
     * Builds a minimal RFC 5280 X.509 v3 self-signed certificate signed with SHA256withRSA.
     */
    private fun generateSelfSignedCert(pair: KeyPair, cn: String): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60L * 60L * 1000L) // 1 day back for clock skew
        val notAfter = Date(now + 30L * 365L * 24L * 60L * 60L * 1000L) // 30 years

        val serialBytes = ByteArray(8)
        SecureRandom().nextBytes(serialBytes)
        serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
        val serial = BigInteger(1, serialBytes).max(BigInteger.ONE)

        // OID 1.2.840.113549.1.1.11 = sha256WithRSAEncryption
        val sha256RsaAlgId = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            derNull(),
        )

        // Subject / Issuer: CN=<cn> (OID 2.5.4.3)
        val name = derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)),
                    derUtf8String(cn),
                )
            )
        )

        val validity = derSequence(
            derTime(notBefore),
            derTime(notAfter),
        )

        val tbsCertificate = derSequence(
            derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3 = 2
            derInteger(serial),
            sha256RsaAlgId,
            name, // issuer
            validity,
            name, // subject
            pair.public.encoded, // SubjectPublicKeyInfo (already DER)
        )

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(pair.private)
        sig.update(tbsCertificate)
        val signatureBytes = sig.sign()

        val certDer = derSequence(
            tbsCertificate,
            sha256RsaAlgId,
            derBitString(signatureBytes),
        )

        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 128) {
            out.write(len)
        } else {
            val buf = ByteArray(4)
            var n = 0
            var v = len
            while (v > 0) {
                buf[3 - n] = (v and 0xFF).toByte()
                v = v ushr 8
                n++
            }
            out.write(0x80 or n)
            out.write(buf, 4 - n, n)
        }
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return derTag(0x30, out.toByteArray())
    }

    private fun derSet(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return derTag(0x31, out.toByteArray())
    }

    private fun derExplicitTag(tagNum: Int, inner: ByteArray): ByteArray =
        derTag(0xA0 or tagNum, inner)

    private fun derInteger(v: BigInteger): ByteArray = derTag(0x02, v.toByteArray())

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(s: String): ByteArray = derTag(0x0C, s.toByteArray(Charsets.UTF_8))

    private fun derBitString(bytes: ByteArray): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = 0 // 0 unused bits
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derTag(0x03, content)
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val tmp = ByteArray(5)
            var n = 0
            tmp[n++] = (v and 0x7F).toByte()
            v = v ushr 7
            while (v > 0) {
                tmp[n++] = ((v and 0x7F) or 0x80).toByte()
                v = v ushr 7
            }
            for (j in n - 1 downTo 0) out.write(tmp[j].toInt())
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derTime(date: Date): ByteArray {
        // Use GeneralizedTime (YYYYMMDDHHMMSSZ, tag 0x18) for dates >= 2050, UTCTime (YYMMDDHHMMSSZ, tag 0x17) before 2050
        val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
        val year = cal.get(java.util.Calendar.YEAR)
        return if (year in 1950..2049) {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
        } else {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            derTag(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII))
        }
    }
}
