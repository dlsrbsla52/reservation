package com.media.bus.iam.sales.dto

import java.util.*

/** 대행사를 바꾸기 전후 값. stoppedMemberIds는 이번에 거래 중에서 중지로 바뀐 회사에 연결된 모든 계정이고, 아니면 비어 있다 */
data class SalesAgencyChange(
    val before: SalesAgencyResponse,
    val after: SalesAgencyResponse,
    val stoppedMemberIds: List<UUID>,
)
