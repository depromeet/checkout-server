package com.depromeet.checkout.worker

import com.depromeet.checkout.core.auth.AuthSettings
import com.depromeet.checkout.core.auth.FakeAccessTokenIssuer
import com.depromeet.checkout.core.auth.FakeRefreshTokenRepository
import com.depromeet.checkout.core.auth.RefreshToken
import com.depromeet.checkout.core.auth.TokenService
import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatAnswerRunner
import com.depromeet.checkout.core.chat.ChatAnswerService
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.FakeChatAnswerer
import com.depromeet.checkout.core.chat.FakeChatMessageRepository
import com.depromeet.checkout.core.chat.FakeChatRepository
import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.awaitUntil
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemSearchService
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.item.uploadImage
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobService
import com.depromeet.checkout.core.job.TEST_PROCESSING_JOB_SETTINGS
import com.depromeet.checkout.core.job.processingJobService
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.WithdrawnMemberCleanupService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.worker.chat.ChatAnswerRunnerConfig
import com.depromeet.checkout.worker.job.JobReceiveLoop
import com.depromeet.checkout.worker.job.JobWorkerConfig
import com.depromeet.checkout.worker.schedule.BehaviorEventCleanupScheduler
import com.depromeet.checkout.worker.schedule.ChatStaleAnswerScheduler
import com.depromeet.checkout.worker.schedule.ItemImageCleanupScheduler
import com.depromeet.checkout.worker.schedule.ItemRecoveryScheduler
import com.depromeet.checkout.worker.schedule.JobRepublishScheduler
import com.depromeet.checkout.worker.schedule.ProcessingDeadlineScheduler
import com.depromeet.checkout.worker.schedule.RefreshTokenCleanupScheduler
import com.depromeet.checkout.worker.schedule.SchedulingConfig
import com.depromeet.checkout.worker.schedule.WaitingJobScheduler
import com.depromeet.checkout.worker.schedule.WithdrawnMemberCleanupScheduler
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 설정 플래그로 받기 루프와 예약 작업을 켜고 끈다. */
class WorkerSwitchTest {
    private val clock = FixedClock(Instant.parse("2026-11-21T03:00:00Z"))
    private val jobRepository = FakeProcessingJobRepository()
    private val jobQueue = FakeJobQueue()
    private val service = processingJobService(jobRepository, jobQueue, emptyList(), clock)
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val memberRepository = FakeMemberRepository()
    private val tokenService = TokenService(
        memberRepository,
        refreshTokenRepository,
        FakeAccessTokenIssuer(),
        AuthSettings(refreshTokenReuseGrace = Duration.ofSeconds(30)),
        clock,
    )
    private val withdrawnMemberCleanupService = WithdrawnMemberCleanupService(memberRepository, emptyList(), clock)
    private val savedItems = FakeSavedItemRepository()
    private val deadlineMembers = FakeMemberRepository()
    private val deadlineJobs = FakeProcessingJobRepository { savedItems.findById(it)?.memberId }
    private val images = FakeImageStorage()
    private val deadlineItemService =
        itemService(savedItems, deadlineMembers, deadlineJobs, images = images, clock = clock)
    private var scheduledItemService = deadlineItemService
    private val chatRepository = FakeChatRepository()
    private val chatMessageRepository = FakeChatMessageRepository(chatRepository, clock)
    private val behaviorEvents = FakeBehaviorEventRepository()
    private val behaviorEventService = BehaviorEventService(behaviorEvents, clock)
    private val chatAnswerService = ChatAnswerService(
        chatRepository,
        chatMessageRepository,
        itemSearchService(clock = clock),
        FakeChatAnswerer(),
        MemberConsentService(FakeMemberRepository()),
        behaviorEventService,
        clock,
    )

    @Test
    fun `WORKER_ENABLED 가 false 여도 채팅 답변 실행기는 뜬다`() {
        context("worker.enabled" to "false", "scheduler.enabled" to "false").use { context ->
            assertEquals(1, context.getBeansOfType(ChatAnswerRunner::class.java).size)
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 멈춘 답변 정리 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(ChatStaleAnswerScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 30초 넘게 만드는 중인 답변을 주기적으로 실패로 끝낸다`() {
        val chatId = chatRepository.save(Chat.create(1, clock.instant())).id!!
        val answer = chatMessageRepository.save(ChatMessage.answer(chatId, clock.instant()))
        clock.advance(Duration.ofSeconds(31))

        context("scheduler.enabled" to "true", "chat.stale-answer-check-interval" to "PT0.05S").use {
            awaitUntil { chatMessageRepository.findById(answer.id!!)!!.status == ChatMessageStatus.FAILED }
        }
    }

    @Test
    fun `WORKER_ENABLED 가 false 면 받기 루프가 뜨지 않는다`() {
        context("worker.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(JobReceiveLoop::class.java).isEmpty())
            assertTrue(jobQueue.receiveRequests.isEmpty())
        }
    }

    @Test
    fun `WORKER_ENABLED 가 true 면 받기 루프가 큐에서 받는다`() {
        context("worker.enabled" to "true", "worker.concurrency" to "2").use {
            awaitUntil { jobQueue.receiveRequests.isNotEmpty() }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 재발행 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(JobRepublishScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 멈춘 작업을 주기적으로 다시 발행한다`() {
        val job = jobRepository.create(ProcessingJob.create(1, JobType.ANALYZE, JobReason.INITIAL, clock.instant()))!!
        clock.advance(TEST_PROCESSING_JOB_SETTINGS.republishAfter.plusSeconds(1))

        context("scheduler.enabled" to "true", "job.republish-interval" to "PT0.05S").use {
            awaitUntil { jobQueue.published.contains(job.id) }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 차례를 기다리는 작업을 발행하는 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(WaitingJobScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 차례를 기다리는 작업을 주기적으로 발행한다`() {
        val jobs = jobRepository.createGroup(
            (1L..2L).map { ProcessingJob.create(it, JobType.ANALYZE, JobReason.INITIAL, clock.instant()) },
        )

        context("scheduler.enabled" to "true", "job.waiting-publish-interval" to "PT0.05S").use {
            awaitUntil { jobQueue.published.containsAll(jobs.map { it.id }) }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 정리 5분 마감 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(ProcessingDeadlineScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 5분이 지나도 정리 중인 저장물을 주기적으로 정리 실패로 끝낸다`() {
        val memberId = deadlineMembers.save(agreedMember(now = clock.instant())).id!!
        val item = savedItems.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.PROCESSING, createdAt = clock.instant()),
        )
        val job = ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.INITIAL, clock.instant())
        deadlineJobs.start(deadlineJobs.create(job)!!.id!!, clock.instant(), clock.instant())
        clock.advance(Duration.ofMinutes(5))

        context("scheduler.enabled" to "true", "item.processing-deadline-check-interval" to "PT0.05S").use {
            awaitUntil { savedItems.findById(item.id!!)!!.processStatus == ProcessStatus.FAILED }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 멈춘 저장물을 다시 챙기는 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(ItemRecoveryScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 정리 전에 멈춘 저장물의 정리를 주기적으로 이어 간다`() {
        val itemId = savedItems.put(savedItem(memberId = agreedMemberId(), processStatus = ProcessStatus.PENDING)).id!!

        context("scheduler.enabled" to "true", "item.stalled-item-resume-cron" to "* * * * * *").use {
            awaitUntil { deadlineJobs.existsActiveAnalyze(itemId) }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 벡터가 없는 저장물의 벡터를 주기적으로 다시 만든다`() {
        val itemId = savedItems.put(savedItem(memberId = agreedMemberId(), memo = "카페")).id!!

        context("scheduler.enabled" to "true", "item.embedding-recreate-cron" to "* * * * * *").use {
            awaitUntil { deadlineJobs.existsActiveEmbed(itemId) }
        }
    }

    @Test
    fun `벡터 재생성이 오래 걸려도 멈춘 답변 정리는 밀리지 않는다`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slowItems = object : SavedItemRepository by savedItems {
            override fun findIdsWithoutFreshEmbeddingAfter(afterId: Long, limit: Int): List<Long> {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                return emptyList()
            }
        }
        scheduledItemService = itemService(slowItems, deadlineMembers, deadlineJobs, clock = clock)

        context(
            "scheduler.enabled" to "true",
            "item.embedding-recreate-cron" to "* * * * * *",
            "chat.stale-answer-check-interval" to "PT0.05S",
        ).use {
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS))
                val chatId = chatRepository.save(Chat.create(1, clock.instant())).id!!
                val answer = chatMessageRepository.save(ChatMessage.answer(chatId, clock.instant()))
                clock.advance(Duration.ofSeconds(31))

                awaitUntil { chatMessageRepository.findById(answer.id!!)!!.status == ChatMessageStatus.FAILED }
            } finally {
                release.countDown()
            }
        }
    }

    private fun agreedMemberId(): Long = deadlineMembers.save(agreedMember(now = clock.instant())).id!!

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 만료 토큰 정리 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(RefreshTokenCleanupScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 만료된 리프레시 토큰을 주기적으로 지운다`() {
        val expired = refreshTokenRepository.save(
            RefreshToken.create(1, "a".repeat(64), UUID.randomUUID(), clock.instant()),
        )
        clock.advance(RefreshToken.VALIDITY.plus(TokenService.EXPIRED_RETENTION))
        val live = refreshTokenRepository.save(
            RefreshToken.create(1, "b".repeat(64), UUID.randomUUID(), clock.instant()),
        )

        context("scheduler.enabled" to "true", "auth.expired-refresh-token-cleanup-interval" to "PT0.05S").use {
            awaitUntil { refreshTokenRepository.findByTokenHash(expired.tokenHash) == null }
        }

        assertNotNull(refreshTokenRepository.findByTokenHash(live.tokenHash))
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 행동 이벤트 정리 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(BehaviorEventCleanupScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 90일이 지난 행동 이벤트를 주기적으로 지운다`() {
        behaviorEventService.record(BehaviorEventName.ITEM_VIEWED, 1, emptyMap())
        clock.advance(Duration.ofDays(90).plusSeconds(1))
        behaviorEventService.record(BehaviorEventName.ITEM_VIEWED, 2, emptyMap())

        context("scheduler.enabled" to "true", "metric.expired-behavior-event-cleanup-interval" to "PT0.05S").use {
            awaitUntil { behaviorEvents.all().map { it.memberId } == listOf(2L) }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 이미지 정리 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(ItemImageCleanupScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 false 면 탈퇴 회원 삭제 예약 작업이 뜨지 않는다`() {
        context("scheduler.enabled" to "false").use { context ->
            assertTrue(context.getBeansOfType(WithdrawnMemberCleanupScheduler::class.java).isEmpty())
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 업로드만 하고 저장하지 않은 이미지를 정한 시각에 지운다`() {
        deadlineItemService.uploadImage(deadlineMembers.signUpAgreed("image"), pngBytes())
        clock.advance(Duration.ofHours(26))

        context("scheduler.enabled" to "true", "item.image.cleanup-cron" to "* * * * * *").use {
            awaitUntil { images.files.isEmpty() }
        }
    }

    @Test
    fun `SCHEDULER_ENABLED 가 true 면 탈퇴한 지 30일이 지난 회원을 정해진 시각에 지운다`() {
        val withdrawnId = memberRepository.signUpAgreed("kakao-withdrawn", clock.instant())
        memberRepository.withdraw(memberRepository.findById(withdrawnId)!!.withdraw(clock.instant()))
        val activeId = memberRepository.signUpAgreed("kakao-active", clock.instant())
        clock.advance(Duration.ofDays(30).plusSeconds(1))

        context("scheduler.enabled" to "true", "member.withdrawn-member-cleanup-cron" to "* * * * * *").use {
            awaitUntil { memberRepository.findById(withdrawnId) == null }
        }

        assertNotNull(memberRepository.findById(activeId))
    }

    private fun context(vararg properties: Pair<String, String>): AnnotationConfigApplicationContext =
        AnnotationConfigApplicationContext().apply {
            val defaults = mapOf(
                "worker.enabled" to "false",
                "scheduler.enabled" to "false",
                "job.republish-interval" to "PT1H",
                "job.waiting-publish-interval" to "PT1H",
                "auth.expired-refresh-token-cleanup-interval" to "PT1H",
                "metric.expired-behavior-event-cleanup-interval" to "PT1H",
                "member.withdrawn-member-cleanup-cron" to "-",
                "chat.answer-concurrency" to "2",
                "chat.stale-answer-check-interval" to "PT1H",
                "item.processing-deadline-check-interval" to "PT1H",
                "item.stalled-item-resume-cron" to "-",
                "item.embedding-recreate-cron" to "-",
                "item.image.cleanup-cron" to "-",
            )
            environment.propertySources.addFirst(MapPropertySource("test", defaults + properties.toMap()))
            registerBean(ProcessingJobService::class.java, Supplier { service })
            registerBean(FakeJobQueue::class.java, Supplier { jobQueue })
            registerBean(TokenService::class.java, Supplier { tokenService })
            registerBean(ChatAnswerService::class.java, Supplier { chatAnswerService })
            registerBean(WithdrawnMemberCleanupService::class.java, Supplier { withdrawnMemberCleanupService })
            registerBean(BehaviorEventService::class.java, Supplier { behaviorEventService })
            // 앱과 같은 스케줄러. 가상 스레드를 켜면(spring.threads.virtual.enabled) Spring Boot 가 이것을 쓴다.
            registerBean(
                TaskScheduler::class.java,
                Supplier { SimpleAsyncTaskScheduler().apply { setVirtualThreads(true) } },
            )
            registerBean(ItemService::class.java, Supplier { scheduledItemService })
            register(
                ChatAnswerRunnerConfig::class.java,
                ChatStaleAnswerScheduler::class.java,
                JobWorkerConfig::class.java,
                SchedulingConfig::class.java,
                JobRepublishScheduler::class.java,
                WaitingJobScheduler::class.java,
                RefreshTokenCleanupScheduler::class.java,
                BehaviorEventCleanupScheduler::class.java,
                ProcessingDeadlineScheduler::class.java,
                ItemImageCleanupScheduler::class.java,
                ItemRecoveryScheduler::class.java,
                WithdrawnMemberCleanupScheduler::class.java,
            )
            refresh()
        }
}
