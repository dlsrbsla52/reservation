package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.ContractAdminPort
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.ContractView
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.service.InternalContractFacade
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*
import com.media.bus.iam.port.dto.reservation.AdminContractView as IamAdminContractView
import com.media.bus.iam.port.dto.reservation.CreateContractRequest as IamCreateContractRequest
import com.media.bus.reservation.contract.dto.request.CreateContractRequest as ReservationCreateContractRequest
import com.media.bus.reservation.contract.dto.response.AdminContractView as ReservationAdminContractView

/** iam 관리자 계약 관리 → reservation 어댑터 */
@Component
class IamContractAdminAdapter(
    private val internalContractFacade: InternalContractFacade,
) : ContractAdminPort {

    override fun searchContracts(
        memberId: UUID?,
        stopId: UUID?,
        status: String?,
        keyword: String?,
        contractStartFrom: OffsetDateTime?,
        contractStartTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): PageResult<IamAdminContractView> = callProvider {
        val condition = AdminContractSearchCondition(
            memberId = memberId,
            stopId = stopId,
            status = parseOptionalCode(status, ContractStatus::fromName),
            keyword = keyword,
            contractStartFrom = contractStartFrom,
            contractStartTo = contractStartTo,
        )
        internalContractFacade.searchContracts(condition, page, size).map(::toAdminContractView)
    }

    override fun createContract(request: IamCreateContractRequest): ContractView = callProvider {
        val contract = internalContractFacade.createContract(
            ReservationCreateContractRequest(
                stopId = request.stopId,
                contractName = request.contractName,
                totalAmount = request.totalAmount,
                payAmount = request.payAmount,
                paymentCycle = parseCode(request.paymentCycle, PaymentCycle::fromName),
                paymentMethod = parseCode(request.paymentMethod, PaymentMethod::fromName),
                memberId = request.memberId,
                note = request.note,
                contractStartDate = request.contractStartDate,
                contractEndDate = request.contractEndDate,
                durationMonths = request.durationMonths,
                managerId = request.managerId,
            ),
        )
        ContractView(
            id = contract.id,
            stopId = contract.stopId,
            stopNumber = contract.stopNumber,
            stopName = contract.stopName,
            memberId = contract.memberId,
            contractName = contract.contractName,
            status = contract.status.name,
            contractStartDate = contract.contractStartDate,
            contractEndDate = contract.contractEndDate,
            createdAt = contract.createdAt,
        )
    }

    override fun updateContractStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: String,
        cancelReason: String?,
    ): AdminValueChange = callProvider {
        internalContractFacade.updateContractStatus(
            contractId,
            requiredManagerId,
            parseCode(status, ContractStatus::fromName),
            cancelReason,
        ).toAdminValueChange()
    }

    override fun updateContractPaymentStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: String,
        paidAmount: BigDecimal?,
        paidAt: OffsetDateTime?,
    ): AdminValueChange = callProvider {
        internalContractFacade.updateContractPaymentStatus(
            contractId,
            requiredManagerId,
            parseCode(status, PaymentStatus::fromName),
            paidAmount,
            paidAt,
        ).toAdminValueChange()
    }

    override fun getContractDetail(contractId: UUID): IamAdminContractView =
        callProvider { toAdminContractView(internalContractFacade.getContractDetail(contractId)) }

    override fun getContractsByMember(
        memberId: UUID,
        page: Int,
        size: Int,
    ): PageResult<IamAdminContractView> =
        callProvider { internalContractFacade.getContractsByMemberId(memberId, page, size).map(::toAdminContractView) }

    private fun toAdminContractView(view: ReservationAdminContractView) = IamAdminContractView(
        id = view.id,
        stopId = view.stopId,
        stopNumber = view.stopNumber,
        stopName = view.stopName,
        memberId = view.memberId,
        managerId = view.managerId,
        contractName = view.contractName,
        status = view.status.name,
        contractStartDate = view.contractStartDate,
        contractEndDate = view.contractEndDate,
        totalAmount = view.totalAmount,
        payAmount = view.payAmount,
        paymentCycle = view.paymentCycle?.name,
        paymentMethod = view.paymentMethod?.name,
        paymentStatus = view.paymentStatus?.name,
        paidAmount = view.paidAmount,
        paidAt = view.paidAt,
        createdAt = view.createdAt,
    )
}
