package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.BaseTable
import com.media.bus.iam.sales.entity.enums.SellerType
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 직원 판매자 유형 적용 기간 테이블 */
object SellerTypePeriodTable : BaseTable("auth.seller_type_period") {

    val memberId = javaUUID("member_id")
    val sellerType = enumerationByName<SellerType>("seller_type", 20)
    val effectiveFrom = date("effective_from")
    val effectiveTo = date("effective_to").nullable()
    val closedPeriodId = javaUUID("closed_period_id").nullable()
    val reason = varchar("reason", 500).nullable()
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }

    init {
        uniqueIndex("uq_seller_type_period_member_from", memberId, effectiveFrom)
    }
}
