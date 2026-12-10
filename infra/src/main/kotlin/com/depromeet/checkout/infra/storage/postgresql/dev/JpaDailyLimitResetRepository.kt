package com.depromeet.checkout.infra.storage.postgresql.dev

import com.depromeet.checkout.core.dev.DailyLimitResetRepository
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * 개발용. 회원이 [since] 이후 만든 저장물 · 정리 작업 · 채팅 메시지의 생성 시각을 모두 하루 앞으로 옮긴다.
 * 한도로 세는 행만이 아니라 그날 만든 행을 모두 옮겨, 같은 날 만든 행끼리의 순서를 지킨다.
 */
@Repository
class JpaDailyLimitResetRepository(private val entityManager: EntityManager) : DailyLimitResetRepository {
    @Transactional
    override fun reset(memberId: Long, since: Instant): DailyLimitResetResult {
        val jobs = update(
            """
            update processing_job j set created_at = j.created_at - interval '1 day'
            from saved_item i
            where i.id = j.saved_item_id and i.member_id = :memberId and j.created_at >= :since
            """,
            memberId,
            since,
        )
        val items = update(
            """
            update saved_item set created_at = created_at - interval '1 day'
            where member_id = :memberId and created_at >= :since
            """,
            memberId,
            since,
        )
        val messages = update(
            """
            update chat_message m set created_at = m.created_at - interval '1 day'
            from chat c
            where c.id = m.chat_id and c.member_id = :memberId and m.created_at >= :since
            """,
            memberId,
            since,
        )
        return DailyLimitResetResult(savedItems = items, processingJobs = jobs, chatMessages = messages)
    }

    private fun update(sql: String, memberId: Long, since: Instant): Int = entityManager.createNativeQuery(sql)
        .setParameter("memberId", memberId)
        .setParameter("since", since)
        .executeUpdate()
}
