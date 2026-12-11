package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmPurpose
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ItemSearchTest {
    private val clock = FixedClock(Instant.parse("2026-12-04T03:00:00Z"))
    private val items = FakeSavedItemRepository()
    private val embeddingClient = FakeEmbeddingClient(vectorOf = { QUERY })
    private val usages = FakeLlmUsageRepository()
    private val service = itemService(
        items = items,
        embeddingClient = embeddingClient,
        usages = usages,
        searchSettings = ItemSearchSettings(minSimilarity = 0.5),
        clock = clock,
    )

    @Test
    fun `기준값을 넘는 내 저장물을 관련도순으로 돌려준다`() {
        val far = itemWithVector(floatArrayOf(0.6f, 0.8f))
        val near = itemWithVector(floatArrayOf(1f, 0.1f))
        itemWithVector(floatArrayOf(0f, 1f))

        val hits = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10)

        assertEquals(listOf(near.id, far.id), hits.map { it.item.id })
        assertTrue(hits.first().similarity > hits.last().similarity)
    }

    @Test
    fun `다른 회원의 저장물은 나오지 않는다`() {
        itemWithVector(floatArrayOf(1f, 0f), memberId = OTHER)

        val hits = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10)

        assertTrue(hits.isEmpty())
    }

    @Test
    fun `지운 저장물은 나오지 않는다`() {
        val item = itemWithVector(floatArrayOf(1f, 0f))
        items.delete(item.id!!, clock.instant())

        val hits = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10)

        assertTrue(hits.isEmpty())
    }

    @Test
    fun `벡터를 읽은 뒤 그사이 지운 저장물은 나오지 않는다`() {
        val kept = itemWithVector(floatArrayOf(1f, 0f))
        val deleted = itemWithVector(floatArrayOf(1f, 0.1f))
        items.afterFindEmbeddings = { items.delete(deleted.id!!, clock.instant()) }

        val hits = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10)

        assertEquals(listOf(kept.id), hits.map { it.item.id })
    }

    @Test
    fun `최대 개수까지만 돌려준다`() {
        repeat(3) { itemWithVector(floatArrayOf(1f, 0f)) }

        val hits = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 2)

        assertEquals(2, hits.size)
    }

    @Test
    fun `찾은 저장물의 주제어를 함께 준다`() {
        val item = itemWithVector(floatArrayOf(1f, 0f))
        items.replaceKeywords(item.id!!, listOf("성수동", "카페"), clock.instant())

        val hit = service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10).single()

        assertEquals(listOf("성수동", "카페"), hit.keywords)
    }

    @Test
    fun `질문 벡터는 검색 질문으로 만들고 답변 메시지 번호로 사용량을 기록한다`() {
        service.searchRelated(MEMBER, "성수동 카페", chatMessageId = 5, limit = 10)

        val request = embeddingClient.requests.single()
        assertEquals(EmbeddingTask.QUERY, request.task)
        assertEquals("성수동 카페", request.text)
        val usage = usages.all().single()
        assertEquals(LlmPurpose.EMBED, usage.purpose)
        assertEquals(5, usage.chatMessageId)
    }

    private fun itemWithVector(vector: FloatArray, memberId: Long = MEMBER): SavedItem {
        val item = items.put(savedItem(memberId = memberId, summary = "요약"))
        items.saveEmbedding(SavedItemEmbedding(item.id!!, memberId, vector, "fake-embedding", 0, clock.instant()))
        return item
    }

    companion object {
        private const val MEMBER = 1L
        private const val OTHER = 2L
        private val QUERY = floatArrayOf(1f, 0f)
    }
}
