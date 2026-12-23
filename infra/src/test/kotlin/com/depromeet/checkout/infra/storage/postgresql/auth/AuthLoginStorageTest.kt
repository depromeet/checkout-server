package com.depromeet.checkout.infra.storage.postgresql.auth

import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.AuthSettings
import com.depromeet.checkout.core.auth.FakeAccessTokenIssuer
import com.depromeet.checkout.core.auth.FakeOAuthClient
import com.depromeet.checkout.core.auth.LoginResult
import com.depromeet.checkout.core.auth.MemberWithdrawalService
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.OAuthUser
import com.depromeet.checkout.core.auth.RefreshTokenRepository
import com.depromeet.checkout.core.auth.TokenService
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.core.metric.FakeWithdrawalReasonRepository
import com.depromeet.checkout.core.metric.WithdrawalReasonService
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

/**
 * 로그인(A-1)의 가입이 실제 DB 의 유일 제약과 어떻게 맞물리는지. 저장소 테스트에는 core 서비스가 올라오지 않아
 * [AuthService] 를 직접 만든다. 회원 저장소와 리프레시 토큰 저장소는 실제 구현을 쓴다.
 */
class AuthLoginStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @Test
    fun `같은 카카오 계정의 첫 로그인이 겹치면 두 요청 모두 같은 회원으로 로그인한다`() {
        // 두 탭에서 각자 받은 인가 코드가 같은 카카오 계정이다.
        val kakao = FakeOAuthClient()
        listOf("code-tab-1", "code-tab-2").forEach {
            kakao.register(it, OAuthUser(AuthProvider.KAKAO, KAKAO_USER_ID, "나현", null))
        }
        // 이 테스트가 만든 회원만 세려고, 시작 전 가장 큰 회원 ID 를 둔다.
        val lastMemberIdBefore = jdbcTemplate.queryForObject(
            "select coalesce(max(id), 0) from member",
            Long::class.java,
        )!!
        // 두 요청이 모두 "로그인 수단 없음"을 본 뒤에야 가입으로 넘어가게 해, 가입이 겹치는 순서를 매번 만든다.
        // 처음 두 번의 조회만 기다린다. 가입이 겹친 뒤 다시 읽는 조회까지 기다리면 실패 원인이 시간 초과로 가려진다.
        val bothSawNoCredential = CyclicBarrier(2)
        val firstLookups = AtomicInteger()
        val members = object : MemberRepository by memberRepository {
            override fun findActiveCredential(provider: AuthProvider, providerUserId: String): MemberCredential? =
                memberRepository.findActiveCredential(provider, providerUserId).also {
                    if (it == null &&
                        firstLookups.incrementAndGet() <= 2
                    ) {
                        bothSawNoCredential.await(10, TimeUnit.SECONDS)
                    }
                }
        }
        val authService = authService(kakao, members)
        val executor = Executors.newFixedThreadPool(2)

        val results: List<LoginResult> = try {
            listOf("code-tab-1", "code-tab-2")
                .map { code ->
                    executor.submit(
                        Callable {
                            authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web(code, REDIRECT_URI))
                        },
                    )
                }
                .map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        val winner = memberRepository.findActiveCredential(AuthProvider.KAKAO, KAKAO_USER_ID)?.memberId
        assertEquals(listOf(winner, winner), results.map { it.memberId })
        assertEquals(1, results.count { it.newMember })
        // 진 쪽이 만든 회원 행은 로그인 수단 없이 남지 않는다.
        assertEquals(
            0,
            jdbcTemplate.queryForObject(
                "select count(*) from member where id > ? and id not in (select member_id from member_credential)",
                Int::class.java,
                lastMemberIdBefore,
            ),
        )
    }

    private fun authService(kakao: FakeOAuthClient, members: MemberRepository): AuthService {
        val clock = Clock.fixed(NOW, ZoneOffset.UTC)
        return AuthService(
            listOf(kakao),
            members,
            MemberAccountService(members),
            TokenService(
                members,
                refreshTokenRepository,
                FakeAccessTokenIssuer(),
                AuthSettings(refreshTokenReuseGrace = Duration.ofSeconds(30)),
                clock,
            ),
            clock,
            BehaviorEventService(FakeBehaviorEventRepository(), clock),
            WithdrawalReasonService(FakeWithdrawalReasonRepository(), clock),
            MemberWithdrawalService(MemberAccountService(members), refreshTokenRepository),
        )
    }

    companion object {
        private const val KAKAO_USER_ID = "kakao-concurrent-first-login"
        private const val REDIRECT_URI = "http://localhost:3000/auth/kakao/callback"
    }
}
