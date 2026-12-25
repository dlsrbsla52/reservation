package com.media.bus.iam.sales.service

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.auth.session.LoginSessionProperties
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.partner.entity.SalesAgencyMemberEntity
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.partner.repository.SalesAgencyMemberRepository
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.dto.SalesAgencyChange
import com.media.bus.iam.sales.dto.SalesAgencyResponse
import com.media.bus.iam.sales.dto.UpdateSalesAgencyRequest
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.facade.AdminSalesFacade
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.salesCalendarOn
import io.mockk.Runs
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 거래를 중지한 트랜잭션이 끊을 계정을 돌려주고, Facade가 그 계정의 세션만 끝내는지 확인한다 */
@DisplayName("대행사 거래 중지와 끊을 계정")
class SalesAgencyStopSpecTest {

    private val adminId = UUID.randomUUID()

    @Nested
    @DisplayName("서비스가 돌려주는 계정")
    inner class StoppedMembers {

        private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesAgencyMemberTable) } }
        private val service = SalesAgencyService(SalesAgencyRepository(), SalesAgencyMemberRepository())
        private val agency = database.tx { service.create("파트너-A", adminId) }
        private val memberIds = listOf(MemberStatus.ACTIVE, MemberStatus.ACTIVE, MemberStatus.SUSPENDED).map { link(agency.id, it) }

        @Test
        fun `거래 중인 회사를 중지하면 그 회사에 연결된 모든 계정만 돌려준다`() {
            val other = database.tx { service.create("파트너-B", adminId) }
            link(other.id)

            val change = update(agency.name, SalesAgencyStatus.INACTIVE)

            assertThat(change.before.status to change.after.status).isEqualTo(SalesAgencyStatus.ACTIVE to SalesAgencyStatus.INACTIVE)
            assertThat(change.stoppedMemberIds).containsExactlyInAnyOrderElementsOf(memberIds)
        }

        @Test
        fun `이름을 함께 바꿔도 거래를 중지하면 연결된 모든 계정을 돌려준다`() {
            val change = update("파트너-C", SalesAgencyStatus.INACTIVE)

            assertThat(change.after.name).isEqualTo("파트너-C")
            assertThat(change.stoppedMemberIds).containsExactlyInAnyOrderElementsOf(memberIds)
        }

        @Test
        fun `이미 중지된 회사를 다시 중지하면 빈 목록이다`() {
            update(agency.name, SalesAgencyStatus.INACTIVE)

            assertThat(update(agency.name, SalesAgencyStatus.INACTIVE).stoppedMemberIds).isEmpty()
        }

        @Test
        fun `이름만 바꾸면 거래 상태와 상관없이 빈 목록이다`() {
            assertThat(update("파트너-C", SalesAgencyStatus.ACTIVE).stoppedMemberIds).isEmpty()

            update("파트너-C", SalesAgencyStatus.INACTIVE)

            assertThat(update("파트너-D", SalesAgencyStatus.INACTIVE).stoppedMemberIds).isEmpty()
        }

        @Test
        fun `중지된 회사를 다시 거래 중으로 바꾸면 빈 목록이다`() {
            update(agency.name, SalesAgencyStatus.INACTIVE)

            val change = update(agency.name, SalesAgencyStatus.ACTIVE)

            assertThat(change.after.status).isEqualTo(SalesAgencyStatus.ACTIVE)
            assertThat(change.stoppedMemberIds).isEmpty()
        }

        private fun update(name: String, status: SalesAgencyStatus): SalesAgencyChange =
            database.tx { service.update(agency.id, name, status, adminId) }

        private fun link(agencyId: UUID, status: MemberStatus = MemberStatus.ACTIVE): UUID {
            val memberId = database.saveMember(MemberType.PARTNER, status)
            database.tx { SalesAgencyMemberEntity.create(agencyId, memberId, adminId) }

            return memberId
        }
    }

    @Nested
    @DisplayName("Facade의 세션 끝내기")
    inner class EndSessions {

        private val salesAgencyService = mockk<SalesAgencyService>()
        private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
        private val auditLogWriter = mockk<AuditLogWriter>()
        private val facade = AdminSalesFacade(
            salesAgencyService,
            mockk(),
            AuditLogService(auditLogWriter),
            salesCalendarOn(LocalDate.of(2026, 12, 22)),
            LoginSessionService(sessionRepository, mockk(), mockk(), LoginSessionProperties()),
        )
        private val agencyId = UUID.randomUUID()

        init {
            every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs
        }

        @Test
        fun `거래를 중지하면 돌려받은 계정의 세션을 모두 끝내고 계정을 따로 조회하지 않는다`() {
            val stopped = listOf(UUID.randomUUID(), UUID.randomUUID())
            val sessions = stopped.associateWith { listOf(MapSession(), MapSession()) }
            sessions.forEach { (memberId, owned) ->
                every { sessionRepository.findByPrincipalName(memberId.toString()) } returns owned.associateBy { it.id }
            }
            every { sessionRepository.deleteById(any()) } just Runs
            givenChange(SalesAgencyStatus.ACTIVE, SalesAgencyStatus.INACTIVE, stopped)

            val result = facade.updateAgency(adminId, agencyId, UpdateSalesAgencyRequest(AGENCY_NAME, SalesAgencyStatus.INACTIVE))

            assertThat(result).isEqualTo(agency(SalesAgencyStatus.INACTIVE))
            sessions.values.flatten().forEach { verify(exactly = 1) { sessionRepository.deleteById(it.id) } }
            verify(exactly = 1) { salesAgencyService.update(agencyId, AGENCY_NAME, SalesAgencyStatus.INACTIVE, adminId) }
            confirmVerified(salesAgencyService)
        }

        @Test
        fun `돌려받은 계정이 없으면 아무 세션도 끝내지 않는다`() {
            val changes = listOf(
                SalesAgencyStatus.ACTIVE to SalesAgencyStatus.INACTIVE,
                SalesAgencyStatus.INACTIVE to SalesAgencyStatus.INACTIVE,
                SalesAgencyStatus.INACTIVE to SalesAgencyStatus.ACTIVE,
            )

            changes.forEach { (before, after) ->
                givenChange(before, after, emptyList())
                val result = facade.updateAgency(adminId, agencyId, UpdateSalesAgencyRequest(AGENCY_NAME, after))
                assertThat(result.status).isEqualTo(after)
            }

            verify(exactly = 0) { sessionRepository.findByPrincipalName(any()) }
            verify(exactly = 0) { sessionRepository.deleteById(any()) }
        }

        private fun givenChange(
            before: SalesAgencyStatus,
            after: SalesAgencyStatus,
            stoppedMemberIds: List<UUID>,
        ) {
            every { salesAgencyService.update(agencyId, AGENCY_NAME, after, adminId) } returns
                SalesAgencyChange(before = agency(before), after = agency(after), stoppedMemberIds = stoppedMemberIds)
        }

        private fun agency(status: SalesAgencyStatus) = SalesAgencyResponse(
            id = agencyId,
            name = AGENCY_NAME,
            status = status,
            createdBy = adminId,
            updatedBy = adminId,
            createdAt = CREATED_AT,
            updatedAt = CREATED_AT,
        )
    }

    private companion object {

        const val AGENCY_NAME = "테스트파트너"
        val CREATED_AT: OffsetDateTime = OffsetDateTime.parse("2026-12-01T09:00:00+09:00")
    }
}
