package com.media.bus.reservation.reservation.hold

import com.media.bus.common.logging.MdcContextUtil
import com.media.bus.reservation.reservation.service.ReservationFacade
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/** 선점 만료 스케줄러 */
@Component
@ConditionalOnProperty(prefix = "reservation.hold", name = ["expiry-enabled"], havingValue = "true", matchIfMissing = true)
class ReservationHoldExpiryScheduler(
    private val reservationFacade: ReservationFacade,
    private val properties: HoldProperties,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private var runs = 0
    private var expiredTotal = 0
    private var nextReportAt: Instant = Instant.now().plus(REPORT_INTERVAL)

    companion object {

        private const val MAX_BATCHES_PER_RUN = 20

        private val REPORT_INTERVAL: Duration = Duration.ofHours(1)
    }

    /** 선점 기간이 지난 예약을 만료시킨다. 한 번에 처리할 양을 넘겨 남은 건이 있으면 WARN을, 한 시간마다 실행 요약을 남긴다. */
    @Scheduled(
        fixedDelayString = "\${reservation.hold.expiry-interval:PT1M}",
        initialDelayString = "\${reservation.hold.expiry-initial-delay:PT30S}",
    )
    fun expireOverdueHolds() {
        MdcContextUtil.withJob("hold-expiry") {
            try {
                var batches = 0
                var expired: Int

                do {
                    expired = reservationFacade.expireOverdueHolds()
                    expiredTotal += expired
                    batches++
                } while (expired >= properties.expiryBatchSize && batches < MAX_BATCHES_PER_RUN)

                if (expired >= properties.expiryBatchSize) {
                    log.warn("[ReservationHoldExpiryScheduler] 한 번에 처리할 양을 넘겨 만료 대상이 남음. batches={}", batches)
                }
            } catch (e: Exception) {
                log.error("[ReservationHoldExpiryScheduler] 선점 만료 처리 실패", e)
            }

            reportIfDue()
        }
    }

    private fun reportIfDue() {
        runs++
        val now = Instant.now()
        if (now < nextReportAt) return

        log.info("[ReservationHoldExpiryScheduler] 실행 요약: runs={}, expired={}", runs, expiredTotal)
        runs = 0
        expiredTotal = 0
        nextReportAt = now.plus(REPORT_INTERVAL)
    }
}
