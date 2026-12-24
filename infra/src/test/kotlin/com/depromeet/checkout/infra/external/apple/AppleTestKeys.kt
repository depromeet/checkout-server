package com.depromeet.checkout.infra.external.apple

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** 테스트에서 만든 키. 실제 애플 키가 아니다. */
internal object AppleTestKeys {
    val appleKey: RSAKey = RSAKeyGenerator(2048).keyID("apple-key-1").generate()
    val otherKey: RSAKey = RSAKeyGenerator(2048).keyID("apple-key-1").generate()
    val rotatedKey: RSAKey = RSAKeyGenerator(2048).keyID("apple-key-2").generate()

    val clientKeyPair: KeyPair = ecKeyPair("secp256r1")

    /** `.p8` 파일을 base64 한 줄로 바꾼 값. SSM 에 넣는 모양과 같다. */
    val privateKeyBase64: String = p8(clientKeyPair)

    /** 모양은 맞지만 애플이 쓰는 서명(ES256)을 할 수 없는 키. */
    val p384PrivateKeyBase64: String = p8(ecKeyPair("secp384r1"))

    val cipherKeyBase64: String = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })

    private fun ecKeyPair(curve: String): KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec(curve)) }
        .generateKeyPair()

    private fun p8(keyPair: KeyPair): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keyPair.private.encoded)
        val label = "PRIVATE KEY"
        return Base64.getEncoder()
            .encodeToString("-----BEGIN $label-----\n$body\n-----END $label-----\n".toByteArray())
    }

    fun jwks(vararg keys: RSAKey): String = JWKSet(keys.map { it.toPublicJWK() }).toString()

    fun sign(claims: JWTClaimsSet, key: RSAKey = appleKey): String =
        SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
            .apply { sign(RSASSASigner(key)) }
            .serialize()
}
