package com.depromeet.checkout.infra.storage.postgresql.member

import com.depromeet.checkout.core.auth.MemberWithdrawalService
import com.depromeet.checkout.core.auth.RefreshToken
import com.depromeet.checkout.core.auth.RefreshTokenRepository
import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageReference
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.chat.ChatWriteService
import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.ImportBatch
import com.depromeet.checkout.core.item.ImportBatchRepository
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberRetentionExpiredListener
import com.depromeet.checkout.core.member.WithdrawnMemberCleanupService
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 탈퇴하고 30일이 지난 회원의 데이터가 실제 DB 에서 남김없이 지워지는지. 저장소 테스트에는 core 서비스가 올라오지 않아
 * 데이터를 지우는 [ItemWriteService], [ChatWriteService] 를 직접 만들고, Spring 이 입힌 `@Transactional` 프록시로 부른다.
 */
class WithdrawnMemberCleanupStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var batchRepository: ImportBatchRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var messageRepository: ChatMessageRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    /** 표를 스키마에서 읽으므로, 회원 데이터를 담는 표를 새로 만들고 지우는 것을 빠뜨리면 이 테스트가 실패한다. */
    @Test
    fun `남기기로 한 표를 빼고 모든 표에서 회원의 데이터를 지운다`() {
        val memberId = memberWithData("kakao-1")
        val tables = allTables() - KEPT_TABLES.keys
        assertEquals(emptyList(), tables.filter { countRows(it) == 0 }, "준비 단계에서 모든 표에 데이터를 넣는다")
        withdraw(memberId)

        val deleted = cleanup()

        assertEquals(1, deleted)
        assertEquals(emptyMap(), tables.associateWith { countRows(it) }.filterValues { it > 0 })
    }

    @Test
    fun `다른 회원의 데이터는 그대로 둔다`() {
        val memberId = memberWithData("kakao-1")
        val tables = allTables() - KEPT_TABLES.keys
        val rowsOfOne = tables.associateWith { countRows(it) }
        memberWithData("kakao-2")
        withdraw(memberId)

        cleanup()

        assertEquals(rowsOfOne, tables.associateWith { countRows(it) })
    }

    /** 사용량 행이 가리키는 처리 작업과 답변은 지워진다. 그래도 삭제가 막히지 않고 행이 그대로 남아야 한다. */
    @Test
    fun `LLM 사용량은 지운 처리 작업과 답변의 번호를 가진 채로 남긴다`() {
        val memberId = memberWithData("kakao-1")
        val jobId = maxId("select max(id) from processing_job where $JOB_OF_MEMBER", memberId)
        val answerId = maxId("select max(id) from chat_message where $MESSAGE_OF_MEMBER", memberId)
        saveLlmUsage(memberId, "ANALYZE", jobId, null)
        saveLlmUsage(memberId, "CHAT", null, answerId)
        withdraw(memberId)

        cleanup()

        assertEquals(0, countRows("processing_job where id = ?", jobId))
        assertEquals(0, countRows("chat_message where id = ?", answerId))
        assertEquals(1, countRows("llm_usage where member_id = ? and processing_job_id = ?", memberId, jobId))
        assertEquals(1, countRows("llm_usage where member_id = ? and chat_message_id = ?", memberId, answerId))
    }

    @Test
    fun `저장물을 없애다 실패하면 처리 작업도 되돌린다`() {
        val memberId = memberWithData("kakao-1")
        val failing = object : SavedItemRepository by savedItemRepository {
            override fun purge(memberId: Long): Int = error("저장물 삭제 실패(테스트)")
        }

        assertFailsWith<IllegalStateException> { itemWriteService(failing).purge(memberId) }

        assertEquals(2, countRows("processing_job where $JOB_OF_MEMBER", memberId))
    }

    @Test
    fun `대화를 없애다 실패하면 메시지도 되돌린다`() {
        val memberId = memberWithData("kakao-1")
        val failing = object : ChatRepository by chatRepository {
            override fun purge(memberId: Long): Int = error("대화 삭제 실패(테스트)")
        }

        assertFailsWith<IllegalStateException> { chatWriteService(failing).purge(memberId) }

        assertEquals(4, countRows("chat_message where $MESSAGE_OF_MEMBER", memberId))
        assertEquals(
            2,
            countRows(
                "chat_message_reference where chat_message_id in (select id from chat_message where $MESSAGE_OF_MEMBER)",
                memberId,
            ),
        )
    }

    private fun cleanup(): Int {
        val items = itemService(
            savedItemRepository,
            jobs = jobRepository,
            writeService = itemWriteService(savedItemRepository),
        )
        val chats = chatWriteService(chatRepository)
        return WithdrawnMemberCleanupService(
            memberRepository,
            listOf(items, MemberRetentionExpiredListener(chats::purge)),
            FixedClock(NOW.plus(Duration.ofDays(30)).plusSeconds(1)),
        ).deleteExpired()
    }

    private fun itemWriteService(items: SavedItemRepository) = beanFactory.transactionalProxy(
        ItemWriteService(
            memberRepository,
            MemberConsentService(memberRepository),
            items,
            batchRepository,
            jobRepository,
            ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20),
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            MemberAccountService(memberRepository),
            FixedClock(NOW),
        ),
    )

    private fun chatWriteService(chats: ChatRepository) = beanFactory.transactionalProxy(
        ChatWriteService(
            chats,
            messageRepository,
            itemService(savedItemRepository),
            MemberAccountService(memberRepository),
        ),
    )

    private fun withdraw(memberId: Long) {
        val member = memberRepository.findById(memberId)!!.withdraw(NOW)
        check(
            beanFactory.transactionalProxy(
                MemberWithdrawalService(MemberAccountService(memberRepository), refreshTokenRepository),
            ).withdraw(member),
        )
    }

    /** 저장물 셋(링크 둘 중 하나는 지움, 이미지 하나)과 업로드만 한 이미지, 대화 둘(하나는 지움)을 가진 회원. 남기는 표 말고는 모든 표에 행이 생긴다. */
    private fun memberWithData(providerUserId: String): Long {
        val memberId = memberRepository.signUpAgreed(providerUserId, NOW)
        refreshTokenRepository.save(
            RefreshToken.create(memberId, providerUserId.padEnd(64, '0'), UUID.randomUUID(), NOW),
        )

        val deletedItemId = saveItem(memberId, "a")
        savedItemRepository.delete(deletedItemId, NOW)
        val itemId = saveItem(memberId, "b")
        savedItemRepository.saveEmbedding(SavedItemEmbedding(itemId, memberId, floatArrayOf(1f), "model", 0, NOW))

        savedItemRepository.insert(SavedItem.createImage(memberId, saveImage(memberId), memo = null, now = NOW))
        saveImage(memberId)
        batchRepository.insert(ImportBatch(null, memberId, UUID.randomUUID(), ItemType.LINK, 1, 0, NOW))

        saveChat(memberId, deletedItemId).let { chatRepository.delete(it, NOW) }
        saveChat(memberId, itemId)
        return memberId
    }

    private fun saveItem(memberId: Long, hash: String): Long {
        val url = "https://example.com/$hash"
        val item = SavedItem.create(
            memberId = memberId,
            originalUrl = url,
            normalizedUrl = url,
            normalizedUrlHash = hash.repeat(64),
            platform = Platform.OTHER,
            collectLevel = CollectLevel.AUTO,
            memo = "메모",
            now = NOW,
        )
        val itemId = (savedItemRepository.insert(item) as SavedItemInsertResult.Inserted).id
        savedItemRepository.replaceKeywords(itemId, listOf("주제어"), NOW)
        checkNotNull(jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, NOW)))
        return itemId
    }

    private fun saveImage(memberId: Long): UUID {
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "c".repeat(64), NOW)
        savedItemRepository.insertImage(image)
        return image.id
    }

    private fun saveChat(memberId: Long, itemId: Long): Long {
        val chatId = chatRepository.save(Chat.create(memberId, NOW)).id!!
        messageRepository.save(ChatMessage.question(chatId, "질문", NOW))
        val answer = messageRepository.save(ChatMessage.answer(chatId, NOW))
        messageRepository.complete(
            answer.id!!,
            0,
            "답변",
            listOf(ChatMessageReference(answer.id!!, itemId, 0, true)),
            NOW,
        )
        return chatId
    }

    private fun allTables(): List<String> = jdbcTemplate.queryForList(
        """
        select schemaname || '.' || tablename from pg_tables
        where schemaname in ('public', 'analytics') and tablename <> 'flyway_schema_history'
        """.trimIndent(),
        String::class.java,
    ).filterNotNull()

    private fun saveLlmUsage(memberId: Long, purpose: String, jobId: Long?, answerId: Long?) {
        jdbcTemplate.update(
            """
            insert into llm_usage
                (member_id, purpose, model, input_tokens, output_tokens, processing_job_id, chat_message_id, created_at)
            values (?, ?, 'model', 1, 1, ?, ?, ?)
            """.trimIndent(),
            memberId,
            purpose,
            jobId,
            answerId,
            Timestamp.from(NOW),
        )
    }

    private fun maxId(sql: String, memberId: Long): Long =
        jdbcTemplate.queryForObject(sql, Long::class.java, memberId)!!

    /** [from] 은 표 이름이나 `표 where 조건`. */
    private fun countRows(from: String, vararg args: Any): Int =
        jdbcTemplate.queryForObject("select count(*) from $from", Int::class.java, *args)!!

    companion object {
        /** 처리 작업과 메시지에는 회원 번호가 없어 저장물 · 대화로 찾는다. */
        private const val JOB_OF_MEMBER = "saved_item_id in (select id from saved_item where member_id = ?)"
        private const val MESSAGE_OF_MEMBER = "chat_id in (select id from chat where member_id = ?)"

        /** 회원을 지워도 남기는 표와 이유. 회원 데이터를 담는 표를 여기에 더하려면 PRD COMMON-04 와 맞는지 먼저 확인한다. */
        private val KEPT_TABLES = mapOf(
            "public.llm_usage" to "토큰 사용량 통계. 질문 · 저장물 내용은 없다",
            "analytics.behavior_event" to "90일이 지나면 다른 예약 작업이 지운다",
            "analytics.withdrawal_reason" to "회원과 연결하지 않고 저장한다",
            "analytics.excluded_member" to "사람이 관리하는 집계 제외 목록",
        )
    }
}
