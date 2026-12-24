package com.depromeet.checkout.infra.storage.postgresql.metric

import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JpaBehaviorEventRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var behaviorEventRepository: BehaviorEventRepository

    @Test
    fun `이벤트를 analytics 스키마에 이벤트 코드와 jsonb 속성으로 저장한다`() {
        behaviorEventRepository.save(
            BehaviorEvent(BehaviorEventName.ITEM_VIEWED, 1, mapOf("entryPath" to "CHAT"), NOW),
        )

        val row = jdbcTemplate.queryForMap(
            "select event_name, properties ->> 'entryPath' as entry_path from analytics.behavior_event",
        )
        assertEquals("item_viewed", row["event_name"])
        assertEquals("CHAT", row["entry_path"])
    }

    @Test
    fun `답변 번호를 jsonb 숫자로 저장한다`() {
        behaviorEventRepository.save(
            BehaviorEvent(
                BehaviorEventName.ITEM_ORIGINAL_OPENED,
                1,
                mapOf("entryPath" to "CHAT", "messageId" to 7L),
                NOW,
            ),
        )

        val row = jdbcTemplate.queryForMap(
            "select jsonb_typeof(properties -> 'messageId') as type, " +
                "(properties ->> 'messageId')::bigint as message_id from analytics.behavior_event",
        )
        assertEquals("number", row["type"])
        assertEquals(7L, row["message_id"])
    }

    @Test
    fun `그 시각 이후에 같은 회원의 같은 이벤트가 없으면 저장한다`() {
        val saved = behaviorEventRepository.saveIfAbsentSince(userActive(1, NOW), DAY_START)

        assertTrue(saved)
        assertEquals(1, count("user_active", 1))
    }

    @Test
    fun `그 시각 이후에 이미 있으면 저장하지 않는다`() {
        behaviorEventRepository.saveIfAbsentSince(userActive(1, DAY_START), DAY_START)

        val saved = behaviorEventRepository.saveIfAbsentSince(userActive(1, NOW), DAY_START)

        assertFalse(saved)
        assertEquals(1, count("user_active", 1))
    }

    @Test
    fun `그 시각보다 앞의 이벤트만 있으면 저장한다`() {
        behaviorEventRepository.saveIfAbsentSince(userActive(1, DAY_START.minusSeconds(1)), DAY_START.minusSeconds(60))

        val saved = behaviorEventRepository.saveIfAbsentSince(userActive(1, NOW), DAY_START)

        assertTrue(saved)
        assertEquals(2, count("user_active", 1))
    }

    @Test
    fun `다른 회원의 이벤트와 다른 이름의 이벤트는 막지 않는다`() {
        behaviorEventRepository.saveIfAbsentSince(userActive(2, NOW), DAY_START)
        behaviorEventRepository.save(BehaviorEvent(BehaviorEventName.ITEM_VIEWED, 1, mapOf("entryPath" to "CHAT"), NOW))

        val saved = behaviorEventRepository.saveIfAbsentSince(userActive(1, NOW), DAY_START)

        assertTrue(saved)
        assertEquals(1, count("user_active", 1))
    }

    @Test
    fun `같은 회원의 같은 이벤트를 동시에 저장해도 하나만 남는다`() {
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(8)
        val saved = try {
            val futures = (1..8).map {
                executor.submit(
                    Callable {
                        ready.await()
                        behaviorEventRepository.saveIfAbsentSince(userActive(1, NOW), DAY_START)
                    },
                )
            }
            ready.countDown()
            futures.map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, saved.count { it })
        assertEquals(1, count("user_active", 1))
    }

    @Test
    fun `기준 시각보다 먼저 일어난 이벤트만 이름과 상관없이 지운다`() {
        val before = NOW.minusSeconds(60)
        BehaviorEventName.entries.forEach {
            behaviorEventRepository.save(BehaviorEvent(it, 1, emptyMap(), before.minusMillis(1)))
        }
        behaviorEventRepository.save(userActive(2, before))
        behaviorEventRepository.save(userActive(3, NOW))

        val deleted = behaviorEventRepository.deleteOccurredBefore(before)

        assertEquals(BehaviorEventName.entries.size, deleted)
        assertEquals(listOf(2L, 3L), remainingMemberIds())
    }

    /** 코드에서 뺀 이벤트 이름의 행이 보관 기간을 넘겨 남지 않는다. */
    @Test
    fun `코드에 없는 이름의 이벤트도 지운다`() {
        jdbcTemplate.update(
            "insert into analytics.behavior_event (event_name, member_id, occurred_at) values (?, ?, ?::timestamptz)",
            "removed_event",
            1,
            NOW.minusSeconds(1).toString(),
        )

        val deleted = behaviorEventRepository.deleteOccurredBefore(NOW)

        assertEquals(1, deleted)
        assertEquals(emptyList(), remainingMemberIds())
    }

    private fun remainingMemberIds(): List<Long> =
        jdbcTemplate.query("select member_id from analytics.behavior_event order by member_id") { rs, _ ->
            rs.getLong("member_id")
        }

    private fun userActive(memberId: Long, occurredAt: Instant) =
        BehaviorEvent(BehaviorEventName.USER_ACTIVE, memberId, emptyMap(), occurredAt)

    private fun count(eventName: String, memberId: Long): Int = jdbcTemplate.queryForObject(
        "select count(*) from analytics.behavior_event where event_name = ? and member_id = ?",
        Int::class.java,
        eventName,
        memberId,
    )!!

    companion object {
        /** [NOW] 가 속한 한국 시간 날짜의 시작(2026-11-21 00:00 KST). */
        private val DAY_START: Instant = Instant.parse("2026-11-20T15:00:00Z")
    }
}
