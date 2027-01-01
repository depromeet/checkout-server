package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.image.ImageUploadMemory
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobCompletionService
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.job.ProcessingJobService
import com.depromeet.checkout.core.job.ProcessingJobSettings
import com.depromeet.checkout.core.link.FakeRegistrableDomains
import com.depromeet.checkout.core.link.RegistrableDomains
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.llmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** 가짜 구현으로 조립한 [ItemService]. 작업 수행 구현은 없어서 발행까지만 한다. */
fun itemService(
    items: SavedItemRepository = FakeSavedItemRepository(),
    members: MemberRepository = FakeMemberRepository(),
    jobs: ProcessingJobRepository = FakeProcessingJobRepository { items.findById(it)?.memberId },
    queue: FakeJobQueue = FakeJobQueue(),
    settings: ItemLimitSettings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20),
    domains: RegistrableDomains = FakeRegistrableDomains(),
    behaviorEvents: FakeBehaviorEventRepository = FakeBehaviorEventRepository(),
    deadline: ProcessingDeadline = ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
    images: ImageStorage = FakeImageStorage(),
    uploadMemory: ImageUploadMemory = ImageUploadMemory(ImageUpload.MAX_BYTES * 2, Duration.ZERO),
    clock: Clock = FixedClock(Instant.parse("2026-12-12T03:00:00Z")),
    batches: ImportBatchRepository = FakeImportBatchRepository(),
    writeService: ItemWriteService = ItemWriteService(
        members,
        MemberConsentService(members),
        items,
        batches,
        jobs,
        settings,
        deadline,
        MemberAccountService(members),
        clock,
    ),
): ItemService {
    val jobService = ProcessingJobService(
        jobs,
        queue,
        emptyList(),
        JobCompletionService(jobs, clock),
        ProcessingJobSettings(
            maxAttempts = 3,
            runningTimeout = Duration.ofMinutes(5),
            republishAfter = Duration.ofMinutes(10),
            republishBatchSize = 100,
            retryDelay = Duration.ofSeconds(30),
            waitingInFlight = 6,
        ),
        clock,
    )
    return ItemService(
        items,
        batches,
        writeService,
        jobService,
        jobs,
        settings,
        domains,
        members,
        MemberConsentService(members),
        BehaviorEventService(behaviorEvents, clock),
        deadline,
        MemberAccountService(members),
        images,
        uploadMemory,
        clock,
    )
}

/** 이미 읽은 파일을 올린다. */
fun ItemService.uploadImage(memberId: Long, content: ByteArray, originalHash: String? = null): ImageUploadResult =
    uploadImage(memberId, content.size.toLong(), originalHash) { content }

/** 가짜 구현으로 조립한 채팅 검색 [ItemSearchService]. */
fun itemSearchService(
    items: FakeSavedItemRepository = FakeSavedItemRepository(),
    members: FakeMemberRepository = FakeMemberRepository(),
    embeddingClient: FakeEmbeddingClient = FakeEmbeddingClient(),
    usages: FakeLlmUsageRepository = FakeLlmUsageRepository(),
    settings: ItemSearchSettings = ItemSearchSettings(minSimilarity = 0.62),
    clock: Clock = FixedClock(Instant.parse("2026-12-12T03:00:00Z")),
): ItemSearchService = ItemSearchService(
    items,
    LlmService(
        FakeLlmClient(),
        embeddingClient,
        usages,
        MemberAccountService(members),
        llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
        clock,
    ),
    settings,
)
