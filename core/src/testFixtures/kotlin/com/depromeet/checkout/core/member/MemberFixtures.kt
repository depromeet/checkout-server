package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.itemService
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private val FIXTURE_NOW: Instant = Instant.parse("2026-12-04T03:00:00Z")

/** 회원 저장소와 저장물 서비스만 바꿔 끼우는 [MemberTermsService]. */
fun memberTermsService(
    members: MemberRepository = FakeMemberRepository(),
    itemService: ItemService = itemService(),
    clock: Clock = Clock.fixed(FIXTURE_NOW, ZoneOffset.UTC),
): MemberTermsService = MemberTermsService(members, itemService, clock)

/** 약관마다 화면에 지금 버전을 보여 줬을 때 [MemberTermsService.agreeToTerms] 에 넘기는 값. */
fun currentVersions(vararg types: TermsType): Map<TermsType, Int> = types.associateWith { it.currentVersion }

/** 모든 약관(외부 AI 전송 포함)에 동의한 회원. 외부 AI 로 보낼 수 있다. */
fun agreedMember(id: Long? = null, now: Instant = FIXTURE_NOW): Member = Member.create("회원", null, now).copy(
    id = id,
    termsAgreements = TermsType.entries.map { TermsAgreement(it, it.currentVersion, TermsAction.AGREED, now) },
)

/** 필수 약관에는 동의했지만 외부 AI 전송 동의를 철회한 회원. 외부 AI 로 보낼 수 없다. */
fun aiTransferWithdrawnMember(id: Long? = null, now: Instant = FIXTURE_NOW): Member = agreedMember(id, now).let {
    it.copy(
        termsAgreements = it.termsAgreements +
            TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, TermsAction.WITHDRAWN, now),
    )
}

/** 새로 가입한 회원. 가입이 겹쳐 [SignUpResult.AlreadySignedUp] 이면 실패한다. 가입이 겹치지 않는 준비 단계에서 쓴다. */
fun SignUpResult.signedUpMember(): Member = (this as? SignUpResult.SignedUp)?.member ?: error("새 가입이 아니다: $this")

/** 모든 약관에 동의하고 카카오 계정 [providerUserId] 로 가입한 회원의 ID. */
fun MemberRepository.signUpAgreed(providerUserId: String, now: Instant = FIXTURE_NOW): Long =
    signUp(agreedMember(now = now), AuthProvider.KAKAO, providerUserId).signedUpMember().id!!

/** [memberId] 를 탈퇴시키고 그 회원의 카카오 계정으로 다시 가입한 새 회원(모든 약관 동의)의 ID. */
fun MemberRepository.withdrawAndSignUpAgain(memberId: Long, now: Instant = FIXTURE_NOW): Long {
    val credential = findCredentials(memberId).single { it.revokedAt == null }
    check(withdraw(checkNotNull(findById(memberId)).withdraw(now))) { "이미 탈퇴한 회원이다 memberId=$memberId" }
    return signUpAgreed(credential.providerUserId, now)
}
