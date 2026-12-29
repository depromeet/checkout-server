package com.depromeet.checkout.infra.storage.postgresql.metric

import com.depromeet.checkout.core.metric.WithdrawalReasonRecord
import com.depromeet.checkout.core.metric.WithdrawalReasonRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import kotlin.test.assertEquals

class JpaWithdrawalReasonRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var withdrawalReasonRepository: WithdrawalReasonRepository

    @Test
    fun `저장한 사유를 날짜별 · 사유별로 셀 수 있다`() {
        val day = LocalDate.of(2026, 12, 23)
        withdrawalReasonRepository.save(WithdrawalReasonRecord(listOf("CHAT_HARD_TO_FIND", "OTHER"), day))
        withdrawalReasonRepository.save(WithdrawalReasonRecord(listOf("OTHER"), day))

        val counts = jdbcTemplate.queryForList(
            """
            select withdrawn_on || ':' || reason || ':' || count(*)
            from analytics.withdrawal_reason, jsonb_array_elements_text(reasons) as reason
            where withdrawn_on = ?
            group by withdrawn_on, reason
            order by reason
            """.trimIndent(),
            String::class.java,
            day,
        )

        assertEquals(listOf("2026-12-23:CHAT_HARD_TO_FIND:1", "2026-12-23:OTHER:2"), counts)
    }
}
