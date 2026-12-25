package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.withoutForeignMessages
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 탈퇴하고 보관 기간([RETENTION])이 지난 회원의 데이터를 지운다(PRD COMMON-04). 예약 작업이 하루 한 번 부른다.
 *
 * 저장물과 대화는 [MemberRetentionExpiredListener] 로 각 기능이 지우고, 회원 행은 모두 성공한 뒤 마지막에 지운다.
 * 중간에 실패하면 회원 행이 남아 다음 실행의 대상에 다시 들어가므로, 재시도할 일을 따로 저장하지 않는다. 이 순서를 바꾸지 않는다.
 *
 * 기능마다 따로 커밋하므로 트랜잭션을 걸지 않는다. 일부만 지워진 채 남아도 탈퇴한 회원의 데이터는 아무도 볼 수 없다.
 */
@Service
class WithdrawnMemberCleanupService(
    private val memberRepository: MemberRepository,
    private val listeners: List<MemberRetentionExpiredListener>,
    private val clock: Clock,
) {
    /** 지운 회원 수를 돌려준다. 딱 보관 기간이 된 회원은 남긴다. 한 회원이 실패해도 다음 회원을 이어서 지운다. */
    fun deleteExpired(): Int {
        val now = clock.instant()
        val before = now.minus(RETENTION)
        return findExpired(before).count { member ->
            try {
                listeners.forEach { it.onMemberRetentionExpired(member.id) }
                memberRepository.purgeWithdrawn(member.id, before)
            } catch (e: Exception) {
                logFailure(member, now, e)
                false
            }
        }
    }

    /** 읽지 못하면 그날 아무도 지우지 못하고 회원별 실패 로그도 남지 않으므로, 바로 경보를 울린다. */
    private fun findExpired(before: Instant): List<WithdrawnMember> = try {
        memberRepository.findWithdrawnBefore(before)
    } catch (e: Exception) {
        // 경보 withdrawn-member-overdue 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
        log.error("탈퇴 회원 목록을 읽지 못해 아무도 지우지 못했다. 다음 실행에서 다시 지운다", e.withoutForeignMessages())
        emptyList()
    }

    private fun logFailure(member: WithdrawnMember, now: Instant, e: Exception) {
        val withdrawnDays = Duration.between(member.withdrawnAt, now).toDays()
        if (withdrawnDays >= OVERDUE_DAYS) {
            // 경보 withdrawn-member-overdue 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
            log.error(
                "보관 기한이 3일 지난 탈퇴 회원을 지우지 못했다: memberId={}, withdrawnDays={}",
                member.id,
                withdrawnDays,
                e.withoutForeignMessages(),
            )
        } else {
            log.error(
                "탈퇴한 회원의 데이터를 지우지 못했다. 다음 실행에서 다시 지운다: memberId={}",
                member.id,
                e.withoutForeignMessages(),
            )
        }
    }

    companion object {
        /** 탈퇴한 회원의 데이터 보관 기간. PRD COMMON-04 · 개인정보 처리방침에 알린 기간과 같아야 한다. */
        val RETENTION: Duration = Duration.ofDays(30)

        /** 탈퇴한 지 이만큼 지나도 지우지 못했으면 다음 날 저절로 풀리지 않는 것으로 보고 경보를 울린다. */
        private val OVERDUE_DAYS = RETENTION.toDays() + 3

        private val log = LoggerFactory.getLogger(WithdrawnMemberCleanupService::class.java)
    }
}
