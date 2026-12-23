package com.media.bus.stop.grade.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.RegionSource
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** 관리 대상 정류장 테이블. stopId는 stop.stop의 PK(UUID)다 */
object ManagedStopTable : DateBaseTable("stop.managed_stop") {

    val stopId = javaUUID("stop_id").uniqueIndex("uq_managed_stop_stop_id")
    val status = enumerationByName<ManagedStopStatus>("status", 20)
    val managedFrom = date("managed_from")
    val regionCode = varchar("region_code", 5).nullable()
    val legalDongCode = varchar("legal_dong_code", 10).nullable()
    val legalDongName = varchar("legal_dong_name", 50).nullable()
    val regionSource = enumerationByName<RegionSource>("region_source", 20).nullable()
    val regionResolvedAt = timestampWithTimeZone("region_resolved_at").nullable()
    val registeredById = javaUUID("registered_by_id")
}
