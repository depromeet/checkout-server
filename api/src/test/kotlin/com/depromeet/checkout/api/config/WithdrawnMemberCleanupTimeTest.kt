package com.depromeet.checkout.api.config

import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySourcesPropertyResolver
import org.springframework.core.io.ClassPathResource
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.support.CronExpression
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.assertEquals

/**
 * 탈퇴 회원 삭제는 운영 서버 스냅샷(03:00 KST)과 DB 백업(03:30 KST)보다 먼저 돌아야 그날 백업부터 지운 데이터가 빠진다.
 * 예약 작업에 시간대를 적지 않으면 서버 시간대로 돌아 시각이 어긋난다.
 * `application.yml` 의 값과 예약 작업에 적은 시간대로 다음 실행 시각을 계산한다. 예약 작업은 worker 에 있어 이름으로 찾는다.
 */
class WithdrawnMemberCleanupTimeTest {
    @Test
    fun `탈퇴 회원 삭제는 매일 한국 시간 02시 30분에 돈다`() {
        val scheduled = Class.forName(SCHEDULER).getMethod("deleteExpired").getAnnotation(Scheduled::class.java)
        val sources = MutablePropertySources()
        YamlPropertySourceLoader().load(
            "application.yml",
            ClassPathResource("application.yml"),
        ).forEach(sources::addLast)
        val cron = CronExpression.parse(
            PropertySourcesPropertyResolver(sources).resolveRequiredPlaceholders(scheduled.cron),
        )
        val justBefore = ZonedDateTime.parse("2027-01-11T02:29:59+09:00[Asia/Seoul]")

        val first = cron.next(justBefore.withZoneSameInstant(ZoneId.of(scheduled.zone)))!!
        val second = cron.next(first)!!

        assertEquals(ZonedDateTime.parse("2027-01-11T02:30:00+09:00").toInstant(), first.toInstant())
        assertEquals(ZonedDateTime.parse("2027-01-12T02:30:00+09:00").toInstant(), second.toInstant())
    }

    companion object {
        private const val SCHEDULER = "com.depromeet.checkout.worker.schedule.WithdrawnMemberCleanupScheduler"
    }
}
