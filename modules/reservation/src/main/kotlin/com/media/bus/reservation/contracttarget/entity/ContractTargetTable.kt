package com.media.bus.reservation.contracttarget.entity

import com.media.bus.common.entity.common.DateBaseTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import org.jetbrains.exposed.v1.core.java.javaUUID

/** 계약 대상(병원 등) 테이블. 이름과 사업자등록번호는 겹쳐도 된다 */
object ContractTargetTable : DateBaseTable("reservation.contract_target") {

    val name = varchar("name", 100)
    val businessNo = varchar("business_no", 10).nullable()
    val address = varchar("address", 200).nullable()
    val memo = varchar("memo", 500).nullable()
    val status = enumerationByName<ContractTargetStatus>("status", 20)
    val createdBy = javaUUID("created_by")
    val updatedBy = javaUUID("updated_by")
}
