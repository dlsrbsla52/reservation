package com.media.bus.reservation.contracttarget.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.contracttarget.dto.ContractTargetChange
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.dto.CreateContractTargetCommand
import com.media.bus.reservation.contracttarget.dto.UpdateContractTargetCommand
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.repository.ContractTargetRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime
import java.util.*

/** 계약 대상의 트랜잭션 경계. 값은 Facade가 검증하고 정리한 뒤에 받는다 */
@Service
class ContractTargetService(
    private val contractTargetRepository: ContractTargetRepository,
    private val clock: Clock = Clock.systemUTC(),
) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional(readOnly = true)
    fun search(
        condition: ContractTargetSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<ContractTargetView> = PageResult(
        items = contractTargetRepository.search(condition, page, size).map(::toView),
        totalCnt = contractTargetRepository.count(condition),
        pageRows = size,
        pageNum = page,
    )

    /** 없으면 R0018 */
    @Transactional(readOnly = true)
    fun find(id: UUID): ContractTargetView = toView(contractTargetRepository.findById(id) ?: throw notFound())

    /** 사용 중인 대상만 돌려준다. 없으면 R0018, 사용 중지면 R0019. 승인처럼 다른 트랜잭션 안에서 부르면 그 트랜잭션에서 마지막으로 커밋된 값을 읽는다 */
    @Transactional(readOnly = true)
    fun requireActive(id: UUID): ContractTargetView {
        val target = contractTargetRepository.findById(id) ?: throw notFound()

        if (target.status != ContractTargetStatus.ACTIVE) throw BusinessException(ReservationResult.CONTRACT_TARGET_INACTIVE)

        return toView(target)
    }

    @Transactional
    fun create(adminId: UUID, command: CreateContractTargetCommand): ContractTargetView {
        val created = ContractTargetEntity.create(command.name, command.businessNo, command.address, command.memo, adminId)
        log.info("[ContractTargetService] 계약 대상 등록: targetId={}", created.id.value)

        return toView(created)
    }

    /** 행을 잠그고 모든 칸을 새 값으로 바꾼다. 없으면 R0018 */
    @Transactional
    fun update(
        adminId: UUID,
        id: UUID,
        command: UpdateContractTargetCommand,
    ): ContractTargetChange {
        val target = contractTargetRepository.findByIdForUpdate(id) ?: throw notFound()
        val changed = target.change(
            name = command.name,
            businessNo = command.businessNo,
            address = command.address,
            memo = command.memo,
            status = command.status,
            updatedBy = adminId,
            now = OffsetDateTime.now(clock),
        )
        log.info("[ContractTargetService] 계약 대상 수정: targetId={}, changedFields={}", id, changed)

        return ContractTargetChange(toView(target), changed)
    }

    private fun notFound() = BusinessException(ReservationResult.CONTRACT_TARGET_NOT_FOUND)

    private fun toView(target: ContractTargetEntity) = ContractTargetView(
        id = target.id.value,
        name = target.name,
        businessNo = target.businessNo,
        address = target.address,
        memo = target.memo,
        status = target.status,
        createdAt = target.createdAt,
    )
}
