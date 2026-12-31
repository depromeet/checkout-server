package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.EntryPath
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ItemServiceTest {
    private val repository = FakeSavedItemRepository()
    private val memberRepository = FakeMemberRepository()
    private val events = FakeBehaviorEventRepository()
    private val service = itemService(repository, memberRepository, behaviorEvents = events, clock = FixedClock(NOW))

    init {
        check(memberRepository.save(agreedMember()).id == MEMBER)
    }

    @Test
    fun `현황은 최근 저장물 4개와 가장 최근 미확인 저장 시각을 준다`() {
        val ids = (0L..5).map { put(savedAt = BASE.plusSeconds(it)) }.reversed()

        val summary = service.summary(MEMBER)

        assertEquals(6, summary.totalCount)
        assertEquals(ids.subList(0, 4), summary.recent.map { it.itemId })
        assertEquals(BASE.plusSeconds(5), summary.unconfirmedLastSavedAt)
    }

    @Test
    fun `현황의 미확인 썸네일은 썸네일 주소가 있는 가장 최근 미확인 저장물의 것이다`() {
        put(savedAt = BASE, ogImageUrl = "https://img.example.com/old.png")
        put(savedAt = BASE.plusSeconds(1), ogImageUrl = "https://img.example.com/third.png")
        put(savedAt = BASE.plusSeconds(2), ogImageUrl = " ")
        put(savedAt = BASE.plusSeconds(3))

        val summary = service.summary(MEMBER)

        assertEquals("https://img.example.com/third.png", summary.unconfirmedThumbnailUrl)
        assertEquals(BASE.plusSeconds(3), summary.unconfirmedLastSavedAt)
    }

    @Test
    fun `썸네일 있는 미확인 저장물이 없으면 현황의 미확인 썸네일은 null 이다`() {
        put(savedAt = BASE)
        put(savedAt = BASE.plusSeconds(1), confirmedAt = NOW, ogImageUrl = "https://img.example.com/confirmed.png")

        val summary = service.summary(MEMBER)

        assertNull(summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `미확인 저장물이 없으면 현황의 미확인 썸네일과 저장 시각은 null 이다`() {
        put(confirmedAt = NOW, ogImageUrl = "https://img.example.com/confirmed.png")

        val summary = service.summary(MEMBER)

        assertNull(summary.unconfirmedThumbnailUrl)
        assertNull(summary.unconfirmedLastSavedAt)
    }

    @Test
    fun `현황 카드에 원문 주소의 도메인으로 플랫폼 이름을 채운다`() {
        put()

        val summary = service.summary(MEMBER)

        assertEquals(listOf("example"), summary.recent.map { it.platformName })
    }

    @Test
    fun `목록 카드에 원문 주소의 도메인으로 플랫폼 이름을 채운다`() {
        put()

        val page = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 20)

        assertEquals(listOf("example"), page.items.map { it.platformName })
    }

    @Test
    fun `상세에 원문 주소의 도메인으로 플랫폼 이름을 채운다`() {
        val id = put()

        assertEquals("example", service.detail(MEMBER, id).platformName)
    }

    @Test
    fun `목록에 더 남은 카드가 있으면 다음 커서를 준다`() {
        val ids = (0L..2).map { put(savedAt = BASE.plusSeconds(it)) }.reversed()

        val page = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 2)

        assertEquals(ids.subList(0, 2), page.items.map { it.itemId })
        assertEquals(ItemCursor(BASE.plusSeconds(1), ids[1]), page.nextCursor)
    }

    @Test
    fun `마지막 페이지는 다음 커서가 없다`() {
        val ids = (0L..2).map { put(savedAt = BASE.plusSeconds(it)) }.reversed()
        val first = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 2)

        val last = service.list(MEMBER, ItemFilter.ALL, assertNotNull(first.nextCursor).encode(), size = 2)

        assertEquals(listOf(ids[2]), last.items.map { it.itemId })
        assertNull(last.nextCursor)
    }

    @Test
    fun `개수는 첫 페이지에만 준다`() {
        (0L..2).forEach { put(savedAt = BASE.plusSeconds(it)) }
        val first = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 2)

        val next = service.list(MEMBER, ItemFilter.ALL, assertNotNull(first.nextCursor).encode(), size = 2)

        assertEquals(3, first.count)
        assertNull(next.count)
    }

    @Test
    fun `목록 크기가 1에서 50 사이가 아니면 INVALID_INPUT 이다`() {
        listOf(0, 51).forEach { size ->
            val error =
                assertFailsWith<AppException> { service.list(MEMBER, ItemFilter.ALL, cursor = null, size = size) }

            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        }
    }

    @Test
    fun `서버가 만들지 않은 커서는 INVALID_INPUT 이다`() {
        val error = assertFailsWith<AppException> { service.list(MEMBER, ItemFilter.ALL, cursor = "abc", size = 20) }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
    }

    @Test
    fun `정리가 끝나지 않은 저장물도 보면 현황의 개수와 최근 저장물과 목록에 함께 들어간다`() {
        val done = put(savedAt = BASE)
        val unfinished = listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.FAILED)
            .mapIndexed { i, status -> put(savedAt = BASE.plusSeconds(i + 1L), status = status, category = null) }
        val expected = (listOf(done) + unfinished).reversed()

        val summary = service.summary(MEMBER, includeUnfinished = true)
        val page = service.list(
            MEMBER,
            ItemFilter.ALL,
            cursor = null,
            size = 20,
            ItemListCondition(includeUnfinished = true),
        )

        assertEquals(4, summary.totalCount)
        assertEquals(expected, summary.recent.map { it.itemId })
        assertEquals(4, page.count)
        assertEquals(expected, page.items.map { it.itemId })
    }

    @Test
    fun `정리가 끝나지 않은 저장물까지 본 목록은 같은 조건으로만 이어 받는다`() {
        val ids = (0L..2).map { put(savedAt = BASE.plusSeconds(it), status = ProcessStatus.PENDING, category = null) }
        val first = service.list(
            MEMBER,
            ItemFilter.ALL,
            cursor = null,
            size = 2,
            ItemListCondition(includeUnfinished = true),
        )
        val cursor = assertNotNull(first.nextCursor).encode()

        val last = service.list(MEMBER, ItemFilter.ALL, cursor, size = 2, ItemListCondition(includeUnfinished = true))

        assertEquals(listOf(ids[0]), last.items.map { it.itemId })
        listOf(
            { service.list(MEMBER, ItemFilter.ALL, cursor, size = 2) },
            { service.importList(MEMBER, ImportFilter.ALL, cursor, size = 2) },
        ).forEach {
            assertEquals(CommonError.INVALID_INPUT, assertFailsWith<AppException> { it() }.errorCode)
        }
    }

    @Test
    fun `상세는 정리가 끝나지 않은 내 저장물도 준다`() {
        val id = put(status = ProcessStatus.PENDING)

        val detail = service.detail(MEMBER, id)

        assertEquals(id, detail.itemId)
        assertEquals(ProcessStatus.PENDING, detail.processStatus)
    }

    @Test
    fun `없는 저장물의 상세는 ITEM_NOT_FOUND 다`() {
        val error = assertFailsWith<AppException> { service.detail(MEMBER, 999) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `다른 회원의 저장물 상세는 ITEM_NOT_FOUND 다`() {
        val id = put(memberId = OTHER_MEMBER)

        val error = assertFailsWith<AppException> { service.detail(MEMBER, id) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `지운 저장물의 상세는 ITEM_NOT_FOUND 다`() {
        val id = put(deletedAt = BASE)

        val error = assertFailsWith<AppException> { service.detail(MEMBER, id) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `카테고리 목록은 고정 8개를 정해진 순서로 준다`() {
        val categories = service.categories()

        assertEquals(
            listOf(
                Category.PLACE,
                Category.SHOPPING,
                Category.LIFESTYLE,
                Category.WORK_STUDY,
                Category.CONTENT,
                Category.DESIGN,
                Category.BENEFIT,
                Category.ETC,
            ),
            categories,
        )
    }

    @Test
    fun `카테고리를 고르면 출처는 USER 가 되고 상세 정보는 비고 version 이 오른다`() {
        val id = repository.put(savedItem(memberId = MEMBER).copy(categoryData = mapOf("menu" to "국밥"))).id!!

        val chosen = service.chooseCategory(MEMBER, id, Category.PLACE)

        assertEquals(Category.PLACE, chosen)
        val item = assertNotNull(repository.findById(id))
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
        assertNull(item.categoryData)
        assertEquals(1, item.version)
        assertEquals(NOW, item.updatedAt)
    }

    @Test
    fun `정리 실패 저장물도 카테고리를 고를 수 있다`() {
        val id = put(status = ProcessStatus.FAILED, category = null)

        service.chooseCategory(MEMBER, id, Category.PLACE)

        assertEquals(Category.PLACE, repository.findById(id)?.category)
    }

    @Test
    fun `정리 전 · 정리 중 저장물은 카테고리를 고를 수 없다`() {
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING).forEach { status ->
            val id = put(status = status, category = null)

            val error = assertFailsWith<AppException> { service.chooseCategory(MEMBER, id, Category.PLACE) }

            assertEquals(ItemError.ITEM_CATEGORY_NOT_EDITABLE, error.errorCode)
            assertNull(repository.findById(id)?.category)
        }
    }

    @Test
    fun `없는 · 다른 회원의 · 지운 저장물의 카테고리는 ITEM_NOT_FOUND 다`() {
        val ids = listOf(999L, put(memberId = OTHER_MEMBER), put(deletedAt = BASE))

        ids.forEach { id ->
            val error = assertFailsWith<AppException> { service.chooseCategory(MEMBER, id, Category.PLACE) }

            assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        }
    }

    @Test
    fun `앞단 검사를 지난 뒤 지워져 카테고리를 바꾸지 못하면 ITEM_NOT_FOUND 다`() {
        val id = put(category = Category.CONTENT)
        repository.beforeChangeCategory = { repository.delete(it, NOW) }

        val error = assertFailsWith<AppException> { service.chooseCategory(MEMBER, id, Category.PLACE) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        assertEquals(Category.CONTENT, repository.findById(id)?.category)
    }

    @Test
    fun `앞단 검사를 지난 뒤 정리 상태가 바뀌어 카테고리를 바꾸지 못하면 ITEM_CATEGORY_NOT_EDITABLE 이다`() {
        val id = put(status = ProcessStatus.FAILED, category = null)
        repository.beforeChangeCategory = { repository.resetForRetry(it, NOW) }

        val error = assertFailsWith<AppException> { service.chooseCategory(MEMBER, id, Category.PLACE) }

        assertEquals(ItemError.ITEM_CATEGORY_NOT_EDITABLE, error.errorCode)
        assertNull(repository.findById(id)?.category)
    }

    @Test
    fun `지금 카테고리와 같은 값을 고르면 아무것도 바꾸지 않는다`() {
        val id = put(category = Category.CONTENT)
        val before = assertNotNull(repository.findById(id))

        val chosen = service.chooseCategory(MEMBER, id, Category.CONTENT)

        assertEquals(Category.CONTENT, chosen)
        assertEquals(before, repository.findById(id))
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 카테고리를 고를 수 없다`() {
        val id = put()
        memberRepository.appendTermsAgreements(
            MEMBER,
            listOf(TermsAgreement(TermsType.PRIVACY, TermsType.PRIVACY.currentVersion, TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        val error = assertFailsWith<AppException> { service.chooseCategory(MEMBER, id, Category.PLACE) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        assertEquals(Category.CONTENT, repository.findById(id)?.category)
    }

    @Test
    fun `미분류 저장물의 카테고리를 고르면 재분류 버튼이 사라진다`() {
        val id = put(category = null)

        service.chooseCategory(MEMBER, id, Category.PLACE)

        assertEquals(ItemReclassifyState.HIDDEN, service.detail(MEMBER, id).reclassify)
    }

    @Test
    fun `저장물을 지우면 지금 시각으로 삭제 시각을 채우고 상세는 ITEM_NOT_FOUND 다`() {
        val id = put()

        service.delete(MEMBER, id)

        assertEquals(NOW, repository.findById(id)?.deletedAt)
        val error = assertFailsWith<AppException> { service.detail(MEMBER, id) }
        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `이미 지운 내 저장물을 다시 지우면 그대로 끝난다`() {
        val id = put(deletedAt = BASE)

        service.delete(MEMBER, id)

        assertEquals(BASE, repository.findById(id)?.deletedAt)
    }

    @Test
    fun `없는 · 다른 회원의 저장물은 지울 수 없고 ITEM_NOT_FOUND 다`() {
        val other = put(memberId = OTHER_MEMBER)

        listOf(999L, other).forEach { id ->
            val error = assertFailsWith<AppException> { service.delete(MEMBER, id) }

            assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        }
        assertNull(repository.findById(other)?.deletedAt)
    }

    @Test
    fun `다른 회원이 이미 지운 저장물을 지우면 ITEM_NOT_FOUND 다`() {
        val id = put(memberId = OTHER_MEMBER, deletedAt = BASE)

        val error = assertFailsWith<AppException> { service.delete(MEMBER, id) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `정리 중인 저장물도 지운다`() {
        val id = put(status = ProcessStatus.PROCESSING)

        service.delete(MEMBER, id)

        assertEquals(NOW, repository.findById(id)?.deletedAt)
    }

    @Test
    fun `동의를 철회해도 저장물을 지운다`() {
        val id = put()
        memberRepository.appendTermsAgreements(
            MEMBER,
            listOf(TermsAgreement(TermsType.PRIVACY, TermsType.PRIVACY.currentVersion, TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        service.delete(MEMBER, id)

        assertEquals(NOW, repository.findById(id)?.deletedAt)
    }

    @Test
    fun `미확인 저장물의 원문을 열면 확인으로 바뀐다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.DETAIL.name)

        assertEquals(NOW, repository.findById(id)?.confirmedAt)
    }

    @Test
    fun `이미 확인한 저장물의 원문을 열면 처음 확인 시각을 그대로 둔다`() {
        val id = put(confirmedAt = BASE)

        service.open(MEMBER, id, EntryPath.DETAIL.name)

        assertEquals(BASE, repository.findById(id)?.confirmedAt)
    }

    @Test
    fun `채팅에서 원문을 열어도 확인으로 바뀐다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.CHAT.name)

        assertEquals(NOW, repository.findById(id)?.confirmedAt)
    }

    @Test
    fun `원문을 열 때마다 원문 열기 기록을 들어온 곳과 함께 남긴다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.CHAT.name)
        service.open(MEMBER, id, EntryPath.DETAIL.name)

        assertEquals(
            listOf(opened(EntryPath.CHAT), opened(EntryPath.DETAIL)),
            events.all(),
        )
    }

    @Test
    fun `채팅에서 원문을 열면 답변 번호를 함께 기록한다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.CHAT.name, messageId = 7)

        assertEquals(
            listOf(mapOf("entryPath" to "CHAT", "messageId" to 7L)),
            events.all().map { it.properties },
        )
    }

    @Test
    fun `상세에서 원문을 열면 답변 번호가 와도 기록하지 않는다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.DETAIL.name, messageId = 7)

        assertEquals(listOf(opened(EntryPath.DETAIL)), events.all())
    }

    @Test
    fun `원문 열기에 맞지 않는 들어온 곳이면 확인만 하고 기록은 남기지 않는다`() {
        val ids = listOf(put(), put(savedAt = BASE.plusSeconds(1)))

        service.open(MEMBER, ids[0], "HOME")
        service.open(MEMBER, ids[1], EntryPath.COLLECTION.name)

        assertEquals(listOf(NOW, NOW), ids.map { repository.findById(it)?.confirmedAt })
        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `기록을 남기지 못해도 원문 열기는 확인으로 바뀐다`() {
        val id = put()
        events.failing = true

        service.open(MEMBER, id, EntryPath.DETAIL.name)

        assertEquals(NOW, repository.findById(id)?.confirmedAt)
    }

    @Test
    fun `정리가 끝나지 않았거나 실패한 저장물도 원문을 열면 확인으로 바뀐다`() {
        val ids = unfinishedItems()

        ids.forEach { service.open(MEMBER, it, EntryPath.DETAIL.name) }

        assertEquals(ids.map { NOW }, ids.map { repository.findById(it)?.confirmedAt })
    }

    @Test
    fun `정리가 끝나지 않았거나 실패한 저장물도 북마크를 켠다`() {
        val ids = unfinishedItems()

        ids.forEach { service.bookmark(MEMBER, it) }

        assertEquals(ids.map { NOW }, ids.map { repository.findById(it)?.bookmarkedAt })
    }

    @Test
    fun `정리가 끝나지 않았거나 실패한 저장물도 조회 기록을 남긴다`() {
        val ids = unfinishedItems()

        ids.forEach { service.view(MEMBER, it, EntryPath.COLLECTION.name) }

        assertEquals(ids.map { viewed(EntryPath.COLLECTION) }, events.all())
    }

    @Test
    fun `북마크를 두 번 켜도 켜진 상태다`() {
        val id = put()

        service.bookmark(MEMBER, id)
        service.bookmark(MEMBER, id)

        assertEquals(NOW, repository.findById(id)?.bookmarkedAt)
    }

    @Test
    fun `북마크를 두 번 꺼도 꺼진 상태다`() {
        val id = put(bookmarkedAt = BASE)

        service.unbookmark(MEMBER, id)
        service.unbookmark(MEMBER, id)

        assertNull(repository.findById(id)?.bookmarkedAt)
    }

    @Test
    fun `조회 기록은 부를 때마다 들어온 곳과 함께 남긴다`() {
        val id = put()

        service.view(MEMBER, id, EntryPath.COLLECTION.name)
        service.view(MEMBER, id, EntryPath.DASHBOARD.name)

        assertEquals(listOf(viewed(EntryPath.COLLECTION), viewed(EntryPath.DASHBOARD)), events.all())
    }

    @Test
    fun `조회 기록에 맞지 않는 들어온 곳이면 기록 없이 끝난다`() {
        val id = put()

        service.view(MEMBER, id, "HOME")
        service.view(MEMBER, id, EntryPath.DETAIL.name)

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `새 목록과 중복 안내에서 연 것도 조회 기록으로 남긴다`() {
        val id = put()
        val paths = listOf(EntryPath.CATEGORY, EntryPath.BOOKMARK, EntryPath.ATTENTION, EntryPath.DUPLICATE)

        paths.forEach { service.view(MEMBER, id, it.name) }

        assertEquals(paths.map { viewed(it) }, events.all())
    }

    @Test
    fun `조회 기록에만 쓰는 들어온 곳은 원문 열기에서 받지 않는다`() {
        val id = put()

        listOf("CATEGORY", "BOOKMARK", "ATTENTION", "DUPLICATE").forEach { service.open(MEMBER, id, it) }

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `모르는 들어온 곳이면 받은 값과 함께 경고를 남긴다`(output: CapturedOutput) {
        val id = put()

        service.view(MEMBER, id, "NEW_SCREEN")

        val line = output.out.lines().single { "모르는 들어온 곳" in it }
        assertTrue("WARN" in line, line)
        assertTrue(
            "event=item_viewed, memberId=$MEMBER, savedItemId=$id, entryPath=NEW_SCREEN, length=10" in line,
            line,
        )
    }

    @Test
    fun `모르는 들어온 곳이 값 이름의 모양이 아니면 원문 없이 길이만 남긴다`(output: CapturedOutput) {
        val id = put()

        service.open(MEMBER, id, "https://example.com/secret")

        val line = output.out.lines().single { "모르는 들어온 곳" in it }
        assertTrue("event=item_original_opened" in line && "entryPath=null, length=26" in line, line)
        assertFalse("secret" in output.out, output.out)
    }

    @Test
    fun `아는 들어온 곳이면 경고를 남기지 않는다`(output: CapturedOutput) {
        val id = put()

        service.view(MEMBER, id, EntryPath.DUPLICATE.name)

        assertFalse("모르는 들어온 곳" in output.out, output.out)
    }

    @Test
    fun `조회 기록은 저장물을 확인으로 바꾸지 않는다`() {
        val id = put()

        service.view(MEMBER, id, EntryPath.COLLECTION.name)

        assertNull(repository.findById(id)?.confirmedAt)
    }

    @Test
    fun `상세를 열면 본 횟수가 1 오르고 센 시각이 남는다`() {
        val id = put()

        service.view(MEMBER, id, EntryPath.COLLECTION.name)

        assertEquals(1 to NOW, viewsOf(id))
    }

    @Test
    fun `들어온 곳을 몰라도 상세를 열었으면 센다`() {
        val id = put()

        service.view(MEMBER, id, "UNKNOWN_SCREEN")

        assertEquals(1 to NOW, viewsOf(id))
    }

    @Test
    fun `채팅에서 원문을 바로 열면 본 횟수를 센다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.CHAT.name)

        assertEquals(1 to NOW, viewsOf(id))
    }

    @Test
    fun `상세 안에서 원문을 열거나 들어온 곳을 모르는 원문 열기는 세지 않는다`() {
        val id = put()

        service.open(MEMBER, id, EntryPath.DETAIL.name)
        service.open(MEMBER, id, "UNKNOWN_SCREEN")

        assertEquals(0 to null, viewsOf(id))
    }

    @Test
    fun `없거나 다른 회원의 것이거나 지운 저장물은 원문 열기 북마크 조회 기록 모두 ITEM_NOT_FOUND 다`() {
        val ids = listOf(999L, put(memberId = OTHER_MEMBER), put(savedAt = BASE.plusSeconds(1), deletedAt = BASE))
        val calls = listOf<(Long) -> Unit>(
            { service.open(MEMBER, it, EntryPath.DETAIL.name) },
            { service.bookmark(MEMBER, it) },
            { service.unbookmark(MEMBER, it) },
            { service.view(MEMBER, it, EntryPath.COLLECTION.name) },
            { service.open(MEMBER, it, EntryPath.CHAT.name) },
        )

        ids.forEach { id ->
            calls.forEach { call ->
                val error = assertFailsWith<AppException> { call(id) }

                assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
            }
        }
        assertEquals(emptyList(), events.all())
        assertEquals(listOf(0, 0), ids.drop(1).map { repository.findById(it)?.viewCount })
    }

    @Test
    fun `정리 상태 목록은 정리와 분류가 끝나지 않은 내 저장물을 최근 저장순 카드로 준다`() {
        val failed = put(savedAt = BASE.plusSeconds(2), status = ProcessStatus.FAILED, category = null)
        val pending = put(savedAt = BASE.plusSeconds(1), status = ProcessStatus.PENDING, category = null)
        val unclassified = put(savedAt = BASE, category = null)
        put(savedAt = BASE.plusSeconds(3))
        put(savedAt = BASE.plusSeconds(4), status = ProcessStatus.PENDING, category = null, deletedAt = NOW)
        put(savedAt = BASE.plusSeconds(5), status = ProcessStatus.PENDING, category = null, memberId = OTHER_MEMBER)

        val page = service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 20)

        assertEquals(listOf(failed, pending, unclassified), page.items.map { it.itemId })
        assertEquals(ImportChip.FAILED, page.items.first().chip)
        assertNull(page.nextCursor)
    }

    @Test
    fun `정리 상태 미분류 목록은 정리가 끝났고 카테고리가 없는 저장물만 준다`() {
        val unclassified = put(category = null)
        put(savedAt = BASE.plusSeconds(1), status = ProcessStatus.FAILED, category = null)
        put(savedAt = BASE.plusSeconds(2), status = ProcessStatus.PENDING, category = null)

        val page = service.importList(MEMBER, ImportFilter.UNCLASSIFIED, cursor = null, size = 20)

        assertEquals(listOf(unclassified), page.items.map { it.itemId })
    }

    @Test
    fun `정리 상태 목록 카드는 저장할 때 준 카드와 같다`() {
        val saved = service.save(MEMBER, "https://www.coupang.com/vp/1", memo = null).card

        val listed = service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 20).items.single()

        assertEquals(saved, listed)
    }

    @Test
    fun `정리 상태 목록에 더 남은 카드가 있으면 다음 커서로 이어 받는다`() {
        val ids = (0L..2).map { put(savedAt = BASE.plusSeconds(it), status = ProcessStatus.PENDING, category = null) }
            .reversed()

        val first = service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 2)
        val last = service.importList(MEMBER, ImportFilter.ALL, assertNotNull(first.nextCursor).encode(), size = 2)

        assertEquals(ids.subList(0, 2), first.items.map { it.itemId })
        assertEquals(ids.subList(2, 3), last.items.map { it.itemId })
        assertNull(last.nextCursor)
    }

    @Test
    fun `정리 상태 목록은 첫 페이지에만 필터와 상관없이 두 목록의 개수를 준다`() {
        (0L..2).forEach { put(savedAt = BASE.plusSeconds(it), status = ProcessStatus.PENDING, category = null) }
        put(category = null)
        put(status = ProcessStatus.FAILED, category = Category.ETC)
        put()

        val all = service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 2)
        val unclassified = service.importList(MEMBER, ImportFilter.UNCLASSIFIED, cursor = null, size = 2)
        val next = service.importList(MEMBER, ImportFilter.ALL, assertNotNull(all.nextCursor).encode(), size = 2)

        assertEquals(ImportCounts(all = 4, unclassified = 1), all.counts)
        assertEquals(ImportCounts(all = 4, unclassified = 1), unclassified.counts)
        assertNull(next.counts)
    }

    @Test
    fun `정리 상태 목록 크기가 1에서 50 사이가 아니거나 커서가 서버가 만든 것이 아니면 INVALID_INPUT 이다`() {
        val calls = listOf(
            { service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 0) },
            { service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 51) },
            { service.importList(MEMBER, ImportFilter.ALL, cursor = "abc", size = 20) },
        )

        calls.forEach { call ->
            assertEquals(CommonError.INVALID_INPUT, assertFailsWith<AppException> { call() }.errorCode)
        }
    }

    @Test
    fun `정리 상태 확인은 목록에 남은 저장물을 카드로 주고 분류가 끝난 저장물은 완료로 준다`() {
        val processing = put(status = ProcessStatus.PROCESSING, category = null)
        val unclassified = put(category = null)
        val classified = put()

        val status = service.importStatus(MEMBER, listOf(processing, unclassified, classified))

        assertEquals(listOf(processing, unclassified), status.items.map { it.itemId })
        assertEquals(ImportChip.PROCESSING, status.items.first().chip)
        assertEquals(listOf(classified), status.completedItemIds)
    }

    @Test
    fun `정리 상태 확인은 지금 두 목록의 개수를 준다`() {
        val processing = put(status = ProcessStatus.PROCESSING, category = null)
        put(category = null)
        put(status = ProcessStatus.FAILED, category = null)
        put()

        val status = service.importStatus(MEMBER, listOf(processing))

        assertEquals(ImportCounts(all = 3, unclassified = 1), status.counts)
    }

    @Test
    fun `미분류 저장물에 카테고리를 고르면 정리 상태 목록에서 빠지고 확인에서는 완료다`() {
        val unclassified = put(status = ProcessStatus.DONE, category = null)

        service.chooseCategory(MEMBER, unclassified, Category.PLACE)

        assertEquals(emptyList(), service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 20).items)
        assertEquals(listOf(unclassified), service.importStatus(MEMBER, listOf(unclassified)).completedItemIds)
    }

    @Test
    fun `정리 실패 저장물은 카테고리를 고르면 정리 상태 목록에서 빠지고 정리 실패인 채로 컬렉션에 들어간다`() {
        val failed = put(status = ProcessStatus.FAILED, category = null)

        service.chooseCategory(MEMBER, failed, Category.PLACE)

        assertEquals(emptyList(), service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 20).items)
        assertEquals(listOf(failed), service.importStatus(MEMBER, listOf(failed)).completedItemIds)
        assertEquals(
            listOf(failed),
            service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 20).items.map { it.itemId },
        )
        assertEquals(ProcessStatus.FAILED, service.detail(MEMBER, failed).processStatus)
    }

    @Test
    fun `정리 상태 확인은 지운 저장물과 다른 회원의 저장물과 없는 ID 를 어디에도 넣지 않는다`() {
        val deleted = put(status = ProcessStatus.PENDING, category = null, deletedAt = NOW)
        val deletedClassified = put(deletedAt = NOW)
        val others = put(status = ProcessStatus.PENDING, category = null, memberId = OTHER_MEMBER)
        val othersClassified = put(memberId = OTHER_MEMBER)

        val status = service.importStatus(MEMBER, listOf(deleted, deletedClassified, others, othersClassified, 999L))

        assertEquals(emptyList(), status.items)
        assertEquals(emptyList(), status.completedItemIds)
    }

    @Test
    fun `정리 상태 확인은 같은 ID 를 여러 번 보내도 한 번만 준다`() {
        val pending = put(status = ProcessStatus.PENDING, category = null)
        val classified = put()

        val status = service.importStatus(MEMBER, listOf(pending, classified, pending, classified))

        assertEquals(listOf(pending), status.items.map { it.itemId })
        assertEquals(listOf(classified), status.completedItemIds)
    }

    @Test
    fun `정리 상태 확인의 ID 가 1개에서 50개 사이가 아니면 INVALID_INPUT 이다`() {
        listOf(emptyList(), (1L..51).toList()).forEach { ids ->
            val error = assertFailsWith<AppException> { service.importStatus(MEMBER, ids) }

            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        }
    }

    @Test
    fun `필수 약관 동의가 남은 회원도 정리 상태 목록과 확인을 부를 수 있다`() {
        val pending = put(status = ProcessStatus.PENDING, category = null)
        memberRepository.appendTermsAgreements(
            MEMBER,
            listOf(TermsAgreement(TermsType.PRIVACY, TermsType.PRIVACY.currentVersion, TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        val page = service.importList(MEMBER, ImportFilter.ALL, cursor = null, size = 20)
        val status = service.importStatus(MEMBER, listOf(pending))

        assertEquals(listOf(pending), page.items.map { it.itemId })
        assertEquals(listOf(pending), status.items.map { it.itemId })
    }

    private fun opened(entryPath: EntryPath) =
        BehaviorEvent(BehaviorEventName.ITEM_ORIGINAL_OPENED, MEMBER, mapOf("entryPath" to entryPath.name), NOW)

    private fun viewsOf(id: Long) = repository.findById(id)!!.let { it.viewCount to it.lastViewedAt }

    private fun viewed(entryPath: EntryPath) =
        BehaviorEvent(BehaviorEventName.ITEM_VIEWED, MEMBER, mapOf("entryPath" to entryPath.name), NOW)

    private fun unfinishedItems(): List<Long> =
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.FAILED)
            .mapIndexed { index, status -> put(savedAt = BASE.plusSeconds(index.toLong()), status = status) }

    private fun put(
        memberId: Long = MEMBER,
        savedAt: Instant = BASE,
        status: ProcessStatus = ProcessStatus.DONE,
        deletedAt: Instant? = null,
        category: Category? = Category.CONTENT,
        confirmedAt: Instant? = null,
        bookmarkedAt: Instant? = null,
        ogImageUrl: String? = null,
    ): Long = repository.put(
        savedItem(
            memberId = memberId,
            createdAt = savedAt,
            processStatus = status,
            deletedAt = deletedAt,
            category = category,
            confirmedAt = confirmedAt,
            bookmarkedAt = bookmarkedAt,
            ogImageUrl = ogImageUrl,
        ),
    ).id!!

    private fun agreedMember() = Member.create("승환", null, NOW).copy(
        termsAgreements = TermsType.entries.map { TermsAgreement(it, it.currentVersion, TermsAction.AGREED, NOW) },
    )

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L
        private val BASE = Instant.parse("2026-12-01T00:00:00Z")
        private val NOW = Instant.parse("2026-12-03T00:00:00Z")
    }
}
