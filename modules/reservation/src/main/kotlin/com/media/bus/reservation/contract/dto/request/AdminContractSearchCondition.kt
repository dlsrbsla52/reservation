package com.media.bus.reservation.contract.dto.request

import com.media.bus.reservation.contract.entity.enums.ContractStatus
import java.time.OffsetDateTime
import java.util.*

/** 관리자 계약 검색 조건. 조회 쿼리와 count 쿼리가 같은 조건 객체를 공유한다. */
data class AdminContractSearchCondition(
    val memberId: UUID? = null,
    val stopId: UUID? = null,
    val status: ContractStatus? = null,
    val keyword: String? = null,
    val contractStartFrom: OffsetDateTime? = null,
    val contractStartTo: OffsetDateTime? = null,
)
