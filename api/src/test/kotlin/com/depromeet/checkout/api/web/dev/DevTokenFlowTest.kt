package com.depromeet.checkout.api.web.dev

import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import javax.sql.DataSource

/** 발급한 테스트 토큰이 실제 DB · 실제 인증에서 쓰이는지 본다. */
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
class DevTokenFlowTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var dataSource: DataSource

    private var memberId: Long = 0

    @AfterEach
    fun cleanDatabase() {
        dataSource.connection.use { connection ->
            listOf(
                "delete from analytics.behavior_event where member_id = ?",
                "delete from refresh_token where member_id = ?",
                "delete from member_credential where member_id = ?",
                "delete from member where id = ?",
            ).forEach { sql ->
                connection.prepareStatement(sql).use {
                    it.setLong(1, memberId)
                    it.executeUpdate()
                }
            }
        }
    }

    @Test
    fun `발급한 토큰으로 내 정보를 보고 탈퇴할 수 있다`() {
        val issued = mockMvc.perform(post("/api/v1/dev/tokens").param("tester", "5"))
            .andExpect(status().isOk)
            .andReturn().response.contentAsString
        memberId = JsonPath.read<Number>(issued, "$.data.memberId").toLong()
        val authorization = "Bearer " + JsonPath.read<String>(issued, "$.data.accessToken")

        mockMvc.perform(get("/api/v1/members/me").header("Authorization", authorization))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.nickname").value("테스터5"))
            .andExpect(jsonPath("$.data.termsAgreementRequired").value(false))
            .andExpect(jsonPath("$.data.aiTransferAgreed").value(true))
        mockMvc.perform(
            delete("/api/v1/members/me").header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON).content("""{"reasons":["ITEMS_POORLY_ORGANIZED"]}"""),
        ).andExpect(status().isNoContent)
    }
}
