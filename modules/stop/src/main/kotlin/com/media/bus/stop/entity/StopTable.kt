package com.media.bus.stop.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.support.Coordinate
import org.jetbrains.exposed.v1.core.java.javaUUID

/** 정류소 테이블 정의 */
object StopTable : DateBaseTable("stop.stop") {

    val stopId = varchar("stop_id", 50).uniqueIndex()
    val stopName = varchar("stop_name", 50).index("idx_stop_name")
    val xCrd = decimal("x_crd", 10, Coordinate.SCALE)
    val yCrd = decimal("y_crd", 10, Coordinate.SCALE)
    val arsNo = varchar("ars_no", 50).nullable().index("idx_stop_ars_no")
    val stopsType = enumerationByName<StopType>("stops_type", 30)
    val version = long("version").default(0L)
    val registeredById = javaUUID("registered_by_id").nullable()
    val registeredBySource = enumerationByName<ChangeSource>("registered_by_source", 20)
    val stopSource = enumerationByName<StopSource>("source", 20)
}
