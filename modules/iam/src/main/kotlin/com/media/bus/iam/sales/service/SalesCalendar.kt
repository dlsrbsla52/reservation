package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** 판매·수수료 데이터의 날짜 기준(한국 날짜)과 판·기간을 넣거나 취소할 수 있는 시작일 하한 */
@Component
class SalesCalendar(
    private val clock: Clock = Clock.system(ZONE),
) {

    /** 오늘(한국 날짜) */
    fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZONE)

    /** 적용 시작일 하한. 이번 달 1일(한국 날짜)이다 */
    fun earliestEffectiveFrom(): LocalDate = today().withDayOfMonth(1)

    /** 시작일이 하한보다 앞이면 거절한다 */
    fun requireOpen(effectiveFrom: LocalDate) {
        if (effectiveFrom < earliestEffectiveFrom()) {
            throw BusinessException(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH)
        }
    }

    companion object {

        val ZONE: ZoneId = SEOUL_ZONE
    }
}
