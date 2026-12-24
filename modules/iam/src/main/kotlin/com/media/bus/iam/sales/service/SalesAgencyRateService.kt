package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.dto.CreateSalesAgencyRateRequest
import com.media.bus.iam.sales.dto.SalesAgencyRateResponse
import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 대행사 요율 판 관리 서비스. 판은 쌓기만 하고 고치지 않는다 */
@Service
class SalesAgencyRateService(
    private val agencyRepository: SalesAgencyRepository,
    private val agencyRateRepository: SalesAgencyRateRepository,
    private val salesCalendar: SalesCalendar,
) {

    /** 대행사 요율 판을 최신 적용 순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findAgencyRates(agencyId: UUID): List<SalesAgencyRateResponse> {
        agencyRepository.findById(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)

        return agencyRateRepository.findAllByAgencyId(agencyId).map(SalesAgencyRateResponse::from)
    }

    /** 대행사 행을 잠그고 요율 판을 쌓는다. 시작일에 그때까지 적용되던 판을 함께 돌려준다 */
    @Transactional
    fun createAgencyRate(
        agencyId: UUID,
        request: CreateSalesAgencyRateRequest,
        adminId: UUID,
    ): Change<SalesAgencyRateResponse> {
        salesCalendar.requireOpen(request.effectiveFrom)
        val agency = agencyRepository.findByIdForUpdate(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
        val before = agencyRateRepository.findEffective(listOf(agencyId), request.effectiveFrom)[agencyId]
            ?.let(SalesAgencyRateResponse::from)
        val created = SalesAgencyRateEntity.create(
            agency = agency,
            rate = request.rate,
            effectiveFrom = request.effectiveFrom,
            revision = agencyRateRepository.nextRevision(agencyId, request.effectiveFrom),
            reason = request.reason,
            createdBy = adminId,
        )

        return Change(before = before, after = SalesAgencyRateResponse.from(created))
    }
}
