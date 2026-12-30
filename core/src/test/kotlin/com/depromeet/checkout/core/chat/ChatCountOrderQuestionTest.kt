package com.depromeet.checkout.core.chat

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ChatCountOrderQuestionTest {
    @Test
    fun `담은 개수를 묻는 질문을 알아본다`() = assertAsks(
        "내가 담아둔 게 모두 몇 개야?",
        "담아둔거 몇갠지 세줘",
        "이번 주에 몇 개 담았어?",
        "업무·학습에 몇 개 있어?",
        "쿠폰 몇 개 남았어?",
        "저장 개수 알려줘",
        "나 얼마나 많이 저장했어?",
        "전부 합치면 몇이나 돼?",
    )

    @Test
    fun `어느 카테고리가 많은지 묻는 질문을 알아본다`() = assertAsks(
        "제일 많이 담은 카테고리가 뭐야?",
        "카테고리 중에 뭐가 제일 많아?",
        "맛집이 많아 레시피가 많아?",
    )

    @Test
    fun `담은 순서를 묻는 질문을 알아본다`() = assertAsks(
        "최신순으로 보여줘",
        "오래된 순서대로 정리해줘",
        "가장 최근에 담은 것 3개 알려줘",
        "최근 거 5개만 뽑아줘",
        "마지막으로 담은 글이 뭐였지?",
        "두 번째로 최근에 담은 거",
        "방금 담은 거 뭐였지",
    )

    @Test
    fun `개수나 순서 낱말이 글의 내용이면 아니다`() = assertDoesNotAsk(
        "이 레시피 재료 몇 개야?",
        "그 글에서 추천한 앱이 몇 개야?",
        "노션 템플릿 3개 비교한 글 있어?",
        "요리 순서 알려주는 레시피 있어?",
        "처음 창업하는 사람한테 좋은 글 있어?",
        "SQL 정렬이랑 개수 세는 함수 설명한 글 어딨어",
    )

    @Test
    fun `최근 · 처음에 담은 것 가운데 찾을 내용이 있으면 아니다`() = assertDoesNotAsk(
        "최근 담은 카페 중에 조용한 데",
        "많이 저장해둔 운동 루틴 중에 하체",
        "방금 담은 파스타 레시피 재료 알려줘",
        "이번 주에 담은 것 중에 개발 글 있어?",
    )

    private fun assertAsks(vararg questions: String) =
        assertEquals(emptyList(), questions.filterNot(::asksCountOrOrder))

    private fun assertDoesNotAsk(vararg questions: String) =
        assertEquals(emptyList(), questions.filter(::asksCountOrOrder))
}
