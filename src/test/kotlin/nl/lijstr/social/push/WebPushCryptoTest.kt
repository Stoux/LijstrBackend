package nl.lijstr.social.push

import org.junit.jupiter.api.Test
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebPushCryptoTest {
    @Test
    fun `a browser decrypts what we send, with the aes128gcm header in place`() {
        val browser = EcKeys.newKeyPair()
        val auth = ByteArray(16) { it.toByte() }
        val payload = """{"title":"Kim reageerde","body":"Dune"}""".toByteArray()

        val body = WebPushCrypto.encrypt(payload, EcKeys.raw(browser.public as ECPublicKey), auth)

        assertContentEquals(payload, WebPushCrypto.decrypt(body, browser, auth))
        assertEquals(
            4096,
            java.nio.ByteBuffer
                .wrap(body, 16, 4)
                .int,
        )
        assertEquals(65, body[20].toInt())
    }

    @Test
    fun `the vapid token is an ES256 JWT for the push service, signed by our key`() {
        val server = EcKeys.newKeyPair()
        val publicRaw = EcKeys.raw(server.public as ECPublicKey)
        val privateKey = EcKeys.privateKey(EcKeys.raw(server.private as ECPrivateKey))

        val header =
            WebPushCrypto.vapid(
                "https://fcm.googleapis.com",
                "https://lijstr.nl",
                1_900_000_000,
                privateKey,
                publicRaw,
            )

        val (token, key) = Regex("""vapid t=(\S+), k=(\S+)""").find(header)!!.destructured
        val (head, claims, signature) = token.split('.')
        val verifier = Signature.getInstance("SHA256withECDSAinP1363Format")
        verifier.initVerify(EcKeys.publicKey(EcKeys.decode(key)))
        verifier.update("$head.$claims".toByteArray())
        assertTrue(verifier.verify(EcKeys.decode(signature)))
        assertEquals(
            """{"aud":"https://fcm.googleapis.com","exp":1900000000,"sub":"https://lijstr.nl"}""",
            String(EcKeys.decode(claims)),
        )
    }

    @Test
    fun `only the browsers' push services get our posts`() {
        assertTrue(PushServices.allowed("https://fcm.googleapis.com/fcm/send/abc"))
        assertTrue(PushServices.allowed("https://web.push.apple.com/QGx"))
        assertTrue(PushServices.allowed("https://updates.push.services.mozilla.com/wpush/v2/x"))
        assertFalse(PushServices.allowed("http://fcm.googleapis.com/fcm/send/abc"))
        assertFalse(PushServices.allowed("https://evil-push.apple.com.example.org/x"))
        assertFalse(PushServices.allowed("https://127.0.0.1/x"))
        assertFalse(PushServices.allowed("not a url"))
    }
}
