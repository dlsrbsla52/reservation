package com.media.bus.iam.sales.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.auth.session.LoginSessionProperties
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.partner.service.PartnerAccountService
import com.media.bus.iam.sales.dto.Change
import com.media.bus.iam.sales.dto.SalesAgencyResponse
import com.media.bus.iam.sales.dto.UpdateSalesAgencyRequest
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.salesCalendarOn
import com.media.bus.iam.sales.service.SalesAgencyService
import com.media.bus.iam.sales.service.SellerTypeService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 대행사 거래 중지에서 파트너 세션 끝내기가 실패해도 성공으로 끝나고 감사 기록이 남는지 확인한다 */
@DisplayName("대행사 거래 중지와 파트너 세션 끝내기")
class AdminSalesFacadeSpecTest {

    private val salesAgencyService = mockk<SalesAgencyService>()
    private val sellerTypeService = mockk<SellerTypeService>()
    private val partnerAccountService = mockk<PartnerAccountService>()
    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val loginSessionService = LoginSessionService(sessionRepository, mockk(), mockk(), LoginSessionProperties())
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminSalesFacade(
        salesAgencyService,
        sellerTypeService,
        AuditLogService(auditLogWriter),
        salesCalendarOn(LocalDate.of(2026, 12, 22)),
        partnerAccountService,
        loginSessionService,
    )

    private val adminId = UUID.randomUUID()
    private val agencyId = UUID.randomUUID()
    private val partnerIds = listOf(UUID.randomUUID(), UUID.randomUUID())
    private val active = agency(SalesAgencyStatus.ACTIVE)
    private val inactive = agency(SalesAgencyStatus.INACTIVE)
    private val written = mutableListOf<WrittenAudit>()

    init {
        every { salesAgencyService.update(agencyId, AGENCY_NAME, SalesAgencyStatus.INACTIVE, adminId) } returns Change(active, inactive)
        every { partnerAccountService.findMemberIds(agencyId) } returns partnerIds
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += WrittenAudit(firstArg(), secondArg(), thirdArg(), arg(4), arg(7))
        }
    }

    @Test
    fun `세션 끝내기가 실패해도 바뀐 대행사를 돌려주고 거래 중지 감사 기록이 한 줄 남는다`() {
        every { sessionRepository.findByPrincipalName(any()) } throws RedisConnectionFailureException("테스트 장애")

        val result = facade.updateAgency(adminId, agencyId, UpdateSalesAgencyRequest(AGENCY_NAME, SalesAgencyStatus.INACTIVE))

        assertThat(result).isEqualTo(inactive)
        assertThat(written).containsExactly(expectedAudit())
        verify(exactly = 1) { salesAgencyService.update(agencyId, AGENCY_NAME, SalesAgencyStatus.INACTIVE, adminId) }
        partnerIds.forEach { verify(exactly = 1) { sessionRepository.findByPrincipalName(it.toString()) } }
    }

    @Test
    fun `세션 끝내기가 성공하면 지금처럼 모든 파트너의 세션을 끝내고 거래 중지 감사 기록이 한 줄 남는다`() {
        val sessions = partnerIds.associateWith { MapSession() }
        sessions.forEach { (partnerId, session) ->
            every { sessionRepository.findByPrincipalName(partnerId.toString()) } returns mapOf(session.id to session)
        }
        every { sessionRepository.deleteById(any()) } just Runs

        val result = facade.updateAgency(adminId, agencyId, UpdateSalesAgencyRequest(AGENCY_NAME, SalesAgencyStatus.INACTIVE))

        assertThat(result).isEqualTo(inactive)
        assertThat(written).containsExactly(expectedAudit())
        sessions.values.forEach { verify(exactly = 1) { sessionRepository.deleteById(it.id) } }
    }

    private fun expectedAudit() =
        WrittenAudit(adminId, AuditActorType.ADMIN, AuditAction.SALES_AGENCY_CHANGE, agencyId.toString(), AuditResult.SUCCESS)

    private fun agency(status: SalesAgencyStatus) = SalesAgencyResponse(
        id = agencyId,
        name = AGENCY_NAME,
        status = status,
        createdBy = adminId,
        updatedBy = adminId,
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT,
    )

    private data class WrittenAudit(
        val actorId: UUID?,
        val actorType: AuditActorType,
        val action: String,
        val targetId: String?,
        val result: AuditResult,
    )

    private companion object {

        const val AGENCY_NAME = "테스트파트너"
        val CREATED_AT: OffsetDateTime = OffsetDateTime.parse("2026-12-01T09:00:00+09:00")
    }
}
