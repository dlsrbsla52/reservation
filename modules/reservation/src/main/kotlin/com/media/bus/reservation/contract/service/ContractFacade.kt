package com.media.bus.reservation.contract.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.common.web.wrapper.PageWindow
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.contract.dto.response.ContractResponse
import com.media.bus.reservation.reservation.service.StopResolutionService
import org.springframework.stereotype.Service
import java.util.*

/** 회원 본인 계약 조회를 조율하는 Facade */
@Service
class ContractFacade(
    private val stopResolutionService: StopResolutionService,
    private val contractService: ContractService,
) {

    /** 본인 계약 목록 조회 + 정류소 정보 결합. */
    fun getMyContracts(
        principal: MemberPrincipal,
        page: Int,
        size: Int,
    ): PageResult<ContractResponse> {
        val window = PageWindow.of(page, size)
        val contracts = contractService.getMyContracts(principal.id, window.page, window.size)

        return stopResolutionService.attachStops(contracts, { it.stopId }) { contract, stop ->
            contract.copy(stopNumber = stop?.stopId, stopName = stop?.stopName)
        }
    }

    /** 본인 계약 단건 상세 + 정류소 정보 결합. 정류소 조회에 실패해도 계약은 돌려준다. */
    fun getContractDetail(principal: MemberPrincipal, contractId: UUID): ContractResponse {
        val contract = contractService.getContractDetail(principal.id, contractId)
        val stop = stopResolutionService.findStop(contract.stopId)

        return contract.copy(stopNumber = stop?.stopId, stopName = stop?.stopName)
    }
}
