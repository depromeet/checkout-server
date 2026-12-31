package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.AttentionGroup
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.ItemAttention
import com.depromeet.checkout.core.item.ItemAttentionCounts
import com.depromeet.checkout.core.item.ItemAttentionPage
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCardPage
import com.depromeet.checkout.core.item.ItemCardStatus
import com.depromeet.checkout.core.item.ItemCategorySummary
import com.depromeet.checkout.core.item.ItemCollectionSummary
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemDailyLimit
import com.depromeet.checkout.core.item.ItemDetail
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemInsight
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ItemListCounts
import com.depromeet.checkout.core.item.ItemReclassifyResult
import com.depromeet.checkout.core.item.ItemReclassifyState
import com.depromeet.checkout.core.item.ItemRetryAllResult
import com.depromeet.checkout.core.item.ItemRetryState
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.LastReclassifyResult
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberStatusService
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.then
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import kotlin.test.assertTrue

/**
 * 컬렉션 · 저장물 상세 API(spec `be/api-collection.md`). 서비스는 목으로 두고 요청 변환 · 응답 모양 · 에러를 본다.
 * 경로 목록은 OpenApiDocsTest 가 본다.
 */
@WebMvcTest(controllers = [ItemController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class ItemControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var itemService: ItemService

    @Autowired
    private lateinit var memberStatusService: MemberStatusService

    @Test
    fun `S-1 현황은 미확인 전체 북마크 개수와 최근 저장한 정보를 준다`() {
        given(itemService.summary(42)).willReturn(
            ItemCollectionSummary(
                totalCount = 30,
                unconfirmedCount = 12,
                bookmarkedCount = 4,
                recent = listOf(card(55)),
                unconfirmedLastSavedAt = SAVED_AT,
                unconfirmedThumbnailUrl = "https://img.example.com/53.png",
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items/summary")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.unconfirmed.count").value(12))
            .andExpect(jsonPath("$.data.unconfirmed.lastSavedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.unconfirmed.thumbnailUrl").value("https://img.example.com/53.png"))
            .andExpect(jsonPath("$.data.unconfirmed.thumbnailUrls").doesNotExist())
            .andExpect(jsonPath("$.data.total.count").value(30))
            .andExpect(jsonPath("$.data.bookmarked.count").value(4))
            .andExpect(jsonPath("$.data.recent[0].itemId").value(55))
            .andExpect(jsonPath("$.data.recent[0].cardType").value("A"))
            .andExpect(jsonPath("$.data.recent[0].title").value("브런치"))
            .andExpect(jsonPath("$.data.recent[0].thumbnailUrl").value("https://img.example.com/55.png"))
            .andExpect(jsonPath("$.data.recent[0].platform").value("NOTION"))
            .andExpect(jsonPath("$.data.recent[0].platformName").value("노션"))
            .andExpect(jsonPath("$.data.recent[0].originalUrl").value("https://www.notion.so/55"))
            .andExpect(jsonPath("$.data.recent[0].savedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.recent[0].memo").value("주말"))
            .andExpect(jsonPath("$.data.recent[0].confirmed").value(false))
            .andExpect(jsonPath("$.data.recent[0].bookmarked").value(true))
    }

    @Test
    fun `S-1 현황은 카테고리별 개수와 썸네일과 정리 중인 개수를 준다`() {
        given(itemService.summary(42, includeUnfinished = true)).willReturn(
            ItemCollectionSummary(
                totalCount = 3,
                unconfirmedCount = 0,
                bookmarkedCount = 0,
                recent = emptyList(),
                unconfirmedLastSavedAt = null,
                unconfirmedThumbnailUrl = null,
                inProgressCount = 2,
                attentionCount = 3,
                categories = listOf(
                    ItemCategorySummary(Category.PLACE, 3, "https://img.example.com/53.png"),
                    ItemCategorySummary(Category.ETC, 0, null),
                ),
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items/summary")).param("includeUnfinished", "true"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.inProgressCount").value(2))
            .andExpect(jsonPath("$.data.attentionCount").value(3))
            .andExpect(jsonPath("$.data.categories.length()").value(2))
            .andExpect(jsonPath("$.data.categories[0].code").value("PLACE"))
            .andExpect(jsonPath("$.data.categories[0].name").value("맛집·장소"))
            .andExpect(jsonPath("$.data.categories[0].count").value(3))
            .andExpect(jsonPath("$.data.categories[0].thumbnailUrl").value("https://img.example.com/53.png"))
            .andExpect(jsonPath("$.data.categories[1].count").value(0))
            .andExpect(jsonPath("$.data.categories[1].thumbnailUrl").value(nullValue()))
    }

    @Test
    fun `S-2 카드는 카테고리와 정리 상태를 주고 정리가 끝나지 않은 저장물도 보는 조건을 넘긴다`() {
        given(itemService.list(42, ItemFilter.ALL, null, 20, ItemListCondition(includeUnfinished = true))).willReturn(
            ItemCardPage(
                count = 2,
                items = listOf(
                    card(55),
                    card(54).copy(
                        category = null,
                        processStatus = ProcessStatus.DONE,
                        classifying = true,
                        retrying = false,
                    ),
                ),
                nextCursor = null,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items")).param("includeUnfinished", "true"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items[0].category.code").value("PLACE"))
            .andExpect(jsonPath("$.data.items[0].category.name").value("맛집·장소"))
            .andExpect(jsonPath("$.data.items[0].processStatus").value("FAILED"))
            .andExpect(jsonPath("$.data.items[0].classifying").value(false))
            .andExpect(jsonPath("$.data.items[0].retrying").value(true))
            .andExpect(jsonPath("$.data.items[1].category").value(nullValue()))
            .andExpect(jsonPath("$.data.items[1].processStatus").value("DONE"))
            .andExpect(jsonPath("$.data.items[1].classifying").value(true))
            .andExpect(jsonPath("$.data.items[1].retrying").value(false))
    }

    @Test
    fun `S-2 카테고리 종류 확인 여부를 필터와 함께 넘긴다`() {
        val condition = ItemListCondition(
            includeUnfinished = true,
            category = Category.PLACE,
            itemType = ItemType.IMAGE,
            confirmed = false,
        )
        given(itemService.list(42, ItemFilter.BOOKMARKED, null, 20, condition))
            .willReturn(ItemCardPage(count = 1, items = listOf(card(55)), nextCursor = null))

        mockMvc.perform(
            authorized(get("/api/v1/items"))
                .param("filter", "BOOKMARKED")
                .param("includeUnfinished", "true")
                .param("category", "PLACE")
                .param("itemType", "IMAGE")
                .param("confirmed", "false"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items[0].itemId").value(55))
    }

    @Test
    fun `S-2 첫 페이지에 링크 이미지 미확인 개수를 준다`() {
        given(itemService.list(42, ItemFilter.ALL, null, 20)).willReturn(
            ItemCardPage(
                count = 48,
                items = listOf(card(55)),
                nextCursor = null,
                counts = ItemListCounts(link = 36, image = 12, unconfirmed = 5),
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.counts.link").value(36))
            .andExpect(jsonPath("$.data.counts.image").value(12))
            .andExpect(jsonPath("$.data.counts.unconfirmed").value(5))
    }

    @Test
    fun `S-2 카테고리 종류 확인 여부의 빈 값은 고르지 않은 것으로 본다`() {
        given(itemService.list(42, ItemFilter.ALL, null, 20))
            .willReturn(ItemCardPage(count = 1, items = listOf(card(55)), nextCursor = null))

        for (name in listOf("category", "itemType", "confirmed")) {
            mockMvc.perform(authorized(get("/api/v1/items")).param(name, ""))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.data.items[0].itemId").value(55))
        }
    }

    @Test
    fun `S-2 카테고리 종류 확인 여부가 정해진 값이 아니면 400 INVALID_INPUT 이다`() {
        val invalid = listOf(
            "category" to "UNKNOWN",
            "category" to "0",
            "itemType" to "VIDEO",
            "itemType" to "0",
            "confirmed" to "abc",
        )

        for ((name, value) in invalid) {
            mockMvc.perform(authorized(get("/api/v1/items")).param(name, value))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(itemService)
    }

    @Test
    fun `S-1 S-2 includeUnfinished 가 참 거짓이 아니면 400 INVALID_INPUT 이다`() {
        for (path in listOf("/api/v1/items/summary", "/api/v1/items")) {
            mockMvc.perform(authorized(get(path)).param("includeUnfinished", "abc"))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
    }

    @Test
    fun `S-1 미확인이 없으면 lastSavedAt 과 thumbnailUrl 은 null 이다`() {
        given(itemService.summary(42)).willReturn(ItemCollectionSummary(0, 0, 0, emptyList(), null, null))

        mockMvc.perform(authorized(get("/api/v1/items/summary")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.unconfirmed.lastSavedAt").value(null as Any?))
            .andExpect(jsonPath("$.data.unconfirmed.thumbnailUrl").value(null as Any?))
            .andExpect(jsonPath("$.data.recent").isEmpty)
    }

    @Test
    fun `S-15 인사이트는 카테고리와 개수와 썸네일을 준다`() {
        given(itemService.insight(42)).willReturn(
            ItemInsight(Category.PLACE, 5, listOf("https://img.example.com/1.png", "https://img.example.com/2.png")),
        )

        mockMvc.perform(authorized(get("/api/v1/items/insight")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.insight.category.code").value("PLACE"))
            .andExpect(jsonPath("$.data.insight.category.name").value("맛집·장소"))
            .andExpect(jsonPath("$.data.insight.count").value(5))
            .andExpect(jsonPath("$.data.insight.thumbnailUrls.length()").value(2))
            .andExpect(jsonPath("$.data.insight.thumbnailUrls[0]").value("https://img.example.com/1.png"))
    }

    @Test
    fun `S-15 보여 줄 인사이트가 없으면 404 가 아니라 200 이고 insight 는 null 이다`() {
        given(itemService.insight(42)).willReturn(null)

        mockMvc.perform(authorized(get("/api/v1/items/insight")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.insight").value(nullValue()))
    }

    @Test
    fun `S-2 목록은 필터 커서 크기를 넘기고 카드와 다음 커서를 준다`() {
        val next = ItemCursor(SAVED_AT, 54)
        given(itemService.list(42, ItemFilter.UNCONFIRMED, "abc", 2))
            .willReturn(ItemCardPage(count = null, items = listOf(card(55, title = null)), nextCursor = next))

        mockMvc.perform(
            authorized(get("/api/v1/items"))
                .param("filter", "UNCONFIRMED")
                .param("cursor", "abc")
                .param("size", "2"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.count").value(null as Any?))
            .andExpect(jsonPath("$.data.counts").value(nullValue()))
            .andExpect(jsonPath("$.data.items[0].itemId").value(55))
            .andExpect(jsonPath("$.data.items[0].cardType").value("C"))
            .andExpect(jsonPath("$.data.items[0].originalUrl").value("https://www.notion.so/55"))
            .andExpect(jsonPath("$.data.nextCursor").value(next.encode()))
    }

    @Test
    fun `S-2 필터와 크기를 주지 않으면 전체 20개다`() {
        given(itemService.list(42, ItemFilter.ALL, null, 20))
            .willReturn(ItemCardPage(count = 0, items = emptyList(), nextCursor = null))

        mockMvc.perform(authorized(get("/api/v1/items")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.count").value(0))
            .andExpect(jsonPath("$.data.nextCursor").value(null as Any?))
    }

    @Test
    fun `S-2 저장 시각이 받는 범위 밖인 커서는 500 이 아니라 400 INVALID_INPUT 이다`() {
        val cursor = ItemCursor(Instant.parse("+300000-01-01T00:00:00Z"), 55).encode()
        given(itemService.list(42, ItemFilter.ALL, cursor, 20)).willAnswer {
            ItemCursor.parse(cursor)
            ItemCardPage(count = null, items = emptyList(), nextCursor = null)
        }

        mockMvc.perform(authorized(get("/api/v1/items")).param("cursor", cursor))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-2 서비스가 잘못된 입력으로 거절하면 400 INVALID_INPUT 이다`() {
        given(itemService.list(42, ItemFilter.ALL, null, 51)).willThrow(AppException(CommonError.INVALID_INPUT))

        mockMvc.perform(authorized(get("/api/v1/items").param("size", "51")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-3 내용을 읽지 못한 저장물이면 contentUnreadable 이 참이다`() {
        given(itemService.detail(42, 55))
            .willReturn(detail(category = null).copy(linkOnly = true, contentUnreadable = true))

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.linkOnly").value(true))
            .andExpect(jsonPath("$.data.contentUnreadable").value(true))
    }

    @Test
    fun `S-12 정리 상태 확인은 쉼표로 이은 ID 의 카드와 확인이 필요한 정보 수를 준다`() {
        given(itemService.cardStatus(42, listOf(55, 54)))
            .willReturn(ItemCardStatus(items = listOf(card(55), card(54)), attentionCount = 3))

        mockMvc.perform(authorized(get("/api/v1/items/status")).param("ids", "55,54"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.items[0].itemId").value(55))
            .andExpect(jsonPath("$.data.items[0].processStatus").value("FAILED"))
            .andExpect(jsonPath("$.data.items[0].retrying").value(true))
            .andExpect(jsonPath("$.data.items[1].itemId").value(54))
            .andExpect(jsonPath("$.data.attentionCount").value(3))
    }

    @Test
    fun `S-12 ids 가 없거나 숫자가 아니거나 서비스가 거절하면 400 INVALID_INPUT 이다`() {
        given(itemService.cardStatus(42, emptyList())).willThrow(AppException(CommonError.INVALID_INPUT))

        for (query in listOf("", "?ids=", "?ids=41,abc")) {
            mockMvc.perform(authorized(get("/api/v1/items/status$query")))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
    }

    @Test
    fun `S-13 확인이 필요한 정보는 묶음 커서 크기를 넘기고 개수와 카드와 다시 정리 상태를 준다`() {
        val next = ItemCursor(SAVED_AT, 55)
        given(itemService.attention(42, AttentionGroup.RETRY, "abc", 1, 7)).willReturn(
            ItemAttentionPage(
                counts = ItemAttentionCounts(retry = 2, memo = 1),
                items = listOf(ItemAttention(card(55), ItemFailReason.TEMPORARY, ItemRetryState.AVAILABLE)),
                nextCursor = next,
            ),
        )

        mockMvc.perform(
            authorized(get("/api/v1/items/attention"))
                .param("group", "RETRY")
                .param("cursor", "abc")
                .param("size", "1")
                .param("batchId", "7"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.counts.retry").value(2))
            .andExpect(jsonPath("$.data.counts.memo").value(1))
            .andExpect(jsonPath("$.data.items[0].card.itemId").value(55))
            .andExpect(jsonPath("$.data.items[0].failReason").value("TEMPORARY"))
            .andExpect(jsonPath("$.data.items[0].retry").value("AVAILABLE"))
            .andExpect(jsonPath("$.data.nextCursor").value(next.encode()))
    }

    @Test
    fun `S-13 크기를 주지 않으면 20개이고 이어 받는 페이지의 counts 와 메모 묶음의 failReason 은 null 이다`() {
        given(itemService.attention(42, AttentionGroup.MEMO, null, 20, null)).willReturn(
            ItemAttentionPage(null, listOf(ItemAttention(card(55), null, ItemRetryState.HIDDEN)), nextCursor = null),
        )

        mockMvc.perform(authorized(get("/api/v1/items/attention")).param("group", "MEMO"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.counts").value(nullValue()))
            .andExpect(jsonPath("$.data.items[0].failReason").value(nullValue()))
            .andExpect(jsonPath("$.data.items[0].retry").value("HIDDEN"))
            .andExpect(jsonPath("$.data.nextCursor").value(nullValue()))
    }

    @Test
    fun `S-14 모두 다시 정리는 202 와 받아들인 수와 다시 정리 한도를 준다`() {
        given(itemService.retryAll(42)).willReturn(ItemRetryAllResult(120, ItemDailyLimit(2, 5, SAVED_AT)))

        mockMvc.perform(authorized(post("/api/v1/items/retry-all")))
            .andExpect(status().isAccepted)
            .andExpect(jsonPath("$.data.acceptedCount").value(120))
            .andExpect(jsonPath("$.data.retryLimit.used").value(2))
            .andExpect(jsonPath("$.data.retryLimit.limit").value(5))
            .andExpect(jsonPath("$.data.retryLimit.resetAt").value(SAVED_AT.toString()))
    }

    @Test
    fun `S-13 group 이 없거나 정해진 값이 아니면 400 INVALID_INPUT 이다`() {
        for (query in listOf("", "?group=", "?group=ALL", "?group=0")) {
            mockMvc.perform(authorized(get("/api/v1/items/attention$query")))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(itemService)
    }

    @Test
    fun `S-3 상세는 원문 주소와 화면 상태를 준다`() {
        given(itemService.detail(42, 55)).willReturn(
            ItemDetail(
                itemId = 55,
                itemType = ItemType.LINK,
                title = "주말 브런치 맛집 정리",
                summary = "성수동 브런치 가게 세 곳을 비교한 영상이다.",
                thumbnailUrl = null,
                platform = Platform.YOUTUBE,
                platformName = "유튜브",
                savedAt = SAVED_AT,
                originalUrl = "https://www.youtube.com/watch?v=abc123&t=90",
                confirmed = false,
                bookmarked = true,
                memo = "주말에 갈 곳",
                category = Category.PLACE,
                processStatus = ProcessStatus.FAILED,
                failReason = ItemFailReason.TEMPORARY,
                retry = ItemRetryState.AVAILABLE,
                linkOnly = false,
                contentUnreadable = false,
                reclassify = ItemReclassifyState.HIDDEN,
                reclassifyResult = null,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.itemId").value(55))
            .andExpect(jsonPath("$.data.title").value("주말 브런치 맛집 정리"))
            .andExpect(jsonPath("$.data.summary").value("성수동 브런치 가게 세 곳을 비교한 영상이다."))
            .andExpect(jsonPath("$.data.thumbnailUrl").value(null as Any?))
            .andExpect(jsonPath("$.data.platform").value("YOUTUBE"))
            .andExpect(jsonPath("$.data.platformName").value("유튜브"))
            .andExpect(jsonPath("$.data.savedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.originalUrl").value("https://www.youtube.com/watch?v=abc123&t=90"))
            .andExpect(jsonPath("$.data.confirmed").value(false))
            .andExpect(jsonPath("$.data.bookmarked").value(true))
            .andExpect(jsonPath("$.data.memo").value("주말에 갈 곳"))
            .andExpect(jsonPath("$.data.category.code").value("PLACE"))
            .andExpect(jsonPath("$.data.category.name").value("맛집·장소"))
            .andExpect(jsonPath("$.data.processStatus").value("FAILED"))
            .andExpect(jsonPath("$.data.failReason").value("TEMPORARY"))
            .andExpect(jsonPath("$.data.retry").value("AVAILABLE"))
            .andExpect(jsonPath("$.data.linkOnly").value(false))
            .andExpect(jsonPath("$.data.contentUnreadable").value(false))
            .andExpect(jsonPath("$.data.reclassify").value("HIDDEN"))
            .andExpect(jsonPath("$.data.reclassifyResult").value(null as Any?))
    }

    @Test
    fun `S-3 재분류가 못 찾음으로 끝났고 메모를 고치지 않았으면 MEMO_NOT_CHANGED 와 NOT_FOUND 다`() {
        given(itemService.detail(42, 55)).willReturn(
            detail(category = null).copy(
                reclassify = ItemReclassifyState.MEMO_NOT_CHANGED,
                reclassifyResult = LastReclassifyResult.NOT_FOUND,
            ),
        )

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.reclassify").value("MEMO_NOT_CHANGED"))
            .andExpect(jsonPath("$.data.reclassifyResult").value("NOT_FOUND"))
    }

    @Test
    fun `S-3 요약이 없는 저장물의 summary 는 null 이다`() {
        given(itemService.detail(42, 55)).willReturn(detail(category = null).copy(summary = null))

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.summary").value(null as Any?))
    }

    @Test
    fun `S-3 미분류 저장물의 category 는 null 이다`() {
        given(itemService.detail(42, 55)).willReturn(detail(category = null))

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.category").value(null as Any?))
    }

    @Test
    fun `S-3 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        given(itemService.detail(42, 55)).willThrow(AppException(ItemError.ITEM_NOT_FOUND))

        mockMvc.perform(authorized(get("/api/v1/items/55")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-8 카테고리 목록은 코드와 이름을 받은 순서대로 준다`() {
        given(itemService.categories()).willReturn(listOf(Category.PLACE, Category.ETC))

        mockMvc.perform(authorized(get("/api/v1/categories")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.categories[0].code").value("PLACE"))
            .andExpect(jsonPath("$.data.categories[0].name").value("맛집·장소"))
            .andExpect(jsonPath("$.data.categories[1].code").value("ETC"))
            .andExpect(jsonPath("$.data.categories[1].name").value("기타"))
    }

    @Test
    fun `S-8 탈퇴한 회원의 남은 액세스 토큰으로 카테고리 목록을 부르면 401 AUTH_UNAUTHORIZED 다`() {
        willThrow(AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴")).given(memberStatusService).requireActive(77)

        mockMvc.perform(get("/api/v1/categories").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(77)}"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `S-2 목록의 filter 를 순서 번호로 보내면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/items").param("filter", "0")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(itemService)
    }

    @Test
    fun `S-2 목록의 filter 가 정해진 값이 아니면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/items").param("filter", "UNCLASSIFIED")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-4 원문 열기는 모르는 entryPath 도 받아들인다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"HOME"}"""))
            .andExpectAccepted()
    }

    @Test
    fun `S-4 원문 열기에 entryPath 가 없으면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("{}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-11 조회 기록에 entryPath 가 없으면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/view")).json("""{"entryPath":null}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-11 조회 기록은 모르는 entryPath 도 받아들인다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/view")).json("""{"entryPath":"SEARCH"}"""))
            .andExpectAccepted()
    }

    @Test
    fun `S-6 memo 키가 없으면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("{}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-6 memo 가 null 이면 지우기 요청으로 넘기고 null 을 준다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":null}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memo").value(nullValue()))

        verify(itemService).writeMemo(42, 55, null)
    }

    @Test
    fun `S-6 메모를 쓰면 저장된 메모를 준다`() {
        given(itemService.writeMemo(42, 55, "  주말에 갈 곳 ")).willReturn("주말에 갈 곳")

        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":"  주말에 갈 곳 "}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memo").value("주말에 갈 곳"))
    }

    @Test
    fun `S-6 200자를 넘으면 400 ITEM_MEMO_TOO_LONG 이다`() {
        given(itemService.writeMemo(42, 55, "긴 메모")).willThrow(AppException(ItemError.ITEM_MEMO_TOO_LONG))

        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":"긴 메모"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("ITEM_MEMO_TOO_LONG"))
    }

    @Test
    fun `S-6 정리 전 · 정리 중이면 409 ITEM_MEMO_NOT_EDITABLE 이다`() {
        given(itemService.writeMemo(42, 55, "메모")).willThrow(AppException(ItemError.ITEM_MEMO_NOT_EDITABLE))

        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":"메모"}"""))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ITEM_MEMO_NOT_EDITABLE"))
    }

    @Test
    fun `S-6 필수 약관 동의가 남았으면 403 AUTH_TERMS_AGREEMENT_REQUIRED 다`() {
        given(itemService.writeMemo(42, 55, "메모"))
            .willThrow(AppException(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED))

        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":"메모"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("AUTH_TERMS_AGREEMENT_REQUIRED"))
    }

    @Test
    fun `S-6 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        given(itemService.writeMemo(42, 55, "메모")).willThrow(AppException(ItemError.ITEM_NOT_FOUND))

        mockMvc.perform(authorized(post("/api/v1/items/55/memo")).json("""{"memo":"메모"}"""))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-7 없는 카테고리를 고르면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/category")).json("""{"category":"MUSIC"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-7 카테고리를 이름 대신 순서 번호(숫자 · 숫자 문자열)로 보내면 400 INVALID_INPUT 이고 바꾸지 않는다`() {
        listOf("""{"category":0}""", """{"category":"0"}""").forEach { body ->
            mockMvc.perform(authorized(post("/api/v1/items/55/category")).json(body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }

        verifyNoInteractions(itemService)
    }

    @Test
    fun `S-7 카테고리를 고르면 고른 카테고리의 코드와 이름을 준다`() {
        given(itemService.chooseCategory(42, 55, Category.PLACE)).willReturn(Category.PLACE)

        mockMvc.perform(authorized(post("/api/v1/items/55/category")).json("""{"category":"PLACE"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.category.code").value("PLACE"))
            .andExpect(jsonPath("$.data.category.name").value(Category.PLACE.displayName))
    }

    @Test
    fun `S-7 정리 전 · 정리 중이면 409 ITEM_CATEGORY_NOT_EDITABLE 이다`() {
        given(itemService.chooseCategory(42, 55, Category.PLACE))
            .willThrow(AppException(ItemError.ITEM_CATEGORY_NOT_EDITABLE))

        mockMvc.perform(authorized(post("/api/v1/items/55/category")).json("""{"category":"PLACE"}"""))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ITEM_CATEGORY_NOT_EDITABLE"))
    }

    @Test
    fun `S-7 필수 약관 동의가 남았으면 403 AUTH_TERMS_AGREEMENT_REQUIRED 다`() {
        given(itemService.chooseCategory(42, 55, Category.PLACE))
            .willThrow(AppException(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED))

        mockMvc.perform(authorized(post("/api/v1/items/55/category")).json("""{"category":"PLACE"}"""))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("AUTH_TERMS_AGREEMENT_REQUIRED"))
    }

    @Test
    fun `S-7 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        given(itemService.chooseCategory(42, 55, Category.PLACE)).willThrow(AppException(ItemError.ITEM_NOT_FOUND))

        mockMvc.perform(authorized(post("/api/v1/items/55/category")).json("""{"category":"PLACE"}"""))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-9 재분류를 받아들이면 202 와 재분류 중 · 오늘 재분류 한도를 준다`() {
        given(itemService.reclassify(42, 55)).willReturn(
            ItemReclassifyResult(ItemReclassifyState.IN_PROGRESS, ItemDailyLimit(2, 5, RESET_AT)),
        )

        mockMvc.perform(authorized(post("/api/v1/items/55/reclassify")))
            .andExpect(status().isAccepted)
            .andExpect(jsonPath("$.data.reclassify").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.data.reclassifyLimit.used").value(2))
            .andExpect(jsonPath("$.data.reclassifyLimit.limit").value(5))
            .andExpect(jsonPath("$.data.reclassifyLimit.resetAt").value("2026-12-12T15:00:00Z"))
    }

    @Test
    fun `S-9 재분류할 수 없는 저장물이면 409 ITEM_RECLASSIFY_NOT_ALLOWED 다`() {
        given(itemService.reclassify(42, 55)).willThrow(AppException(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED))

        mockMvc.perform(authorized(post("/api/v1/items/55/reclassify")))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ITEM_RECLASSIFY_NOT_ALLOWED"))
    }

    @Test
    fun `S-9 오늘 재분류를 다 썼으면 429 ITEM_RECLASSIFY_LIMIT_EXCEEDED 다`() {
        given(itemService.reclassify(42, 55)).willThrow(AppException(ItemError.ITEM_RECLASSIFY_LIMIT_EXCEEDED))

        mockMvc.perform(authorized(post("/api/v1/items/55/reclassify")))
            .andExpect(status().isTooManyRequests)
            .andExpect(jsonPath("$.code").value("ITEM_RECLASSIFY_LIMIT_EXCEEDED"))
    }

    @Test
    fun `S-9 외부 AI 전송 동의를 철회했으면 403 AUTH_TERMS_AGREEMENT_REQUIRED 다`() {
        given(itemService.reclassify(42, 55)).willThrow(AppException(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED))

        mockMvc.perform(authorized(post("/api/v1/items/55/reclassify")))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("AUTH_TERMS_AGREEMENT_REQUIRED"))
    }

    @Test
    fun `S-9 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        given(itemService.reclassify(42, 55)).willThrow(AppException(ItemError.ITEM_NOT_FOUND))

        mockMvc.perform(authorized(post("/api/v1/items/55/reclassify")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-10 저장물을 지우면 204 이고 본문이 없다`() {
        mockMvc.perform(authorized(delete("/api/v1/items/55")))
            .andExpect(status().isNoContent)
            .andExpect(content().string(""))

        then(itemService).should().delete(42, 55)
    }

    @Test
    fun `S-10 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        willThrow(AppException(ItemError.ITEM_NOT_FOUND)).given(itemService).delete(42, 55)

        mockMvc.perform(authorized(delete("/api/v1/items/55")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `저장물 ID 가 숫자가 아니면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(get("/api/v1/items/abc")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `토큰이 없으면 401 이다`() {
        mockMvc.perform(get("/api/v1/items/summary"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `S-4 원문 열기는 들어온 곳을 넘기고 204 다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"CHAT"}"""))
            .andExpect(status().isNoContent)

        verify(itemService).open(42, 55, "CHAT")
    }

    @Test
    fun `S-4 원문 열기는 채팅 답변 번호를 함께 넘긴다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"CHAT","messageId":7}"""))
            .andExpect(status().isNoContent)

        verify(itemService).open(42, 55, "CHAT", 7)
    }

    @Test
    fun `S-4 답변 번호가 null 이면 없는 것과 같다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"CHAT","messageId":null}"""))
            .andExpect(status().isNoContent)

        verify(itemService).open(42, 55, "CHAT", null)
    }

    @Test
    fun `S-4 답변 번호가 숫자가 아니면 400 INVALID_INPUT 이다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"CHAT","messageId":"abc"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `S-4 모르는 entryPath 도 받은 그대로 넘긴다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"HOME"}"""))
            .andExpect(status().isNoContent)

        verify(itemService).open(42, 55, "HOME")
    }

    @Test
    fun `S-4 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        willThrow(AppException(ItemError.ITEM_NOT_FOUND)).given(itemService).open(42, 55, "DETAIL")

        mockMvc.perform(authorized(post("/api/v1/items/55/open")).json("""{"entryPath":"DETAIL"}"""))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-5 북마크 켜기는 204 다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/bookmark")))
            .andExpect(status().isNoContent)

        verify(itemService).bookmark(42, 55)
    }

    @Test
    fun `S-5 북마크 끄기는 204 다`() {
        mockMvc.perform(authorized(delete("/api/v1/items/55/bookmark")))
            .andExpect(status().isNoContent)

        verify(itemService).unbookmark(42, 55)
    }

    @Test
    fun `S-5 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        willThrow(AppException(ItemError.ITEM_NOT_FOUND)).given(itemService).bookmark(42, 55)

        mockMvc.perform(authorized(post("/api/v1/items/55/bookmark")))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    @Test
    fun `S-11 조회 기록은 들어온 곳을 넘기고 204 다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/view")).json("""{"entryPath":"COLLECTION"}"""))
            .andExpect(status().isNoContent)

        verify(itemService).view(42, 55, "COLLECTION", null)
    }

    @Test
    fun `S-11 조회 기록은 채팅 답변 번호를 함께 넘긴다`() {
        mockMvc.perform(authorized(post("/api/v1/items/55/view")).json("""{"entryPath":"CHAT","messageId":7}"""))
            .andExpect(status().isNoContent)

        verify(itemService).view(42, 55, "CHAT", 7)
    }

    @Test
    fun `S-11 내 저장물이 아니면 404 ITEM_NOT_FOUND 다`() {
        willThrow(AppException(ItemError.ITEM_NOT_FOUND)).given(itemService).view(42, 55, "COLLECTION")

        mockMvc.perform(authorized(post("/api/v1/items/55/view")).json("""{"entryPath":"COLLECTION"}"""))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"))
    }

    private fun card(id: Long, title: String? = "브런치", thumbnailUrl: String? = "https://img.example.com/$id.png") =
        ItemCard(
            id,
            title,
            thumbnailUrl,
            Platform.NOTION,
            SAVED_AT,
            "주말",
            confirmed = false,
            bookmarked = true,
            originalUrl = "https://www.notion.so/$id",
            platformName = "노션",
            category = Category.PLACE,
            processStatus = ProcessStatus.FAILED,
            retrying = true,
        )

    private fun detail(category: Category?) = ItemDetail(
        itemId = 55,
        itemType = ItemType.LINK,
        title = "제목",
        summary = null,
        thumbnailUrl = null,
        platform = Platform.BLOG,
        platformName = "example",
        savedAt = SAVED_AT,
        originalUrl = "https://blog.example.com/1",
        confirmed = false,
        bookmarked = false,
        memo = null,
        category = category,
        processStatus = ProcessStatus.DONE,
        failReason = null,
        retry = ItemRetryState.HIDDEN,
        linkOnly = false,
        contentUnreadable = false,
        reclassify = ItemReclassifyState.AVAILABLE,
        reclassifyResult = null,
    )

    private fun authorized(request: MockHttpServletRequestBuilder) =
        request.header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}")

    private fun MockHttpServletRequestBuilder.json(body: String) = contentType(MediaType.APPLICATION_JSON).content(body)

    /** 요청을 받아들인다: 그 API 의 성공 응답(2xx)이다. 4xx · 500 이면 실패한다. */
    private fun ResultActions.andExpectAccepted() = andExpect {
        val status = HttpStatus.valueOf(it.response.status)
        assertTrue(status.is2xxSuccessful, "status=$status")
    }

    companion object {
        private val SAVED_AT = Instant.parse("2026-12-12T03:00:00Z")
        private val RESET_AT = Instant.parse("2026-12-12T15:00:00Z")
    }
}
