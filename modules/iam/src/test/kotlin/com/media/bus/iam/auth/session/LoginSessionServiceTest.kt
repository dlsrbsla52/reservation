package com.media.bus.iam.auth.session

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.auditDetail
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.auth.service.MemberPrincipalService
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpSession
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.time.Duration
import java.time.Instant
import java.util.*

@DisplayName("LoginSessionService 단위 테스트")
class LoginSessionServiceTest {

    private val sessionRepository = mockk<FindByIndexNameSessionRepository<MapSession>>()
    private val memberPrincipalService = mockk<MemberPrincipalService>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val properties = LoginSessionProperties()
    private val service = LoginSessionService(sessionRepository, memberPrincipalService, auditLogService, properties)

    private val memberId = UUID.randomUUID()

    private fun user(vararg permissions: Permission) =
        MemberPrincipal(memberId, MemberType.MEMBER, true, permissions.toSet(), LoginSite.USER)

    private fun admin() =
        MemberPrincipal(memberId, MemberType.ADMIN_USER, true, setOf(Permission.READ, Permission.WRITE), LoginSite.ADMIN)

    private fun login(
        principal: MemberPrincipal = user(),
        displayId: String = UUID.randomUUID().toString(),
        expiresAt: Instant = Instant.now() + Duration.ofDays(1),
        checkedAt: Instant = Instant.now(),
    ) = LoginSession(principal, displayId, "Chrome", "203.0.113.10", expiresAt, checkedAt)

    private fun requestWith(login: LoginSession): MockHttpServletRequest {
        val session = MockHttpSession()
        login.toAttributes().forEach(session::setAttribute)

        return MockHttpServletRequest().apply { setSession(session) }
    }

    private fun stored(login: LoginSession): MapSession =
        MapSession().apply { login.toAttributes().forEach { (name, value) -> setAttribute(name, value) } }

    private fun givenStored(vararg sessions: MapSession) {
        every { sessionRepository.findByPrincipalName(memberId.toString()) } returns sessions.associateBy { it.id }
        every { sessionRepository.deleteById(any()) } just Runs
    }

    @Nested
    @DisplayName("로그인")
    inner class Start {

        @Test
        fun `로그인하면 이전 세션을 버리고 새 세션을 만든다`() {
            val request = MockHttpServletRequest()
            val before = request.getSession(true) as MockHttpSession

            service.start(request, user())

            assertThat(before.isInvalid).isTrue()
            assertThat(checkNotNull(request.getSession(false)).id).isNotEqualTo(before.id)
        }

        @Test
        fun `로그인한 회원 정보를 세션에서 그대로 되찾는다`() {
            listOf(user(), admin()).forEach { principal ->
                val request = MockHttpServletRequest()

                every { memberPrincipalService.findLoginable(memberId, principal.site) } returns principal
                service.start(request, principal)

                assertThat(service.findMember(request, principal.site)).isEqualTo(principal)
            }
        }

        @Test
        fun `비밀번호 변경 전에 인증하고 변경 후 저장한 세션은 첫 요청에서 끝낸다`() {
            val request = MockHttpServletRequest()
            val principal = user()
            every { memberPrincipalService.findLoginable(memberId, principal.site) } returns principal.copy(passwordRevision = UUID.randomUUID())

            service.start(request, principal)

            assertThat(service.findMember(request, principal.site)).isNull()
            assertThat(request.getSession(false)).isNull()
        }

        @Test
        fun `쓰지 않으면 일반은 7일, 관리자는 30분 뒤에 만료된다`() {
            val userRequest = MockHttpServletRequest().also { service.start(it, user()) }
            val adminRequest = MockHttpServletRequest().also { service.start(it, admin()) }

            assertThat(userRequest.session.maxInactiveInterval).isEqualTo(Duration.ofDays(7).toSeconds().toInt())
            assertThat(adminRequest.session.maxInactiveInterval).isEqualTo(Duration.ofMinutes(30).toSeconds().toInt())
        }

        @Test
        fun `감사 로그에는 실제 세션 ID를 남기지 않는다`() {
            val request = MockHttpServletRequest()
            val detail = slot<String>()
            every { auditLogService.success(any(), any(), any(), any(), any(), capture(detail)) } just Runs

            service.start(request, user())

            assertThat(detail.captured).contains("\"sessionId\":\"").doesNotContain("\"${checkNotNull(request.getSession(false)).id}\"")
        }
    }

    @Nested
    @DisplayName("로그인 확인")
    inner class FindMember {

        @Test
        fun `세션이 없으면 로그인 상태가 아니고 세션을 만들지도 않는다`() {
            val request = MockHttpServletRequest()

            assertThat(service.findMember(request, LoginSite.USER)).isNull()
            assertThat(request.getSession(false)).isNull()
        }

        @Test
        fun `로그인하지 않은 세션은 로그인 상태가 아니다`() {
            val request = MockHttpServletRequest().apply { getSession(true) }

            assertThat(service.findMember(request, LoginSite.USER)).isNull()
        }

        @Test
        fun `다른 사이트에서 로그인한 세션은 쓸 수 없다`() {
            val request = requestWith(login(user()))

            assertThat(service.findMember(request, LoginSite.ADMIN)).isNull()
            assertThat(service.findMember(request, LoginSite.USER)).isEqualTo(user())
        }

        @Test
        fun `계속 쓰고 있어도 최대 시간이 지나면 세션을 끝낸다`() {
            val request = requestWith(login(expiresAt = Instant.now().minusSeconds(1)))
            val session = request.getSession(false) as MockHttpSession

            assertThat(service.findMember(request, LoginSite.USER)).isNull()
            assertThat(session.isInvalid).isTrue()
        }

        @Test
        fun `확인한 지 5분이 안 됐으면 DB를 읽지 않는다`() {
            val request = requestWith(login(checkedAt = Instant.now() - Duration.ofMinutes(4)))

            assertThat(service.findMember(request, LoginSite.USER)).isEqualTo(user())
            verify(exactly = 0) { memberPrincipalService.findLoginable(any(), any()) }
        }

        @Test
        fun `5분이 지나면 DB에서 최신 권한을 읽어 세션에 반영한다`() {
            val request = requestWith(login(checkedAt = Instant.now() - Duration.ofMinutes(6)))
            every { memberPrincipalService.findLoginable(memberId, LoginSite.USER) } returns user(Permission.WRITE)

            repeat(2) { assertThat(service.findMember(request, LoginSite.USER)).isEqualTo(user(Permission.WRITE)) }

            verify(exactly = 1) { memberPrincipalService.findLoginable(memberId, LoginSite.USER) }
        }

        @Test
        fun `5분이 지나 확인했을 때 로그인할 수 없는 회원이면 세션을 끝낸다`() {
            val request = requestWith(login(checkedAt = Instant.now() - Duration.ofMinutes(6)))
            val session = request.getSession(false) as MockHttpSession
            every { memberPrincipalService.findLoginable(memberId, LoginSite.USER) } returns null

            assertThat(service.findMember(request, LoginSite.USER)).isNull()
            assertThat(session.isInvalid).isTrue()
        }
    }

    @Nested
    @DisplayName("로그아웃과 세션 관리")
    inner class Manage {

        @Test
        fun `로그아웃하면 세션을 끝내고 표시용 ID로 감사 로그를 남긴다`() {
            val login = login()
            val request = requestWith(login)
            val session = request.getSession(false) as MockHttpSession

            service.end(request, user())

            assertThat(session.isInvalid).isTrue()
            verify {
                auditLogService.success(memberId, AuditActorType.MEMBER, AuditAction.LOGOUT, AuditTargetType.SESSION, login.displayId)
            }
        }

        @Test
        fun `목록에는 실제 세션 ID 대신 표시용 ID가 나오고 지금 세션이 표시된다`() {
            val current = login()
            val other = login()
            val sessions = arrayOf(stored(current), stored(other))
            givenStored(*sessions)

            val result = service.list(requestWith(current), memberId)

            assertThat(result.associate { it.sessionId to it.current })
                .isEqualTo(mapOf(current.displayId to true, other.displayId to false))
            assertThat(result.map { it.sessionId }).doesNotContainAnyElementsOf(sessions.map { it.id })
        }

        @Test
        fun `최대 시간이 지난 세션은 목록에 나오지 않는다`() {
            givenStored(stored(login(expiresAt = Instant.now().minusSeconds(1))))

            assertThat(service.list(MockHttpServletRequest(), memberId)).isEmpty()
        }

        @Test
        fun `고른 세션 하나만 로그아웃한다`() {
            val target = stored(login(displayId = "target"))
            givenStored(target, stored(login()))

            service.revoke(user(), "target")

            verify(exactly = 1) { sessionRepository.deleteById(any()) }
            verify { sessionRepository.deleteById(target.id) }
        }

        @Test
        fun `본인 세션이 아닌 ID를 보내면 아무것도 지우지 않는다`() {
            givenStored(stored(login()))

            service.revoke(user(), "someone-else")

            verify(exactly = 0) { sessionRepository.deleteById(any()) }
        }

        @Test
        fun `지금 세션을 뺀 나머지를 모두 로그아웃한다`() {
            val currentLogin = login()
            val current = stored(currentLogin)
            val others = listOf(stored(login()), stored(login()))
            givenStored(current, *others.toTypedArray())

            service.revokeOthers(requestWith(currentLogin), user())

            others.forEach { verify { sessionRepository.deleteById(it.id) } }
            verify(exactly = 0) { sessionRepository.deleteById(current.id) }
            verify(exactly = 1) {
                auditLogService.success(
                    memberId,
                    AuditActorType.MEMBER,
                    AuditAction.SESSION_REVOKE_OTHERS,
                    AuditTargetType.SESSION,
                    null,
                    auditDetail("revokedCount" to 2, "currentSessionId" to currentLogin.displayId),
                )
            }
        }

        @Test
        fun `지금 세션 말고 다른 세션이 없으면 지우지 않고 감사 로그도 남기지 않는다`() {
            val currentLogin = login()
            givenStored(stored(currentLogin))

            service.revokeOthers(requestWith(currentLogin), user())

            verify(exactly = 0) { sessionRepository.deleteById(any()) }
            verify(exactly = 0) { auditLogService.success(any(), any(), any(), any(), any(), any()) }
        }

        @Test
        fun `회원의 모든 세션을 끝낸다`() {
            val sessions = arrayOf(stored(login()), stored(login()))
            givenStored(*sessions)

            service.endAll(memberId)

            sessions.forEach { verify { sessionRepository.deleteById(it.id) } }
        }

        @Test
        fun `커밋한 뒤에 부르는 세션 끝내기도 회원의 모든 세션을 끝낸다`() {
            val sessions = arrayOf(stored(login()), stored(login()))
            givenStored(*sessions)

            service.endAllAfterCommit(memberId, "정지")

            sessions.forEach { verify { sessionRepository.deleteById(it.id) } }
        }

        @Test
        fun `저장소 장애는 커밋한 뒤에만 넘어가고 강제 로그아웃에서는 실패한다`() {
            val failure = RedisConnectionFailureException("테스트 장애")
            every { sessionRepository.findByPrincipalName(memberId.toString()) } throws failure

            assertThatThrownBy { service.endAll(memberId) }.isSameAs(failure)
            assertThatCode { service.endAllAfterCommit(memberId, "정지") }.doesNotThrowAnyException()
        }

        @Test
        fun `저장소 장애가 아닌 오류는 커밋한 뒤에도 숨기지 않는다`() {
            val failure = IllegalStateException("테스트 오류")
            every { sessionRepository.findByPrincipalName(memberId.toString()) } throws failure

            assertThatThrownBy { service.endAllAfterCommit(memberId, "정지") }.isSameAs(failure)
        }
    }
}
