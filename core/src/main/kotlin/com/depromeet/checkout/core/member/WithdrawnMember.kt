package com.depromeet.checkout.core.member

import java.time.Instant

/**
 * 보관 기간이 지나 지울 탈퇴 회원. 지우는 데 필요한 값만 담는다.
 * [Member] 로 읽으면 읽을 수 없는 회원 한 명 때문에 목록 전체가 실패해 아무도 지우지 못한다.
 */
data class WithdrawnMember(val id: Long, val withdrawnAt: Instant)
