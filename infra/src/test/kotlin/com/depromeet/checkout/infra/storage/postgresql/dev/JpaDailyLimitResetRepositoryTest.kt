package com.depromeet.checkout.infra.storage.postgresql.dev

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.dev.DailyLimitResetRepository
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.assertEquals

/** 개발용 한도 초기화: 이번 주 저장물과 오늘 만든 작업 · 메시지를 앞으로 옮겨 한도 조회가 0을 센다. */
class JpaDailyLimitResetRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var resetRepository: DailyLimitResetRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var messageRepository: ChatMessageRepository

    private var sequence = 0

    @Test
    fun `오늘 센 저장 · 다시 정리 · 메모 자동 분류 · 질문을 그 회원 것만 0으로 되돌린다`() {
        job(item(MEMBER), JobReason.RETRY)
        job(item(MEMBER), JobReason.MEMO_WRITTEN)
        answer(MEMBER)
        job(item(OTHER_MEMBER), JobReason.RETRY)
        answer(OTHER_MEMBER)

        val result = resetRepository.reset(MEMBER, TODAY_START, WEEK_START)

        assertEquals(DailyLimitResetResult(savedItems = 2, processingJobs = 2, chatMessages = 1), result)
        assertEquals(0, savedItemRepository.countCreatedSince(listOf(MEMBER), WEEK_START))
        assertEquals(0, jobRepository.countRetrySince(listOf(MEMBER), TODAY_START))
        assertEquals(emptyList(), jobRepository.findMemoWrittenSince(listOf(MEMBER), TODAY_START))
        assertEquals(0, messageRepository.countAnswersSince(listOf(MEMBER), TODAY_START))
        assertEquals(1, savedItemRepository.countCreatedSince(listOf(OTHER_MEMBER), WEEK_START))
        assertEquals(1, jobRepository.countRetrySince(listOf(OTHER_MEMBER), TODAY_START))
        assertEquals(1, messageRepository.countAnswersSince(listOf(OTHER_MEMBER), TODAY_START))
    }

    @Test
    fun `이번 주에 저장한 것은 오늘 전에 저장했어도 되돌린다`() {
        item(MEMBER, at = WEEK_START)
        item(MEMBER, at = TODAY_START.minusSeconds(1))

        val result = resetRepository.reset(MEMBER, TODAY_START, WEEK_START)

        assertEquals(DailyLimitResetResult(savedItems = 2, processingJobs = 0, chatMessages = 0), result)
        assertEquals(0, savedItemRepository.countCreatedSince(listOf(MEMBER), WEEK_START))
    }

    @Test
    fun `지난주에 저장한 것과 오늘 전에 만든 정리 작업은 옮기지 않는다`() {
        job(item(MEMBER, at = WEEK_START.minusSeconds(1)), JobReason.RETRY, at = TODAY_START.minusSeconds(1))

        val result = resetRepository.reset(MEMBER, TODAY_START, WEEK_START)

        assertEquals(DailyLimitResetResult(savedItems = 0, processingJobs = 0, chatMessages = 0), result)
    }

    private fun item(memberId: Long, at: Instant = NOW): Long {
        val number = ++sequence
        return savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://blog.example.com/reset/$number",
                normalizedUrl = "https://blog.example.com/reset/$number",
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = at,
            ),
        ).id
    }

    private fun job(savedItemId: Long, reason: JobReason, at: Instant = NOW) {
        checkNotNull(jobRepository.create(ProcessingJob.create(savedItemId, JobType.ANALYZE, reason, at)))
    }

    private fun answer(memberId: Long) {
        val chatId = chatRepository.save(Chat.create(memberId, NOW)).id!!
        messageRepository.save(
            ChatMessage(null, chatId, ChatMessageRole.ASSISTANT, "답변", ChatMessageStatus.DONE, null, 0, NOW, NOW),
        )
    }

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L

        /** [NOW](2026-11-21T03:00Z)의 한국 시간 하루 시작. */
        private val TODAY_START: Instant = Instant.parse("2026-11-20T15:00:00Z")

        /** [NOW](토요일)가 속한 주의 월요일 00:00(한국 시간). */
        private val WEEK_START: Instant = Instant.parse("2026-11-15T15:00:00Z")
    }
}
