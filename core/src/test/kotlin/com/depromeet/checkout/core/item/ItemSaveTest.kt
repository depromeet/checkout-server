package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ItemSaveTest {
    private val clock = FixedClock(NOW)
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 3, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = member(agreed = true)

    @Test
    fun `새 링크는 정리 전 저장물로 저장하고 정리 전 카드를 준다`() {
        val result = service.save(memberId, "이거 보기 https://www.example.com/a?utm_source=x", "  주말에 볼 것 ")

        assertFalse(result.alreadySaved)
        val item = items.findById(result.card.itemId)!!
        assertEquals("https://www.example.com/a?utm_source=x", item.originalUrl)
        assertEquals("https://example.com/a", item.normalizedUrl)
        assertEquals("주말에 볼 것", item.memo)
        assertEquals(ProcessStatus.PENDING, item.processStatus)
        assertEquals(ImportChip.PENDING, result.card.chip)
        assertEquals(NOW, result.card.savedAt)
    }

    @Test
    fun `새로 저장하면 첫 정리 작업을 만들고 발행한다`() {
        val result = service.save(memberId, "https://example.com/a", null)

        val job = jobs.all().single()
        assertEquals(result.card.itemId, job.savedItemId)
        assertEquals(JobType.ANALYZE to JobReason.INITIAL, job.jobType to job.reason)
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals(listOf(job.id), queue.published)
    }

    @Test
    fun `발행하지 못해도 저장은 된다`() {
        queue.publishFailure = IllegalStateException("큐 장애")

        val result = service.save(memberId, "https://example.com/a", null)

        assertFalse(result.alreadySaved)
        assertEquals(JobStatus.PENDING, jobs.all().single().status)
    }

    @Test
    fun `발행 실패 로그는 원인이 AppException 이면 에러 코드 이름을 남긴다`(output: CapturedOutput) {
        queue.publishFailure = AppException(LlmError.LLM_UNAVAILABLE, "status=503")

        val result = service.save(memberId, "https://example.com/a", null)

        val line = output.out.lines().single { "작업 발행 실패" in it }
        assertTrue(line.endsWith("savedItemId=${result.card.itemId}, cause=LLM_UNAVAILABLE"), line)
    }

    @Test
    fun `새로 저장하면 이번 주 저장 개수에 세고 다음 월요일 0시에 다시 채워진다`() {
        val result = service.save(memberId, "https://example.com/a", null)

        assertEquals(ItemDailyLimit(1, 3, NEXT_MONDAY), result.saveLimit)
    }

    @Test
    fun `메모가 공백만이면 메모 없이 저장한다`() {
        val result = service.save(memberId, "https://example.com/a", "   ")

        assertNull(items.findById(result.card.itemId)!!.memo)
    }

    @Test
    fun `이미 저장한 링크는 기존 저장물을 주고 메모와 개수와 작업은 그대로다`() {
        val first = service.save(memberId, "https://example.com/a", "처음 메모")

        val again = service.save(memberId, "http://www.example.com/a/#top", "새 메모")

        assertTrue(again.alreadySaved)
        assertEquals(first.card.itemId, again.card.itemId)
        assertEquals("처음 메모", items.findById(first.card.itemId)!!.memo)
        assertEquals(1, again.saveLimit.used)
        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `담은 경로를 남기고 주지 않으면 직접 담기다`() {
        val direct = service.save(memberId, "https://example.com/a", null)
        val shared = service.save(memberId, "https://example.com/b", null, SaveRoute.SHARE_SHEET)

        assertEquals(SaveRoute.DIRECT, items.findById(direct.card.itemId)!!.saveRoute)
        assertEquals(SaveRoute.SHARE_SHEET, items.findById(shared.card.itemId)!!.saveRoute)
    }

    @Test
    fun `이미 저장한 링크를 다른 방법으로 다시 담아도 처음 담은 경로 그대로다`() {
        val first = service.save(memberId, "https://example.com/a", null, SaveRoute.SHARE_SHEET)

        val again = service.save(memberId, "https://example.com/a", null, SaveRoute.DIRECT)

        assertTrue(again.alreadySaved)
        assertEquals(SaveRoute.SHARE_SHEET, items.findById(first.card.itemId)!!.saveRoute)
    }

    @Test
    fun `다른 회원이 저장한 링크는 새로 저장한다`() {
        service.save(member(agreed = true), "https://example.com/a", null)

        val result = service.save(memberId, "https://example.com/a", null)

        assertFalse(result.alreadySaved)
    }

    @Test
    fun `지운 저장물의 링크는 새로 저장한다`() {
        val deleted = items.put(
            savedItem(memberId = memberId, originalUrl = "https://example.com/a", deletedAt = NOW)
                .copy(normalizedUrlHash = SavedLink.of("https://example.com/a").normalizedUrlHash),
        )

        val result = service.save(memberId, "https://example.com/a", null)

        assertFalse(result.alreadySaved)
        assertTrue(result.card.itemId != deleted.id)
    }

    @Test
    fun `유튜브 영상의 시작 시점을 저장하고 시작 시점만 다른 주소는 같은 링크로 본다`() {
        val first = service.save(memberId, "https://youtu.be/abcdefghijk?t=90", null)

        val again = service.save(memberId, "https://www.youtube.com/watch?v=abcdefghijk&t=30", null)

        assertTrue(again.alreadySaved)
        assertEquals(90, items.findById(first.card.itemId)!!.videoStartSeconds)
    }

    @Test
    fun `저장할 때 플랫폼과 수집 수준을 정하고 지원하지 않는 링크는 사이트 이름을 제목으로 둔다`() {
        val result = service.save(memberId, "https://www.coupang.com/vp/products/1", null)

        val item = items.findById(result.card.itemId)!!
        assertEquals(Platform.OTHER to CollectLevel.LINK_MEMO, item.platform to item.collectLevel)
        assertEquals("쿠팡", item.title)
        assertEquals("쿠팡", result.card.platformName)
    }

    @Test
    fun `저장 응답 카드의 플랫폼 이름은 표에 없으면 등록 도메인의 이름 부분이다`() {
        val result = service.save(memberId, "https://blog.example.com/post/1", null)

        assertEquals("example", result.card.platformName)
    }

    @Test
    fun `필수 약관에 동의하지 않은 회원은 입력값이 틀려도 약관 동의가 먼저다`() {
        val notAgreed = member(agreed = false)

        val e = assertFailsWith<AppException> { service.save(notAgreed, "링크 없음", null) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, e.errorCode)
    }

    @Test
    fun `링크가 없으면 저장하지 않는다`() {
        val e = assertFailsWith<AppException> { service.save(memberId, "링크 없음", null) }

        assertEquals(ItemError.ITEM_INVALID_URL, e.errorCode)
        assertTrue(items.all().isEmpty())
    }

    @Test
    fun `메모가 너무 길면 저장하지 않는다`() {
        val e = assertFailsWith<AppException> { service.save(memberId, "https://example.com/a", "가".repeat(201)) }

        assertEquals(ItemError.ITEM_MEMO_TOO_LONG, e.errorCode)
    }

    @Test
    fun `이번 주 한도를 다 쓰면 새 링크는 저장하지 않는다`() {
        (1..3).forEach { service.save(memberId, "https://example.com/$it", null) }

        val e = assertFailsWith<AppException> { service.save(memberId, "https://example.com/4", null) }

        assertEquals(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, e.errorCode)
        assertEquals(3, items.all().size)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 이번 주 저장 개수를 이어 센다`() {
        val before = members.signUpAgreed("kakao-1")
        (1..3).forEach { service.save(before, "https://example.com/$it", null) }
        val after = members.withdrawAndSignUpAgain(before)

        val e = assertFailsWith<AppException> { service.save(after, "https://example.com/4", null) }

        assertEquals(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, e.errorCode)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입한 회원의 이번 주 남은 한도는 예전 회원의 저장을 센다`() {
        val before = members.signUpAgreed("kakao-1")
        service.save(before, "https://example.com/a", null)
        val after = members.withdrawAndSignUpAgain(before)

        val limits = service.limits(after)

        assertEquals(1, limits.save.used)
    }

    @Test
    fun `이번 주 한도를 다 써도 이미 저장한 링크는 기존 저장물을 준다`() {
        (1..3).forEach { service.save(memberId, "https://example.com/$it", null) }

        val result = service.save(memberId, "https://example.com/1", null)

        assertTrue(result.alreadySaved)
    }

    @Test
    fun `저장한 뒤 지우거나 정리에 실패해도 이번 주 저장 개수에 센다`() {
        val deleted = service.save(memberId, "https://example.com/1", null).card.itemId
        service.delete(memberId, deleted)
        val failed = service.save(memberId, "https://example.com/2", null).card.itemId
        items.updateProcessStatus(failed, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)

        val result = service.save(memberId, "https://example.com/3", null)

        assertEquals(3, result.saveLimit.used)
        assertEquals(3, service.limits(memberId).save.used)
    }

    @Test
    fun `월요일 0시부터 저장한 것만 이번 주 개수에 센다`() {
        listOf(WEEK_START.minusMillis(1), WEEK_START).forEach {
            items.put(savedItem(memberId = memberId, originalUrl = "https://example.com/$it", createdAt = it))
        }

        val result = service.save(memberId, "https://example.com/a", null)

        assertEquals(2, result.saveLimit.used)
    }

    @Test
    fun `일요일 23시 59분까지는 한도가 그대로이고 월요일 0시에 새로 센다`() {
        (1..3).forEach { service.save(memberId, "https://example.com/$it", null) }

        clock.advance(Duration.between(NOW, NEXT_MONDAY.minusSeconds(60)))
        val e = assertFailsWith<AppException> { service.save(memberId, "https://example.com/4", null) }
        clock.advance(Duration.ofSeconds(60))
        val result = service.save(memberId, "https://example.com/4", null)

        assertEquals(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, e.errorCode)
        assertEquals(ItemDailyLimit(1, 3, NEXT_MONDAY.plus(Duration.ofDays(7))), result.saveLimit)
    }

    @Test
    fun `남은 한도는 링크 · 이미지 저장을 이번 주로, 다시 정리 · 재분류를 오늘로 준다`() {
        service.save(memberId, "https://example.com/a", null)

        val limits = service.limits(memberId)

        val midnight = Instant.parse("2026-12-12T15:00:00Z")
        assertEquals(ItemDailyLimit(1, 3, NEXT_MONDAY), limits.save)
        assertEquals(ItemDailyLimit(0, 50, NEXT_MONDAY), limits.saveImage)
        assertEquals(ItemDailyLimit(0, 5, midnight), limits.retry)
        assertEquals(ItemDailyLimit(0, 5, midnight), limits.reclassify)
    }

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
        /** 한국 시간 2026-12-12(토) 12:00. */
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")

        /** 한국 시간 12/7(월) 00:00. */
        private val WEEK_START = Instant.parse("2026-12-06T15:00:00Z")
        private val NEXT_MONDAY = Instant.parse("2026-12-13T15:00:00Z")
    }
}
