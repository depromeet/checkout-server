package com.depromeet.checkout.api.web.dev

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.dev.DailyLimitResetResult
import com.depromeet.checkout.core.dev.DailyLimitResetService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@WebMvcTest(controllers = [DailyLimitResetController::class])
@Import(
    SecurityConfig::class,
    DevConfig::class,
    AuthenticationErrorEntryPoint::class,
    TestJwt.DecoderConfig::class,
)
class DailyLimitResetControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var dailyLimitResetService: DailyLimitResetService

    @Test
    fun `토큰 주인의 한도만 초기화한다`() {
        given(dailyLimitResetService.reset(42)).willReturn(DailyLimitResetResult(3, 2, 1))

        mockMvc.perform(post("/api/v1/dev/members/me/daily-limits/reset").header("Authorization", bearer(42)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.savedItems").value(3))
            .andExpect(jsonPath("$.data.processingJobs").value(2))
            .andExpect(jsonPath("$.data.chatMessages").value(1))

        verify(dailyLimitResetService).reset(42)
        verifyNoMoreInteractions(dailyLimitResetService)
    }

    @Test
    fun `토큰이 없으면 초기화하지 않고 401 로 거절한다`() {
        mockMvc.perform(post("/api/v1/dev/members/me/daily-limits/reset")).andExpect(status().isUnauthorized)

        verifyNoInteractions(dailyLimitResetService)
    }

    @Test
    fun `회원 번호로 초기화하는 경로는 없다`() {
        mockMvc.perform(post("/api/v1/dev/members/7/daily-limits/reset").header("Authorization", bearer(42)))
            .andExpect(status().isNotFound)

        verifyNoInteractions(dailyLimitResetService)
    }

    private fun bearer(memberId: Long) = "Bearer ${TestJwt.token(memberId)}"
}
