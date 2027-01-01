package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.auth.AccessTokenIssuer
import com.depromeet.checkout.core.member.ActiveMember
import com.depromeet.checkout.core.member.MemberStatusService
import com.depromeet.checkout.core.metric.UserActiveService
import com.nimbusds.jose.jwk.source.ImmutableSecret
import org.mockito.Mockito
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** 컨트롤러·보안 테스트용 액세스 토큰. infra 의 JwtConfiguration 과 같은 방식(HS256, 시계 오차 0)으로 만들고 검증한다. */
object TestJwt {
    val NOW: Instant = Instant.parse("2026-11-21T03:00:00Z")
    val KEY: SecretKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "HmacSHA256")

    fun token(memberId: Long, issuedAt: Instant = NOW, key: SecretKey = KEY, shareSession: Boolean = false): String {
        val claims = JwtClaimsSet.builder()
            .subject(memberId.toString())
            .issuedAt(issuedAt)
            .expiresAt(issuedAt.plus(Duration.ofMinutes(30)))
            .apply { if (shareSession) claim(AccessTokenIssuer.SHARE_SESSION_CLAIM, true) }
            .build()
        return NimbusJwtEncoder(ImmutableSecret(key))
            .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .tokenValue
    }

    /**
     * [KEY] 로 검증하고 시각을 [NOW] 로 고정한 디코더. 모든 컨트롤러·보안 테스트(`@WebMvcTest`)가 가져다 쓰는 공통 설정이라,
     * 인증 필터가 인증된 요청마다 부르는 [MemberStatusService] 의 대역도 여기에 둔다. 대역은 모든 회원을 가입을 마친 활성 회원으로 본다.
     * 탈퇴 회원을 다루는 테스트는 이 빈을 주입받아 거절하도록 바꾼다.
     */
    @TestConfiguration
    class DecoderConfig {
        @Bean
        fun memberStatusService(): MemberStatusService = Mockito.mock(MemberStatusService::class.java) { invocation ->
            if (invocation.method.name == "requireActive") {
                ActiveMember(invocation.getArgument(0), signupCompleted = true)
            } else {
                Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }

        /** 인증 필터가 인증된 요청마다 부르는 방문 기록의 대역. 아무것도 하지 않는다. */
        @Bean
        fun userActiveService(): UserActiveService = Mockito.mock(UserActiveService::class.java)

        @Bean
        fun jwtDecoder(): JwtDecoder =
            NimbusJwtDecoder.withSecretKey(KEY).macAlgorithm(MacAlgorithm.HS256).build().apply {
                setJwtValidator(
                    JwtTimestampValidator(Duration.ZERO).apply {
                        setClock(Clock.fixed(NOW, ZoneOffset.UTC))
                    },
                )
            }
    }
}
