package com.depromeet.checkout.infra.storage.postgresql.dev

import com.depromeet.checkout.core.dev.DailyLimitResetRepository
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * 개발용. 회원이 이번 주 만든 저장물은 일주일, 오늘 만든 정리 작업 · 채팅 메시지는 하루 앞으로 생성 시각을 옮긴다.
 * 한도로 세는 행만이 아니라 그 기간에 만든 행을 모두 옮겨, 함께 옮긴 행끼리의 순서를 지킨다.
 */
@Repository
class JpaDailyLimitResetRepository(private val entityManager: EntityManager) : DailyLimitResetRepository {
    @Transactional
    override fun reset(memberId: Long, dayStart: Instant, weekStart: Instant): DailyLimitResetResult {
        val jobs = update(
            """
            update processing_job j set created_at = j.created_at - interval '1 day'
            from saved_item i
            where i.id = j.saved_item_id and i.member_id = :memberId and j.created_at >= :since
            """,
            memberId,
            dayStart,
        )
        val items = update(
            """
            update saved_item set created_at = created_at - interval '7 days'
            where member_id = :memberId and created_at >= :since
            """,
            memberId,
            weekStart,
        )
        val messages = update(
            """
            update chat_message m set created_at = m.created_at - interval '1 day'
            from chat c
            where c.id = m.chat_id and c.member_id = :memberId and m.created_at >= :since
            """,
            memberId,
            dayStart,
        )
        return DailyLimitResetResult(savedItems = items, processingJobs = jobs, chatMessages = messages)
    }

    private fun update(sql: String, memberId: Long, since: Instant): Int = entityManager.createNativeQuery(sql)
        .setParameter("memberId", memberId)
        .setParameter("since", since)
        .executeUpdate()
}
