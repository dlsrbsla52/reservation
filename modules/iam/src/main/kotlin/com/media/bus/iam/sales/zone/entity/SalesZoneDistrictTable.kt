package com.media.bus.iam.sales.zone.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 구역에 넣은 지역 테이블. effectiveTo는 마지막 적용일(포함)이고 비어 있으면 계속이다 */
object SalesZoneDistrictTable : BaseTable("auth.sales_zone_district") {

    val zoneId = javaUUID("zone_id").index("idx_sales_zone_district_zone_id")
    val regionCode = varchar("region_code", 5)
    val effectiveFrom = date("effective_from")
    val effectiveTo = date("effective_to").nullable()
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }
}
