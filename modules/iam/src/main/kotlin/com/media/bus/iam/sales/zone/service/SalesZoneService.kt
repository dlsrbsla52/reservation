package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.zone.dto.SalesZone
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.repository.SalesZoneRepository
import java.time.LocalDate
import java.util.*

/** 판매 구역을 만들고 지역을 넣고 빼는 서비스 */
class SalesZoneService(
    private val salesZoneRepository: SalesZoneRepository,
    private val salesAgencyRepository: SalesAgencyRepository,
    private val regionPort: StopAdminPort,
) {

    /** 구역을 이름순으로 돌려준다. 지역은 기준일에 적용 중이거나 그 뒤에 시작하는 것만 담는다 */
    fun findAll(date: LocalDate): List<SalesZone> = TODO()

    fun create(
        name: String,
        zoneType: ZoneType,
        agencyId: UUID?,
        adminId: UUID,
    ): SalesZone = TODO()

    fun rename(
        zoneId: UUID,
        name: String,
        adminId: UUID,
    ): Change<SalesZone> = TODO()

    /** 지역을 모두 넣거나 하나도 넣지 않는다 */
    fun addDistricts(
        zoneId: UUID,
        regionCodes: List<String>,
        effectiveFrom: LocalDate,
        adminId: UUID,
    ): Change<SalesZone> = TODO()

    /** 마지막 적용일을 정한다. 시작일보다 앞이면 배정을 지운다 */
    fun endDistrict(
        zoneId: UUID,
        districtId: UUID,
        effectiveTo: LocalDate,
        adminId: UUID,
    ): Change<SalesZone> = TODO()
}
