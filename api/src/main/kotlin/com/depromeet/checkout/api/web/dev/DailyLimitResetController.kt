package com.depromeet.checkout.api.web.dev

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.api.web.common.CurrentMemberId
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import com.depromeet.checkout.core.dev.DailyLimitResetService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Profile
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 개발용. 운영(prod)에서는 빈을 만들지 않아 경로가 없다. */
@Profile("!prod")
@Tag(name = "개발용")
@RestController
@RequestMapping("/api/v1/dev/members/me/daily-limits")
class DailyLimitResetController(private val dailyLimitResetService: DailyLimitResetService) {
    @Operation(
        summary = "한도 초기화 (개발용)",
        description = "토큰 주인의 이번 주 저장 한도(링크 · 이미지)와 오늘 하루 한도(다시 정리 · 메모 자동 분류 · 챗봇 질문)를 처음으로 되돌린다. " +
            "내가 이번 주(월요일부터, 한국 시간) 만든 저장물은 일주일, 오늘 만든 정리 작업 · 채팅 메시지는 하루 앞으로 생성 시각을 옮기는 방식이라, " +
            "이번 주에 저장한 카드의 저장 시각이 지난주로 보인다. LLM 토큰 사용량 상한은 건드리지 않는다. 운영에는 없다.",
    )
    @PostMapping("/reset")
    fun reset(@Parameter(hidden = true) @CurrentMemberId memberId: Long): ApiResponse<DailyLimitResetResponse> =
        ApiResponse(DailyLimitResetResponse.from(dailyLimitResetService.reset(memberId)))
}

data class DailyLimitResetResponse(val savedItems: Int, val processingJobs: Int, val chatMessages: Int) {
    companion object {
        fun from(result: DailyLimitResetResult) =
            DailyLimitResetResponse(result.savedItems, result.processingJobs, result.chatMessages)
    }
}
