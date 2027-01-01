package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.ImportCard
import com.depromeet.checkout.core.item.ImportCardPage
import com.depromeet.checkout.core.item.ImportChip
import com.depromeet.checkout.core.item.ImportCounts
import com.depromeet.checkout.core.item.ImportFilter
import com.depromeet.checkout.core.item.ImportLimits
import com.depromeet.checkout.core.item.ImportStatus
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemDailyLimit
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemRetryResult
import com.depromeet.checkout.core.item.ItemSaveResult
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.SaveRoute
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.AuthError
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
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

/**
 * 가져오기 API(spec `be/api-import.md`). 서비스를 목으로 두고 요청 · 응답 변환을 본다. 경로 · 응답 모양은 OpenApiDocsTest 가 본다.
 */
@WebMvcTest(controllers = [ImportController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class ImportControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var itemService: ItemService

    @Test
    fun `I-1 새로 저장하면 201 과 정리 전 카드와 저장 한도를 준다`() {
        given(itemService.save(42, "보기 https://www.coupang.com/vp/1", "메모", SaveRoute.DIRECT))
            .willReturn(
                ItemSaveResult(alreadySaved = false, card = card(), saveLimit = ItemDailyLimit(4, 500, NEXT_MONDAY)),
            )

        mockMvc.perform(
            authorized(post("/api/v1/items")).json("""{"url":"보기 https://www.coupang.com/vp/1","memo":"메모"}"""),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.alreadySaved").value(false))
            .andExpect(jsonPath("$.data.item.itemId").value(41))
            .andExpect(jsonPath("$.data.item.originalUrl").value("https://www.coupang.com/vp/1"))
            .andExpect(jsonPath("$.data.item.title").value("쿠팡"))
            .andExpect(jsonPath("$.data.item.platform").value("OTHER"))
            .andExpect(jsonPath("$.data.item.platformName").value("쿠팡"))
            .andExpect(jsonPath("$.data.item.chip").value("PENDING"))
            .andExpect(jsonPath("$.data.item.failReason").value(null as Any?))
            .andExpect(jsonPath("$.data.item.retryable").value(false))
            .andExpect(jsonPath("$.data.item.memoNeeded").value(false))
            .andExpect(jsonPath("$.data.item.reclassifying").value(false))
            .andExpect(jsonPath("$.data.item.inCollection").value(false))
            .andExpect(jsonPath("$.data.item.requestedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.item.savedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.saveLimit.used").value(4))
            .andExpect(jsonPath("$.data.saveLimit.limit").value(500))
            .andExpect(jsonPath("$.data.saveLimit.resetAt").value("2026-12-13T15:00:00Z"))
    }

    @Test
    fun `I-1 공유 시트 토큰으로 저장하면 담은 경로를 공유 시트로 넘긴다`() {
        given(itemService.save(42, "https://www.coupang.com/vp/1", null, SaveRoute.SHARE_SHEET))
            .willReturn(
                ItemSaveResult(alreadySaved = false, card = card(), saveLimit = ItemDailyLimit(4, 20, RESET_AT)),
            )
        val token = TestJwt.token(42, shareSession = true)

        mockMvc.perform(
            post("/api/v1/items").header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                .json("""{"url":"https://www.coupang.com/vp/1"}"""),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.item.itemId").value(41))
    }

    @Test
    fun `I-1 이미 저장한 링크면 200 과 기존 저장물의 카드를 준다`() {
        given(itemService.save(42, "https://www.coupang.com/vp/1", null, SaveRoute.DIRECT))
            .willReturn(
                ItemSaveResult(
                    alreadySaved = true,
                    card = card(chip = null, inCollection = true),
                    saveLimit = ItemDailyLimit(3, 500, NEXT_MONDAY),
                ),
            )

        mockMvc.perform(authorized(post("/api/v1/items")).json("""{"url":"https://www.coupang.com/vp/1"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.alreadySaved").value(true))
            .andExpect(jsonPath("$.data.item.chip").value(null as Any?))
            .andExpect(jsonPath("$.data.item.inCollection").value(true))
            .andExpect(jsonPath("$.data.saveLimit.used").value(3))
    }

    @Test
    fun `I-1 서비스가 거절하면 그 에러 코드의 상태로 응답한다`() {
        listOf(
            AuthError.AUTH_TERMS_AGREEMENT_REQUIRED to 403,
            ItemError.ITEM_INVALID_URL to 400,
            ItemError.ITEM_URL_TOO_LONG to 400,
            ItemError.ITEM_MEMO_TOO_LONG to 400,
            ItemError.ITEM_SAVE_LIMIT_EXCEEDED to 429,
        ).forEach { (error, httpStatus) ->
            willThrow(AppException(error)).given(itemService).save(42, "x", null)

            mockMvc.perform(authorized(post("/api/v1/items")).json("""{"url":"x"}"""))
                .andExpect(status().`is`(httpStatus))
                .andExpect(jsonPath("$.code").value(error.name))
        }
    }

    @Test
    fun `I-3 다시 정리를 받아들이면 202 와 정리 전 카드와 다시 정리 한도를 준다`() {
        given(itemService.retry(42, 41))
            .willReturn(ItemRetryResult(card = card(), retryLimit = ItemDailyLimit(2, 5, RESET_AT)))

        mockMvc.perform(authorized(post("/api/v1/items/41/retry")))
            .andExpect(status().isAccepted)
            .andExpect(jsonPath("$.data.item.itemId").value(41))
            .andExpect(jsonPath("$.data.item.chip").value("PENDING"))
            .andExpect(jsonPath("$.data.item.retryable").value(false))
            .andExpect(jsonPath("$.data.item.requestedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.retryLimit.used").value(2))
            .andExpect(jsonPath("$.data.retryLimit.limit").value(5))
            .andExpect(jsonPath("$.data.retryLimit.resetAt").value("2026-12-12T15:00:00Z"))
    }

    @Test
    fun `I-3 서비스가 거절하면 그 에러 코드의 상태로 응답한다`() {
        listOf(
            AuthError.AUTH_TERMS_AGREEMENT_REQUIRED to 403,
            ItemError.ITEM_NOT_FOUND to 404,
            ItemError.ITEM_RETRY_NOT_ALLOWED to 409,
            ItemError.ITEM_RETRY_LIMIT_EXCEEDED to 429,
        ).forEach { (error, httpStatus) ->
            willThrow(AppException(error)).given(itemService).retry(42, 41)

            mockMvc.perform(authorized(post("/api/v1/items/41/retry")))
                .andExpect(status().`is`(httpStatus))
                .andExpect(jsonPath("$.code").value(error.name))
        }
    }

    @Test
    fun `I-4 이번 주 저장 한도를 링크 · 이미지로 나눠 주고 save 는 링크 한도와 같다`() {
        given(itemService.limits(42)).willReturn(
            ImportLimits(
                save = ItemDailyLimit(3, 500, NEXT_MONDAY),
                saveImage = ItemDailyLimit(2, 50, NEXT_MONDAY),
                retry = ItemDailyLimit(0, 5, RESET_AT),
                reclassify = ItemDailyLimit(0, 5, RESET_AT),
                imageBatchMax = 20,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/import/limits")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.save.used").value(3))
            .andExpect(jsonPath("$.data.save.limit").value(500))
            .andExpect(jsonPath("$.data.save.resetAt").value("2026-12-13T15:00:00Z"))
            .andExpect(jsonPath("$.data.saveByType.link.used").value(3))
            .andExpect(jsonPath("$.data.saveByType.link.limit").value(500))
            .andExpect(jsonPath("$.data.saveByType.link.resetAt").value("2026-12-13T15:00:00Z"))
            .andExpect(jsonPath("$.data.saveByType.image.used").value(2))
            .andExpect(jsonPath("$.data.saveByType.image.limit").value(50))
            .andExpect(jsonPath("$.data.imageBatchMax").value(20))
            .andExpect(jsonPath("$.data.saveByType.image.resetAt").value("2026-12-13T15:00:00Z"))
            .andExpect(jsonPath("$.data.retry.used").value(0))
            .andExpect(jsonPath("$.data.retry.limit").value(5))
            .andExpect(jsonPath("$.data.retry.resetAt").value("2026-12-12T15:00:00Z"))
            .andExpect(jsonPath("$.data.reclassify.limit").value(5))
    }

    @Test
    fun `I-2 정리 상태 목록의 filter 를 순서 번호로 보내면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/import/items").param("filter", "0")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `I-2 정리 상태 목록의 filter 가 정해진 값이 아니면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/import/items").param("filter", "DONE")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `I-5 정리 상태 확인에 ids 가 없으면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/import/items/status")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `I-2 정리 상태 목록은 기본 전체 20개이고 두 목록의 개수와 카드와 다음 커서를 준다`() {
        given(itemService.importList(42, ImportFilter.ALL, null, 20))
            .willReturn(
                ImportCardPage(
                    ImportCounts(all = 7, unclassified = 5),
                    listOf(card()),
                    ItemCursor(Instant.parse("2026-12-12T03:00:00Z"), 41),
                ),
            )

        mockMvc.perform(authorized(get("/api/v1/import/items")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.counts.all").value(7))
            .andExpect(jsonPath("$.data.counts.unclassified").value(5))
            .andExpect(jsonPath("$.data.items[0].itemId").value(41))
            .andExpect(jsonPath("$.data.items[0].chip").value("PENDING"))
            .andExpect(jsonPath("$.data.items[0].platformName").value("쿠팡"))
            .andExpect(
                jsonPath("$.data.nextCursor")
                    .value(ItemCursor(Instant.parse("2026-12-12T03:00:00Z"), 41).encode()),
            )
    }

    @Test
    fun `I-2 필터와 커서와 크기를 서비스에 넘기고 이어 받는 페이지는 개수가 null 이고 끝이면 다음 커서가 null 이다`() {
        given(itemService.importList(42, ImportFilter.UNCLASSIFIED, "abc", 5))
            .willReturn(ImportCardPage(null, emptyList(), null))

        mockMvc.perform(
            authorized(get("/api/v1/import/items"))
                .param("filter", "UNCLASSIFIED")
                .param("cursor", "abc")
                .param("size", "5"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items").isEmpty)
            .andExpect(jsonPath("$.data.nextCursor").value(null as Any?))
    }

    @Test
    fun `I-2 서비스가 잘못된 커서나 크기를 거절하면 400 INVALID_INPUT 이다`() {
        willThrow(AppException(CommonError.INVALID_INPUT)).given(itemService).importList(42, ImportFilter.ALL, null, 0)

        mockMvc.perform(authorized(get("/api/v1/import/items")).param("size", "0"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `I-5 정리 상태 확인은 두 목록의 개수와 남은 카드와 완료된 ID 를 준다`() {
        given(itemService.importStatus(42, listOf(41L, 42L)))
            .willReturn(
                ImportStatus(
                    ImportCounts(all = 6, unclassified = 5),
                    listOf(card(chip = ImportChip.PROCESSING)),
                    listOf(42L),
                ),
            )

        mockMvc.perform(authorized(get("/api/v1/import/items/status")).param("ids", "41,42"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.counts.all").value(6))
            .andExpect(jsonPath("$.data.counts.unclassified").value(5))
            .andExpect(jsonPath("$.data.items[0].itemId").value(41))
            .andExpect(jsonPath("$.data.items[0].chip").value("PROCESSING"))
            .andExpect(jsonPath("$.data.completedItemIds[0]").value(42))
    }

    @Test
    fun `I-5 ids 가 숫자가 아니면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/import/items/status")).param("ids", "41,abc"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `토큰이 없으면 401 이다`() {
        mockMvc.perform(get("/api/v1/import/limits"))
            .andExpect(status().isUnauthorized)
    }

    private fun authorized(request: MockHttpServletRequestBuilder) =
        request.header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}")

    private fun MockHttpServletRequestBuilder.json(body: String) = contentType(MediaType.APPLICATION_JSON).content(body)

    private fun card(chip: ImportChip? = ImportChip.PENDING, inCollection: Boolean = false) = ImportCard(
        itemId = 41,
        itemType = ItemType.LINK,
        originalUrl = "https://www.coupang.com/vp/1",
        title = "쿠팡",
        platform = Platform.OTHER,
        platformName = "쿠팡",
        chip = chip,
        failReason = null,
        retryable = false,
        memoNeeded = false,
        reclassifying = false,
        inCollection = inCollection,
        requestedAt = SAVED_AT,
        savedAt = SAVED_AT,
    )

    companion object {
        private val SAVED_AT = Instant.parse("2026-12-12T03:00:00Z")
        private val RESET_AT = Instant.parse("2026-12-12T15:00:00Z")
        private val NEXT_MONDAY = Instant.parse("2026-12-13T15:00:00Z")
    }
}
