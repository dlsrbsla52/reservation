package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.service.AdminMemberService
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.iam.auth.session.LoginSessionProperties
import com.media.bus.iam.auth.session.LoginSessionService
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

/** 비밀번호를 바꾼 뒤 세션 저장소가 멈춰도 초기화가 성공으로 끝나는지 확인한다 */
@DisplayName("회원 비밀번호 초기화와 세션 끝내기")
class AdminMemberPasswordResetFacadeTest {

    private val adminMemberService = mockk<AdminMemberService>()
    private val passwordVerifier = mockk<PasswordVerifier>()
    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val loginSessionService = LoginSessionService(sessionRepository, mockk(), mockk(), LoginSessionProperties())
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val facade = AdminMemberFacade(adminMemberService, passwordVerifier, loginSessionService, AuditLogService(auditLogWriter))

    @Test
    fun `세션 끝내기가 실패해도 예외 없이 끝나고 감사 기록이 한 줄 남는다`() {
        val adminId = UUID.randomUUID()
        val memberId = UUID.randomUUID()
        val written = mutableListOf<List<Any?>>()
        every { passwordVerifier.encode(TEMPORARY_PASSWORD) } returns ENCODED_PASSWORD
        every { adminMemberService.resetPassword(adminId, memberId, ENCODED_PASSWORD) } just Runs
        every { sessionRepository.findByPrincipalName(memberId.toString()) } throws RedisConnectionFailureException("테스트 장애")
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written.add(listOf(firstArg(), secondArg(), thirdArg(), arg(4)))
        }

        assertThatCode { facade.resetPassword(adminId, memberId, TEMPORARY_PASSWORD) }.doesNotThrowAnyException()

        assertThat(written).containsExactly(listOf(adminId, AuditActorType.ADMIN, AuditAction.MEMBER_PASSWORD_RESET, memberId.toString()))
        verify(exactly = 1) { sessionRepository.findByPrincipalName(memberId.toString()) }
    }

    private companion object {

        const val TEMPORARY_PASSWORD = "Temp-password-1!"
        const val ENCODED_PASSWORD = "encoded-temporary-password"
    }
}
