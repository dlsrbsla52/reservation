package com.media.bus.iam.sales.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.jetbrains.exposed.v1.core.java.javaUUID

/** 대행사(파트너사) 테이블 */
object SalesAgencyTable : DateBaseTable("auth.sales_agency") {

    val name = varchar("name", 100).uniqueIndex("uq_sales_agency_name")
    val status = enumerationByName<SalesAgencyStatus>("status", 20)
    val createdBy = javaUUID("created_by")
    val updatedBy = javaUUID("updated_by")
}
