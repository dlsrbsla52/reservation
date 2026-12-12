package com.media.bus.stop.region.entity

import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass

/** 시도·시군구 지역 Exposed DAO 엔티티. 운영 데이터는 changelog 시드로 넣고 앱은 읽기만 한다 */
class RegionEntity(
    id: EntityID<String>,
) : Entity<String>(id) {

    companion object : EntityClass<String, RegionEntity>(RegionTable) {

        /** 지역 행을 만든다. 운영 데이터는 changelog 시드가 넣으므로 테스트 데이터를 만들 때 쓴다 */
        fun create(
            code: String,
            name: String,
            level: RegionLevel,
            parentCode: String?,
            active: Boolean,
        ): RegionEntity = new(code) {
            this.name = name
            this.level = level
            this.parentCode = parentCode
            this.active = active
        }
    }

    val code: String get() = id.value

    var name by RegionTable.name
        private set
    var level by RegionTable.level
        private set
    var parentCode by RegionTable.parentCode
        private set
    var active by RegionTable.active
        private set
}
