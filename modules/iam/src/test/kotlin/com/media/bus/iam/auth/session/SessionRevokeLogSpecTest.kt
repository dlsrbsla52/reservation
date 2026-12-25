package com.media.bus.iam.auth.session

import com.media.bus.common.test.LogCapture
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.service.AuditLogService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.time.Duration
import java.time.Instant
import java.util.*

/** 세션 끄기에 잘못 넣은 값이 로그에 남지 않는지 확인한다. 실제 세션 ID를 넣었을 수 있기 때문이다. */
@DisplayName("본인 세션 하나 끄기의 로그")
class SessionRevokeLogSpecTest {

    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val service = LoginSessionService(
        sessionRepository,
        mockk(),
        AuditLogService(mockk { every { write(any(), any(), any(), any(), any(), any(), any(), any(), any()) } just Runs }),
        LoginSessionProperties(),
    )

    private val member = MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER)
    private val displayId = UUID.randomUUID().toString()
    private val session = stored(displayId)

    init {
        every { sessionRepository.findByPrincipalName(member.id.toString()) } returns mapOf(session.id to session)
        every { sessionRepository.deleteById(any()) } just Runs
    }

    @Test
    fun `형식이 틀린 값은 로그에 남지 않고 회원 ID는 남는다`() = assertNotLogged("wrong-format-probe", "wrong-format-probe")

    @Test
    fun `줄바꿈이 든 값은 앞뒤 어느 부분도 로그에 남지 않고 회원 ID는 남는다`() =
        assertNotLogged("first-line-probe\r\nsecond-line-probe", "first-line-probe", "second-line-probe")

    @Test
    fun `본인 세션의 표시용 ID가 아닌 UUID는 로그에 남지 않고 회원 ID는 남는다`() {
        val unknown = UUID.randomUUID().toString()

        assertNotLogged(unknown, unknown)
    }

    @Test
    fun `본인의 실제 세션 ID를 넣어도 로그에 남지 않고 회원 ID는 남는다`() {
        assertThat(UUID.fromString(session.id).toString()).isEqualTo(session.id)

        assertNotLogged(session.id, session.id)
    }

    @Test
    fun `본인 세션의 표시용 ID는 로그에 남는다`() {
        assertThat(revoke(displayId).filter { displayId in it && member.id.toString() in it }).isNotEmpty()
    }

    private fun assertNotLogged(value: String, vararg fragments: String) {
        val logs = revoke(value)

        assertThat(logs.joinToString("\n")).doesNotContain(*fragments)
        assertThat(logs.filter { member.id.toString() in it }).hasSize(1).noneMatch { "\n" in it || "\r" in it }
    }

    /** 세션 끄기를 부르고 서비스가 남긴 로그를 수준과 상관없이 예외까지 모아 돌려준다. */
    private fun revoke(value: String): List<String> =
        LogCapture.of(LoginSessionService::class, Level.TRACE) { service.revoke(member, value) }
            .map { it.message + it.thrown?.stackTraceToString().orEmpty() }

    private fun stored(displayId: String): MapSession {
        val now = Instant.now()
        val login = LoginSession(member, displayId, "Chrome", "203.0.113.10", now + Duration.ofDays(1), now)

        return MapSession().apply { login.toAttributes().forEach { (name, value) -> setAttribute(name, value) } }
    }
}
