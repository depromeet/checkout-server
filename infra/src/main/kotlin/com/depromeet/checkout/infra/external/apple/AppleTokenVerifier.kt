package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.member.AuthError
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.KeySourceException
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator
import com.nimbusds.jose.jwk.source.JWKSetSource
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.jwk.source.RateLimitReachedException
import com.nimbusds.jose.proc.BadJOSEException
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import org.slf4j.LoggerFactory
import tools.jackson.databind.json.JsonMapper
import java.text.ParseException
import java.time.Clock

/** 애플 토큰의 발급자이자, 클라이언트 시크릿을 받는 쪽. */
internal const val APPLE_ISSUER = "https://appleid.apple.com"

/**
 * 애플이 서명한 JWT(신원 토큰, 서버 알림)를 애플 공개 키(JWKS)로 검증한다.
 * 공개 키는 캐시하고, 모르는 키로 서명된 토큰이 오면 다시 받는다. 알림은 토큰 없이 부를 수 있는 API 라 아무나 모르는 키를 보낼 수 있어,
 * 다시 받는 횟수는 Nimbus 의 호출 제한(기본 30초에 두 번)을 따른다.
 */
internal class AppleTokenVerifier(
    private val properties: AppleProperties,
    private val clock: Clock,
    fetchKeys: () -> String,
) {
    private val keySet = AppleKeySetSource(fetchKeys)
    private val keys: JWKSource<SecurityContext> = JWKSourceBuilder.create(keySet).build()

    private val processor = DefaultJWTProcessor<SecurityContext>().apply {
        jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.RS256, keys)
        // 만료 · 발급자 등은 아래에서 주입받은 시계로 본다. 알림에는 만료 시각이 없다.
        setJWTClaimsSetVerifier(null)
    }

    /** 신원 토큰: 서명 · 발급자 · 받는 앱 · 만료 · 사용자. */
    fun verifyIdentityToken(token: String): JWTClaimsSet {
        val claims = verifySigned(token)
        if (claims.expirationTime?.toInstant()?.isAfter(clock.instant()) != true) throw rejected("exp")
        if (claims.subject.isNullOrBlank()) throw rejected("sub")
        return claims
    }

    /** 서명 · 발급자 · 받는 앱만 본다. */
    fun verifySigned(token: String): JWTClaimsSet {
        val claims = try {
            processor.process(token, null)
        } catch (e: ParseException) {
            throw unreadable(e)
        } catch (e: BadJOSEException) {
            throw unreadable(e)
        } catch (e: RateLimitReachedException) {
            // 실패한 조회도 횟수에 들어간다. 마지막 조회가 실패했으면 키가 없어 확인하지 못한 것이라 토큰 탓으로 돌리지 않는다.
            keySet.lastFailure?.let { throw keysUnavailable(it) }
            // 방금 받은 공개 키에도 없는 키다. 위조한 토큰이 쏟아질 때 여기에 걸리므로 애플 장애로 보지 않는다.
            throw unreadable(e)
        } catch (e: KeySourceException) {
            throw keysUnavailable(e.cause ?: e)
        } catch (e: JOSEException) {
            throw unreadable(e)
        }
        if (claims.issuer != APPLE_ISSUER) throw rejected("iss")
        logNotificationShape(claims)
        if (properties.webClientId !in claims.audience) throw rejected("aud")
        return claims
    }

    // TODO(#375): 실제 알림의 aud 와 event_time 을 확인하면 지운다. 사용자 번호와 이메일은 남기지 않는다.
    private fun logNotificationShape(claims: JWTClaimsSet) {
        val events = claims.getClaim("events") ?: return
        val values = events as? Map<*, *>
            ?: runCatching { JsonMapper.builder().build().readValue(events.toString(), Map::class.java) }.getOrNull()
        val eventTime = values?.get("event_time")
        log.info(
            "애플 알림 모양 확인용: aud={}, iat={}, eventsType={}, vendorType={}, eventTime={}, eventTimeType={}",
            claims.audience,
            claims.issueTime?.toInstant(),
            events.javaClass.simpleName,
            values?.get("type"),
            eventTime,
            eventTime?.javaClass?.simpleName,
        )
    }

    fun rejected(claim: String) = AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "애플 토큰의 값이 맞지 않아 거절했다: claim=$claim")

    /** 애플 호출의 실패([AppException])는 이미 정한 에러 코드(호출 한도 초과 등)를 따르고, 받았지만 읽을 수 없는 응답은 연동 실패로 본다. */
    private fun keysUnavailable(cause: Throwable) = if (cause is AppException) {
        AppException(cause.errorCode, cause.detail)
    } else {
        AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "애플 호출이 실패했다: step=공개 키 조회, cause=${causeName(cause)}")
    }

    /** 원인 예외는 붙이지 않는다. 메시지에 토큰 내용이 섞일 수 있다. */
    private fun unreadable(e: Exception) =
        AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "애플 서명을 확인할 수 없는 토큰이라 거절했다: cause=${causeName(e)}")

    companion object {
        private val log = LoggerFactory.getLogger(AppleTokenVerifier::class.java)
    }
}

/** [fetch] 로 공개 키를 받아 읽고, 마지막 조회가 실패했으면 그 이유를 기억한다. 받았지만 읽을 수 없는 응답도 실패다. */
private class AppleKeySetSource(private val fetch: () -> String) : JWKSetSource<SecurityContext> {
    @Volatile
    var lastFailure: Exception? = null
        private set

    override fun getJWKSet(
        refreshEvaluator: JWKSetCacheRefreshEvaluator?,
        currentTime: Long,
        context: SecurityContext?,
    ): JWKSet = try {
        JWKSet.parse(fetch()).also { lastFailure = null }
    } catch (e: AppException) {
        throw failed(e)
    } catch (e: ParseException) {
        throw failed(e)
    }

    override fun close() = Unit

    private fun failed(cause: Exception): KeySourceException {
        lastFailure = cause
        return KeySourceException("애플 공개 키를 받지 못했다", cause)
    }
}
