package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.processing.AnalysisRequest
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmPurpose
import com.depromeet.checkout.core.llm.LlmResponse
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.llmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class LlmItemAnalyzerTest {
    private val llmClient = FakeLlmClient()
    private val usages = FakeLlmUsageRepository()
    private val llmService = LlmService(
        llmClient,
        FakeEmbeddingClient(),
        usages,
        MemberAccountService(FakeMemberRepository()),
        llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
        FixedClock(Instant.parse("2026-12-04T03:00:00Z")),
    )
    private val analyzer = LlmItemAnalyzer(llmService)
    private val request = AnalysisRequest(
        memberId = 7,
        processingJobId = 11,
        url = "https://blog.example.com/1",
        title = "성수동 카페 후기",
        author = null,
        description = null,
        body = "성수동에 새로 생긴 카페에 다녀왔다.",
        memo = "주말에 가 볼 곳",
    )

    @Test
    fun `응답 JSON 을 카테고리 · 요약 · 주제어 · 상세 정보로 바꾼다`() {
        respond(
            """
            {"category": "맛집·장소", "alt_category": "", "summary": "성수동 카페 후기다.",
             "keywords": ["성수동", "카페"],
             "details": {"place_name": "카페 성수", "location": "", "place_type": "카페"}}
            """,
        )

        val analysis = analyzer.analyze(request)

        assertEquals(Category.PLACE, analysis.category)
        assertEquals("성수동 카페 후기다.", analysis.summary)
        assertEquals(listOf("성수동", "카페"), analysis.keywords)
        assertEquals(mapOf("place_name" to "카페 성수", "place_type" to "카페"), analysis.categoryData)
        assertEquals(LlmItemAnalyzer.PROMPT_VERSION, analysis.promptVersion)
    }

    @Test
    fun `코드 블록으로 감싼 JSON 도 읽는다`() {
        respond("```json\n{\"category\": \"기타\", \"summary\": \"\", \"keywords\": [], \"details\": {}}\n```")

        val analysis = analyzer.analyze(request)

        assertEquals(Category.ETC, analysis.category)
        assertNull(analysis.summary)
        assertNull(analysis.categoryData)
    }

    @Test
    fun `고른 카테고리에 없는 상세 정보 키와 선택지에 없는 값은 버린다`() {
        respond(
            """
            {"category": "맛집·장소", "summary": "요약", "keywords": [],
             "details": {"place_type": "놀이공원", "brand": "브랜드"}}
            """,
        )

        val analysis = analyzer.analyze(request)

        assertNull(analysis.categoryData)
    }

    @Test
    fun `모르는 카테고리는 형식 오류다`() {
        respond("""{"category": "여행", "summary": "요약", "keywords": [], "details": {}}""")

        val e = assertFailsWith<AppException> { analyzer.analyze(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `JSON 이 아니면 형식 오류다`() {
        respond("분석할 수 없습니다")

        val e = assertFailsWith<AppException> { analyzer.analyze(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `프롬프트에 수집한 내용과 메모를 넣고 지시문에 카테고리 기준을 넣는다`() {
        respond("""{"category": "기타", "summary": "", "keywords": [], "details": {}}""")

        analyzer.analyze(request)

        val sent = llmClient.requests.single()
        assertContains(sent.prompt, "본문: 성수동에 새로 생긴 카페에 다녀왔다.")
        assertContains(sent.prompt, "사용자 메모: 주말에 가 볼 곳")
        Category.entries.forEach { assertContains(sent.systemInstruction!!, it.displayName) }
    }

    @Test
    fun `유튜브 채널은 프롬프트에 넣고 작성자가 없는 링크는 작성자 줄을 넣지 않는다`() {
        respond("""{"category": "기타", "summary": "", "keywords": [], "details": {}}""")

        analyzer.analyze(request.copy(url = "https://www.youtube.com/watch?v=abc123def45", author = "채널 이름"))
        analyzer.analyze(request)

        val (youtube, blog) = llmClient.requests.map { it.prompt }
        assertContains(youtube, "작성자: 채널 이름")
        assertFalse(blog.contains("작성자"), blog)
    }

    @Test
    fun `수집한 텍스트가 없으면 요약을 지어내지 말라고 알린다`() {
        respond("""{"category": "기타", "summary": "", "keywords": [], "details": {}}""")

        analyzer.analyze(request.copy(title = null, body = null))

        val sent = llmClient.requests.single()
        assertFalse(sent.prompt.contains("본문:"))
        assertContains(sent.prompt, "원문 내용 없음")
    }

    @Test
    fun `사용량을 분석 용도와 작업 번호로 기록한다`() {
        respond("""{"category": "기타", "summary": "", "keywords": [], "details": {}}""")

        analyzer.analyze(request)

        val usage = usages.all().single()
        assertEquals(LlmPurpose.ANALYZE, usage.purpose)
        assertEquals(7, usage.memberId)
        assertEquals(11, usage.processingJobId)
    }

    @Test
    fun `인스타그램 게시물은 AI 가 만든 제목을 돌려주고 프롬프트 버전을 따로 남긴다`() {
        respondWithTitle("홍길동의 성수동 카페 게시물")

        val analysis = analyzer.analyze(post)

        assertEquals("홍길동의 성수동 카페 게시물", analysis.title)
        assertEquals(LlmItemAnalyzer.POST_PROMPT_VERSION, analysis.promptVersion)
    }

    @Test
    fun `인스타그램 게시물이면 제목을 만드는 지시문을 쓰고 글은 게시물 글 칸으로 보낸다`() {
        respondWithTitle("제목")

        analyzer.analyze(post)

        val sent = llmClient.requests.single()
        assertContains(sent.prompt, "URL: https://www.instagram.com/p/DXtnrWFEt1z/")
        assertContains(sent.prompt, "제목: 홍길동 (GILDONG) on Instagram")
        assertContains(sent.prompt, "게시물 글: 성수동 카페에 다녀왔다.")
        assertFalse(sent.prompt.contains("본문:"), sent.prompt)
        val instruction = sent.systemInstruction!!
        assertContains(instruction, "title: 저장물 목록 카드에 보일 제목 한 줄")
        assertContains(instruction, "\"title\"")
        Category.entries.forEach { assertContains(instruction, it.criteria) }
    }

    @Test
    fun `다른 링크는 제목을 만들지 않고 지시문에도 제목이 없다`() {
        respondWithTitle("AI 가 붙인 제목")

        assertNull(analyzer.analyze(request).title)
        assertFalse(llmClient.requests.single().systemInstruction!!.contains("\"title\""))
    }

    @Test
    fun `인스타그램 게시물의 제목은 40자까지 쓰고 넘으면 줄인다`() {
        val cases = mapOf(
            "가".repeat(40) to "가".repeat(40),
            "가".repeat(41) to "가".repeat(39) + "…",
            // 두 자리를 쓰는 이모지가 잘리는 자리에 걸리면 이모지째 뺀다.
            "가".repeat(38) + "🐰" + "나" to "가".repeat(38) + "…",
        )

        for ((given, expected) in cases) {
            respondWithTitle(given)

            assertEquals(expected, analyzer.analyze(post).title)
        }
    }

    @Test
    fun `인스타그램 게시물에 제목이 없으면 형식 오류다`() {
        for (title in listOf("", "  ")) {
            respondWithTitle(title)

            val e = assertFailsWith<AppException> { analyzer.analyze(post) }

            assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
        }
    }

    private val post = request.copy(
        url = "https://www.instagram.com/p/DXtnrWFEt1z/",
        title = "홍길동 (GILDONG) on Instagram",
        body = "성수동 카페에 다녀왔다.",
        instagramPost = true,
    )

    private fun respondWithTitle(title: String) =
        respond("""{"title": "$title", "category": "기타", "summary": "", "keywords": [], "details": {}}""")

    private fun respond(text: String) {
        llmClient.response =
            LlmResponse(text = text.trimIndent(), model = "fake-model", inputTokens = 10, outputTokens = 5)
    }
}
