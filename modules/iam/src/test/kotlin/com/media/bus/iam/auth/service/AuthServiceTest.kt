package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.auth.dto.*
import com.media.bus.iam.auth.guard.AuthRateLimiter
import com.media.bus.iam.auth.guard.PasswordResetValidator
import com.media.bus.iam.auth.result.AuthResult
import io.mockk.*
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.assertj.core.api.Assertions.*
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.data.redis.RedisConnectionFailureException
import java.util.*
import java.util.function.Consumer

@ExtendWith(MockKExtension::class)
@DisplayName("AuthService 단위 테스트")
class AuthServiceTest {

    @MockK(relaxUnitFun = true) private lateinit var loginSessionService: com.media.bus.iam.auth.session.LoginSessionService

    @MockK private lateinit var authMemberStore: AuthMemberStore

    @MockK(relaxUnitFun = true) private lateinit var authTokenStore: AuthTokenStore

    @MockK(relaxUnitFun = true) private lateinit var memberVerificationStore: MemberVerificationStore

    @MockK private lateinit var passwordVerifier: PasswordVerifier

    @MockK(relaxUnitFun = true) private lateinit var authRateLimiter: AuthRateLimiter

    @MockK private lateinit var passwordResetValidator: PasswordResetValidator

    @MockK(relaxUnitFun = true) private lateinit var auditLogService: com.media.bus.iam.audit.service.AuditLogService

    @InjectMockKs private lateinit var authService: AuthService

    private val testMemberId = UUID.randomUUID()
    private val ticket = PasswordResetTicket(testMemberId, UUID.randomUUID())

    private fun givenCredential(matches: Boolean): MemberCredential {
        val credential = MemberCredential(testMemberId, "encodedPassword")
        every { authMemberStore.findCredential("testuser") } returns credential
        every { authMemberStore.findCredential(testMemberId) } returns credential
        every { passwordVerifier.matches("Password123!", "encodedPassword") } returns matches

        return credential
    }

    @Nested
    @DisplayName("호출 제한")
    inner class RateLimited {

        private val limited = BusinessException(AuthResult.RATE_LIMITED)

        @Test
        fun `한도를 넘으면 비밀번호를 계산하지 않는다`() {
            val login = LoginRequest(loginId = "testuser", password = "Password123!")
            every { authRateLimiter.checkLogin(CLIENT_IP, "testuser") } throws limited
            every { authRateLimiter.checkPassword(testMemberId) } throws limited
            every { authRateLimiter.checkRegister(CLIENT_IP) } throws limited
            every { authRateLimiter.checkPasswordResetToken(CLIENT_IP) } throws limited

            listOf<() -> Unit>(
                { authService.login(login, LoginSite.USER, CLIENT_IP) },
                { authService.reactivate(login, LoginSite.USER, CLIENT_IP) },
                { authService.verifyMember(testMemberId, VerifyMemberRequest("Password123!")) },
                { authService.changePassword(testMemberId, PasswordChangeRequest("Password123!", "NewPass123!")) },
                { authService.register(mockk(), CLIENT_IP) },
                { authService.confirmPasswordReset(PasswordResetConfirmRequest("token", "NewPass123!"), CLIENT_IP) },
            ).forEach { assertThatThrownBy { it() }.isSameAs(limited) }

            verify { listOf(passwordVerifier, authMemberStore, authTokenStore, auditLogService) wasNot Called }
        }

        @Test
        fun `성공했을 때만 횟수를 지운다`() {
            givenCredential(matches = false)
            runCatching { authService.login(LoginRequest("testuser", "Password123!"), LoginSite.USER, CLIENT_IP) }
            runCatching { authService.verifyMember(testMemberId, VerifyMemberRequest("Password123!")) }
            verify(exactly = 0) { authRateLimiter.clearLogin(any()) }
            verify(exactly = 0) { authRateLimiter.clearPassword(any()) }

            givenCredential(matches = true)
            every { authMemberStore.createPrincipal(any(), any()) } returns
                MemberPrincipal(testMemberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)
            authService.login(LoginRequest("testuser", "Password123!"), LoginSite.USER, CLIENT_IP)
            authService.verifyMember(testMemberId, VerifyMemberRequest("Password123!"))
            verify(exactly = 1) { authRateLimiter.clearLogin("testuser") }
            verify(exactly = 1) { authRateLimiter.clearPassword(testMemberId) }
        }

        @Test
        fun `비밀번호가 맞아도 다른 사이트 계정이면 횟수를 지우지 않는다`() {
            val credential = givenCredential(matches = true)
            every { authMemberStore.createPrincipal(credential, LoginSite.USER) } throws
                NoAuthorizationException(AuthResult.ADMIN_SITE_LOGIN_REQUIRED)

            assertThatThrownBy { authService.login(LoginRequest("testuser", "Password123!"), LoginSite.USER, CLIENT_IP) }
                .isInstanceOf(NoAuthorizationException::class.java)

            verify(exactly = 0) { authRateLimiter.clearLogin(any()) }
        }
    }

    @Nested
    @DisplayName("login")
    inner class Login {

        private val loginRequest = LoginRequest(loginId = "testuser", password = "Password123!")

        @Test
        fun `정상 로그인`() {
            val credential = givenCredential(matches = true)
            val principal = MemberPrincipal(testMemberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)
            every { authMemberStore.createPrincipal(credential, LoginSite.USER) } returns principal

            assertThat(authService.login(loginRequest, LoginSite.USER, CLIENT_IP)).isEqualTo(principal)
        }

        @Test
        fun `존재하지 않는 아이디도 비밀번호를 계산한 뒤 거절한다`() {
            every { authMemberStore.findCredential("testuser") } returns null
            every { passwordVerifier.matches("Password123!", null) } returns false

            assertThatThrownBy { authService.login(loginRequest, LoginSite.USER, CLIENT_IP) }
                .isInstanceOf(NoAuthenticationException::class.java)
                .extracting("result").isEqualTo(CommonResult.BAD_CREDENTIAL_FAIL)
            verify(exactly = 1) { passwordVerifier.matches("Password123!", null) }
        }

        @Test
        fun `비밀번호 불일치`() {
            givenCredential(matches = false)

            assertThatThrownBy { authService.login(loginRequest, LoginSite.USER, CLIENT_IP) }
                .isInstanceOf(NoAuthenticationException::class.java)
                .extracting("result").isEqualTo(CommonResult.BAD_CREDENTIAL_FAIL)
            verify(exactly = 0) { authMemberStore.createPrincipal(any(), any()) }
        }
    }

    @Nested
    @DisplayName("reactivate")
    inner class Reactivate {

        private val request = LoginRequest(loginId = "testuser", password = "Password123!")

        @Test
        fun `비밀번호가 틀리면 재활성화하지 않는다`() {
            givenCredential(matches = false)

            assertThatThrownBy { authService.reactivate(request, LoginSite.USER, CLIENT_IP) }
                .isInstanceOf(NoAuthenticationException::class.java)
            verify(exactly = 0) { authMemberStore.reactivate(any(), any()) }
        }

        @Test
        fun `재활성화한 뒤 로그인 횟수를 지우지 못해도 감사 기록을 남기고 성공한다`() {
            val credential = givenCredential(matches = true)
            val principal = MemberPrincipal(testMemberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER)
            every { authMemberStore.reactivate(credential, LoginSite.USER) } returns principal
            every { authRateLimiter.clearLogin("testuser") } throws RedisConnectionFailureException("down")

            assertThat(authService.reactivate(request, LoginSite.USER, CLIENT_IP)).isEqualTo(principal)
            verify(exactly = 1) {
                auditLogService.success(testMemberId, any(), AuditAction.MEMBER_REACTIVATE, any(), testMemberId.toString(), any())
            }
        }
    }

    @Nested
    @DisplayName("verifyEmail")
    inner class VerifyEmail {

        @Test
        fun `정상 인증`() {
            every { authTokenStore.takeEmailToken("valid-token") } returns testMemberId
            every { authMemberStore.verifyEmail(testMemberId) } just Runs

            assertThatNoException().isThrownBy { authService.verifyEmail("valid-token") }
            verify { authMemberStore.verifyEmail(testMemberId) }
        }

        @Test
        fun `유효하지 않은 토큰`() {
            every { authTokenStore.takeEmailToken("invalid-token") } returns null

            assertThatThrownBy { authService.verifyEmail("invalid-token") }
                .isInstanceOf(NoAuthenticationException::class.java)
            verify(exactly = 0) { authMemberStore.verifyEmail(any()) }
        }
    }

    @Nested
    @DisplayName("2차 본인 인증")
    inner class MemberVerification {

        @Test
        fun `verifyMember 정상`() {
            givenCredential(matches = true)

            assertThatNoException().isThrownBy {
                authService.verifyMember(testMemberId, VerifyMemberRequest("Password123!"))
            }
            verify { memberVerificationStore.mark(testMemberId) }
        }

        @Test
        fun `verifyMember 비밀번호 불일치`() {
            givenCredential(matches = false)

            assertThatThrownBy {
                authService.verifyMember(testMemberId, VerifyMemberRequest("Password123!"))
            }.isInstanceOf(NoAuthenticationException::class.java)
            verify(exactly = 0) { memberVerificationStore.mark(any()) }
        }
    }

    @Nested
    @DisplayName("비밀번호 초기화")
    inner class PasswordReset {

        private val request = PasswordResetRequest(loginId = "testuser")

        private fun requestPasswordReset() {
            every { passwordResetValidator.validate(request) } just Runs

            authService.requestPasswordReset(request, CLIENT_IP)
        }

        private fun verifyTokenSaved(times: Int) = verify(exactly = times) { authTokenStore.issueResetToken(ticket) }

        @Test
        fun `requestPasswordReset 정상`() {
            every { authMemberStore.findResettable(request) } returns ticket
            every { authRateLimiter.allowPasswordResetMail(testMemberId) } returns true

            requestPasswordReset()

            verifyTokenSaved(times = 1)
        }

        @Test
        fun `requestPasswordReset 회원 없음`() {
            every { authMemberStore.findResettable(request) } returns null

            requestPasswordReset()

            verifyTokenSaved(times = 0)
        }

        @Test
        fun `같은 회원에게 너무 자주 요청하면 오류 없이 토큰만 만들지 않는다`() {
            every { authMemberStore.findResettable(request) } returns ticket
            every { authRateLimiter.allowPasswordResetMail(testMemberId) } returns false

            requestPasswordReset()

            verifyTokenSaved(times = 0)
        }

        @Test
        fun `verifyPasswordResetToken 정상`() {
            every { authTokenStore.findResetTicket("valid-token") } returns ticket

            assertThatNoException().isThrownBy { authService.verifyPasswordResetToken("valid-token", CLIENT_IP) }
        }

        @Test
        fun `verifyPasswordResetToken 만료`() {
            every { authTokenStore.findResetTicket("expired-token") } returns null

            assertThatThrownBy { authService.verifyPasswordResetToken("expired-token", CLIENT_IP) }
                .isInstanceOf(BusinessException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BusinessException).result).isEqualTo(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
                    },
                )
        }

        @Test
        fun `confirmPasswordReset 정상`() {
            val request = PasswordResetConfirmRequest(token = "reset-token", newPassword = "NewPass123!")
            every { authTokenStore.findResetTicket("reset-token") } returns ticket
            every { authTokenStore.takeResetTicket("reset-token") } returns ticket
            every { passwordVerifier.encode("NewPass123!") } returns "newEncodedPassword"
            every { authMemberStore.resetPassword(ticket, "newEncodedPassword") } just Runs

            assertThatNoException().isThrownBy { authService.confirmPasswordReset(request, CLIENT_IP) }

            verifyOrder {
                passwordVerifier.encode("NewPass123!")
                authTokenStore.takeResetTicket("reset-token")
                authMemberStore.resetPassword(ticket, "newEncodedPassword")
                auditLogService.success(testMemberId, any(), AuditAction.PASSWORD_RESET_CONFIRM, any(), any(), any())
                loginSessionService.endAllAfterCommit(testMemberId, any())
            }
        }

        @Test
        fun `비밀번호를 계산하는 사이에 다른 요청이 토큰을 썼으면 저장하지 않는다`() {
            every { authTokenStore.findResetTicket("reset-token") } returns ticket
            every { authTokenStore.takeResetTicket("reset-token") } returns null
            every { passwordVerifier.encode("NewPass123!") } returns "newEncodedPassword"

            assertThatThrownBy { authService.confirmPasswordReset(PasswordResetConfirmRequest("reset-token", "NewPass123!"), CLIENT_IP) }
                .extracting("result").isEqualTo(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
            verify(exactly = 0) { authMemberStore.resetPassword(any(), any()) }
        }

        @Test
        fun `confirmPasswordReset 유효하지 않은 토큰`() {
            val request = PasswordResetConfirmRequest(token = "bad-token", newPassword = "NewPass123!")
            every { authTokenStore.findResetTicket("bad-token") } returns null

            assertThatThrownBy { authService.confirmPasswordReset(request, CLIENT_IP) }
                .isInstanceOf(BusinessException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BusinessException).result).isEqualTo(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
                    },
                )
            verify(exactly = 0) { passwordVerifier.encode(any()) }
        }
    }

    @Nested
    @DisplayName("changePassword")
    inner class ChangePassword {

        private val request = PasswordChangeRequest(currentPassword = "Password123!", newPassword = "NewPass123!")

        private fun assertRejected(request: PasswordChangeRequest, result: AuthResult) {
            assertThatThrownBy { authService.changePassword(testMemberId, request) }
                .extracting("result").isEqualTo(result)
            verify(exactly = 0) { authMemberStore.changePassword(any(), any()) }
        }

        @Test
        fun `changePassword 정상`() {
            val credential = givenCredential(matches = true)
            every { passwordVerifier.encode("NewPass123!") } returns "encodedNew"
            every { authMemberStore.changePassword(credential, "encodedNew") } just Runs

            authService.changePassword(testMemberId, request)

            verifyOrder {
                authMemberStore.changePassword(credential, "encodedNew")
                auditLogService.success(testMemberId, any(), AuditAction.PASSWORD_CHANGE, any(), any(), any())
                loginSessionService.endAllAfterCommit(testMemberId, any())
                authRateLimiter.clearPassword(testMemberId)
            }
        }

        @Test
        fun `횟수를 지우다 저장소 장애가 나도 비밀번호 변경은 성공으로 끝난다`() {
            val credential = givenCredential(matches = true)
            every { passwordVerifier.encode("NewPass123!") } returns "encodedNew"
            every { authMemberStore.changePassword(credential, "encodedNew") } just Runs
            every { authRateLimiter.clearPassword(testMemberId) } throws RedisConnectionFailureException("테스트 장애")

            assertThatNoException().isThrownBy { authService.changePassword(testMemberId, request) }
        }

        @Test
        fun `changePassword 현재 비밀번호 불일치`() {
            givenCredential(matches = false)

            assertRejected(request, AuthResult.CURRENT_PASSWORD_MISMATCH)
        }

        @Test
        fun `changePassword 동일 비밀번호`() {
            givenCredential(matches = true)

            assertRejected(request.copy(newPassword = request.currentPassword), AuthResult.NEW_PASSWORD_SAME_AS_CURRENT)
        }

        @Test
        fun `changePassword 회원 없음`() {
            every { authMemberStore.findCredential(testMemberId) } returns null

            assertRejected(request, AuthResult.MEMBER_NOT_FOUND)
        }
    }

    private companion object {

        const val CLIENT_IP = "203.0.113.10"
    }
}
