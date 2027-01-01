package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.member.ActiveMember
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 방문 이벤트 `user_active`(docs/metrics.md): 가입을 마친 회원의 한국 시간 날짜별 첫 인증 요청을 남긴다.
 * api 의 인증 필터가 활성 회원 확인을 지난 요청마다 부른다. 필수 약관 동의가 남은 회원은 약관 화면만 볼 수 있어 방문으로 세지 않는다.
 * 앱 공유 시트의 요청도 다른 앱에서 담기만 한 것이라 방문으로 세지 않는다. 담은 수는 저장물의 담은 경로로 센다.
 *
 * 요청마다 DB 를 읽지 않으려고 오늘 남긴 회원을 메모리에 기억한다. 기억은 비용을 줄이는 용도이고, 하루 한 번은 저장소가 지킨다
 * ([BehaviorEventRepository.saveIfAbsentSince]). 그래서 서버가 다시 뜨거나 여러 대여도 하루 한 번이다.
 * 날짜가 바뀌면 지난 날짜의 기억을 버린다. 남기지 못했으면 기억하지 않아 다음 요청에서 다시 남긴다.
 */
@Service
class UserActiveService(private val behaviorEventService: BehaviorEventService, private val clock: Clock) {
    private val today = AtomicReference(Recorded(LocalDate.MIN))

    /** [fromShareSheet] 는 앱 공유 시트의 요청인지다. 기억하지 않고 건너뛰어, 같은 날 웹으로 들어오면 그때 남긴다. */
    fun record(member: ActiveMember, fromShareSheet: Boolean) {
        if (!member.signupCompleted || fromShareSheet) return
        val date = KoreanDay.date(clock.instant())
        val recorded = today.updateAndGet { if (it.date == date) it else Recorded(date) }
        if (member.memberId in recorded.memberIds) return
        if (behaviorEventService.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, member.memberId)) {
            recorded.memberIds += member.memberId
        }
    }

    /** 오늘 남겼다고 기억하는 회원 수. */
    internal fun rememberedCount(): Int = today.get().memberIds.size

    private class Recorded(val date: LocalDate) {
        val memberIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    }
}
