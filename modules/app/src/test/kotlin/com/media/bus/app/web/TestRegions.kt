package com.media.bus.app.web

import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.entity.RegionTable
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** 지역 API·할증 자치구 검증 테스트용 지역 행. 법정동코드 공개 값 일부와 사용 안 함 행(11990) 하나를 한 번만 넣는다. 트랜잭션 안에서 부른다 */
fun seedTestRegions() {
    TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS stop")
    SchemaUtils.create(RegionTable)
    if (RegionEntity.findById("11") != null) return
    RegionEntity.create("11", "서울특별시", RegionLevel.SIDO, null, true)
    RegionEntity.create("41", "경기도", RegionLevel.SIDO, null, true)
    RegionEntity.create("11110", "종로구", RegionLevel.SIGUNGU, "11", true)
    RegionEntity.create("11140", "중구", RegionLevel.SIGUNGU, "11", true)
    RegionEntity.create("11990", "폐지구", RegionLevel.SIGUNGU, "11", false)
    RegionEntity.create("41110", "수원시", RegionLevel.SIGUNGU, "41", true)
}
