package com.depromeet.checkout.api.web.chat

import com.depromeet.checkout.core.chat.ChatAnswerReference
import com.depromeet.checkout.core.chat.ChatAskResult
import com.depromeet.checkout.core.chat.ChatDailyLimit
import com.depromeet.checkout.core.chat.ChatMessageDetail
import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatMessageView
import com.depromeet.checkout.core.chat.ChatScreen
import com.depromeet.checkout.core.item.ItemType
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

data class ChatQuestionRequest(
    @Schema(description = "질문. 앞뒤 공백을 뺀 1~500자")
    val content: String,
)

data class ChatScreenResponse(
    @Schema(description = "지금 대화. 아직 질문한 적이 없으면 null")
    val chatId: Long?,
    @Schema(description = "거짓이면 0개 화면을 보여 주고 전송 버튼을 끈다. 정리 전 · 정리 중인 저장물도 센다")
    val hasSavedItems: Boolean,
    @Schema(description = "참이면 정리 전 · 정리 중인 저장물이 있다")
    val hasProcessingItems: Boolean,
    val dailyLimit: ChatDailyLimitResponse,
    @Schema(description = "오래된 것부터")
    val messages: List<ChatMessageResponse>,
    @Schema(description = "더 앞의 메시지가 있는지")
    val hasMore: Boolean,
) {
    companion object {
        fun from(screen: ChatScreen) = ChatScreenResponse(
            chatId = screen.chatId,
            hasSavedItems = screen.savedItems.hasSavedItems,
            hasProcessingItems = screen.savedItems.hasProcessingItems,
            dailyLimit = ChatDailyLimitResponse.from(screen.dailyLimit),
            messages = screen.messages.map { ChatMessageResponse.from(it) },
            hasMore = screen.hasMore,
        )
    }
}

data class ChatAskResponse(
    val chatId: Long,
    val question: ChatMessageResponse,
    val answer: ChatMessageResponse,
    val hasProcessingItems: Boolean,
    val dailyLimit: ChatDailyLimitResponse,
) {
    companion object {
        fun from(result: ChatAskResult) = ChatAskResponse(
            chatId = result.chatId,
            question = ChatMessageResponse.from(result.question),
            answer = ChatMessageResponse.from(result.answer),
            hasProcessingItems = result.hasProcessingItems,
            dailyLimit = ChatDailyLimitResponse.from(result.dailyLimit),
        )
    }
}

data class ChatMessageDetailResponse(
    val message: ChatMessageResponse,
    val hasProcessingItems: Boolean,
    val dailyLimit: ChatDailyLimitResponse,
) {
    companion object {
        fun from(detail: ChatMessageDetail) = ChatMessageDetailResponse(
            message = ChatMessageResponse.from(detail.message),
            hasProcessingItems = detail.hasProcessingItems,
            dailyLimit = ChatDailyLimitResponse.from(detail.dailyLimit),
        )
    }
}

data class ChatMessageResponse(
    val id: Long,
    val role: ChatMessageRole,
    val status: ChatMessageStatus,
    @Schema(description = "말풍선의 글. 만드는 중이거나 실패하면 빈 문자열")
    val content: String,
    @Schema(description = "FAILED 일 때만 있다")
    val failCode: ChatMessageFailCode?,
    @Schema(description = "참이면 다시 묻기를 보여 준다. 대화의 마지막 메시지가 ERROR 실패일 때만 참")
    val retryable: Boolean,
    val createdAt: Instant,
    @Schema(description = "답변의 관련 저장물. 화면에 보일 순서대로. 질문과 실패한 답변은 빈 배열")
    val references: List<ChatReferenceResponse>,
) {
    companion object {
        fun from(view: ChatMessageView) = ChatMessageResponse(
            id = view.message.id!!,
            role = view.message.role,
            status = view.message.status,
            content = view.message.content,
            failCode = view.message.failCode,
            retryable = view.retryable,
            createdAt = view.message.createdAt,
            references = view.references.map { ChatReferenceResponse.from(it) },
        )
    }
}

data class ChatReferenceResponse(
    val savedItemId: Long,
    @Schema(description = "LINK 링크, IMAGE 이미지. 지운 저장물도 준다")
    val itemType: ItemType,
    @Schema(description = "지금 저장물의 제목. 메모만 있는 저장물은 메모. 지운 저장물은 null")
    val title: String?,
    val savedAt: Instant,
    @Schema(description = "바로 열 수 있는 원문 주소. 이미지면 기한이 있는 이미지 주소다. 지운 저장물은 null")
    val originalUrl: String?,
    @Schema(description = "참이면 답변에 쓴 저장물, 거짓이면 찾았지만 답변에 쓰지 않은 저장물(화면에 보여 주지 않는다)")
    val cited: Boolean,
    @Schema(description = "참이면 메모 뱃지")
    val memoOnly: Boolean,
    @Schema(description = "참이면 지운 저장물")
    val deleted: Boolean,
) {
    companion object {
        fun from(reference: ChatAnswerReference) = ChatReferenceResponse(
            savedItemId = reference.savedItemId,
            itemType = reference.itemType,
            title = reference.title,
            savedAt = reference.savedAt,
            originalUrl = reference.originalUrl,
            cited = reference.cited,
            memoOnly = reference.memoOnly,
            deleted = reference.deleted,
        )
    }
}

data class ChatDailyLimitResponse(
    @Schema(description = "오늘 쓴 질문 수")
    val used: Int,
    val limit: Int,
    @Schema(description = "다시 채워지는 시각. 한국 시간 자정")
    val resetAt: Instant,
) {
    companion object {
        fun from(limit: ChatDailyLimit) = ChatDailyLimitResponse(limit.used, limit.limit, limit.resetAt)
    }
}
