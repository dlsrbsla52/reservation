package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.response.StopInfo
import java.math.BigDecimal
import java.time.OffsetDateTime

/** 회원 없는 계약 등록 요청. 종료 일시와 개월 수 가운데 하나만 준다 */
internal fun contractRequestOf(
    stop: StopInfo,
    start: OffsetDateTime,
    end: OffsetDateTime? = null,
    months: Int? = null,
    totalAmount: BigDecimal? = BigDecimal("1000"),
): CreateContractRequest = CreateContractRequest(
    stopId = stop.id,
    contractName = "테스트 계약",
    totalAmount = totalAmount,
    payAmount = null,
    paymentCycle = PaymentCycle.MONTHLY,
    paymentMethod = PaymentMethod.BANK_TRANSFER,
    memberId = null,
    note = null,
    contractStartDate = start,
    contractEndDate = end,
    durationMonths = months,
)
