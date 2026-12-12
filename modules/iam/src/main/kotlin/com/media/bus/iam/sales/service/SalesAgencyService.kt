package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.dto.SalesAgencyResponse
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 대행사(파트너사) 조직 서비스 */
@Service
class SalesAgencyService(
    private val salesAgencyRepository: SalesAgencyRepository,
) {

    /** 대행사 목록을 이름순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findAll(status: SalesAgencyStatus?): List<SalesAgencyResponse> =
        salesAgencyRepository.findAll(status).map(SalesAgencyResponse::from)

    /** 대행사 하나를 돌려준다 */
    @Transactional(readOnly = true)
    fun find(agencyId: UUID): SalesAgencyResponse =
        SalesAgencyResponse.from(salesAgencyRepository.findById(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND))

    /** 거래 중 상태로 대행사를 등록한다 */
    @Transactional
    fun create(name: String, adminId: UUID): SalesAgencyResponse {
        val trimmed = name.trim()

        if (salesAgencyRepository.existsByName(trimmed)) {
            throw BusinessException(AuthResult.SALES_AGENCY_NAME_DUPLICATED)
        }

        val created = SalesAgencyEntity.create(trimmed, adminId)
        flushName()

        return SalesAgencyResponse.from(created)
    }

    /** 대행사 행을 잠그고 이름·거래 상태를 바꾼 뒤 전후 값을 돌려준다 */
    @Transactional
    fun update(
        agencyId: UUID,
        name: String,
        status: SalesAgencyStatus,
        adminId: UUID,
    ): Change<SalesAgencyResponse> {
        val agency = salesAgencyRepository.findByIdForUpdate(agencyId) ?: throw BusinessException(AuthResult.SALES_AGENCY_NOT_FOUND)
        val trimmed = name.trim()

        if (salesAgencyRepository.existsByName(trimmed, excludeId = agencyId)) {
            throw BusinessException(AuthResult.SALES_AGENCY_NAME_DUPLICATED)
        }

        val before = SalesAgencyResponse.from(agency)

        if (before.name != trimmed || before.status != status) {
            agency.change(trimmed, status, adminId)
            flushName()
        }

        return Change(before = before, after = SalesAgencyResponse.from(agency))
    }

    /** 중복 검사와 저장 사이에 다른 요청이 같은 이름을 먼저 저장했으면 중복으로 알린다 */
    private fun flushName() {
        try {
            TransactionManager.current().flushCache()
        } catch (e: ExposedSQLException) {
            if (e.sqlState != SQLSTATE_UNIQUE_VIOLATION) throw e
            throw BusinessException(AuthResult.SALES_AGENCY_NAME_DUPLICATED)
        }
    }

    private companion object {

        const val SQLSTATE_UNIQUE_VIOLATION = "23505"
    }
}
