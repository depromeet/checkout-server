package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException

/** 토큰은 유효하나 회원 행이 없으면 로그인이 필요하다고 거절한다. */
internal fun MemberRepository.findMemberOrReject(memberId: Long): Member =
    findById(memberId) ?: throw memberNotFound(memberId)

/** [findMemberOrReject] 와 같지만 회원 행을 잠그고(`for update`) 읽는다. 바깥 트랜잭션 안에서 부른다. */
internal fun MemberRepository.lockMemberOrReject(memberId: Long): Member =
    lockById(memberId) ?: throw memberNotFound(memberId)

/**
 * 회원 행이 없을 때의 401 은 여기서만 만든다. 다른 기능은 [MemberConsentService] 를 거친다.
 * 탈퇴(`core/auth`)만 동의와 상관없이 되어야 해서 [findMemberOrReject] 를 직접 부른다.
 * 토큰 재발급은 리프레시 토큰 거절로 답하므로 대상이 아니다.
 */
private fun memberNotFound(memberId: Long) = AppException(AuthError.AUTH_UNAUTHORIZED, "회원이 없다: memberId=$memberId")
