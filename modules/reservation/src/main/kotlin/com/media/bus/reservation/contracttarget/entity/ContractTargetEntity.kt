package com.media.bus.reservation.contracttarget.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.util.*

/** 계약 대상 Exposed DAO 엔티티 */
class ContractTargetEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, ContractTargetTable) {

    companion object : UUIDEntityClass<ContractTargetEntity>(ContractTargetTable) {

        /** 사용 중인 계약 대상을 만든다. 값은 정리된 뒤에 받는다 */
        fun create(
            name: String,
            businessNo: String?,
            address: String?,
            memo: String?,
            createdBy: UUID,
        ): ContractTargetEntity = new(UuidV7.generate()) {
            this.name = name
            this.businessNo = businessNo
            this.address = address
            this.memo = memo
            this.status = ContractTargetStatus.ACTIVE
            this.createdBy = createdBy
            this.updatedBy = createdBy
        }
    }

    var name by ContractTargetTable.name
        private set
    var businessNo by ContractTargetTable.businessNo
        private set
    var address by ContractTargetTable.address
        private set
    var memo by ContractTargetTable.memo
        private set
    var status by ContractTargetTable.status
        private set
    var createdBy by ContractTargetTable.createdBy
        private set
    var updatedBy by ContractTargetTable.updatedBy
        private set
}
