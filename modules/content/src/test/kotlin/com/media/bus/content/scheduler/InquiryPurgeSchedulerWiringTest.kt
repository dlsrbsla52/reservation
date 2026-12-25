package com.media.bus.content.scheduler

import com.media.bus.content.guard.InquiryProperties
import com.media.bus.content.service.InquiryService
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ApplicationContext
import org.springframework.scheduling.config.CronTask
import org.springframework.scheduling.config.ScheduledTaskHolder

/** app의 통합 테스트는 문의 파기를 끄고 뜨므로, 켰을 때 스케줄이 실제로 등록되는지 여기서 확인한다 */
@DisplayName("문의 파기 스케줄 등록")
class InquiryPurgeSchedulerWiringTest {

    private val runner = ApplicationContextRunner()
        .withUserConfiguration(InquiryPurgeScheduler::class.java)
        .withBean(InquiryService::class.java, { mockk<InquiryService>() })
        .withBean(InquiryProperties::class.java, { InquiryProperties() })

    @Test
    fun `설정하지 않으면 매일 새벽 3시 30분에 실행하도록 등록된다`() {
        runner.run { assertThat(cronsOf(it)).containsExactly("0 30 3 * * *") }
    }

    @Test
    fun `끄면 등록되지 않는다`() {
        runner.withPropertyValues("content.inquiry.purge-enabled=false").run { assertThat(cronsOf(it)).isEmpty() }
    }

    private fun cronsOf(context: ApplicationContext): List<String> = context.getBeansOfType(ScheduledTaskHolder::class.java).values
        .flatMap { it.scheduledTasks }
        .map { it.task }
        .filterIsInstance<CronTask>()
        .map { it.expression }
}
