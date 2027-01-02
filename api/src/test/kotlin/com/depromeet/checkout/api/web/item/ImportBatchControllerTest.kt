package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.ImportBatchProgress
import com.depromeet.checkout.core.item.ImportBatchRequest
import com.depromeet.checkout.core.item.ImportBatchSaveResult
import com.depromeet.checkout.core.item.ImportBatchStatus
import com.depromeet.checkout.core.item.ImportSource
import com.depromeet.checkout.core.item.ItemDailyLimit
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ItemType
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.then
import org.mockito.BDDMockito.willThrow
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

/** 한 번에 담기 API(I-7 ~ I-9, spec `be/api-import.md` 7절). 서비스를 목으로 두고 요청 · 응답 변환을 본다. */
@WebMvcTest(controllers = [ImportController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class ImportBatchControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var itemService: ItemService

    @Test
    fun `I-7 새로 담으면 201 과 진행 상황과 뺀 수와 이번 주 한도를 준다`() {
        val request =
            ImportBatchRequest(REQUEST_ID, ItemType.LINK, listOf("https://a.com", null), null, ImportSource.NOTION)
        given(itemService.saveBatch(42, request)).willReturn(ImportBatchSaveResult(BATCH, true, 1, LIMIT))

        val links = """[{"url":"https://a.com"},{}]"""
        val body = """{"requestId":"$REQUEST_ID","type":"LINK","links":$links,"source":"NOTION"}"""
        mockMvc.perform(save(body))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.batch.batchId").value(8))
            .andExpect(jsonPath("$.data.batch.type").value("LINK"))
            .andExpect(jsonPath("$.data.batch.status").value("PROCESSING"))
            .andExpect(jsonPath("$.data.batch.totalCount").value(120))
            .andExpect(jsonPath("$.data.batch.finishedCount").value(45))
            .andExpect(jsonPath("$.data.batch.failedCount").value(2))
            .andExpect(jsonPath("$.data.batch.attentionCount").value(3))
            .andExpect(jsonPath("$.data.batch.createdAt").value("2026-12-28T03:00:00Z"))
            .andExpect(jsonPath("$.data.duplicateCount").value(1))
            .andExpect(jsonPath("$.data.limit.used").value(121))
    }

    @Test
    fun `I-7 새로 담지 않았으면 200 이고 모두 겹치면 batch 가 null 이다`() {
        val request = ImportBatchRequest(REQUEST_ID, ItemType.LINK, listOf("https://a.com"), null, null)
        given(itemService.saveBatch(42, request)).willReturn(ImportBatchSaveResult(null, false, 1, LIMIT))

        mockMvc.perform(save("""{"requestId":"$REQUEST_ID","type":"LINK","links":[{"url":"https://a.com"}]}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.batch").value(nullValue()))
    }

    @Test
    fun `I-7 빠졌거나 모르는 값은 동의를 먼저 보도록 서비스가 판정하게 넘긴다`() {
        val empty = ImportBatchRequest(null, null, null, null, null)
        given(itemService.saveBatch(42, empty)).willThrow(AppException(ItemError.ITEM_BATCH_IN_PROGRESS))

        for (body in listOf("{}", """{"type":"VIDEO","source":"SLACK"}""")) {
            mockMvc.perform(save(body))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value("ITEM_BATCH_IN_PROGRESS"))
        }
    }

    @Test
    fun `I-7 목록이 1,000개를 넘으면 서비스를 부르지 않고 400 INVALID_INPUT 이다`() {
        val links = List(1_001) { """{"url":"https://a.com/$it"}""" }.joinToString(",", "[", "]")
        val imageIds = List(1_001) { "\"a\"" }.joinToString(",", "[", "]")

        for (field in listOf("\"links\":$links", "\"imageIds\":$imageIds", "\"links\":[\"https://a.com\"]")) {
            mockMvc.perform(save("""{"requestId":"$REQUEST_ID","type":"LINK",$field}"""))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(itemService)
    }

    @Test
    fun `I-8 진행 상황을 주고 없으면 batch 가 null 이다`() {
        given(itemService.currentBatch(42)).willReturn(BATCH, null)

        mockMvc.perform(authorized(get("/api/v1/import/batches/current")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.batch.batchId").value(8))
        mockMvc.perform(authorized(get("/api/v1/import/batches/current")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.batch").value(nullValue()))
    }

    @Test
    fun `I-9 확인하면 204 이고 없으면 404 다`() {
        willThrow(AppException(ItemError.ITEM_BATCH_NOT_FOUND)).given(itemService).confirmBatch(42, 9)

        mockMvc.perform(authorized(post("/api/v1/import/batches/8/confirm"))).andExpect(status().isNoContent)
        then(itemService).should().confirmBatch(42, 8)
        mockMvc.perform(authorized(post("/api/v1/import/batches/9/confirm")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_BATCH_NOT_FOUND"))
    }

    private fun save(body: String) =
        authorized(post("/api/v1/import/batches")).contentType(MediaType.APPLICATION_JSON).content(body)

    private fun authorized(request: MockHttpServletRequestBuilder) =
        request.header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}")

    companion object {
        private const val REQUEST_ID = "5f0c6a0e-6a53-4f43-9d5c-0b6a1f6f7c11"
        private val LIMIT = ItemDailyLimit(121, 500, Instant.parse("2027-01-03T15:00:00Z"))
        private val BATCH = ImportBatchProgress(
            batchId = 8,
            itemType = ItemType.LINK,
            status = ImportBatchStatus.PROCESSING,
            totalCount = 120,
            finishedCount = 45,
            failedCount = 2,
            attentionCount = 3,
            createdAt = Instant.parse("2026-12-28T03:00:00Z"),
        )
    }
}
