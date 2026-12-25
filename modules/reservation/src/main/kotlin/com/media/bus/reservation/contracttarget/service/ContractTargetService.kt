package com.media.bus.reservation.contracttarget.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.contracttarget.dto.ContractTargetChange
import com.media.bus.reservation.contracttarget.dto.ContractTargetProfile
import com.media.bus.reservation.contracttarget.dto.ContractTargetSearchCondition
import com.media.bus.reservation.contracttarget.dto.ContractTargetView
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.contracttarget.repository.ContractTargetRepository
import com.media.bus.reservation.reservation.result.ReservationResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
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

    /** 사용 중인 대상만 돌려준다. 없으면 R0018, 사용 중지면 R0019. 잠그지 않으므로 다른 트랜잭션 안에서 부르면 그 순간 마지막으로 커밋된 값을 읽는다 */
    @Transactional(readOnly = true)
    fun requireActive(id: UUID): ContractTargetView = toView(active(contractTargetRepository.findById(id)))

    /** [requireActive]와 같은 확인을 행을 공유 잠금으로 읽어 한다. 부르는 트랜잭션이 끝날 때까지 대상은 사용 중지되지 않고, 고치는 중이면 끝난 뒤의 값을 본다 */
    @Transactional(propagation = Propagation.MANDATORY)
    fun requireActiveLocked(id: UUID): ContractTargetView = toView(active(contractTargetRepository.findByIdForShare(id)))

    @Transactional
    fun create(adminId: UUID, profile: ContractTargetProfile): ContractTargetView {
        val created = ContractTargetEntity.create(
            name = profile.name,
            businessNo = profile.businessNo,
            address = profile.address,
            memo = profile.memo,
            createdBy = adminId,
        )
        log.info("[ContractTargetService] 계약 대상 등록: targetId={}", created.id.value)

        return toView(created)
    }

    /** 행을 잠그고 모든 칸을 새 값으로 바꾼다. 없으면 R0018 */
    @Transactional
    fun update(
        adminId: UUID,
        id: UUID,
        profile: ContractTargetProfile,
        status: ContractTargetStatus,
    ): ContractTargetChange {
        val target = contractTargetRepository.findByIdForUpdate(id) ?: throw notFound()
        val changed = target.change(
            name = profile.name,
            businessNo = profile.businessNo,
            address = profile.address,
            memo = profile.memo,
            status = status,
            updatedBy = adminId,
            now = OffsetDateTime.now(clock),
        )
        log.info("[ContractTargetService] 계약 대상 수정: targetId={}, changedFields={}", id, changed)

        return ContractTargetChange(toView(target), changed)
    }

    private fun active(target: ContractTargetEntity?): ContractTargetEntity {
        if (target == null) throw notFound()

        if (target.status != ContractTargetStatus.ACTIVE) throw BusinessException(ReservationResult.CONTRACT_TARGET_INACTIVE)

        return target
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
