package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 대행사별 고정 수수료율 판 테이블(append-only) */
object SalesAgencyRateTable : BaseTable("auth.sales_agency_rate") {

    val agencyId = reference("agency_id", SalesAgencyTable, onDelete = ReferenceOption.RESTRICT)
    val rate = decimal("rate", 5, 2)
    val effectiveFrom = date("effective_from")
    val revision = integer("revision")
    val reason = varchar("reason", 500).nullable()
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    init {
        uniqueIndex("uq_sales_agency_rate_agency_from_revision", agencyId, effectiveFrom, revision)
    }
}
