package com.depromeet.checkout.infra.storage.postgresql.dev

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.dev.DailyLimitResetRepository
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.Platform
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.assertEquals

/** 개발용 하루 한도 초기화: 오늘 만든 행을 하루 앞으로 옮겨 한도 조회가 0을 센다. */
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
    fun `오늘 센 저장 · 다시 정리 · 재분류 · 질문을 그 회원 것만 0으로 되돌린다`() {
        job(item(MEMBER), JobReason.RETRY)
        job(item(MEMBER), JobReason.CATEGORY_CHANGED)
        answer(MEMBER)
        job(item(OTHER_MEMBER), JobReason.RETRY)
        answer(OTHER_MEMBER)

        val result = resetRepository.reset(MEMBER, TODAY_START)

        assertEquals(DailyLimitResetResult(savedItems = 2, processingJobs = 2, chatMessages = 1), result)
        assertEquals(0, savedItemRepository.countCreatedSince(listOf(MEMBER), TODAY_START))
        assertEquals(0, jobRepository.countRetrySince(listOf(MEMBER), TODAY_START))
        assertEquals(0, jobRepository.countReclassifySince(listOf(MEMBER), TODAY_START))
        assertEquals(0, messageRepository.countAnswersSince(listOf(MEMBER), TODAY_START))
        assertEquals(1, savedItemRepository.countCreatedSince(listOf(OTHER_MEMBER), TODAY_START))
        assertEquals(1, jobRepository.countRetrySince(listOf(OTHER_MEMBER), TODAY_START))
        assertEquals(1, messageRepository.countAnswersSince(listOf(OTHER_MEMBER), TODAY_START))
    }

    @Test
    fun `오늘 전에 만든 행은 옮기지 않는다`() {
        item(MEMBER, at = TODAY_START.minusSeconds(1))

        val result = resetRepository.reset(MEMBER, TODAY_START)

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

    private fun job(savedItemId: Long, reason: JobReason) {
        checkNotNull(jobRepository.create(ProcessingJob.create(savedItemId, JobType.ANALYZE, reason, NOW)))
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
    }
}
