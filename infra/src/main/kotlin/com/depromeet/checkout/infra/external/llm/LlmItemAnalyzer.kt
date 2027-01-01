package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.processing.AnalysisRequest
import com.depromeet.checkout.core.item.processing.ItemAnalysis
import com.depromeet.checkout.core.item.processing.ItemAnalyzer
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmPurpose
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmService
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * LLM 저장물 분석기. 프롬프트는 실험(`scripts/llm-eval/eval.py` 의 `system_prompt`, `user_prompt`)을 옮긴 것이다.
 * 인스타그램 게시물은 카드 제목도 만들어야 해 지시문([POST_SYSTEM_PROMPT])과 버전을 따로 둔다. 카테고리 · 상세 정보 기준은 같이 쓴다.
 * 호출은 [LlmService] 를 거쳐 사용량 상한 검사와 사용량 기록(ANALYZE)을 한다.
 *
 * 응답은 JSON 으로 받는다. 카테고리가 목록에 없거나 JSON 이 아니면 [LlmError.LLM_UNAVAILABLE] 로 던진다.
 * 프롬프트와 응답 원문은 로그 · 예외 메시지에 남기지 않는다.
 */
@Component
class LlmItemAnalyzer(private val llmService: LlmService) : ItemAnalyzer {
    override fun analyze(request: AnalysisRequest): ItemAnalysis {
        val response = llmService.generate(
            memberId = request.memberId,
            purpose = LlmPurpose.ANALYZE,
            request = LlmRequest(if (request.instagramPost) POST_SYSTEM_PROMPT else SYSTEM_PROMPT, userPrompt(request)),
            processingJobId = request.processingJobId,
        )
        return parse(response.text, request.instagramPost)
    }

    private fun userPrompt(request: AnalysisRequest): String {
        val fields = listOf(
            "URL" to request.url,
            "제목" to request.title,
            "작성자" to request.author,
            "설명" to request.description,
            (if (request.instagramPost) "게시물 글" else "본문") to request.body,
            "사용자 메모" to request.memo,
        )
        val lines = fields.mapNotNull { (label, value) -> value?.takeIf { it.isNotBlank() }?.let { "$label: $it" } }
        if (request.hasText) return lines.joinToString("\n")
        return (lines + "원문 내용 없음: 링크의 내용을 받지 못했다. 사용자 메모만 근거로 하고, summary 는 빈 문자열로 둔다.")
            .joinToString("\n")
    }

    private fun parse(text: String, instagramPost: Boolean): ItemAnalysis {
        val root = try {
            JSON.readTree(text.withoutCodeFence())
        } catch (e: JacksonException) {
            throw invalid("JSON 이 아니다: cause=${e.javaClass.simpleName}")
        }
        if (!root.isObject) throw invalid("객체가 아니다")
        val categoryName = root.path("category").asString("")
        val category = Category.entries.firstOrNull { it.displayName == categoryName } ?: throw invalid("모르는 카테고리다")
        return ItemAnalysis(
            category = category,
            summary = root.path("summary").asString("").trim().ifBlank { null },
            keywords = root.path("keywords").takeIf { it.isArray }?.values()
                ?.mapNotNull { node -> node.asString("").trim().ifBlank { null } }
                ?.distinct()
                ?.take(MAX_KEYWORDS)
                .orEmpty(),
            categoryData = details(category, root.path("details")),
            promptVersion = if (instagramPost) POST_PROMPT_VERSION else PROMPT_VERSION,
            title = if (instagramPost) postTitle(root.path("title")) else null,
        )
    }

    /** 카드에 쓸 제목. 40자까지 쓰라고 지시하지만 넘겨 답할 수 있어, 넘으면 "…" 까지 40자로 줄인다. */
    private fun postTitle(node: JsonNode): String {
        val title = node.asString("").replace(WHITESPACE, " ").trim()
        if (title.isEmpty()) throw invalid("제목이 없다")
        if (title.length <= POST_TITLE_MAX) return title
        // 두 자리를 쓰는 글자(이모지)의 반만 남기지 않는다.
        return title.take(POST_TITLE_MAX - 1).let {
            if (it.last().isHighSurrogate()) it.dropLast(1) else it
        }.trimEnd() +
            "…"
    }

    /** 고른 카테고리의 키만 남긴다. 빈 값과 선택지에 없는 값은 버린다. 남는 것이 없으면 null. */
    private fun details(category: Category, node: JsonNode): Map<String, String>? = category.attributes
        .mapNotNull { attribute ->
            val value = node.path(attribute.key).asString("").trim()
            val valid = value.isNotBlank() && (attribute.choices.isEmpty() || value in attribute.choices)
            if (valid) attribute.key to value else null
        }
        .toMap()
        .ifEmpty { null }

    private fun String.withoutCodeFence(): String =
        trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

    private fun invalid(reason: String) = AppException(LlmError.LLM_UNAVAILABLE, "분석 결과 형식이 맞지 않는다. $reason")

    companion object {
        /** 프롬프트나 카테고리 정의를 바꾸면 올린다. 저장물의 `prompt_version` 에 남는다. */
        const val PROMPT_VERSION = "analyze-v1"

        const val POST_PROMPT_VERSION = "analyze-instagram-v1"

        /** 인스타그램 게시물 카드 제목의 최대 길이(PRD IMPORT-02). */
        private const val POST_TITLE_MAX = 40
        private val WHITESPACE = Regex("\\s+")

        private const val MAX_KEYWORDS = 5
        private val JSON: JsonMapper = JsonMapper.builder().build()

        private val SYSTEM_PROMPT: String = buildString {
            appendLine("사용자가 나중에 다시 쓰려고 저장한 링크를 정리한다. 주어진 정보만 근거로 아래를 한국어로 만든다.")
            appendCategoryGuide("링크")
            appendLine("summary: 무엇에 관한 링크인지 두 문장 이내. 정보가 부족하면 아는 만큼만 쓰고 지어내지 않는다.")
            appendLine("keywords: 나중에 검색할 때 쓸 핵심 주제어 3~5개. 고유명사(가게, 장소, 제품, 사람 이름)를 우선한다.")
            appendDetailsGuide()
            append("다른 말 없이 JSON 객체 하나만 답한다. 형식: ")
            append(
                "{\"category\": \"카테고리 이름\", \"summary\": \"...\", \"keywords\": [\"...\"], \"details\": {\"키\": \"값\"}}",
            )
        }

        /** 제목 · 요약 · 주제어 지시는 실제 게시물로 시험해 정한 문장이다(spec PR #89). 이미지를 함께 보내지 않아 이미지 지시만 뺐다. */
        private val POST_SYSTEM_PROMPT: String = buildString {
            append("사용자가 나중에 다시 쓰려고 저장한 인스타그램 게시물(사진 게시물 · 릴스)을 정리한다. ")
            appendLine("주어진 정보(URL, 제목, 게시물 글)만 근거로 아래를 한국어로 만든다.")
            append("title: 저장물 목록 카드에 보일 제목 한 줄. ")
            appendLine("무엇에 관한 게시물인지 알 수 있게 40자 이내로 쓰고, 근거 없는 내용은 넣지 않는다.")
            append("- 식당 · 카페 같은 가게나 그곳의 음식을 소개하는 게시물(맛집 게시물)은 계정 이름 없이 '~ 게시물'로 쓴다")
            append("(URL 이 /reel/ 이면 '~ 릴스'). 가게 이름 · 동네 · 음식처럼 나중에 찾을 때 떠올릴 말을 넣는다. ")
            appendLine("여러 곳을 모았으면 '~ N곳 게시물'로 쓴다.")
            appendLine("- 그 밖의 게시물은 '누구의 ~ 게시물' 모양으로 쓴다(URL 이 /reel/ 이면 '누구의 ~ 릴스').")
            append("- 누구: 제목 칸 'OO on Instagram'의 OO(계정 이름)를 그대로 쓰고, 괄호 안 다른 표기는 뺀다")
            append("(예: '홍길동 (GILDONG)' → '홍길동'). 계정 아이디(@…, 영문 아이디)와 줄임말은 쓰지 않는다. ")
            appendLine("글에서 @로 부른 계정을 게시자로 쓰지 않는다.")
            appendLine("- 게시자 이름은 한 번만 쓴다. 내용에 게시자가 나오면 '누구의'로 앞에 옮기고 다시 쓰지 않는다.")
            append("- '인스타그램'을 붙이지 않는다. '릴스'는 URL 이 /reel/ 일 때만 쓴다. ")
            appendLine("'(설명은 이모지만 있음)' 같은 상태 설명을 쓰지 않는다.")
            appendLine("- 사람의 몸은 묘사하지 않고, 옷차림은 글에 근거가 있을 때만 쓴다.")
            appendCategoryGuide("게시물")
            append("summary: 무엇에 관한 게시물인지 두 문장 이내. 여러 곳을 모은 게시물이면 둘째 문장에 가게 이름을 모두 적는다. ")
            appendLine("정보가 부족하면 아는 만큼만 쓰고 지어내지 않는다.")
            append("keywords: 나중에 검색할 때 쓸 핵심 주제어 3~5개. 고유명사(가게, 장소, 제품, 사람 이름)를 우선한다. ")
            append("계정 이름을 넣고, 글의 해시태그에 계정의 다른 표기가 있으면 그것도 넣는다. ")
            appendLine("'인스타그램'은 넣지 않는다.")
            appendDetailsGuide()
            append("다른 말 없이 JSON 객체 하나만 답한다. 형식: {\"title\": \"...\", \"category\": \"카테고리 이름\", ")
            append("\"summary\": \"...\", \"keywords\": [\"...\"], \"details\": {\"키\": \"값\"}}")
        }

        private fun StringBuilder.appendCategoryGuide(target: String) {
            append("category: 다음 중 하나만 고른다. 형식(영상·이미지)이나 주제가 아니라, 저장한 사람이 나중에 이 ${target}로 할 일")
            append("(가 보기, 사기, 생활에서 따라 하기, 일·공부에 쓰기, 참고하기, 혜택 쓰기)로 고른다. ")
            appendLine("할 일 없이 읽거나 보고 끝나는 것만 콘텐츠·아티클로 고른다. 제목보다 실제 내용을 따른다.")
            Category.entries.forEach { appendLine("- ${it.displayName}: ${it.criteria}") }
        }

        private fun StringBuilder.appendDetailsGuide() {
            append("details: 고른 category의 필드만 채우고 나머지 필드는 빈 문자열로 둔다. ")
            appendLine("주어진 정보에 근거가 없으면 빈 문자열로 두고 추측하지 않는다.")
            Category.entries.forEach { category ->
                val fields = category.attributes.joinToString(" / ") { attribute ->
                    if (attribute.choices.isEmpty()) {
                        "${attribute.label}(${attribute.key})"
                    } else {
                        "${attribute.label}(${attribute.key}): ${attribute.choices.joinToString(", ")} 중 하나"
                    }
                }
                appendLine("- ${category.displayName}: ${fields.ifEmpty { "없음 (모두 빈 문자열)" }}")
            }
        }
    }
}
