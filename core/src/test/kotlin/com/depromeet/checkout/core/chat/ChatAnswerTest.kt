package com.depromeet.checkout.core.chat

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChatAnswerTest {
    @Test
    fun `관련 저장물은 답변에 쓴 것을 먼저 두고 같은 쪽은 받은 순서를 지킨다`() {
        val answer = ChatAnswer(
            "답변",
            listOf(
                ChatAnswerSource(1, cited = false),
                ChatAnswerSource(2, cited = true),
                ChatAnswerSource(3, cited = true),
            ),
        )

        assertEquals(
            listOf(
                ChatMessageReference(9, 2, 0, cited = true),
                ChatMessageReference(9, 3, 1, cited = true),
                ChatMessageReference(9, 1, 2, cited = false),
            ),
            answer.toReferences(9),
        )
    }

    @Test
    fun `같은 저장물을 두 번 줄 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            ChatAnswer("답변", listOf(ChatAnswerSource(1, cited = true), ChatAnswerSource(1, cited = false)))
        }
    }

    @Test
    fun `답변에 쓴 저장물을 먼저 두고 나머지 후보를 관련도순으로 붙인다`() {
        val answer = ChatAnswer.compose(listOf(1, 2, 3), ChatAnswerDraft("답변", listOf(3)))

        assertEquals(
            listOf(
                ChatAnswerSource(3, cited = true),
                ChatAnswerSource(1, cited = false),
                ChatAnswerSource(2, cited = false),
            ),
            answer.sources,
        )
    }

    @Test
    fun `후보에 없는 번호는 버린다`() {
        val answer = ChatAnswer.compose(listOf(1, 2), ChatAnswerDraft("답변", listOf(99, 2)))

        assertEquals(listOf(ChatAnswerSource(2, cited = true), ChatAnswerSource(1, cited = false)), answer.sources)
    }

    @Test
    fun `답변에 쓴 저장물이 하나도 없으면 관련 저장물 없음이다`() {
        val answer = ChatAnswer.compose(listOf(1, 2), ChatAnswerDraft("답변", listOf(99)))

        assertEquals(ChatAnswer.notFound(), answer)
    }

    @Test
    fun `관련 저장물 없음 문구는 PRD 에서 정한 문구다`() {
        assertEquals("모아둔 정보에서는 찾지 못했어요. 다른 질문으로 다시 찾아볼까요?", ChatAnswer.notFound().content)
    }

    @Test
    fun `개수 · 순서 질문의 문구는 디자인에서 정한 문구다`() {
        assertEquals(
            "개수를 세거나 순서대로 골라 드리는 건 아직 어려워요. 찾고 싶은 내용을 알려 주시면 찾아볼게요.",
            ChatAnswer.countOrderUnsupported().content,
        )
    }

    @Test
    fun `답변기가 쓴 저장물을 비워 주면 정해진 문구로 답하고 관련 저장물은 없다`() {
        val answer = ChatAnswer.compose(listOf(1, 2), ChatAnswerDraft("찾지 못했어요.", emptyList()))

        assertEquals("모아둔 정보에서는 찾지 못했어요. 다른 질문으로 다시 찾아볼까요?", answer.content)
        assertEquals(emptyList(), answer.sources)
    }

    @Test
    fun `관련 저장물은 5개를 넘지 않는다`() {
        val answer = ChatAnswer.compose((1L..8L).toList(), ChatAnswerDraft("답변", listOf(8, 7, 6, 5, 4, 3)))

        assertEquals(listOf(8L, 7, 6, 5, 4), answer.sources.map { it.savedItemId })
    }
}
