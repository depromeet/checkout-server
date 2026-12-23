package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface ChatJpaRepository : JpaRepository<ChatJpaEntity, Long> {
    fun findByMemberIdAndDeletedAtIsNull(memberId: Long): ChatJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ChatJpaEntity c where c.memberId = :memberId and c.deletedAt is null")
    fun lockActive(@Param("memberId") memberId: Long): ChatJpaEntity?

    /** 살아 있는 대화가 있으면 아무것도 하지 않는다. 다른 트랜잭션이 만드는 중이면 그 커밋을 기다린다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
            insert into chat (member_id, created_at) values (:memberId, :now)
            on conflict (member_id) where deleted_at is null do nothing
        """,
        nativeQuery = true,
    )
    fun insertActiveIfAbsent(@Param("memberId") memberId: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ChatJpaEntity c set c.deletedAt = :now where c.id = :id and c.deletedAt is null")
    fun markDeleted(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Query("select count(s) > 0 from SavedItemJpaEntity s where s.memberId = :memberId and s.deletedAt is null")
    fun existsSavedItem(@Param("memberId") memberId: Long): Boolean

    @Query(
        """
        select count(s) > 0 from SavedItemJpaEntity s
        where s.memberId = :memberId and s.deletedAt is null and s.processStatus in :statuses
        """,
    )
    fun existsSavedItemIn(
        @Param("memberId") memberId: Long,
        @Param("statuses") statuses: Collection<ProcessStatus>,
    ): Boolean
}

interface ChatMessageJpaRepository : JpaRepository<ChatMessageJpaEntity, Long> {
    fun findByChatIdOrderById(chatId: Long): List<ChatMessageJpaEntity>

    fun findByChatIdOrderByIdDesc(chatId: Long, limit: Limit): List<ChatMessageJpaEntity>

    fun findByChatIdAndIdLessThanOrderByIdDesc(chatId: Long, id: Long, limit: Limit): List<ChatMessageJpaEntity>

    fun findFirstByChatIdOrderByIdDesc(chatId: Long): ChatMessageJpaEntity?

    fun existsByChatIdAndStatus(chatId: Long, status: ChatMessageStatus): Boolean

    @Query(
        """
        select count(m) from ChatMessageJpaEntity m join ChatJpaEntity c on c.id = m.chatId
        where c.memberId in :memberIds and m.role = :role and m.status in :statuses and m.createdAt >= :since
        """,
    )
    fun countAnswers(
        @Param("memberIds") memberIds: Collection<Long>,
        @Param("role") role: ChatMessageRole,
        @Param("statuses") statuses: Collection<ChatMessageStatus>,
        @Param("since") since: Instant,
    ): Long

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ChatMessageJpaEntity m set m.status = :status, m.content = :content, m.failCode = :failCode, m.updatedAt = :now
        where m.id = :id and m.attempt = :attempt and m.status = :generating
        """,
    )
    fun finishGenerating(
        @Param("id") id: Long,
        @Param("attempt") attempt: Int,
        @Param("status") status: ChatMessageStatus,
        @Param("content") content: String,
        @Param("failCode") failCode: ChatMessageFailCode?,
        @Param("now") now: Instant,
        @Param("generating") generating: ChatMessageStatus = ChatMessageStatus.GENERATING,
    ): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ChatMessageJpaEntity m set
            m.status = :generating, m.content = '', m.failCode = null, m.attempt = :attempt, m.updatedAt = :now
        where m.id = :id and m.attempt = :attempt - 1 and m.status = :failed and m.failCode = :error
        """,
    )
    fun retry(
        @Param("id") id: Long,
        @Param("attempt") attempt: Int,
        @Param("now") now: Instant,
        @Param("generating") generating: ChatMessageStatus = ChatMessageStatus.GENERATING,
        @Param("failed") failed: ChatMessageStatus = ChatMessageStatus.FAILED,
        @Param("error") error: ChatMessageFailCode = ChatMessageFailCode.ERROR,
    ): Int

    /** 시각은 DB 시각(`now()`)이다. 서버마다 시계가 달라도 판정이 같다. [staleSeconds] 는 `ChatAnswerService.STALE_AFTER` 다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
            update chat_message set status = 'FAILED', fail_code = 'ERROR', updated_at = now()
            where status = 'GENERATING' and updated_at < now() - make_interval(secs => :staleSeconds)
        """,
        nativeQuery = true,
    )
    fun failStale(@Param("staleSeconds") staleSeconds: Long): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
            update chat_message set status = 'FAILED', fail_code = 'ERROR', updated_at = now()
            where chat_id = :chatId and status = 'GENERATING' and updated_at < now() - make_interval(secs => :staleSeconds)
        """,
        nativeQuery = true,
    )
    fun failStaleInChat(@Param("chatId") chatId: Long, @Param("staleSeconds") staleSeconds: Long): Int
}

interface ChatMessageReferenceJpaRepository : JpaRepository<ChatMessageReferenceJpaEntity, ChatMessageReferenceId> {
    fun findByChatMessageIdOrderBySortOrder(chatMessageId: Long): List<ChatMessageReferenceJpaEntity>

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ChatMessageReferenceJpaEntity r where r.chatMessageId = :chatMessageId")
    fun deleteByChatMessage(@Param("chatMessageId") chatMessageId: Long): Int

    @Query(
        """
        select new com.depromeet.checkout.infra.storage.postgresql.chat.ChatAnswerReferenceRow(
            r.chatMessageId, r.savedItemId, r.cited, s.createdAt, s.title, s.memo, s.originalUrl,
            s.platform, s.collectLevel, s.videoStartSeconds, s.deletedAt
        )
        from ChatMessageReferenceJpaEntity r join SavedItemJpaEntity s on s.id = r.savedItemId
        where r.chatMessageId in :chatMessageIds
        order by r.chatMessageId, r.sortOrder
        """,
    )
    fun findAnswerReferences(@Param("chatMessageIds") chatMessageIds: Collection<Long>): List<ChatAnswerReferenceRow>
}

/** 관련 저장물과 지금 저장물 값을 조인한 한 줄. */
data class ChatAnswerReferenceRow(
    val chatMessageId: Long,
    val savedItemId: Long,
    val cited: Boolean,
    val savedAt: Instant,
    val title: String?,
    val memo: String?,
    val originalUrl: String,
    val platform: Platform,
    val collectLevel: CollectLevel,
    val videoStartSeconds: Int?,
    val deletedAt: Instant?,
)
