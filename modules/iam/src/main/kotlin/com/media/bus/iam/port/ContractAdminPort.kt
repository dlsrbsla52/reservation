package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.AdminContractView
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.ContractView
import com.media.bus.iam.port.dto.reservation.CreateContractRequest
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 관리자 계약 관리가 쓰는 reservation 모듈 포트 */
interface ContractAdminPort {

    /** 전체 계약을 선택 조건으로 검색한다. keyword가 100자를 넘으면 400(C0005), 시작 범위가 뒤집히면 400(C0006). page와 size는 허용 범위로 맞춘다. */
    fun searchContracts(
        memberId: UUID?,
        stopId: UUID?,
        status: String?,
        keyword: String?,
        contractStartFrom: OffsetDateTime?,
        contractStartTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): PageResult<AdminContractView>

    /** 관리자 요청으로 계약을 생성한다. */
    fun createContract(request: CreateContractRequest): ContractView

    fun updateContractStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: String,
        cancelReason: String?,
    ): AdminValueChange

    fun updateContractPaymentStatus(
        contractId: UUID,
        requiredManagerId: UUID?,
        status: String,
        paidAmount: BigDecimal?,
        paidAt: OffsetDateTime?,
    ): AdminValueChange

    /** 소유자 제한 없이 계약 상세를 조회한다. */
    fun getContractDetail(contractId: UUID): AdminContractView

    /** 매니저의 계약 목록을 페이지 단위로 조회한다. page와 size는 허용 범위로 맞춘다. */
    fun getContractsByMember(
        memberId: UUID,
        page: Int,
        size: Int,
    ): PageResult<AdminContractView>
}
