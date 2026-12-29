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
            request = LlmRequest(SYSTEM_PROMPT, userPrompt(request)),
            processingJobId = request.processingJobId,
        )
        return parse(response.text)
    }

    private fun userPrompt(request: AnalysisRequest): String {
        val fields = listOf(
            "URL" to request.url,
            "제목" to request.title,
            "작성자" to request.author,
            "설명" to request.description,
            "본문" to request.body,
            "사용자 메모" to request.memo,
        )
        val lines = fields.mapNotNull { (label, value) -> value?.takeIf { it.isNotBlank() }?.let { "$label: $it" } }
        if (request.hasText) return lines.joinToString("\n")
        return (lines + "원문 내용 없음: 링크의 내용을 받지 못했다. 사용자 메모만 근거로 하고, summary 는 빈 문자열로 둔다.")
            .joinToString("\n")
    }

    private fun parse(text: String): ItemAnalysis {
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
            promptVersion = PROMPT_VERSION,
        )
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

        private const val MAX_KEYWORDS = 5
        private val JSON: JsonMapper = JsonMapper.builder().build()

        private val SYSTEM_PROMPT: String = buildString {
            appendLine("사용자가 나중에 다시 쓰려고 저장한 링크를 정리한다. 주어진 정보만 근거로 아래를 한국어로 만든다.")
            append("category: 다음 중 하나만 고른다. 형식(영상·이미지)이나 주제가 아니라, 저장한 사람이 나중에 이 링크로 할 일")
            append("(가 보기, 사기, 생활에서 따라 하기, 일·공부에 쓰기, 참고하기, 혜택 쓰기)로 고른다. ")
            appendLine("할 일 없이 읽거나 보고 끝나는 것만 콘텐츠·아티클로 고른다. 제목보다 실제 내용을 따른다.")
            Category.entries.forEach { appendLine("- ${it.displayName}: ${it.criteria}") }
            appendLine("summary: 무엇에 관한 링크인지 두 문장 이내. 정보가 부족하면 아는 만큼만 쓰고 지어내지 않는다.")
            appendLine("keywords: 나중에 검색할 때 쓸 핵심 주제어 3~5개. 고유명사(가게, 장소, 제품, 사람 이름)를 우선한다.")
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
            append("다른 말 없이 JSON 객체 하나만 답한다. 형식: ")
            append(
                "{\"category\": \"카테고리 이름\", \"summary\": \"...\", \"keywords\": [\"...\"], \"details\": {\"키\": \"값\"}}",
            )
        }
    }
}
