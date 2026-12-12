package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.iam.sales.entity.enums.SellerType
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 판매자 유형별 수수료 요율표 판 테이블(append-only) */
object CommissionRateTableTable : BaseTable("auth.commission_rate_table") {

    val sellerType = enumerationByName<SellerType>("seller_type", 20)
    val effectiveFrom = date("effective_from")
    val revision = integer("revision")
    val baseRate = decimal("base_rate", 5, 2)
    val premiumRate = decimal("premium_rate", 5, 2)
    val lowTierCount = integer("low_tier_count").nullable()
    val lowTierRate = decimal("low_tier_rate", 5, 2).nullable()
    val premiumCountsTowardTier = bool("premium_counts_toward_tier").nullable()
    val reason = varchar("reason", 500).nullable()
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    init {
        uniqueIndex("uq_commission_rate_table_type_from_revision", sellerType, effectiveFrom, revision)
    }
}
