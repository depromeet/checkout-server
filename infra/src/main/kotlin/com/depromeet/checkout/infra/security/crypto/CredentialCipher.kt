package com.depromeet.checkout.infra.security.crypto

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor
import org.springframework.security.crypto.encrypt.BytesEncryptor
import org.springframework.security.crypto.keygen.KeyGenerators
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

/** 로그인 제공자 토큰을 암호화하는 키(CREDENTIAL_ENCRYPTION_KEY). Base64 32바이트다. */
@ConfigurationProperties("credential")
data class CredentialEncryptionProperties(val encryptionKey: String = "")

/**
 * DB 에 두는 로그인 제공자 토큰을 AES-256-GCM 으로 암호화한다. 암호화는 Spring Security 가 하고, 여기서는 키와 저장 형식을 정한다.
 * 결과는 Base64(IV 12바이트 + 암호문 + 인증 태그)다. IV 는 암호화할 때마다 새로 만든다.
 * 키를 바꾸면 저장해 둔 값을 풀 수 없다. 그 회원은 다시 로그인해야 탈퇴할 수 있다.
 */
class CredentialCipher private constructor(private val encryptor: BytesEncryptor) {
    fun encrypt(plain: String): String = Base64.getEncoder().encodeToString(encryptor.encrypt(plain.toByteArray()))

    /** 바뀌었거나 다른 키로 암호화한 값이면 예외를 던진다. */
    fun decrypt(encrypted: String): String = String(encryptor.decrypt(Base64.getDecoder().decode(encrypted)))

    companion object {
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12

        fun fromBase64(key: String): CredentialCipher {
            val bytes = Base64.getDecoder().decode(key.trim())
            require(bytes.size == KEY_BYTES) { "CREDENTIAL_ENCRYPTION_KEY 는 Base64 로 ${KEY_BYTES}바이트여야 한다" }
            return CredentialCipher(
                AesGcmBytesEncryptor.withSecretKey(SecretKeySpec(bytes, "AES"))
                    .ivGenerator(KeyGenerators.secureRandom(IV_BYTES))
                    .build(),
            )
        }
    }
}
