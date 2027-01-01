package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import com.depromeet.checkout.core.item.ItemSearchService
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * 답변 만들기와 멈춘 답변 끝내기. [ChatAnswerRunner] 와 예약 작업이 부른다. [ChatService] 와 따로 둔 것은
 * [ChatService] 가 실행기를 부르고 실행기가 이 서비스를 불러, 한 클래스에 두면 서로를 의존하기 때문이다.
 *
 * 답변기 호출은 트랜잭션 밖에서 하고, 결과는 시도 번호가 맞을 때만 저장한다(저장소의 조건부 UPDATE).
 *
 * 답변 만들기: 질문 벡터로 내 저장물을 찾고([ItemSearchService.searchRelated]), 기준값을 넘는 것이 없으면 LLM 을 부르지 않고
 * 관련 저장물 없음으로 답한다. 있으면 찾은 저장물만 답변기에 주고, 관련 저장물은 최대 [ChatAnswer.MAX_SOURCES] 개다.
 * 외부 AI 로 보낼 수 없는 회원([MemberConsentService.requireAiTransferAllowed])이면 질문 벡터 · 답변기를 부르지 않고 ERROR 로 끝낸다.
 * 담은 정보의 개수 · 순서를 묻는 질문([asksCountOrOrder])도 둘 다 부르지 않고 정해진 문구로 답한다. 동의 확인은 그보다 먼저 한다.
 *
 * 답변이 완료(DONE)로 저장되면 `chat_question_sent` 를 남긴다(docs/metrics.md). 관련 저장물 없음 답변도 남기고, 실패한 답변과
 * 차례가 지나 버린 결과는 남기지 않는다. 남기지 못해도 답변은 완료다.
 */
@Service
class ChatAnswerService(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    private val itemSearchService: ItemSearchService,
    private val answerer: ChatAnswerer,
    private val consentService: MemberConsentService,
    private val behaviorEventService: BehaviorEventService,
    private val clock: Clock,
) {
    /**
     * 시도 번호가 지났으면 아무것도 하지 않는다. 질문 벡터를 받은 뒤 답변기를 부르기 전에 차례를 한 번 더 확인해,
     * 그 사이 [STALE_AFTER] 가 지났으면 실패로 끝내고 답변기를 부르지 않는다. 저장할 때 차례가 지났으면(30초 실패, 다시 묻기) 결과를 버린다.
     * 결과 저장(`complete`)이 예외를 내도 답변기 실패와 같이 바로 실패로 기록한다.
     *
     * 실패는 WARN 한 줄(원인 종류와 [AppException.detail])로 남긴다. [AppException] 이 아닌 예외(결과 저장 · 30초 판정 · 다시 읽기의
     * DB 예외 포함)는 우리가 고칠 결함일 수 있어 메시지를 뺀 스택을 붙인 ERROR 한 줄을 더 남긴다(`.claude/rules/logging.md` 채팅 답변).
     */
    fun generate(messageId: Long, attempt: Int) {
        val message = messageRepository.findById(messageId)
        if (message == null || message.status != ChatMessageStatus.GENERATING || message.attempt != attempt) return
        val memberId = checkNotNull(chatRepository.findById(message.chatId)) {
            "답변의 대화가 없다: chatMessageId=$messageId"
        }.memberId
        val question = messageRepository.findPage(message.chatId, messageId, 1).single()

        val completed = try {
            val answer = answer(memberId, message, question.content) ?: return
            if (!messageRepository.complete(
                    messageId,
                    attempt,
                    answer.content,
                    answer.toReferences(messageId),
                    clock.instant(),
                )
            ) {
                log.info("차례가 지난 답변이라 결과를 버린다: chatMessageId={}, attempt={}", messageId, attempt)
                return
            }
            answer
        } catch (e: Exception) {
            val failCode = if ((e as? AppException)?.errorCode == LlmError.LLM_LIMIT_EXCEEDED) {
                ChatMessageFailCode.LIMIT_EXCEEDED
            } else {
                ChatMessageFailCode.ERROR
            }
            logFailure(messageId, attempt, failCode, e)
            messageRepository.fail(messageId, attempt, failCode, clock.instant())
            return
        }
        // 완료로 저장(커밋)된 뒤에 남긴다. 답변 하나는 완료가 한 번뿐이라 다시 묻기로 완료돼도 질문 하나에 한 번이다.
        behaviorEventService.record(
            BehaviorEventName.CHAT_QUESTION_SENT,
            memberId,
            buildMap {
                put(RESULT_COUNT, completed.sources.size)
                completed.unsupported?.let { put(UNSUPPORTED, it.name) }
            },
        )
    }

    /** 예외 메시지에 질문이 들어 있을 수 있어 원인은 종류와 [AppException.detail] 만 남기고, 스택은 메시지를 뺀 사본으로 남긴다. */
    private fun logFailure(messageId: Long, attempt: Int, failCode: ChatMessageFailCode, e: Exception) {
        val detail = (e as? AppException)?.detail
        if (detail == null) {
            log.warn(
                "답변을 만들지 못했다: chatMessageId={}, attempt={}, code={}, cause={}",
                messageId,
                attempt,
                failCode,
                causeName(e),
            )
        } else {
            log.warn(
                "답변을 만들지 못했다: chatMessageId={}, attempt={}, code={}, cause={}, detail={}",
                messageId,
                attempt,
                failCode,
                causeName(e),
                detail,
            )
        }
        if (e !is AppException) {
            log.error(
                "답변을 만들다 예상하지 못한 예외가 났다: chatMessageId={}, attempt={}, code={}",
                messageId,
                attempt,
                failCode,
                e.withoutForeignMessages(),
            )
        }
    }

    /** 차례가 지나 답변기를 부르지 않았으면 null 이다. */
    private fun answer(memberId: Long, message: ChatMessage, question: String): ChatAnswer? {
        val messageId = message.id!!
        consentService.requireAiTransferAllowed(memberId)
        if (asksCountOrOrder(question)) return ChatAnswer.countOrderUnsupported()
        val hits = itemSearchService.searchRelated(memberId, question, messageId, ChatAnswer.MAX_SOURCES)
        if (hits.isEmpty()) return ChatAnswer.notFound()
        if (!stillGenerating(message)) {
            log.info("차례가 지난 답변이라 답변기를 부르지 않는다: chatMessageId={}, attempt={}", messageId, message.attempt)
            return null
        }
        val draft = answerer.answer(ChatAnswerRequest(memberId, messageId, question, hits.map { ChatCandidate.of(it) }))
        return ChatAnswer.compose(hits.map { it.item.id!! }, draft)
    }

    /** [STALE_AFTER] 가 지났으면 먼저 실패로 끝내고(DB 시각 기준), 아직 만드는 중이고 시도 번호가 같은지 본다. */
    private fun stillGenerating(message: ChatMessage): Boolean {
        messageRepository.failStale(message.chatId).also { logStale(log, message.chatId, it) }
        val current = messageRepository.findById(message.id!!)
        return current != null && current.status == ChatMessageStatus.GENERATING && current.attempt == message.attempt
    }

    /**
     * 실행기가 답변을 시작하지 못하고 멈출 때(종료 중 실행 칸 대기) 부른다. 30초를 기다리지 않고 ERROR 로 끝낸다.
     * [cause] 는 실행기가 멈춘 원인이다. 종류만 남긴다.
     */
    fun abandon(messageId: Long, attempt: Int, cause: Exception) {
        if (messageRepository.fail(messageId, attempt, ChatMessageFailCode.ERROR, clock.instant())) {
            log.warn(
                "실행하지 못한 답변을 실패로 끝냈다: chatMessageId={}, attempt={}, code={}, cause={}",
                messageId,
                attempt,
                ChatMessageFailCode.ERROR,
                causeName(cause),
            )
        }
    }

    /** [STALE_AFTER] 넘게 만드는 중인 답변을 ERROR 로 끝낸다. 끝낸 수를 돌려준다. */
    fun failStale(): Int = messageRepository.failStale().also {
        if (it > 0) log.info("멈춘 답변을 실패로 끝냈다: count={}", it)
    }

    companion object {
        /**
         * 만드는 중(GENERATING)인 답변을 실패로 보는 시간. 상태가 마지막으로 바뀐 시각(`updated_at`)부터 잰다.
         * 저장소 구현(DB 시각 기준)과 가짜 구현이 이 값을 쓴다. 질문 벡터 · 답변 LLM · 대체 LLM 호출 시간의 합은 이보다 짧게 둔다
         * (application.yml 의 `gemini.query-embedding-timeout`, `llm.chat-timeout`).
         */
        val STALE_AFTER: Duration = Duration.ofSeconds(30)

        /** `chat_question_sent` 의 속성: 답변에 보여 준 관련 저장물 수(0 ~ [ChatAnswer.MAX_SOURCES]). */
        private const val RESULT_COUNT = "resultCount"

        /** `chat_question_sent` 의 속성: 찾지 않고 정해진 문구로 답한 질문의 종류([ChatUnsupportedQuestion]). 찾아서 답했으면 없다. */
        private const val UNSUPPORTED = "unsupported"
        private val log = LoggerFactory.getLogger(ChatAnswerService::class.java)

        /**
         * 대화 하나의 `failStale(chatId)` 결과를 남긴다. 1건 이상일 때만 INFO 다. 부르는 클래스의 로거로 남기고 문구는 여기 하나로 둔다.
         * 트랜잭션 안([ChatWriteService])에서 부르면 뒤의 예외로 롤백돼도 줄은 남는다.
         */
        internal fun logStale(log: Logger, chatId: Long, count: Int) {
            if (count > 0) log.info("멈춘 답변을 실패로 끝냈다: chatId={}, count={}", chatId, count)
        }
    }
}
