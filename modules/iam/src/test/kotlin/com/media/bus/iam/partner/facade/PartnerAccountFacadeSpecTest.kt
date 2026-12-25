package com.media.bus.iam.partner.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.iam.auth.session.LoginSessionProperties
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.partner.service.PartnerAccountService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.util.*

/** 임시 비밀번호 다시 발급에서 세션 끝내기가 실패해도 성공으로 끝나고 감사 기록이 남는지 확인한다 */
@DisplayName("파트너 임시 비밀번호 다시 발급과 세션 끝내기")
class PartnerAccountFacadeSpecTest {

    private val partnerAccountService = mockk<PartnerAccountService>()
    private val passwordVerifier = mockk<PasswordVerifier>()
    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val loginSessionService = LoginSessionService(sessionRepository, mockk(), mockk(), LoginSessionProperties())
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = PartnerAccountFacade(partnerAccountService, passwordVerifier, loginSessionService, AuditLogService(auditLogWriter))

    private val adminId = UUID.randomUUID()
    private val agencyId = UUID.randomUUID()
    private val memberId = UUID.randomUUID()
    private val written = mutableListOf<WrittenAudit>()

    init {
        every { passwordVerifier.encode(TEMPORARY_PASSWORD) } returns ENCODED_PASSWORD
        every { partnerAccountService.reissuePassword(adminId, agencyId, memberId, ENCODED_PASSWORD) } just Runs
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += WrittenAudit(firstArg(), secondArg(), thirdArg(), arg(4), arg(7))
        }
    }

    @Test
    fun `세션 끝내기가 실패해도 예외 없이 끝나고 다시 발급 감사 기록이 한 줄 남는다`() {
        every { sessionRepository.findByPrincipalName(memberId.toString()) } throws RedisConnectionFailureException("테스트 장애")

        assertThatCode { facade.reissuePassword(adminId, agencyId, memberId, TEMPORARY_PASSWORD) }.doesNotThrowAnyException()

        assertThat(written).containsExactly(expectedAudit())
        verify(exactly = 1) { partnerAccountService.reissuePassword(adminId, agencyId, memberId, ENCODED_PASSWORD) }
        verify(exactly = 1) { sessionRepository.findByPrincipalName(memberId.toString()) }
    }

    @Test
    fun `세션 끝내기가 성공하면 지금처럼 세션을 끝내고 다시 발급 감사 기록이 한 줄 남는다`() {
        val session = MapSession()
        every { sessionRepository.findByPrincipalName(memberId.toString()) } returns mapOf(session.id to session)
        every { sessionRepository.deleteById(session.id) } just Runs

        assertThatCode { facade.reissuePassword(adminId, agencyId, memberId, TEMPORARY_PASSWORD) }.doesNotThrowAnyException()

        assertThat(written).containsExactly(expectedAudit())
        verify(exactly = 1) { partnerAccountService.reissuePassword(adminId, agencyId, memberId, ENCODED_PASSWORD) }
        verify(exactly = 1) { sessionRepository.deleteById(session.id) }
    }

    private fun expectedAudit() =
        WrittenAudit(adminId, AuditActorType.ADMIN, AuditAction.PARTNER_PASSWORD_REISSUE, memberId.toString(), AuditResult.SUCCESS)

    private data class WrittenAudit(
        val actorId: UUID?,
        val actorType: AuditActorType,
        val action: String,
        val targetId: String?,
        val result: AuditResult,
    )

    private companion object {

        const val TEMPORARY_PASSWORD = "Temp-password-1!"
        const val ENCODED_PASSWORD = "encoded-temporary-password"
    }
}
