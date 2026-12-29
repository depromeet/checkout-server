package com.depromeet.checkout.infra.security.crypto

import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.AEADBadTagException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class CredentialCipherTest {
    private val cipher = CredentialCipher.fromBase64(key(1))

    @Test
    fun `암호화한 값을 풀면 원문이 나온다`() {
        val encrypted = cipher.encrypt("apple-refresh-token")

        assertFalse("apple-refresh-token" in encrypted)
        assertEquals("apple-refresh-token", cipher.decrypt(encrypted))
    }

    @Test
    fun `같은 원문도 암호화할 때마다 값이 다르다`() {
        assertNotEquals(cipher.encrypt("token"), cipher.encrypt("token"))
    }

    @Test
    fun `바뀐 값이나 다른 키로 암호화한 값은 풀지 못한다`() {
        val encrypted = Base64.getDecoder().decode(cipher.encrypt("token"))
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()

        val changed = assertFailsWith<IllegalStateException> {
            cipher.decrypt(Base64.getEncoder().encodeToString(encrypted))
        }
        val otherKey = assertFailsWith<IllegalStateException> {
            cipher.decrypt(CredentialCipher.fromBase64(key(2)).encrypt("token"))
        }

        assertIs<AEADBadTagException>(changed.cause)
        assertIs<AEADBadTagException>(otherKey.cause)
    }

    @Test
    fun `키가 32바이트가 아니면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            CredentialCipher.fromBase64(Base64.getEncoder().encodeToString(ByteArray(16)))
        }
    }

    private fun key(fill: Int): String = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })
}
