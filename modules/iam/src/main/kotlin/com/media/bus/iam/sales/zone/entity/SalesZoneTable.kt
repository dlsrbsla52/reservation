package com.media.bus.iam.sales.zone.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import org.jetbrains.exposed.v1.core.java.javaUUID

/** 판매 구역 테이블. 종류와 회사가 맞는지 보는 CHECK는 changelog에 있다 */
object SalesZoneTable : DateBaseTable("auth.sales_zone") {

    val name = varchar("name", 50).uniqueIndex("uq_sales_zone_name")
    val zoneType = enumerationByName<ZoneType>("zone_type", 20)
    val agencyId = javaUUID("agency_id").nullable()
    val createdBy = javaUUID("created_by")
    val updatedBy = javaUUID("updated_by")
}
