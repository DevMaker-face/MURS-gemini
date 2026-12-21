package com.example.capabilities.swarm

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SwarmProtocolException(message: String) : RuntimeException(message)

/**
 * Primitivas del enjambre usando solo JCA estándar (sin dependencias nuevas):
 * - ECDSA P-256 (SHA256withECDSA) para firmas estáticas.
 * - ECDH P-256 para acuerdo de claves.
 * - HKDF-SHA256 implementado sobre HmacSHA256.
 * - AES-256-GCM para sobres cifrados y autenticados.
 */
object SwarmCrypto {

    private val secureRandom = SecureRandom()
    private val b64Encoder: Base64.Encoder = Base64.getEncoder()
    private val b64Decoder: Base64.Decoder = Base64.getDecoder()

    init {
        // Fuerza la inicialización del proveedor EC en algunos JVM/Android.
        runCatching { KeyFactory.getInstance("EC") }
    }

    fun randomBytes(size: Int): ByteArray {
        val out = ByteArray(size)
        secureRandom.nextBytes(out)
        return out
    }

    fun encodeBase64(bytes: ByteArray): String = b64Encoder.encodeToString(bytes)

    fun decodeBase64(raw: String): ByteArray = try {
        b64Decoder.decode(raw)
    } catch (e: IllegalArgumentException) {
        throw SwarmProtocolException("Base64 inválido")
    }

    fun generateEcKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        }.generateKeyPair()

    fun encodePublicKey(key: PublicKey): String = encodeBase64(key.encoded)
    fun encodePrivateKey(key: PrivateKey): String = encodeBase64(key.encoded)

    fun decodeEcPublicKey(raw: String): PublicKey {
        if (raw.isBlank() || raw.length > 2048) throw SwarmProtocolException("Clave pública inválida")
        val pub = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decodeBase64(raw)))
        } catch (e: Exception) {
            throw SwarmProtocolException("No pude leer la clave pública EC")
        }
        val ec = pub as? ECPublicKey ?: throw SwarmProtocolException("La clave no es EC")
        // Acepta únicamente curvas de 256 bits (P-256 / secp256r1).
        if (ec.params.curve.field.fieldSize != 256 || ec.params.order.bitLength() != 256) {
            throw SwarmProtocolException("Curva EC no soportada")
        }
        return pub
    }

    fun decodeEcPrivateKey(raw: String): PrivateKey {
        if (raw.isBlank() || raw.length > 4096) throw SwarmProtocolException("Clave privada inválida")
        return try {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(decodeBase64(raw)))
        } catch (e: Exception) {
            throw SwarmProtocolException("No pude leer la clave privada EC")
        }
    }

    fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun sha256Hex(bytes: ByteArray): String = toHex(sha256(bytes))

    fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append("0123456789abcdef"[v ushr 4])
            out.append("0123456789abcdef"[v and 0x0F])
        }
        return out.toString()
    }

    /**
     * Huella estable de la identidad pública: SHA-256 de versión + ambas claves
     * públicas en su codificación Base64 canónica. 32 hex = 128 bits.
     */
    fun fingerprint(sigPublicKey: String, kaPublicKey: String): String {
        val material = "mur-swarm-card-v1|$sigPublicKey|$kaPublicKey"
        return sha256Hex(material.toByteArray(Charsets.UTF_8)).take(32)
    }

    fun sign(privateKey: PrivateKey, data: ByteArray): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(data)
        return encodeBase64(signer.sign())
    }

    fun verify(publicKey: PublicKey, data: ByteArray, signatureB64: String): Boolean = try {
        if (signatureB64.isBlank() || signatureB64.length > 1024) {
            false
        } else {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(data)
            verifier.verify(decodeBase64(signatureB64))
        }
    } catch (e: Exception) {
        false
    }

    fun ecdh(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(publicKey, true)
        return agreement.generateSecret()
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF (RFC 5869) con HMAC-SHA256: extract + expand. */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32)) { "Longitud HKDF inválida" }
        val realSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(realSalt, ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, length - offset)
            System.arraycopy(previous, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    fun aesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, nonce),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun aesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, nonce),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    /** Comparación en tiempo constante para valores cortos (huellas, tokens). */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
