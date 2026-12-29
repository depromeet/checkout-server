package com.depromeet.checkout.core.item

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class FindMineTest {
    @Test
    fun `여러 개 찾기는 저장소가 다른 순서로 줘도 요청한 ID 순서로 준다`() {
        val fake = FakeSavedItemRepository()
        val ids = List(3) { fake.put(savedItem(memberId = MEMBER)).id!! }
        val requested = listOf(ids[1], ids[2], ids[0])
        // 가짜 저장소는 요청한 순서로 주지만 실제 저장소는 순서를 정하지 않는다.
        val repository = object : SavedItemRepository by fake {
            override fun findMineByIds(memberId: Long, ids: Collection<Long>): List<SavedItem> =
                fake.findMineByIds(memberId, ids).reversed()
        }

        val found = repository.findAllMine(MEMBER, requested)

        assertEquals(requested, found.map { it.id })
    }

    companion object {
        private const val MEMBER = 1L
    }
}
