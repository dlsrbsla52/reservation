package com.media.bus.content.scheduler

import com.media.bus.common.logging.MdcContextUtil
import com.media.bus.content.guard.InquiryProperties
import com.media.bus.content.service.InquiryService
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.OffsetDateTime

/** 처리 완료 후 보관 기간이 지난 온라인 문의를 매일 삭제하는 스케줄러 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "content.inquiry", name = ["purge-enabled"], havingValue = "true", matchIfMissing = true)
class InquiryPurgeScheduler(
    private val inquiryService: InquiryService,
    private val properties: InquiryProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 매일 새벽에 보관 기간이 지난 처리 완료 문의를 지운다. */
    @Scheduled(cron = "\${content.inquiry.purge-cron:0 30 3 * * *}", zone = "Asia/Seoul")
    fun purgeExpiredInquiries() {
        MdcContextUtil.withJob("inquiry-purge") {
            try {
                val cutoff = OffsetDateTime.now(Clock.systemUTC()).minus(properties.retention)
                val deleted = inquiryService.purgeHandledBefore(cutoff)
                log.info("[InquiryPurgeScheduler] 보관 기간이 지난 문의 {}건 삭제. cutoff={}", deleted, cutoff)
            } catch (e: Exception) {
                log.error("[InquiryPurgeScheduler] 문의 파기 실패", e)
            }
        }
    }
}
