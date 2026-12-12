package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 할증 자치구 목록 판 테이블(append-only) */
object CommissionPremiumDistrictVersionTable : BaseTable("auth.commission_premium_district_version") {

    val effectiveFrom = date("effective_from")
    val revision = integer("revision")
    val reason = varchar("reason", 500).nullable()
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    init {
        uniqueIndex("uq_commission_premium_district_version_from_revision", effectiveFrom, revision)
    }
}

/** 할증 자치구 판에 든 자치구 테이블 */
object CommissionPremiumDistrictTable : BaseTable("auth.commission_premium_district") {

    val versionId = reference("version_id", CommissionPremiumDistrictVersionTable, onDelete = ReferenceOption.RESTRICT)
    val sidoCode = varchar("sido_code", 50)
    val sigunguCode = varchar("sigungu_code", 50)

    init {
        uniqueIndex("uq_commission_premium_district_version_district", versionId, sidoCode, sigunguCode)
    }
}
