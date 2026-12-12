package nl.lijstr.social.push

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** P-256 keys as web push passes them: base64url raw points (65 bytes) and scalars (32 bytes). */
object EcKeys {
    const val POINT = 65
    private const val CURVE = "secp256r1"
    private const val COORDINATE = 32
    private const val UNCOMPRESSED: Byte = 4
    private val base64 = Base64.getUrlEncoder().withoutPadding()
    private val params: ECParameterSpec =
        AlgorithmParameters
            .getInstance("EC")
            .apply { init(ECGenParameterSpec(CURVE)) }
            .getParameterSpec(ECParameterSpec::class.java)

    fun encode(bytes: ByteArray): String = base64.encodeToString(bytes)

    fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trim().trimEnd('='))

    fun newKeyPair(): KeyPair =
        KeyPairGenerator
            .getInstance("EC")
            .apply {
                initialize(ECGenParameterSpec(CURVE))
            }.generateKeyPair()

    fun publicKey(raw: ByteArray): ECPublicKey {
        require(raw.size == POINT && raw[0] == UNCOMPRESSED) { "Not an uncompressed P-256 point" }
        val x = BigInteger(1, raw.copyOfRange(1, 1 + COORDINATE))
        val y = BigInteger(1, raw.copyOfRange(1 + COORDINATE, POINT))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
    }

    fun privateKey(raw: ByteArray): ECPrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, raw), params)) as ECPrivateKey

    fun raw(key: ECPublicKey): ByteArray = byteArrayOf(UNCOMPRESSED) + unsigned(key.w.affineX) + unsigned(key.w.affineY)

    fun raw(key: ECPrivateKey): ByteArray = unsigned(key.s)

    private fun unsigned(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        return when {
            bytes.size == COORDINATE -> bytes
            bytes.size > COORDINATE -> bytes.copyOfRange(bytes.size - COORDINATE, bytes.size)
            else -> ByteArray(COORDINATE - bytes.size) + bytes
        }
    }
}

/** Web push on plain JDK crypto: `aes128gcm` payload encryption (RFC 8291) and the VAPID token (RFC 8292). */
object WebPushCrypto {
    private const val SALT = 16
    private const val KEY = 16
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private const val RECORD_SIZE = 4096
    private const val LAST_RECORD: Byte = 2
    private const val HEADER = SALT + Int.SIZE_BYTES + 1 + EcKeys.POINT
    private val random = SecureRandom()

    /** The request body for one subscription: header (salt, record size, our key) + one record. */
    fun encrypt(
        payload: ByteArray,
        uaPublic: ByteArray,
        authSecret: ByteArray,
        ephemeral: KeyPair = EcKeys.newKeyPair(),
    ): ByteArray {
        val salt = ByteArray(SALT).also(random::nextBytes)
        val asPublic = EcKeys.raw(ephemeral.public as ECPublicKey)
        val secret = ecdh(ephemeral.private as ECPrivateKey, EcKeys.publicKey(uaPublic))
        val record =
            cipher(
                Cipher.ENCRYPT_MODE,
                keys(secret, authSecret, uaPublic, asPublic, salt),
            ).doFinal(payload + LAST_RECORD)
        return ByteBuffer
            .allocate(HEADER + record.size)
            .put(salt)
            .putInt(RECORD_SIZE)
            .put(EcKeys.POINT.toByte())
            .put(asPublic)
            .put(record)
            .array()
    }

    /** What the browser does with [body]; for tests. */
    fun decrypt(
        body: ByteArray,
        uaKeys: KeyPair,
        authSecret: ByteArray,
    ): ByteArray {
        val salt = body.copyOfRange(0, SALT)
        val asPublic = body.copyOfRange(HEADER - EcKeys.POINT, HEADER)
        val uaPublic = EcKeys.raw(uaKeys.public as ECPublicKey)
        val secret = ecdh(uaKeys.private as ECPrivateKey, EcKeys.publicKey(asPublic))
        val padded =
            cipher(
                Cipher.DECRYPT_MODE,
                keys(secret, authSecret, uaPublic, asPublic, salt),
            ).doFinal(body.copyOfRange(HEADER, body.size))
        return padded.copyOfRange(0, padded.indexOfLast { it == LAST_RECORD })
    }

    /** `Authorization: vapid t=…, k=…` for a push service at [audience] (scheme + host). */
    fun vapid(
        audience: String,
        subject: String,
        expiresAt: Long,
        privateKey: ECPrivateKey,
        publicKey: ByteArray,
    ): String {
        val header = EcKeys.encode("""{"typ":"JWT","alg":"ES256"}""".toByteArray())
        val claims =
            EcKeys.encode(
                """{"aud":"${json(audience)}","exp":$expiresAt,"sub":"${json(subject)}"}""".toByteArray(),
            )
        val signer = Signature.getInstance("SHA256withECDSAinP1363Format")
        signer.initSign(privateKey)
        signer.update("$header.$claims".toByteArray())
        return "vapid t=$header.$claims.${EcKeys.encode(signer.sign())}, k=${EcKeys.encode(publicKey)}"
    }

    /** Content key and nonce, from the shared secret through the RFC 8291 key schedule. */
    private fun keys(
        secret: ByteArray,
        authSecret: ByteArray,
        uaPublic: ByteArray,
        asPublic: ByteArray,
        salt: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val ikm = hmac(hmac(authSecret, secret), "WebPush: info".toByteArray() + 0 + uaPublic + asPublic + 1)
        val prk = hmac(salt, ikm)
        val key = hmac(prk, "Content-Encoding: aes128gcm".toByteArray() + 0 + 1).copyOf(KEY)
        val nonce = hmac(prk, "Content-Encoding: nonce".toByteArray() + 0 + 1).copyOf(NONCE)
        return key to nonce
    }

    private fun cipher(
        mode: Int,
        keys: Pair<ByteArray, ByteArray>,
    ): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(keys.first, "AES"), GCMParameterSpec(TAG_BITS, keys.second))
        }

    private fun ecdh(
        own: ECPrivateKey,
        other: ECPublicKey,
    ): ByteArray =
        KeyAgreement
            .getInstance("ECDH")
            .apply {
                init(own)
                doPhase(other, true)
            }.generateSecret()

    private fun hmac(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun json(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")

    private operator fun ByteArray.plus(byte: Int): ByteArray = this + byte.toByte()
}
