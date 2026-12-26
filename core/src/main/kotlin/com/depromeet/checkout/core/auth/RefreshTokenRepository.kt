package com.depromeet.checkout.core.auth

import java.time.Instant
import java.util.UUID

interface RefreshTokenRepository {
    fun save(token: RefreshToken): RefreshToken

    fun findByTokenHash(tokenHash: String): RefreshToken?

    /** 로테이션으로 폐기한다. 폐기되지 않은 토큰만 폐기하고, 이미 폐기됐으면(동시에 쓰인 경우 포함) 아무것도 바꾸지 않고 false 를 돌려준다. */
    fun revoke(id: Long, now: Instant): Boolean

    /**
     * 공유 시트 토큰을 저장하고, 같은 웹 로그인([RefreshToken.webFamilyId])에서 나온 이전 공유 시트 토큰은 폐기 여부와 무관하게 모두 지운다.
     * 한 번에 커밋한다. 지운 수를 돌려준다.
     */
    fun replaceShareSession(token: RefreshToken): Int

    /** 회원의 리프레시 토큰 행을 폐기 여부와 무관하게 모두 지우고 지운 수를 돌려준다(탈퇴한 회원의 토큰이 온 경우). */
    fun deleteAllByMemberId(memberId: Long): Int

    /**
     * 로그인 하나를 지운다(로그아웃, 탈취 감지). 그 묶음과, 거기서 나온 공유 시트 세션의 토큰 행을 폐기 여부와 무관하게 모두 지우고 지운 수를 돌려준다.
     * 공유 시트 묶음을 넘기면 그 묶음만 지워지고 웹 로그인은 남는다.
     */
    fun deleteLogin(familyId: UUID): Int

    /**
     * 회원의 로그인 중 [time] 전에 시작한 것을 지우고 지운 수를 돌려준다. 재발급한 토큰과, 그 로그인에서 나온 공유 시트 세션도 함께 지운다.
     * 로그인의 토큰 중 하나라도 [time] 전에 발급했으면([RefreshToken.issuedAt]) 그 전에 시작한 로그인이다.
     */
    fun deleteLoginsStartedBefore(memberId: Long, time: Instant): Int

    /** 만료된([RefreshToken.expiresAt] 이 [now] 이하) 행을 폐기 여부와 무관하게 지우고 지운 수를 돌려준다. 만료 전인 폐기된 행은 탈취 감지에 쓰므로 남긴다. */
    fun deleteExpired(now: Instant): Int
}
