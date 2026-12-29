package com.depromeet.checkout.api.web.chat

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.chat.ChatAnswerReference
import com.depromeet.checkout.core.chat.ChatAskResult
import com.depromeet.checkout.core.chat.ChatDailyLimit
import com.depromeet.checkout.core.chat.ChatError
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageDetail
import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatMessageView
import com.depromeet.checkout.core.chat.ChatSavedItemState
import com.depromeet.checkout.core.chat.ChatScreen
import com.depromeet.checkout.core.chat.ChatService
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.member.AuthError
import org.hamcrest.Matchers.hasEntry
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@WebMvcTest(controllers = [ChatController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class ChatControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var chatService: ChatService

    @Test
    fun `채팅 화면을 불러오면 메시지와 관련 저장물과 하루 한도를 준다`() {
        given(chatService.current(42, null, 50)).willReturn(
            ChatScreen(
                7,
                ChatSavedItemState(hasSavedItems = true, hasProcessingItems = true),
                LIMIT,
                listOf(answerView()),
                hasMore = false,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/chats/current")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.chatId").value(7))
            .andExpect(jsonPath("$.data.hasSavedItems").value(true))
            .andExpect(jsonPath("$.data.hasProcessingItems").value(true))
            .andExpect(jsonPath("$.data.hasMore").value(false))
            .andExpect(jsonPath("$.data.dailyLimit.used").value(5))
            .andExpect(jsonPath("$.data.dailyLimit.limit").value(30))
            .andExpect(jsonPath("$.data.dailyLimit.resetAt").value("2026-12-12T15:00:00Z"))
            .andExpect(jsonPath("$.data.messages[0].id").value(102))
            .andExpect(jsonPath("$.data.messages[0].role").value("ASSISTANT"))
            .andExpect(jsonPath("$.data.messages[0].status").value("DONE"))
            .andExpect(jsonPath("$.data.messages[0]", hasEntry<String, Any?>("failCode", null)))
            .andExpect(jsonPath("$.data.messages[0].retryable").value(false))
            .andExpect(jsonPath("$.data.messages[0].createdAt").value("2026-12-12T03:00:10Z"))
            .andExpect(jsonPath("$.data.messages[0].references[0].savedItemId").value(55))
            .andExpect(jsonPath("$.data.messages[0].references[0].title").value("노션 회의록 템플릿"))
            .andExpect(jsonPath("$.data.messages[0].references[0].savedAt").value("2026-11-20T01:00:00Z"))
            .andExpect(jsonPath("$.data.messages[0].references[0].originalUrl").value("https://notion.so/a"))
            .andExpect(jsonPath("$.data.messages[0].references[0].cited").value(true))
            .andExpect(jsonPath("$.data.messages[0].references[0].memoOnly").value(false))
            .andExpect(jsonPath("$.data.messages[0].references[0].deleted").value(false))
    }

    @Test
    fun `대화가 없어도 chatId 를 null 로 200 응답한다`() {
        given(chatService.current(42, 100, 20)).willReturn(
            ChatScreen(
                null,
                ChatSavedItemState(hasSavedItems = false, hasProcessingItems = false),
                LIMIT,
                emptyList(),
                hasMore = false,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/chats/current").param("before", "100").param("limit", "20")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data", hasEntry<String, Any?>("chatId", null)))
            .andExpect(jsonPath("$.data.messages").isEmpty)
    }

    @Test
    fun `질문을 보내면 201 로 질문과 만드는 중인 답변을 준다`() {
        given(chatService.ask(42, "회의록 어디 있지?")).willReturn(
            ChatAskResult(
                7,
                ChatMessageView(
                    message(101, ChatMessageRole.USER, ChatMessageStatus.DONE, "회의록 어디 있지?"),
                    false,
                    emptyList(),
                ),
                ChatMessageView(
                    message(102, ChatMessageRole.ASSISTANT, ChatMessageStatus.GENERATING, ""),
                    false,
                    emptyList(),
                ),
                hasProcessingItems = false,
                dailyLimit = LIMIT,
            ),
        )

        mockMvc.perform(authorized(post("/api/v1/chats/current/messages")).json("""{"content":"회의록 어디 있지?"}"""))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.chatId").value(7))
            .andExpect(jsonPath("$.data.question.content").value("회의록 어디 있지?"))
            .andExpect(jsonPath("$.data.answer.status").value("GENERATING"))
            .andExpect(jsonPath("$.data.answer.content").value(""))
            .andExpect(jsonPath("$.data.answer.references").isEmpty)
            .andExpect(jsonPath("$.data.hasProcessingItems").value(false))
    }

    @Test
    fun `질문 본문이 없으면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/chats/current/messages")).json("{}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(chatService)
    }

    @Test
    fun `약관 동의가 남은 회원이 질문하면 403 AUTH_TERMS_AGREEMENT_REQUIRED 다`() {
        willThrow(AppException(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, "test")).given(chatService).ask(42, "질문")

        mockMvc.perform(authorized(post("/api/v1/chats/current/messages")).json("""{"content":"질문"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("AUTH_TERMS_AGREEMENT_REQUIRED"))
    }

    @Test
    fun `만드는 중인 답변이 있으면 409 CHAT_ANSWER_IN_PROGRESS 다`() {
        willThrow(AppException(ChatError.CHAT_ANSWER_IN_PROGRESS, "test")).given(chatService).ask(42, "질문")

        mockMvc.perform(authorized(post("/api/v1/chats/current/messages")).json("""{"content":"질문"}"""))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("CHAT_ANSWER_IN_PROGRESS"))
    }

    @Test
    fun `답변 하나를 다시 불러온다`() {
        given(
            chatService.findMessage(42, 102),
        ).willReturn(ChatMessageDetail(answerView(), hasProcessingItems = false, dailyLimit = LIMIT))

        mockMvc.perform(authorized(get("/api/v1/chats/current/messages/102")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.message.id").value(102))
            .andExpect(jsonPath("$.data.message.references[0].savedItemId").value(55))
            .andExpect(jsonPath("$.data.dailyLimit.used").value(5))
    }

    @Test
    fun `내 지금 대화의 메시지가 아니면 404 CHAT_MESSAGE_NOT_FOUND 다`() {
        willThrow(AppException(ChatError.CHAT_MESSAGE_NOT_FOUND, "test")).given(chatService).findMessage(42, 999)

        mockMvc.perform(authorized(get("/api/v1/chats/current/messages/999")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("CHAT_MESSAGE_NOT_FOUND"))
    }

    @Test
    fun `값이 없는 칸은 빠지지 않고 null 로 온다`() {
        val deleted =
            ChatAnswerReference(
                31,
                ItemType.LINK,
                null,
                Instant.parse("2026-11-20T02:00:00Z"),
                null,
                false,
                false,
                true,
            )
        given(chatService.findMessage(42, 102)).willReturn(
            ChatMessageDetail(
                answerView().copy(references = listOf(deleted)),
                hasProcessingItems = false,
                dailyLimit = LIMIT,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/chats/current/messages/102")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.message", hasEntry<String, Any?>("failCode", null)))
            .andExpect(jsonPath("$.data.message.references[0]", hasEntry<String, Any?>("title", null)))
            .andExpect(jsonPath("$.data.message.references[0]", hasEntry<String, Any?>("originalUrl", null)))
            .andExpect(jsonPath("$.data.message.references[0].deleted").value(true))
            .andExpect(jsonPath("$.data.message.references[0].savedAt").value("2026-11-20T02:00:00Z"))
    }

    @Test
    fun `다시 물으면 200 으로 바뀐 답변을 준다`() {
        val failed =
            message(102, ChatMessageRole.ASSISTANT, ChatMessageStatus.FAILED, "", ChatMessageFailCode.LIMIT_EXCEEDED)
        given(chatService.retry(42, 102)).willReturn(
            ChatMessageDetail(
                ChatMessageView(failed, false, emptyList()),
                hasProcessingItems = false,
                dailyLimit = LIMIT,
            ),
        )

        mockMvc.perform(authorized(post("/api/v1/chats/current/messages/102/retry")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.message.status").value("FAILED"))
            .andExpect(jsonPath("$.data.message.failCode").value("LIMIT_EXCEEDED"))
    }

    @Test
    fun `다시 물을 수 없는 답변이면 409 CHAT_RETRY_NOT_ALLOWED 다`() {
        willThrow(AppException(ChatError.CHAT_RETRY_NOT_ALLOWED, "test")).given(chatService).retry(42, 102)

        mockMvc.perform(authorized(post("/api/v1/chats/current/messages/102/retry")))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("CHAT_RETRY_NOT_ALLOWED"))
    }

    @Test
    fun `새 대화를 시작하면 204 다`() {
        mockMvc.perform(authorized(post("/api/v1/chats")))
            .andExpect(status().isNoContent)

        verify(chatService).startNew(42)
    }

    @Test
    fun `토큰 없이 부르면 401 이다`() {
        mockMvc.perform(get("/api/v1/chats/current"))
            .andExpect(status().isUnauthorized)

        verifyNoInteractions(chatService)
    }

    private fun authorized(request: MockHttpServletRequestBuilder) =
        request.header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}")

    private fun MockHttpServletRequestBuilder.json(body: String) = contentType(MediaType.APPLICATION_JSON).content(body)

    private fun answerView() = ChatMessageView(
        message(102, ChatMessageRole.ASSISTANT, ChatMessageStatus.DONE, "노션 회의록 템플릿을 저장해 두셨어요."),
        retryable = false,
        references = listOf(
            ChatAnswerReference(
                55,
                ItemType.LINK,
                "노션 회의록 템플릿",
                Instant.parse("2026-11-20T01:00:00Z"),
                "https://notion.so/a",
                true,
                false,
                false,
            ),
        ),
    )

    private fun message(
        id: Long,
        role: ChatMessageRole,
        status: ChatMessageStatus,
        content: String,
        failCode: ChatMessageFailCode? = null,
    ) = ChatMessage(id, 7, role, content, status, failCode, 0, CREATED_AT, CREATED_AT)

    companion object {
        private val CREATED_AT = Instant.parse("2026-12-12T03:00:10Z")
        private val LIMIT = ChatDailyLimit(5, 30, Instant.parse("2026-12-12T15:00:00Z"))
    }
}
