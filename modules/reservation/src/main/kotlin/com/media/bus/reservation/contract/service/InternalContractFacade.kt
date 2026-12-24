package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.validation.InputValidator
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.dto.response.AdminContractView
import com.media.bus.reservation.contract.dto.response.ContractResponse
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.reservation.service.StopResolutionService
import com.media.bus.reservation.slot.BookingLockKey
import com.media.bus.reservation.slot.BookingLockPreparer
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.reservation.support.ValueChange
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 관리자 전용 계약 조회 Facade */
@Service
class InternalContractFacade(
    private val internalContractService: InternalContractService,
    private val memberVerificationService: MemberVerificationService,
    private val stopResolutionService: StopResolutionService,
    private val contractService: ContractService,
    private val bookingLockPreparer: BookingLockPreparer,
) {

    /** 검색된 계약 페이지에 정류소 정보를 bulk 결합한다. */
    fun searchContracts(
        condition: AdminContractSearchCondition,
        page: Int,
        size: Int,
    ): PageResult<AdminContractView> {
        validateSearchCondition(condition)
        val window = PageWindow.of(page, size)
        val contracts = internalContractService.searchContracts(condition, window.page, window.size)

        return stopResolutionService.attachStops(contracts, { it.stopId }) { contract, stop ->
            contract.copy(stopNumber = stop?.stopId, stopName = stop?.stopName)
        }
    }

    /** 회원(iam)과 정류소(stop)를 포트로 검증한 뒤 계약을 단일 트랜잭션으로 저장한다. */
    fun createContract(request: CreateContractRequest): ContractResponse {
        InputValidator.validate(request)
        memberVerificationService.verifyMemberIfPresent(request.memberId)
        val stopInfo = stopResolutionService.resolveStop(request.stopId)
        bookingLockPreparer.prepare(BookingLockKey.slot(stopInfo.id, StopSlot.DEFAULT_NO))
        val contract = contractService.createContract(stopInfo, request)

        return ContractResponse.from(contract, stopNumber = stopInfo.stopId, stopName = stopInfo.stopName)
    }

    /** 계약 회원(memberId)의 계약 목록을 정류소 정보와 결합하여 반환한다. */
    fun getContractsByMemberId(
        memberId: UUID,
        page: Int,
        size: Int,
    ): PageResult<AdminContractView> = searchContracts(AdminContractSearchCondition(memberId = memberId), page, size)

    /** 계약 상세에 정류소 정보를 결합하여 반환한다. */
    fun getContractDetail(contractId: UUID): AdminContractView {
        val contract = internalContractService.getContractDetail(contractId)
        val stop = stopResolutionService.findStop(contract.stopId)

        return contract.copy(stopNumber = stop?.stopId, stopName = stop?.stopName)
    }

    fun updateContractStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: ContractStatus,
        cancelReason: String?,
    ): ValueChange {
        if (cancelReason != null && (status != ContractStatus.CANCELLED || cancelReason.length > 500)) {
            throw BusinessException(ContractResult.CONTRACT_INVALID_CANCEL_REASON)
        }

        return internalContractService.updateContractStatus(contractId, requiredManagerId, status, cancelReason)
    }

    fun updateContractPaymentStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: PaymentStatus,
        paidAmount: BigDecimal?,
        paidAt: OffsetDateTime?,
    ): ValueChange {
        if (status != PaymentStatus.PAID && (paidAmount != null || paidAt != null)) {
            throw BusinessException(ContractResult.CONTRACT_PAYMENT_DETAILS_REQUIRE_PAID)
        }

        if (paidAmount != null && (paidAmount.signum() <= 0 || paidAmount.scale() > 2 || paidAmount >= BigDecimal.TEN.pow(13))) {
            throw BusinessException(ContractResult.CONTRACT_INVALID_PAID_AMOUNT)
        }

        return internalContractService.updateContractPaymentStatus(contractId, requiredManagerId, status, paidAmount, paidAt)
    }

    private fun validateSearchCondition(condition: AdminContractSearchCondition) {
        val keyword = condition.keyword

        if (keyword != null && keyword.length > MAX_KEYWORD_LENGTH) {
            throw BusinessException(ContractResult.CONTRACT_KEYWORD_TOO_LONG)
        }

        val from = condition.contractStartFrom
        val to = condition.contractStartTo

        if (from != null && to != null && from > to) {
            throw BusinessException(ContractResult.CONTRACT_SEARCH_INVALID_PERIOD)
        }
    }

    private companion object {

        const val MAX_KEYWORD_LENGTH = 100
    }
}
