package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.core.metric.FakeWithdrawalReasonRepository
import com.depromeet.checkout.core.metric.WithdrawalReasonService
import java.time.Clock
import java.time.Duration

/** 로그인 제공자와 저장소만 바꿔 끼우는 [AuthService]. */
fun authService(
    oauthClients: List<OAuthClient>,
    members: MemberRepository,
    refreshTokens: RefreshTokenRepository,
    clock: Clock,
    events: FakeBehaviorEventRepository = FakeBehaviorEventRepository(),
    withdrawalReasons: FakeWithdrawalReasonRepository = FakeWithdrawalReasonRepository(),
): AuthService = AuthService(
    oauthClients,
    members,
    MemberAccountService(members),
    TokenService(
        members,
        refreshTokens,
        FakeAccessTokenIssuer(),
        AuthSettings(refreshTokenReuseGrace = Duration.ofSeconds(30)),
        clock,
    ),
    clock,
    BehaviorEventService(events, clock),
    WithdrawalReasonService(withdrawalReasons),
    MemberWithdrawalService(MemberAccountService(members), refreshTokens),
)
