package com.depromeet.checkout.core.llm

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.MemberAccountService
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * LLM 사용량 상한 검사. 호출 전의 오늘 합계로 검사하는 느슨한 상한이라, 동시에 들어온 호출이 함께 통과해 조금 넘을 수 있다.
 * 상한에 걸린 처리 작업은 재시도하지 않고 FAILED 로 끝낸다(`docs/architecture.md` 처리 작업 상태 전이).
 *
 * 저장물과 채팅은 따로 세고 상한도 따로 둔다([LlmUsageKind]). 한쪽이 상한에 닿아도 다른 쪽은 막히지 않는다.
 *
 * 전체 상한에 걸리면 운영 경보가 보는 WARN 로그를 남긴다(`docs/deployment.md` 운영 서버 관측). 작업·채팅 실패 로그에는
 * 오류 코드만 찍혀 사용자별 상한과 구분되지 않기 때문이다. 상한이 풀릴 때까지 막힌 호출마다 남는다.
 *
 * 사용자별 상한은 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원이면 예전 회원의 사용량도 센다([MemberAccountService]).
 *
 * Spring 빈이 아니다. [LlmService] 가 만들어 쓴다.
 */
class LlmUsageGuard(
    private val usageRepository: LlmUsageRepository,
    private val memberAccountService: MemberAccountService,
    private val settings: LlmUsageSettings,
    private val clock: Clock,
) {
    /** [kind] 의 사용자별·전체 상한 중 하나라도 이미 찼으면 [LlmError.LLM_LIMIT_EXCEEDED] 를 던진다. */
    fun check(memberId: Long, kind: LlmUsageKind) {
        val since = KoreanDay.start(clock.instant())
        val limit = settings.of(kind)
        if (usageRepository.sumTokensByMembersSince(memberAccountService.sameAccountMemberIds(memberId), since, kind) >=
            limit.memberDailyTokenLimit
        ) {
            throw AppException(LlmError.LLM_LIMIT_EXCEEDED, "scope=MEMBER, kind=$kind, memberId=$memberId")
        }
        val used = usageRepository.sumTokensSince(since, kind)
        if (used >= limit.globalDailyTokenLimit) {
            // 경보 llm-global-limit 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
            log.warn("하루 전체 토큰 상한에 걸렸다: kind={}, used={}, limit={}", kind, used, limit.globalDailyTokenLimit)
            throw AppException(LlmError.LLM_LIMIT_EXCEEDED, "scope=GLOBAL, kind=$kind")
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(LlmUsageGuard::class.java)
    }
}
