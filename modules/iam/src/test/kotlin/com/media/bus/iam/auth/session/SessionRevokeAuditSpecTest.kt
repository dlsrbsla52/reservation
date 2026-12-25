package com.media.bus.iam.auth.session

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.time.Duration
import java.time.Instant
import java.util.*

/** 실제로 끈 세션이 있을 때만 세션 끄기 감사 기록이 남는지 확인한다 */
@DisplayName("본인 세션 하나 끄기의 감사 기록")
class SessionRevokeAuditSpecTest {

    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val auditLogWriter = mockk<AuditLogWriter>()
    private val service = LoginSessionService(sessionRepository, mockk(), AuditLogService(auditLogWriter), LoginSessionProperties())

    private val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
    private val written = mutableListOf<WrittenAudit>()

    init {
        every { sessionRepository.deleteById(any()) } just Runs
        every { auditLogWriter.write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            written += WrittenAudit(firstArg(), thirdArg(), arg(4), arg(7))
        }
    }

    @Test
    fun `맞는 세션이 없으면 예외 없이 끝나고 지운 세션과 감사 기록이 없다`() {
        listOf(emptyList(), listOf(stored("other"))).forEach { sessions ->
            givenStored(sessions)

            assertThatCode { service.revoke(member, "target") }.doesNotThrowAnyException()
        }

        verify(exactly = 0) { sessionRepository.deleteById(any()) }
        assertThat(written).isEmpty()
    }

    @Test
    fun `맞는 세션이 있으면 그 세션만 지우고 성공 감사 기록이 한 줄 남는다`() {
        val target = stored("target")
        givenStored(listOf(target, stored("other")))

        service.revoke(member, "target")

        verify(exactly = 1) { sessionRepository.deleteById(any()) }
        verify(exactly = 1) { sessionRepository.deleteById(target.id) }
        assertThat(written).containsExactly(WrittenAudit(member.id, AuditAction.SESSION_REVOKE, "target", AuditResult.SUCCESS))
    }

    private fun givenStored(sessions: List<MapSession>) {
        every { sessionRepository.findByPrincipalName(member.id.toString()) } returns sessions.associateBy { it.id }
    }

    private fun stored(displayId: String): MapSession {
        val now = Instant.now()
        val login = LoginSession(member, displayId, "Chrome", "203.0.113.10", now + Duration.ofDays(1), now)

        return MapSession().apply { login.toAttributes().forEach { (name, value) -> setAttribute(name, value) } }
    }

    private data class WrittenAudit(
        val actorId: UUID?,
        val action: String,
        val targetId: String?,
        val result: AuditResult,
    )
}
