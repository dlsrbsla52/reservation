package com.media.bus.iam.partner.entity

import com.media.bus.common.entity.common.BaseTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import java.time.OffsetDateTime
import java.time.ZoneId

/** 파트너 회사와 로그인 계정을 잇는 테이블 */
object SalesAgencyMemberTable : BaseTable("auth.sales_agency_member") {

    val agencyId = javaUUID("agency_id").index("idx_sales_agency_member_agency_id")
    val memberId = javaUUID("member_id").uniqueIndex("uq_sales_agency_member_member_id")
    val createdBy = javaUUID("created_by")
    val createdAt = timestampWithTimeZone("created_at")
        .also { it.defaultValueFun = { OffsetDateTime.now(ZoneId.of("Asia/Seoul")) } }
}
