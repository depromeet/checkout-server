package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.EntryPath
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 외부 AI 전송 동의를 철회한 회원(PRD COMMON-03). 외부 AI 로 보내는 저장물 API 만 막고 보기 · 정리 API 는 그대로 둔다. */
class ItemAiTransferWithdrawalTest {
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val events = FakeBehaviorEventRepository()
    private val service = itemService(items, members, behaviorEvents = events, clock = FixedClock(NOW))
    private val memberId = members.save(withdrawnMember()).id!!
    private val itemId = items.put(savedItem(memberId = memberId)).id!!

    @Test
    fun `철회한 회원은 새로 저장할 수 없다`() {
        val error = assertFailsWith<AppException> { service.save(memberId, "https://example.com/a", null) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `철회한 회원은 메모를 쓸 수 없다`() {
        val error = assertFailsWith<AppException> { service.writeMemo(memberId, itemId, "메모") }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `철회한 회원은 카테고리를 직접 고를 수 없다`() {
        val error = assertFailsWith<AppException> { service.chooseCategory(memberId, itemId, Category.WORK_STUDY) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `철회한 회원의 메모 · 카테고리 고르기 · 다시 정리는 저장물이 없어도 404 가 아니라 403 이다`() {
        val calls = listOf<() -> Unit>(
            { service.writeMemo(memberId, 999, "메모") },
            { service.chooseCategory(memberId, 999, Category.WORK_STUDY) },
            { service.retry(memberId, 999) },
        )

        calls.forEach { call ->
            val error = assertFailsWith<AppException> { call() }

            assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        }
    }

    @Test
    fun `철회한 회원의 재분류는 저장물이 없어도 404 가 아니라 403 이다`() {
        val error = assertFailsWith<AppException> { service.reclassify(memberId, 999) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `회원 행이 없으면 외부 AI 로 보내는 저장물 API 는 저장물을 찾기 전에 401 로 거절한다`() {
        val calls = mapOf<String, () -> Unit>(
            "저장" to { service.save(NO_MEMBER, "https://example.com/a", null) },
            "메모" to { service.writeMemo(NO_MEMBER, 999, "메모") },
            "카테고리 고르기" to { service.chooseCategory(NO_MEMBER, 999, Category.WORK_STUDY) },
            "재분류" to { service.reclassify(NO_MEMBER, 999) },
            "다시 정리" to { service.retry(NO_MEMBER, 999) },
        )

        calls.forEach { (name, call) ->
            val error = assertFailsWith<AppException>(name) { call() }

            assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode, name)
        }
    }

    @Test
    fun `철회한 회원을 막은 로그에는 저장 · 메모 어느 경로든 철회가 이유라고 남는다`() {
        val blocked = listOf(
            assertFailsWith<AppException> { service.save(memberId, "https://example.com/a", null) },
            assertFailsWith<AppException> { service.writeMemo(memberId, itemId, "메모") },
        )

        for (error in blocked) {
            assertEquals(
                "외부 AI 로 보낼 수 없는 회원이다: memberId=$memberId, reason=AI_TRANSFER_WITHDRAWN, missing=",
                error.detail,
            )
        }
    }

    @Test
    fun `철회한 회원도 현황을 볼 수 있다`() {
        val summary = service.summary(memberId)

        assertEquals(1, summary.totalCount)
    }

    @Test
    fun `철회한 회원도 목록을 볼 수 있다`() {
        val page = service.list(memberId, ItemFilter.ALL, cursor = null, size = 20)

        assertEquals(listOf(itemId), page.items.map { it.itemId })
    }

    @Test
    fun `철회한 회원도 상세를 볼 수 있다`() {
        val detail = service.detail(memberId, itemId)

        assertEquals(itemId, detail.itemId)
    }

    @Test
    fun `철회한 회원도 원문을 열 수 있다`() {
        service.open(memberId, itemId, "HOME")

        assertNotNull(items.findById(itemId)!!.confirmedAt)
    }

    @Test
    fun `철회한 회원도 북마크할 수 있다`() {
        service.bookmark(memberId, itemId)

        assertNotNull(items.findById(itemId)!!.bookmarkedAt)
    }

    @Test
    fun `철회한 회원도 북마크를 해제할 수 있다`() {
        service.bookmark(memberId, itemId)

        service.unbookmark(memberId, itemId)

        assertNull(items.findById(itemId)!!.bookmarkedAt)
    }

    @Test
    fun `철회한 회원도 조회 기록을 남길 수 있다`() {
        service.view(memberId, itemId, EntryPath.COLLECTION.name)

        assertEquals(listOf(BehaviorEventName.ITEM_VIEWED), events.all().map { it.eventName })
    }

    @Test
    fun `철회한 회원도 저장물을 지울 수 있다`() {
        service.delete(memberId, itemId)

        assertNotNull(items.findById(itemId)!!.deletedAt)
    }

    private fun withdrawnMember() = Member.create("승환", null, NOW).copy(
        termsAgreements = TermsType.entries.map { TermsAgreement(it, it.currentVersion, TermsAction.AGREED, NOW) } +
            TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, TermsAction.WITHDRAWN, NOW),
    )

    companion object {
        private const val NO_MEMBER = 9_999L
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
