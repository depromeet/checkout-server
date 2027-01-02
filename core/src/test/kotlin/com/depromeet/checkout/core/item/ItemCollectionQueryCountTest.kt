package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 5초마다 부르는 화면이 저장물 수만큼 처리 작업을 조회하지 않는지. 모두 다시 정리(S-14)하면 한 번에 수백 개가 다시 정리하는 중이 된다. */
class ItemCollectionQueryCountTest {
    @Test
    fun `다시 정리하는 중인 저장물이 늘어도 처리 작업 조회 수는 같다`() {
        val few = calls(retrying = 2)
        val many = calls(retrying = 40)

        assertTrue(few.isNotEmpty())
        assertEquals(few, many)
    }

    /** [retrying] 개를 다시 정리하는 중일 때 정리 상태 확인(S-12)이 부른 저장소 함수들. */
    private fun calls(retrying: Int): List<String> {
        val items = FakeSavedItemRepository()
        val members = FakeMemberRepository()
        val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
        val memberId = members.save(agreedMember()).id!!
        val ids = List(retrying) {
            items.put(
                savedItem(
                    memberId = memberId,
                    processStatus = ProcessStatus.FAILED,
                    failCode = ItemFailReason.TEMPORARY,
                    category = Category.ETC,
                ),
            ).id!!
        }
        val calls = mutableListOf<String>()
        val service = itemService(items, members, recording(jobs, calls), clock = FixedClock(NOW))
        service.retryAll(memberId)
        calls.clear()

        assertTrue(service.cardStatus(memberId, ids).items.all { it.retrying })
        return calls.toList()
    }

    private fun recording(jobs: ProcessingJobRepository, calls: MutableList<String>): ProcessingJobRepository =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(ProcessingJobRepository::class.java),
        ) { _, method, args ->
            calls += method.name
            try {
                method.invoke(jobs, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as ProcessingJobRepository

    companion object {
        private val NOW = Instant.parse("2027-01-01T03:00:00Z")
    }
}
