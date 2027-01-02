package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.itemSearchService
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FakeLinkContentFetcher
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.link.fetchedLink
import com.depromeet.checkout.core.link.instagramPost
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.llmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 인스타그램 게시물의 정리: AI 가 만든 제목, 만료되는 대표 이미지를 복사한 썸네일, 읽지 못한 게시물. */
@ExtendWith(OutputCaptureExtension::class)
class InstagramPostAnalyzeTest {
    private val clock = FixedClock(Instant.parse("2026-12-28T03:00:00Z"))
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val fetcher = FakeLinkContentFetcher { instagramPost(it) }.apply { postImage = { IMAGE } }
    private val analyzer = FakeItemAnalyzer().apply { analysis = analysis.copy(title = "홍길동의 성수동 카페 게시물") }
    private val images = FakeImageStorage()
    private val members = FakeMemberRepository().apply { save(agreedMember(id = 1)) }

    @Test
    fun `게시물은 글을 분석하고 AI 가 만든 제목을 저장한다`() {
        val item = post()

        process(item)

        val request = analyzer.requests.single()
        assertTrue(request.instagramPost)
        assertEquals("홍길동 on Instagram" to "성수동 카페에 다녀왔다.", request.title to request.body)
        val saved = reload(item)
        assertEquals("홍길동의 성수동 카페 게시물", saved.title)
        assertEquals(Category.PLACE to "성수동 카페 소개", saved.category to saved.summary)
    }

    @Test
    fun `대표 이미지를 복사해 두고 만료되는 원래 주소는 저장하지 않는다`() {
        val item = post()

        process(item)

        val saved = reload(item)
        assertNull(saved.ogImageUrl)
        val file = images.files.getValue(assertNotNull(saved.thumbnailKey))
        assertTrue(saved.thumbnailKey!!.value.startsWith("thumbnails/"))
        assertContentEquals(IMAGE, file.content)
        assertEquals(listOf("https://scontent.cdninstagram.com/v/1.jpg"), fetcher.imageRequests)
    }

    @Test
    fun `다시 실행하면 같은 파일에 덮어써 남는 파일이 없다`() {
        val item = post()
        val job = jobFor(item)

        handler().handle(job)
        handler().handle(job).save()

        assertEquals(setOf(reload(item).thumbnailKey), images.files.keys.toSet<ImageKey?>())
    }

    @Test
    fun `이미지를 받거나 올리지 못해도 썸네일 없이 정리를 끝낸다`() {
        val failures = mapOf<String, () -> Unit>(
            "받지 못함" to { fetcher.postImage = { throw AppException(LinkError.LINK_UNAVAILABLE, "status=503") } },
            "이미지가 아님" to { fetcher.postImage = { "글".toByteArray() } },
            "이미지 서버가 주지 않음" to { fetcher.postImage = { null } },
            "올리지 못함" to {
                fetcher.postImage = { IMAGE }
                images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=503")
            },
            "예상하지 못한 오류" to { images.failure = IllegalStateException("저장소 장애") },
        )

        for ((name, fail) in failures) {
            fail()
            val item = post()
            process(item)

            val saved = reload(item)
            assertEquals("홍길동의 성수동 카페 게시물" to null, saved.title to saved.thumbnailKey, name)
        }
        assertTrue(images.files.isEmpty())
    }

    @Test
    fun `썸네일을 복사하지 못하면 주소 없이 원인만 WARN 으로 남긴다`(output: CapturedOutput) {
        fetcher.postImage = { throw AppException(LinkError.LINK_BLOCKED, "status=403") }
        val item = post()

        process(item)

        val line = output.out.lines().single { "썸네일을 복사하지 못해" in it }
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("savedItemId=${item.id}, cause=LINK_BLOCKED, detail=status=403"), line)
        assertFalse("cdninstagram" in output.out)
    }

    @Test
    fun `복사하는 사이 저장물을 지웠으면 올린 파일도 지운다`() {
        val item = post()
        images.whileUploading = { items.delete(item.id!!, clock.instant()) }

        handler().handle(jobFor(item))

        assertEquals(1, images.deleteCalls)
        assertTrue(images.files.isEmpty())
        assertNull(reload(item).thumbnailKey)
    }

    @Test
    fun `복사하는 사이 지운 저장물의 파일을 지우지 못하면 이름을 남겨 새벽 정리 작업이 지우게 한다`() {
        val service = itemService(items = items, members = members, images = images, clock = clock)
        val item = post()
        images.whileUploading = {
            // 삭제 API 는 아직 없는 파일을 지우고 이름을 비운다. 그 뒤에 올리기가 끝난다.
            service.delete(memberId = 1, itemId = item.id!!)
            assertNull(reload(item).thumbnailKey)
            images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=503")
        }

        handler().handle(jobFor(item))

        val left = items.findRemovableThumbnails(limit = 10).single()
        assertEquals(item.id to images.files.keys.single(), left.savedItemId to left.key)
        images.failure = null
        service.removeImages()
        assertTrue(images.files.isEmpty())
        assertNull(reload(item).thumbnailKey)
    }

    @Test
    fun `다시 정리하다 이미지를 받거나 올리지 못하면 보이던 썸네일을 그대로 둔다`(output: CapturedOutput) {
        val failures = mapOf<String, () -> Unit>(
            "받지 못함" to { fetcher.postImage = { null } },
            "올리지 못함" to {
                fetcher.postImage = { IMAGE }
                images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=503")
            },
        )

        for ((name, fail) in failures) {
            val key = ImageKey.create(ImageFolder.THUMBNAIL)
            images.upload(key, ImageUpload.check(IMAGE))
            val item = items.put(
                savedItem(
                    originalUrl = "https://www.instagram.com/p/DXtnrWFEt1z/",
                    platform = Platform.OTHER,
                    processStatus = ProcessStatus.FAILED,
                    title = "홍길동의 성수동 카페 게시물",
                    ogImageUrl = null,
                    thumbnailKey = key,
                ),
            )
            fail()

            process(item, JobReason.RETRY)

            assertEquals(key, reload(item).shownThumbnailKey, name)
            assertTrue(key in images.files, name)
        }
        assertEquals(0, images.deleteCalls)
        assertEquals(2, output.out.lines().count { "썸네일을 복사하지 못해 있던 썸네일을 그대로 둔다" in it })
    }

    @Test
    fun `글로 정리한 게시물을 다시 읽지 못하거나 글이 없어졌으면 있던 제목 · 요약 · 주제어 · 썸네일을 지키고 링크만으로 바꾸지 않는다`() {
        val cases = listOf(FetchMiss.POST_UNREADABLE, FetchMiss.POST_WITHOUT_TEXT).flatMap { miss ->
            listOf(
                miss to Triple(JobReason.CATEGORY_CHANGED, ProcessStatus.DONE, "주말에 갈 카페"),
                miss to Triple(JobReason.RETRY, ProcessStatus.FAILED, null),
            )
        }

        for ((miss, case) in cases) {
            val (reason, status, memo) = case
            fetcher.result = { linkOnly(it, miss) }
            val before = items.put(
                savedItem(
                    originalUrl = "https://www.instagram.com/p/DXtnrWFEt1z/",
                    platform = Platform.OTHER,
                    processStatus = status,
                    category = Category.ETC,
                    categorySource = CategorySource.AI,
                    title = "홍길동의 성수동 카페 게시물",
                    summary = "글로 만든 요약",
                    ogImageUrl = null,
                    memo = memo,
                    thumbnailKey = ImageKey.create(ImageFolder.THUMBNAIL),
                ),
            )
            val keywords = listOf("성수동", "카페")
            items.replaceKeywords(before.id!!, keywords, clock.instant())

            val next = process(before, reason)

            val after = reload(before)
            assertEquals(
                listOf(before.title, before.summary, before.collectLevel, before.thumbnailKey),
                listOf(after.title, after.summary, after.collectLevel, after.thumbnailKey),
                "$miss $reason",
            )
            assertEquals(CollectLevel.AUTO, after.collectLevel, "$miss $reason")
            assertEquals(keywords, items.findKeywords(before.id!!).map { it.keyword }, "$miss $reason")
            assertEquals(JobType.EMBED, jobs.findById(next!!)!!.jobType, "$miss $reason")
        }
    }

    @Test
    fun `정리에 실패한 게시물을 메모로 분류할 때 아이디와 물음표 뒤 값을 뺀 주소를 보낸다`() {
        val item = items.put(
            savedItem(
                originalUrl = "https://www.instagram.com/gildong.h/reel/DXtnrWFEt1z/?igsh=abc",
                platform = Platform.OTHER,
                processStatus = ProcessStatus.FAILED,
                category = null,
                title = null,
                memo = "주말에 갈 카페",
            ),
        )

        process(item, JobReason.MEMO_CLASSIFY)

        assertEquals("https://www.instagram.com/reel/DXtnrWFEt1z/", analyzer.requests.single().url)
    }

    @Test
    fun `게시물에 접근할 수 없어 메모로만 분류할 때도 아이디와 물음표 뒤 값을 뺀 주소를 보낸다`() {
        fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND, "cause=UnknownHostException")
        val item = items.put(
            savedItem(
                originalUrl = "https://www.instagram.com/gildong.h/p/DXtnrWFEt1z/?igsh=abc",
                platform = Platform.OTHER,
                processStatus = ProcessStatus.PENDING,
                category = null,
                title = null,
                memo = "주말에 갈 카페",
            ),
        )

        process(item)

        assertEquals("https://www.instagram.com/p/DXtnrWFEt1z/", analyzer.requests.single().url)
    }

    @Test
    fun `재분류는 썸네일을 다시 복사하지 않는다`() {
        val key = ImageKey.create(ImageFolder.THUMBNAIL)
        val item = items.put(savedItem(ogImageUrl = null, category = null, thumbnailKey = key))

        process(item, JobReason.CATEGORY_CHANGED)

        assertTrue(fetcher.imageRequests.isEmpty())
        assertEquals(key, reload(item).thumbnailKey)
    }

    @Test
    fun `대표 이미지 주소가 만료되지 않는 다른 링크는 복사하지 않고 주소를 저장한다`() {
        fetcher.result = { fetchedLink(it) }
        val item = post()

        process(item)

        val saved = reload(item)
        assertEquals("https://img.example.com/fetched.png" to null, saved.ogImageUrl to saved.thumbnailKey)
        assertEquals("수집한 제목", saved.title)
        assertTrue(fetcher.imageRequests.isEmpty())
    }

    @Test
    fun `읽지 못했거나 글이 없는 게시물은 분석하지 않고 기타로 두며 링크만 남긴다`() {
        for (miss in listOf(FetchMiss.POST_UNREADABLE, FetchMiss.POST_WITHOUT_TEXT)) {
            fetcher.result = { linkOnly(it, miss) }
            val item = post()

            val next = process(item)

            val saved = reload(item)
            assertEquals(CollectLevel.LINK_MEMO, saved.collectLevel, "$miss")
            assertEquals(null to null, saved.title to saved.thumbnailKey, "$miss")
            assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource, "$miss")
            assertEquals(JobType.EMBED, jobs.findById(next!!)!!.jobType, "$miss")
        }
        assertTrue(analyzer.requests.isEmpty())
    }

    @Test
    fun `읽지 못한 게시물은 무엇을 받았는지 누락 로그에 상세로 남기고 주소는 남기지 않는다`(output: CapturedOutput) {
        fetcher.result = { linkOnly(it, FetchMiss.POST_UNREADABLE).copy(missDetail = "status=429") }
        val item = post()

        process(item)

        val line = output.out.lines().single { "miss=" in it }
        assertTrue("INFO" in line, line)
        assertTrue("savedItemId=${item.id}, miss=POST_UNREADABLE, detail=status=429" in line, line)
        assertFalse(item.originalUrl!! in line, line)
    }

    @Test
    fun `읽지 못한 게시물에 메모가 있으면 메모로만 카테고리를 고르고 제목은 만들지 않는다`() {
        fetcher.result = { linkOnly(it, FetchMiss.POST_UNREADABLE) }
        analyzer.analysis = analyzer.analysis.copy(title = null)
        val item = post(memo = "주말에 갈 카페")

        process(item)

        assertFalse(analyzer.requests.single().instagramPost)
        val saved = reload(item)
        assertEquals(CategorySource.AI to null, saved.categorySource to saved.title)
    }

    @Test
    fun `정리된 게시물은 제목 · 요약 · 주제어로 채팅에서 찾는다`() {
        val item = post()
        val embedJobId = process(item)
        val embeddingClient = FakeEmbeddingClient(
            vectorOf = { if ("성수동 카페" in it.text) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f) },
        )
        val embedHandler = EmbedJobHandler(
            items,
            jobs,
            LlmService(
                FakeLlmClient(),
                embeddingClient,
                FakeLlmUsageRepository(),
                MemberAccountService(members),
                llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
                clock,
            ),
            MemberConsentService(members),
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            clock,
        )
        embedHandler.handle(jobs.findById(embedJobId!!)!!).save()

        val search = itemSearchService(items, members, embeddingClient = embeddingClient, clock = clock)
        val hits = search.searchRelated(memberId = 1, question = "성수동 카페 어디였지", chatMessageId = 1, limit = 5)

        assertEquals(listOf("홍길동의 성수동 카페 게시물"), hits.map { it.item.title })
    }

    private fun linkOnly(url: String, miss: FetchMiss) = fetchedLink(
        url = url,
        title = null,
        description = null,
        body = null,
        miss = miss,
        collectLevel = CollectLevel.LINK_MEMO,
    ).copy(platform = Platform.OTHER, ogImageUrl = null)

    private fun handler() =
        AnalyzeJobHandler(items, jobs, fetcher, analyzer, MemberConsentService(members), images, clock)

    private fun process(item: SavedItem, reason: JobReason = JobReason.INITIAL): Long? =
        handler().handle(jobFor(item, reason)).save()

    private fun jobFor(item: SavedItem, reason: JobReason = JobReason.INITIAL): ProcessingJob =
        jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, reason, clock.instant()))!!

    private fun reload(item: SavedItem): SavedItem = items.findById(item.id!!)!!

    private fun post(memo: String? = null): SavedItem = items.put(
        savedItem(
            originalUrl = "https://www.instagram.com/p/DXtnrWFEt1z/",
            platform = Platform.OTHER,
            processStatus = ProcessStatus.PENDING,
            category = null,
            title = null,
            ogImageUrl = null,
            memo = memo,
        ),
    )

    private companion object {
        val IMAGE = pngBytes(width = 640, height = 640)
    }
}
