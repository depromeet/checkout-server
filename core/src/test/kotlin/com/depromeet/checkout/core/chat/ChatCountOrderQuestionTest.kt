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
        "최신 글부터 읽는 뉴스레터 추천 글",
        "단백질은 뭐가 제일 많아?",
        "사진 폴더 정리 앱 중에 가장 많이 쓰는 거",
    )

    @Test
    fun `담은 것이 아니라 글 속의 재료 · 돈 · 횟수를 세는 질문이면 아니다`() = assertDoesNotAsk(
        "이 레시피 재료 총 몇 개야?",
        "이 레시피에 계란 몇 개 넣었어?",
        "레시피 계란 개수 알려줘",
        "하루 알약 개수는 몇 개가 적당해?",
        "설탕 얼마나 넣었지?",
        "전세 자금 얼마나 모아야 하는지 알려주는 글",
        "마늘 가장 많이 넣은 게 어떤 레시피야?",
        "그 글에서 소개한 자료 몇 개야?",
    )

    @Test
    fun `몇 개 골라 달라는 질문이면 아니다`() = assertDoesNotAsk(
        "맛집 몇 개 알려줘",
        "담아둔 맛집 몇 개 알려줘",
        "디자인 아이디어 몇 가지 말해줘",
        "분위기 좋은 맛집 몇 개 좀",
    )

    @Test
    fun `몇 개 담아 뒀다고 말한 뒤 그것을 찾는 질문이면 아니다`() = assertDoesNotAsk(
        "강릉 카페 몇 개 담아뒀는데 어디였지?",
        "성수동 맛집 몇 개 있었는데 어디였지?",
        "파스타 레시피 몇 개 담았던 거 보여줘",
        "성수 맛집 몇 개 있으면 알려줘",
        "제주 맛집 몇 개 있을 텐데 찾아줘",
    )

    @Test
    fun `정렬하거나 정리하는 방법을 찾는 질문이면 아니다`() = assertDoesNotAsk(
        "엑셀 날짜순으로 정렬하는 방법",
        "사진 날짜순으로 정리하는 법",
        "업무 날짜순 정리 노션 템플릿",
        "냉장고 오래된 것부터 정리하는 법",
        "사진 날짜순으로 정리해주는 앱 뭐였지?",
        "여행 일정 날짜순으로 정리해둔 글 보여줘",
    )

    @Test
    fun `띄어쓰기를 빼면 순서 낱말처럼 이어지는 이름은 아니다`() = assertDoesNotAsk(
        "담은 순두부 맛집 어디였지?",
        "저장한 순대국 맛집",
        "최근 순천 여행 정리한 글",
        "식품 저장 수명 알려주는 글",
        "식재료 저장 수납 꿀팁 찾아줘",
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
