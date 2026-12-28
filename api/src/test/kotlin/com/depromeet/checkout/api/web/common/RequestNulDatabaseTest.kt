package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.Base64
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * 요청 본문 문자열의 NUL 문자(U+0000)가 실제 앱 · 실제 PostgreSQL 까지 가는 경로에서 400 `INVALID_INPUT`이 되는지.
 * PostgreSQL 은 NUL 이 든 문자열을 저장하지 못한다. 입구에서 막지 않으면 저장할 때 DB 예외가 나 500 이 된다.
 * 컨트롤러 테스트는 서비스를 대역으로 바꿔 DB 까지 가지 않으므로 여기서 확인한다.
 */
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
class RequestNulDatabaseTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var dataSource: DataSource

    private var memberId: Long = 0

    @BeforeEach
    fun signUp() {
        val now = Instant.now()
        val member = memberRepository.save(Member.create("나현", null, now))
        memberId = member.id!!
        val terms = TermsType.entries.associateWith { it.currentVersion }
        memberRepository.appendTermsAgreements(memberId, member.newTermsAgreements(terms, now), now)
    }

    /** 이 테스트가 만든 회원과 그 회원의 데이터를 지운다. api 테스트에는 `JdbcTemplate`(`DatabaseCleaner`)이 없어 JDBC 로 지운다. */
    @AfterEach
    fun cleanDatabase() {
        listOf(
            "delete from analytics.behavior_event where member_id = ?",
            "delete from chat_message where chat_id in (select id from chat where member_id = ?)",
            "delete from chat where member_id = ?",
            "delete from processing_job where saved_item_id in (select id from saved_item where member_id = ?)",
            "delete from saved_item where member_id = ?",
            "delete from member where id = ?",
        ).forEach { update(it, memberId) }
    }

    @Test
    fun `I-1 링크의 경로에 NUL 이 있으면 400 INVALID_INPUT 이고 저장하지 않는다`() {
        mockMvc.perform(json(post("/api/v1/items"), """{"url":"https://example.com/a\u0000b"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        assertEquals(0L, savedItemCount())
    }

    @Test
    fun `I-1 링크의 쿼리에 NUL 이 있으면 400 INVALID_INPUT 이고 저장하지 않는다`() {
        mockMvc.perform(json(post("/api/v1/items"), """{"url":"https://example.com/a?q=\u0000"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        assertEquals(0L, savedItemCount())
    }

    @Test
    fun `I-1 메모에 NUL 이 있으면 400 INVALID_INPUT 이고 저장하지 않는다`() {
        mockMvc.perform(
            json(post("/api/v1/items"), """{"url":"https://example.com/a","memo":"주말\u0000에"}"""),
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        assertEquals(0L, savedItemCount())
    }

    @Test
    fun `S-6 메모에 NUL 이 있으면 400 INVALID_INPUT 이고 메모를 바꾸지 않는다`() {
        val itemId = saveItem()
        // 메모는 정리가 끝난(완료 · 실패) 저장물에만 쓸 수 있다. 워커를 껐으므로 정리 실패로 바꿔 둔다.
        update("update saved_item set process_status = 'FAILED' where id = ?", itemId)

        mockMvc.perform(json(post("/api/v1/items/$itemId/memo"), """{"memo":"주말\u0000에"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        assertEquals(listOf<Any?>(null), column("select memo from saved_item where id = ?", itemId))
    }

    @Test
    fun `C-2 질문에 NUL 이 있으면 400 INVALID_INPUT 이고 메시지를 저장하지 않는다`() {
        saveItem()

        mockMvc.perform(json(post("/api/v1/chats/current/messages"), """{"content":"회의록\u0000 찾아 줘"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        assertEquals(
            listOf<Any?>(0L),
            column(
                "select count(*) from chat_message m join chat c on c.id = m.chat_id where c.member_id = ?",
                memberId,
            ),
        )
    }

    @Test
    fun `I-1 한글 · 이모지 · 줄바꿈 · 탭이 든 메모는 그대로 저장한다`() {
        mockMvc.perform(
            json(post("/api/v1/items"), """{"url":"https://example.com/memo","memo":"주말에 갈 곳 🏕️\n둘째 줄\t탭"}"""),
        )
            .andExpect(status().isCreated)

        assertEquals(
            listOf<Any?>("주말에 갈 곳 🏕️\n둘째 줄\t탭"),
            column("select memo from saved_item where member_id = ?", memberId),
        )
    }

    @Test
    fun `I-5 ids 에 빈 원소가 있으면 400 INVALID_INPUT 이다`() {
        val itemId = saveItem()

        mockMvc.perform(authorized(get("/api/v1/import/items/status").param("ids", "$itemId,,99999")))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    private fun saveItem(): Long {
        val body = mockMvc.perform(json(post("/api/v1/items"), """{"url":"https://example.com/saved"}"""))
            .andExpect(status().isCreated)
            .andReturn().response.contentAsString
        return Regex("\"itemId\":(\\d+)").find(body)!!.groupValues[1].toLong()
    }

    private fun savedItemCount(): Long =
        column("select count(*) from saved_item where member_id = ?", memberId).single() as Long

    private fun update(sql: String, id: Long) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use {
                it.setLong(1, id)
                it.executeUpdate()
            }
        }
    }

    private fun column(sql: String, id: Long): List<Any?> = dataSource.connection.use { connection ->
        connection.prepareStatement(sql).use { statement ->
            statement.setLong(1, id)
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(rows.getObject(1)) }
            }
        }
    }

    private fun json(request: MockHttpServletRequestBuilder, body: String): MockHttpServletRequestBuilder =
        authorized(request).contentType(MediaType.APPLICATION_JSON).content(body)

    private fun authorized(request: MockHttpServletRequestBuilder): MockHttpServletRequestBuilder =
        request.header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(memberId, issuedAt = Instant.now())}")

    companion object {
        /** [TestJwt.KEY] 와 같은 키. 앱의 실제 토큰 검증기가 [TestJwt.token] 을 받아들이게 한다. */
        @JvmStatic
        @DynamicPropertySource
        fun jwtSecret(registry: DynamicPropertyRegistry) {
            registry.add("jwt.secret") { Base64.getEncoder().encodeToString(TestJwt.KEY.encoded) }
        }
    }
}
