package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.TermsType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** S-6 메모 쓰기 · 고치기 · 지우기. */
@ExtendWith(OutputCaptureExtension::class)
class ItemMemoTest {
    private val clock = FixedClock(NOW)
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val queue = FakeJobQueue()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val writeService =
        ItemWriteService(
            members,
            MemberConsentService(members),
            items,
            FakeImportBatchRepository(),
            jobs,
            ItemLimitSettings(20, 5, 5, 50, 20),
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            MemberAccountService(members),
            clock,
        )
    private val memberId = member(agreed = true)

    @Test
    fun `메모를 쓰면 앞뒤 공백을 뺀 값을 저장하고 version 을 올린다`() {
        val id = put(memo = null)

        val saved = service.writeMemo(memberId, id, "  주말에 갈 곳 \n")

        assertEquals("주말에 갈 곳", saved.memo)
        val item = assertNotNull(items.findById(id))
        assertEquals("주말에 갈 곳", item.memo)
        assertEquals(1, item.version)
        assertEquals(NOW, item.updatedAt)
    }

    @Test
    fun `메모가 바뀌면 임베딩 작업 하나만 등록하고 커밋 뒤 발행한다`() {
        val id = put(memo = "예전 메모")

        service.writeMemo(memberId, id, "새 메모")

        val job = jobs.all().single()
        assertEquals(id, job.savedItemId)
        assertEquals(JobType.EMBED, job.jobType)
        assertEquals(JobReason.MEMO_CHANGED, job.reason)
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals(listOf(job.id), queue.published)
    }

    @Test
    fun `직접 고른 카테고리가 있는 정리 실패 저장물에 메모를 쓰면 임베딩 작업만 등록한다`() {
        val id = put(status = ProcessStatus.FAILED, memo = null, categorySource = CategorySource.USER)

        service.writeMemo(memberId, id, "직접 적은 설명")

        assertEquals("직접 적은 설명", items.findById(id)?.memo)
        assertEquals(listOf(JobType.EMBED), jobs.all().map { it.jobType })
    }

    @Test
    fun `null · 빈 문자열 · 공백만이면 메모를 지운다`() {
        listOf(null, "", " \t　").forEach { raw ->
            val id = put(memo = "지울 메모")

            val saved = service.writeMemo(memberId, id, raw)

            assertNull(saved.memo)
            assertNull(items.findById(id)?.memo)
        }
    }

    @Test
    fun `지금 메모와 같은 값이면 아무것도 바꾸지 않고 작업도 만들지 않는다`() {
        val id = put(memo = "그대로")
        val before = assertNotNull(items.findById(id))

        val saved = service.writeMemo(memberId, id, " 그대로 ")

        assertEquals("그대로", saved.memo)
        assertEquals(before, items.findById(id))
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `메모가 없는 저장물을 지우면 아무것도 바꾸지 않는다`() {
        val id = put(memo = null)
        val before = assertNotNull(items.findById(id))

        service.writeMemo(memberId, id, "   ")

        assertEquals(before, items.findById(id))
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `대기 중인 임베딩 작업이 있으면 새로 만들지 않고 메모는 바꾼다`() {
        val id = put(memo = null)
        service.writeMemo(memberId, id, "첫 메모")

        service.writeMemo(memberId, id, "둘째 메모")

        assertEquals("둘째 메모", items.findById(id)?.memo)
        assertEquals(2, items.findById(id)?.version)
        assertEquals(1, jobs.all().size)
        assertEquals(1, queue.published.size)
    }

    @Test
    fun `발행에 실패해도 메모는 저장되고 작업은 재발행에 맡긴다`() {
        val id = put(memo = null)
        queue.publishFailure = IllegalStateException("큐 장애")

        val saved = service.writeMemo(memberId, id, "메모")

        assertEquals("메모", saved.memo)
        assertEquals("메모", items.findById(id)?.memo)
        assertEquals(JobStatus.PENDING, jobs.all().single().status)
    }

    @Test
    fun `발행 실패 로그는 WARN 으로 작업 번호와 저장물 번호 · 원인 종류를 남긴다`(output: CapturedOutput) {
        put(memo = null)
        val id = put(memo = null) // 작업 번호와 다른 저장물 번호를 쓴다.
        queue.publishFailure = IllegalStateException("https://private.example/secret-path")

        service.writeMemo(memberId, id, "메모")

        val jobId = jobs.all().single().id
        val line = output.out.lines().single { "작업 발행 실패" in it }
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("jobId=$jobId, savedItemId=$id, cause=IllegalStateException"), line)
    }

    @Test
    fun `메모를 바꿔도 직접 고른 카테고리는 그대로다`() {
        val id = put(category = Category.PLACE, categorySource = CategorySource.USER)

        service.writeMemo(memberId, id, "메모")

        val item = assertNotNull(items.findById(id))
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
    }

    @Test
    fun `앞뒤 공백을 뺀 뒤 200자까지 쓸 수 있다`() {
        val id = put(memo = null)
        val memo = "가".repeat(SavedItem.MEMO_MAX)

        assertEquals(memo, service.writeMemo(memberId, id, "  $memo  ").memo)
    }

    @Test
    fun `앞뒤 공백을 뺀 뒤 200자를 넘으면 ITEM_MEMO_TOO_LONG 이고 바꾸지 않는다`() {
        val id = put(memo = "예전 메모")

        val error = assertFailsWith<AppException> {
            service.writeMemo(memberId, id, "가".repeat(SavedItem.MEMO_MAX + 1))
        }

        assertEquals(ItemError.ITEM_MEMO_TOO_LONG, error.errorCode)
        assertEquals("예전 메모", items.findById(id)?.memo)
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `정리 전 · 정리 중 저장물은 ITEM_MEMO_NOT_EDITABLE 이다`() {
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING).forEach { status ->
            val id = put(status = status, memo = null)

            val error = assertFailsWith<AppException> { service.writeMemo(memberId, id, "메모") }

            assertEquals(ItemError.ITEM_MEMO_NOT_EDITABLE, error.errorCode)
            assertNull(items.findById(id)?.memo)
        }
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `없는 · 다른 회원의 · 지운 저장물은 ITEM_NOT_FOUND 다`() {
        val ids = listOf(999L, put(memberId = memberId + 100), put(deletedAt = NOW))

        ids.forEach { id ->
            val error = assertFailsWith<AppException> { service.writeMemo(memberId, id, "메모") }

            assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        }
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 AUTH_TERMS_AGREEMENT_REQUIRED 다`() {
        val notAgreed = member(agreed = false)
        val id = put(memberId = notAgreed, memo = null)

        val error = assertFailsWith<AppException> { service.writeMemo(notAgreed, id, "메모") }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        assertNull(items.findById(id)?.memo)
    }

    @Test
    fun `같은 메모를 동시에 보내 앞단 검사를 함께 지나도 두 번째는 version 을 올리지 않고 작업도 만들지 않는다`() {
        val id = put(memo = "새 메모")

        val outcome = writeService.changeMemo(memberId, id, "새 메모")

        assertEquals(ItemMemoOutcome(emptyList(), MemoClassification.NONE), outcome)
        assertEquals(0, items.findById(id)?.version)
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `메모 지우기를 동시에 보내 앞단 검사를 함께 지나도 두 번째는 version 을 올리지 않는다`() {
        val id = put(memo = null)

        val outcome = writeService.changeMemo(memberId, id, null)

        assertEquals(ItemMemoOutcome(emptyList(), MemoClassification.NONE), outcome)
        assertEquals(0, items.findById(id)?.version)
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `앞단 검사를 지난 뒤 지워져 메모를 바꾸지 못하면 ITEM_NOT_FOUND 이고 작업을 만들지 않는다`() {
        val id = put(deletedAt = NOW)

        val error = assertFailsWith<AppException> { writeService.changeMemo(memberId, id, "새 메모") }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `앞단 검사를 지난 뒤 정리 상태가 바뀌어 메모를 바꾸지 못하면 ITEM_MEMO_NOT_EDITABLE 이고 작업을 만들지 않는다`() {
        val id = put(status = ProcessStatus.PENDING)

        val error = assertFailsWith<AppException> { writeService.changeMemo(memberId, id, "새 메모") }

        assertEquals(ItemError.ITEM_MEMO_NOT_EDITABLE, error.errorCode)
        assertEquals(emptyList(), jobs.all())
    }

    private fun put(
        memberId: Long = this.memberId,
        status: ProcessStatus = ProcessStatus.DONE,
        memo: String? = null,
        category: Category? = Category.CONTENT,
        categorySource: CategorySource? = category?.let { CategorySource.AI },
        deletedAt: Instant? = null,
    ): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = status,
            memo = memo,
            category = category,
            categorySource = categorySource,
            deletedAt = deletedAt,
        ),
    ).id!!

    private fun member(agreed: Boolean): Long {
        val member = Member.create("회원", null, NOW)
        val terms = if (agreed) {
            member.newTermsAgreements(
                TermsType.entries.filter {
                    it.required
                }.associateWith { it.currentVersion },
                NOW,
            )
        } else {
            emptyList()
        }
        return members.save(member.copy(termsAgreements = terms)).id!!
    }

    companion object {
        private val NOW = Instant.parse("2026-12-04T00:00:00Z")
    }
}
