package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.dto.response.AdminContractView
import com.media.bus.reservation.contract.entity.ContractDetailEntity
import com.media.bus.reservation.contract.entity.ContractEntity
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.repository.ContractDetailRepository
import com.media.bus.reservation.contract.repository.ContractRepository
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.support.ValueChange
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 관리자 전용 계약 조회 서비스(트랜잭션 경계) */
@Service
class InternalContractService(
    private val contractRepository: ContractRepository,
    private val contractDetailRepository: ContractDetailRepository,
    private val clock: Clock = Clock.systemUTC(),
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 전체 계약을 선택 조건으로 검색하고 페이지 내 상세를 bulk 결합한다. */
    @Transactional(readOnly = true)
    fun searchContracts(
        condition: AdminContractSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<AdminContractView> {
        val contracts = contractRepository.searchAdminContracts(condition, page, size)
        val totalCnt = contractRepository.countAdminContracts(condition)
        val detailMap = contractDetailRepository
            .findByContractIds(contracts.map { it.id.value })
            .associateBy { it.contractId }
        val items = contracts.map { AdminContractView.from(it, detailMap[it.id.value]) }

        return PageResult(items = items, totalCnt = totalCnt, pageRows = size, pageNum = page)
    }

    @Transactional
    fun updateContractStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: ContractStatus,
        cancelReason: String?,
    ): ValueChange {
        val contract = findManagedContractForUpdate(contractId, requiredManagerId)
        val previous = contract.status
        val change = ValueChange(before = mapOf("status" to previous.name), after = mapOf("status" to status.name))
        if (previous == status) return change

        contract.changeStatus(status, OffsetDateTime.now(clock), cancelReason)
        log.info("[InternalContractService] 계약 상태 변경: contractId={}, fromStatus={}, toStatus={}", contractId, previous, status)

        return change
    }

    @Transactional
    fun updateContractPaymentStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: PaymentStatus,
        paidAmount: BigDecimal?,
        paidAt: OffsetDateTime?,
    ): ValueChange {
        findManagedContractForUpdate(contractId, requiredManagerId)
        val detail = contractDetailRepository.findByContractIds(listOf(contractId)).firstOrNull()
            ?: throw BusinessException(ContractResult.CONTRACT_DETAIL_NOT_FOUND)

        val before = paymentValues(detail)
        detail.changePaymentStatus(status, paidAmount, paidAt, OffsetDateTime.now(clock))
        log.info(
            "[InternalContractService] 계약 결제 상태 변경: contractId={}, fromStatus={}, toStatus={}",
            contractId,
            before["paymentStatus"],
            status,
        )

        return ValueChange(before, paymentValues(detail))
    }

    /** 납부 값을 DB에 저장되는 자릿수(소수 2자리, 마이크로초 반올림)와 한국 시각으로 맞춰 표기 차이가 변경으로 보이지 않게 한다 */
    private fun paymentValues(detail: ContractDetailEntity): Map<String, String?> = mapOf(
        "paymentStatus" to detail.paymentStatus.name,
        "paidAmount" to detail.paidAmount?.setScale(2, RoundingMode.HALF_UP)?.toPlainString(),
        "paidAt" to detail.paidAt?.let(::storedSeoulTime)?.toString(),
    )

    private fun storedSeoulTime(at: OffsetDateTime): OffsetDateTime =
        at.plusNanos(HALF_MICRO_NANOS).truncatedTo(ChronoUnit.MICROS).atZoneSameInstant(SEOUL_ZONE).toOffsetDateTime()

    private fun findManagedContractForUpdate(contractId: UUID, requiredManagerId: UUID?): ContractEntity {
        val contract = contractRepository.findByIdForUpdate(contractId)
            ?: throw BusinessException(ContractResult.CONTRACT_NOT_FOUND)

        if (requiredManagerId != null && contract.managerId != requiredManagerId) {
            throw BusinessException(ContractResult.CONTRACT_ACCESS_DENIED)
        }

        return contract
    }

    /** 소유자 제한 없이 계약과 계약 상세를 조회한다. 접근 제어는 호출 경로가 맡는다(iam 관리자 API의 `@Authorize`와 app 인증 필터의 관리자 발급처 검사). */
    @Transactional(readOnly = true)
    fun getContractDetail(contractId: UUID): AdminContractView {
        val contract = contractRepository.findById(contractId)
            ?: throw BusinessException(ContractResult.CONTRACT_NOT_FOUND)
        val detail = contractDetailRepository.findByContractIds(listOf(contractId)).firstOrNull()

        return AdminContractView.from(contract, detail)
    }

    private companion object {

        const val HALF_MICRO_NANOS = 500L
    }
}
