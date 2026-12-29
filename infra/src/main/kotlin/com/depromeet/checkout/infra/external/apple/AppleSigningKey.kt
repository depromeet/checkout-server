package com.depromeet.checkout.infra.external.apple

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date

/** 애플 `.p8` 키. 애플 API 를 부를 때마다 짧게 쓰는 클라이언트 시크릿(ES256 JWT)을 만든다. */
class AppleSigningKey private constructor(private val key: ECPrivateKey) {
    fun clientSecret(teamId: String, keyId: String, clientId: String, now: Instant): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(teamId)
            .subject(clientId)
            .audience(APPLE_ISSUER)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(VALIDITY)))
            .build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId).build(), claims)
            .apply { sign(ECDSASigner(key)) }
            .serialize()
    }

    companion object {
        private val VALIDITY: Duration = Duration.ofMinutes(5)
        private val PEM_BOUNDARY = Regex("-----[A-Z ]+-----")

        /** base64 한 줄로 바꾼 `.p8`(PEM)을 읽는다. 모양이 틀리면 예외를 던진다. */
        fun fromBase64(encoded: String): AppleSigningKey {
            val pem = String(Base64.getDecoder().decode(encoded.trim()))
            val der = Base64.getMimeDecoder().decode(pem.replace(PEM_BOUNDARY, ""))
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der)) as ECPrivateKey
            // 다른 곡선(P-384 등)의 키도 읽히지만 ES256 으로 서명할 수 없다. 로그인할 때가 아니라 여기서 거른다.
            require(JWSAlgorithm.ES256 in ECDSASigner(key).supportedJWSAlgorithms()) { "ES256 으로 서명할 수 없는 키다" }
            return AppleSigningKey(key)
        }
    }
}
