package com.media.bus.reservation.contract.entity

import com.media.bus.common.entity.common.DateBaseEntity
import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.reservation.dto.response.StopInfo
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import java.time.OffsetDateTime
import java.util.*

/** 계약 Exposed DAO 엔티티 */
class ContractEntity(
    id: EntityID<UUID>,
) : DateBaseEntity(id, ContractTable) {

    companion object : UUIDEntityClass<ContractEntity>(ContractTable) {

        /** 정류소 정보, 요청 DTO로부터 Contract 엔티티를 생성하는 팩토리 메서드. */
        fun create(
            stopInfo: StopInfo,
            request: CreateContractRequest,
            slotNo: Short,
            endDate: OffsetDateTime,
        ): ContractEntity =
            new(UuidV7.generate()) {
                stopId = stopInfo.id
                this.slotNo = slotNo
                memberId = request.memberId
                managerId = request.managerId
                contractName = request.contractName
                status = ContractStatus.PENDING
                autoRenewal = false
                contractStartDate = request.contractStartDate
                contractEndDate = endDate
                note = request.note
            }

        /** 기존 판매분 계약. 회원과 담당자 없이 바로 ACTIVE로 만든다 */
        fun createExistingSale(
            stopId: UUID,
            slotNo: Short,
            contractName: String,
            start: OffsetDateTime,
            end: OffsetDateTime,
        ): ContractEntity =
            new(UuidV7.generate()) {
                this.stopId = stopId
                this.slotNo = slotNo
                memberId = null
                managerId = null
                this.contractName = contractName
                status = ContractStatus.ACTIVE
                autoRenewal = false
                contractStartDate = start
                contractEndDate = end
                origin = ContractOrigin.EXISTING_SALE
            }
    }

    var stopId by ContractTable.stopId
        private set

    var slotNo by ContractTable.slotNo
        private set

    var previousContractId by ContractTable.previousContractId
        private set

    var memberId by ContractTable.memberId
        private set

    var managerId by ContractTable.managerId
        private set

    var contractName by ContractTable.contractName
        private set

    var status by ContractTable.status
        private set

    var autoRenewal by ContractTable.autoRenewal
        private set

    var contractStartDate by ContractTable.contractStartDate
        private set

    var contractEndDate by ContractTable.contractEndDate
        private set

    var renewalNotifiedAt by ContractTable.renewalNotifiedAt
        private set

    var cancelledAt by ContractTable.cancelledAt
        private set

    var cancelReason by ContractTable.cancelReason
        private set

    var origin by ContractTable.origin
        private set

    var note by ContractTable.note
        private set

    /** 상태를 바꾼다. 바꿀 수 없는 상태면 C0010이고, 취소로 바꿀 때만 취소 일시와 사유를 남긴다 */
    fun changeStatus(
        target: ContractStatus,
        now: OffsetDateTime,
        cancelReason: String?,
    ) {
        if (!status.canTransitionTo(target)) {
            throw BusinessException(ContractResult.CONTRACT_INVALID_STATE_TRANSITION)
        }

        this.status = target

        if (target == ContractStatus.CANCELLED) {
            this.cancelledAt = now
            this.cancelReason = cancelReason
        }
    }
}
