package com.media.bus.iam.sales.zone.service

import java.util.*

/** 구역 판정 대상 하나. 지역이 없으면 regionChain이 비어 있다 */
data class ZoneTarget(
    val agencyId: UUID,
    val regionChain: List<String>?,
)
