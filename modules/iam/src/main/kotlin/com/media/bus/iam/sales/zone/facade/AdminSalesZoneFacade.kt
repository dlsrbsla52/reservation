package com.media.bus.iam.sales.zone.facade

import com.media.bus.iam.sales.zone.dto.AddSalesZoneDistrictsRequest
import com.media.bus.iam.sales.zone.dto.CreateSalesZoneRequest
import com.media.bus.iam.sales.zone.dto.SalesZone
import java.time.LocalDate
import java.util.*

/** 판매 구역 관리 Facade. 감사 로그는 서비스의 트랜잭션이 끝난 뒤에 기록한다 */
class AdminSalesZoneFacade {

    /** date가 없으면 오늘(한국 날짜)이다 */
    fun findZones(date: LocalDate?): List<SalesZone> = TODO()

    fun create(adminId: UUID, request: CreateSalesZoneRequest): SalesZone = TODO()

    fun rename(
        adminId: UUID,
        zoneId: UUID,
        name: String,
    ): SalesZone = TODO()

    fun addDistricts(
        adminId: UUID,
        zoneId: UUID,
        request: AddSalesZoneDistrictsRequest,
    ): SalesZone = TODO()

    fun endDistrict(
        adminId: UUID,
        zoneId: UUID,
        districtId: UUID,
        effectiveTo: LocalDate,
    ): SalesZone = TODO()
}
