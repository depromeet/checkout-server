package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException

/** 토큰은 유효하나 회원 행이 없으면 로그인이 필요하다고 거절한다. */
internal fun MemberRepository.findMemberOrReject(memberId: Long): Member = findById(memberId)
    ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "회원이 없다 memberId=$memberId")
