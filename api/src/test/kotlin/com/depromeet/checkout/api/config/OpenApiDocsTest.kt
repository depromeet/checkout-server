package com.depromeet.checkout.api.config

import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.hasItems
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** 웹이 보고 붙는 Swagger 문서(/v3/api-docs)에 가져오기 · 컬렉션 API 계약이 올라가는지 본다. */
@SpringBootTest(
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
    ],
)
@AutoConfigureMockMvc
@Import(PostgreSqlContainerConfiguration::class)
class OpenApiDocsTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Test
    fun `가져오기 I-1 ~ I-5 와 컬렉션 S-1 ~ S-11 이 Swagger 문서에 모두 있다`() {
        val result = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk)

        CONTRACT.forEach { (path, method) ->
            result.andExpect(jsonPath("$.paths['$path'].$method").exists())
        }
    }

    @Test
    fun `개발용 묶음을 맨 위에 두고 애플 · 카카오 로그인 링크를 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(jsonPath("$.tags[0].name").value("개발용"))
            .andExpect(jsonPath("$.tags[0].description").value(containsString("(/api/v1/dev/apple/login)")))
            .andExpect(jsonPath("$.tags[0].description").value(containsString("(/api/v1/dev/kakao/login)")))
            .andExpect(jsonPath("$.paths['/api/v1/dev/tokens'].post.tags[0]").value("개발용"))
            .andExpect(jsonPath("$.paths['/api/v1/dev/tokens'].post.parameters[0].schema.enum.length()").value(5))
            .andExpect(jsonPath("$.paths['/api/v1/dev/apple/callback']").doesNotExist())
            .andExpect(jsonPath("$.paths['/api/v1/dev/kakao/callback']").doesNotExist())
            .andExpect(jsonPath("$.paths['/api/v1/dev/members/me/daily-limits/reset'].post").exists())
            .andExpect(jsonPath("$.paths['/api/v1/dev/members/me/daily-limits/reset'].post.parameters").doesNotExist())
    }

    @Test
    fun `I-1 링크 저장은 새로 저장한 201 과 이미 저장한 200 응답을 모두 문서에 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(jsonPath("$.paths['/api/v1/items'].post.responses.201.content").exists())
            .andExpect(jsonPath("$.paths['/api/v1/items'].post.responses.200.content").exists())
    }

    @Test
    fun `정리 상태 카드는 메모 안내와 재분류 중 여부를 참거짓으로 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(jsonPath("$.components.schemas.ImportCardResponse.properties.memoNeeded.type").value("boolean"))
            .andExpect(
                jsonPath("$.components.schemas.ImportCardResponse.properties.reclassifying.type").value("boolean"),
            )
    }

    @Test
    fun `정리 상태 카드는 컬렉션에 들어가 있는지를 참거짓으로 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(
                jsonPath("$.components.schemas.ImportCardResponse.properties.inCollection.type").value("boolean"),
            )
    }

    @Test
    fun `정리 상태 카드 · 저장물 카드 · 상세는 화면에 보이는 플랫폼 이름을 보인다`() {
        val schemas = "$.components.schemas"
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(jsonPath("$schemas.ImportCardResponse.properties.platformName").exists())
            .andExpect(jsonPath("$schemas.ItemCardResponse.properties.platformName").exists())
            .andExpect(jsonPath("$schemas.ItemDetailResponse.properties.platformName").exists())
    }

    @Test
    fun `S-3 상세는 마지막 재분류 결과를 못 찾음 · 분류 중 오류로 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(
                jsonPath("$.components.schemas.ItemDetailResponse.properties.reclassifyResult.enum")
                    .value(contains("NOT_FOUND", "ERROR")),
            )
    }

    @Test
    fun `S-7 카테고리 직접 고르기의 category 는 필수로 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(jsonPath("$.components.schemas.ItemCategoryRequest.required", hasItem("category")))
    }

    @Test
    fun `S-1 미확인 썸네일은 null 일 수 있는 문자열 하나로 보인다`() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(
                jsonPath(
                    "$.components.schemas.ItemUnconfirmedSummaryResponse.properties.thumbnailUrl.type",
                    hasItems("string", "null"),
                ),
            )
            .andExpect(
                jsonPath("$.components.schemas.ItemUnconfirmedSummaryResponse.properties.thumbnailUrls").doesNotExist(),
            )
    }

    @Test
    fun `S-6 응답 classification 과 S-3 reclassify 는 정한 값만 보인다`() {
        val schemas = "$.components.schemas"
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(
                jsonPath(
                    "$schemas.ItemMemoResponse.properties.classification.enum",
                    contains("STARTED", "LIMIT_REACHED", "NONE"),
                ),
            )
            .andExpect(
                jsonPath(
                    "$schemas.ItemDetailResponse.properties.reclassify.enum",
                    contains("HIDDEN", "NOT_READY", "IN_PROGRESS"),
                ),
            )
    }

    companion object {
        private val CONTRACT = listOf(
            "/api/v1/items" to "post", // I-1
            "/api/v1/import/items" to "get", // I-2
            "/api/v1/items/{itemId}/retry" to "post", // I-3
            "/api/v1/import/limits" to "get", // I-4
            "/api/v1/import/items/status" to "get", // I-5
            "/api/v1/import/links/check" to "post", // I-6
            "/api/v1/import/batches" to "post", // I-7
            "/api/v1/import/batches/current" to "get", // I-8
            "/api/v1/import/batches/{batchId}/confirm" to "post", // I-9
            "/api/v1/items/summary" to "get", // S-1
            "/api/v1/items/insight" to "get", // S-15
            "/api/v1/items" to "get", // S-2
            "/api/v1/items/{itemId}" to "get", // S-3
            "/api/v1/items/{itemId}/open" to "post", // S-4
            "/api/v1/items/{itemId}/bookmark" to "post", // S-5 켜기
            "/api/v1/items/{itemId}/bookmark" to "delete", // S-5 끄기
            "/api/v1/items/{itemId}/memo" to "post", // S-6
            "/api/v1/items/{itemId}/category" to "post", // S-7
            "/api/v1/categories" to "get", // S-8
            "/api/v1/items/{itemId}/reclassify" to "post", // S-9
            "/api/v1/items/{itemId}" to "delete", // S-10
            "/api/v1/items/{itemId}/view" to "post", // S-11
            "/api/v1/items/status" to "get", // S-12
            "/api/v1/items/attention" to "get", // S-13
            "/api/v1/items/retry-all" to "post", // S-14
        )
    }
}
