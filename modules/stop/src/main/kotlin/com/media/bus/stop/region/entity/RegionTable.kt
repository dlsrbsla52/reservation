package com.media.bus.stop.region.entity

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** 시도·시군구 지역 기준 테이블. 상위 코드 FK와 코드 형식 CHECK는 changelog(V008)에 있다 */
object RegionTable : IdTable<String>("stop.region") {

    override val id: Column<EntityID<String>> = varchar("code", 5).entityId()
    val name = varchar("name", 50)
    val level = enumerationByName<RegionLevel>("level", 10)
    val parentCode = varchar("parent_code", 5).nullable()
    val active = bool("active")

    override val primaryKey = PrimaryKey(id)
}
