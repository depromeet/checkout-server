package com.depromeet.checkout.worker.job

import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.processing.AnalyzeJobHandler
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.item.processing.ItemAnalyzer
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.LinkContentFetcher
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.member.MemberConsentService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * 작업 종류별 수행 구현(core 의 `JobHandler`)을 빈으로 만든다. core 의 서비스가 아니라 Spring 애너테이션을 붙이지 않으므로 여기서 만든다.
 * 처리 작업 서비스가 항상 뜨므로(발행에 쓴다) 워커를 꺼도 만든다.
 */
@Configuration(proxyBeanMethods = false)
class JobHandlerConfig {
    @Bean
    fun analyzeJobHandler(
        itemRepository: SavedItemRepository,
        jobRepository: ProcessingJobRepository,
        fetcher: LinkContentFetcher,
        analyzer: ItemAnalyzer,
        consentService: MemberConsentService,
        images: ImageStorage,
        clock: Clock,
    ): AnalyzeJobHandler =
        AnalyzeJobHandler(itemRepository, jobRepository, fetcher, analyzer, consentService, images, clock)

    @Bean
    fun embedJobHandler(
        itemRepository: SavedItemRepository,
        jobRepository: ProcessingJobRepository,
        llmService: LlmService,
        consentService: MemberConsentService,
        deadline: ProcessingDeadline,
        clock: Clock,
    ): EmbedJobHandler = EmbedJobHandler(itemRepository, jobRepository, llmService, consentService, deadline, clock)
}
