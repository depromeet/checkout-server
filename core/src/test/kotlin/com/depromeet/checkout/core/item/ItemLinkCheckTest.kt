package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.LinkCheckStatus.ALREADY_SAVED
import com.depromeet.checkout.core.item.LinkCheckStatus.DUPLICATED
import com.depromeet.checkout.core.item.LinkCheckStatus.INVALID
import com.depromeet.checkout.core.item.LinkCheckStatus.NEW
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.signUpAgreed
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 이미 담은 링크 확인(I-6). */
class ItemLinkCheckTest {
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val service = itemService(items, members, clock = FixedClock(NOW))
    private val memberId = members.signUpAgreed("me")

    @Test
    fun `담지 않은 링크는 NEW 이고 요청한 순서대로 자리 번호를 준다`() {
        val results = service.checkLinks(memberId, listOf("https://example.com/a", "https://example.com/b"))

        assertEquals(listOf(0 to NEW, 1 to NEW), results.map { it.index to it.status })
        assertNotEquals(results[0].linkKey, results[1].linkKey)
    }

    @Test
    fun `이미 담은 링크는 요청에 두 번 있어도 둘 다 ALREADY_SAVED 다`() {
        service.save(memberId, "https://example.com/a", null)

        val results = service.checkLinks(memberId, listOf("https://example.com/a", "https://www.example.com/a/"))

        assertEquals(listOf(ALREADY_SAVED, ALREADY_SAVED), results.statuses())
    }

    @Test
    fun `요청 안에서 겹치는 링크는 처음 것만 NEW 이고 주소 모양이 달라도 linkKey 가 같다`() {
        val results = service.checkLinks(
            memberId,
            listOf("https://youtu.be/abc12345678?t=90", "https://www.youtube.com/watch?v=abc12345678"),
        )

        assertEquals(listOf(NEW, DUPLICATED), results.statuses())
        assertEquals(assertNotNull(results[0].linkKey), results[1].linkKey)
    }

    @Test
    fun `나눠 보낸 요청에서도 같은 링크는 linkKey 가 같다`() {
        val first = service.checkLinks(memberId, listOf("https://example.com/a?utm_source=x")).single()
        val second = service.checkLinks(memberId, listOf("https://example.com/b", "http://example.com/a"))[1]

        assertEquals(assertNotNull(first.linkKey), second.linkKey)
    }

    @Test
    fun `링크로 볼 수 없거나 2,048자를 넘으면 INVALID 이고 나머지는 그대로 판정한다`() {
        val longest = "https://example.com/".padEnd(SaveInput.URL_MAX, 'a')

        val results = service.checkLinks(
            memberId,
            listOf(null, "", "example.com/a", "https://exa mple", "https://[::1", longest + "a", longest),
        )

        // "https://exa mple" 은 링크 저장(I-1)처럼 공백 앞까지(https://exa)를 링크로 본다.
        assertEquals(listOf(INVALID, INVALID, INVALID, NEW, INVALID, INVALID, NEW), results.statuses())
        results.filter { it.status == INVALID }.forEach { assertNull(it.linkKey) }
    }

    @Test
    fun `지운 저장물과 다른 회원이 담은 링크는 NEW 다`() {
        val deleted = service.save(memberId, "https://example.com/deleted", null).card.itemId
        service.delete(memberId, deleted)
        service.save(members.signUpAgreed("other"), "https://example.com/other", null)

        val results = service.checkLinks(memberId, listOf("https://example.com/deleted", "https://example.com/other"))

        assertEquals(listOf(NEW, NEW), results.statuses())
    }

    @Test
    fun `외부 AI 전송에 동의하지 않은 회원도 확인할 수 있다`() {
        val notAgreed = members.save(Member.create("회원", null, NOW)).id!!

        val results = service.checkLinks(notAgreed, listOf("https://example.com/a"))

        assertEquals(listOf(NEW), results.statuses())
    }

    @Test
    fun `1,000개까지 받고 하나도 없거나 넘으면 INVALID_INPUT 이다`() {
        val urls = (1..1_001).map { "https://example.com/$it" }

        assertEquals(1_000, service.checkLinks(memberId, urls.take(1_000)).size)
        listOf(emptyList(), urls).forEach {
            val e = assertFailsWith<AppException> { service.checkLinks(memberId, it) }
            assertEquals(CommonError.INVALID_INPUT, e.errorCode)
            assertEquals("size=${it.size}", e.detail)
        }
    }

    private fun List<LinkCheckResult>.statuses() = map { it.status }

    private companion object {
        val NOW: Instant = Instant.parse("2026-12-12T03:00:00Z")
    }
}
