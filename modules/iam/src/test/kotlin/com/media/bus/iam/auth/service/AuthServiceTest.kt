package com.media.bus.iam.auth.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.NoAuthenticationException
import com.media.bus.common.exceptions.NoAuthorizationException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.auth.dto.*
import com.media.bus.iam.auth.guard.AuthRateLimiter
import com.media.bus.iam.auth.guard.PasswordResetValidator
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import io.mockk.*
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.junit5.MockKExtension
import org.assertj.core.api.Assertions.*
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.util.*
import java.util.function.Consumer

@ExtendWith(MockKExtension::class)
@DisplayName("AuthService 단위 테스트")
class AuthServiceTest {

    @MockK(relaxUnitFun = true) private lateinit var loginSessionService: com.media.bus.iam.auth.session.LoginSessionService

    @MockK private lateinit var memberRepository: MemberRepository

    @MockK private lateinit var authMemberStore: AuthMemberStore

    @MockK private lateinit var passwordVerifier: PasswordVerifier

    @MockK(relaxUnitFun = true) private lateinit var authRateLimiter: AuthRateLimiter

    @MockK private lateinit var redisTemplate: StringRedisTemplate

    @MockK private lateinit var passwordResetValidator: PasswordResetValidator

    @MockK(relaxUnitFun = true) private lateinit var auditLogService: com.media.bus.iam.audit.service.AuditLogService

    @MockK private lateinit var valueOps: ValueOperations<String, String>

    @InjectMockKs private lateinit var authService: AuthService

    private val testMemberId = UUID.randomUUID()
    private val testMemberIdStr = testMemberId.toString()

    private fun mockMember(status: MemberStatus = MemberStatus.ACTIVE, password: String = "encodedPassword"): MemberEntity {
        val member = mockk<MemberEntity>(relaxUnitFun = true)
        val entityId = mockk<EntityID<UUID>>()
        every { entityId.value } returns testMemberId
        every { member.id } returns entityId
        every { member.loginId } returns "testuser"
        every { member.email } returns "test@example.com"
        every { member.password } returns password
        every { member.status } returns status
        every { member.emailVerified } returns true

        return member
    }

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
                { authService.verifyMember(testMemberIdStr, VerifyMemberRequest("Password123!")) },
                { authService.changePassword(testMemberIdStr, PasswordChangeRequest("Password123!", "NewPass123!")) },
                { authService.register(mockk(), CLIENT_IP) },
                { authService.confirmPasswordReset(PasswordResetConfirmRequest("token", "NewPass123!"), CLIENT_IP) },
            ).forEach { assertThatThrownBy { it() }.isSameAs(limited) }

            verify { listOf(passwordVerifier, authMemberStore, auditLogService) wasNot Called }
        }

        @Test
        fun `성공했을 때만 횟수를 지운다`() {
            givenCredential(matches = false)
            runCatching { authService.login(LoginRequest("testuser", "Password123!"), LoginSite.USER, CLIENT_IP) }
            runCatching { authService.verifyMember(testMemberIdStr, VerifyMemberRequest("Password123!")) }
            verify(exactly = 0) { authRateLimiter.clearLogin(any()) }
            verify(exactly = 0) { authRateLimiter.clearPassword(any()) }

            givenCredential(matches = true)
            every { authMemberStore.createPrincipal(any(), any()) } returns mockk()
            every { redisTemplate.opsForValue() } returns mockk(relaxUnitFun = true)
            authService.login(LoginRequest("testuser", "Password123!"), LoginSite.USER, CLIENT_IP)
            authService.verifyMember(testMemberIdStr, VerifyMemberRequest("Password123!"))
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
    }

    @Nested
    @DisplayName("verifyEmail")
    inner class VerifyEmail {

        @Test
        fun `정상 인증`() {
            val member = mockMember()
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("email-verify:valid-token") } returns testMemberIdStr
            every { memberRepository.findById(testMemberId) } returns member
            every { redisTemplate.delete("email-verify:valid-token") } returns true

            assertThatNoException().isThrownBy { authService.verifyEmail("valid-token") }
            verify { member.verifyEmail() }
        }

        @Test
        fun `유효하지 않은 토큰`() {
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("email-verify:invalid-token") } returns null

            assertThatThrownBy { authService.verifyEmail("invalid-token") }
                .isInstanceOf(NoAuthenticationException::class.java)
        }
    }

    @Nested
    @DisplayName("2차 본인 인증")
    inner class MemberVerification {

        @Test
        fun `verifyMember 정상`() {
            givenCredential(matches = true)
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.set(any(), any(), any<java.time.Duration>()) } just Runs

            assertThatNoException().isThrownBy {
                authService.verifyMember(testMemberIdStr, VerifyMemberRequest("Password123!"))
            }
            verify { valueOps.set("member-verify:$testMemberIdStr", "verified", any<java.time.Duration>()) }
        }

        @Test
        fun `verifyMember 비밀번호 불일치`() {
            givenCredential(matches = false)

            assertThatThrownBy {
                authService.verifyMember(testMemberIdStr, VerifyMemberRequest("Password123!"))
            }.isInstanceOf(NoAuthenticationException::class.java)
        }

        @Test
        fun `checkVerified 성공`() {
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("member-verify:$testMemberIdStr") } returns "verified"

            assertThatNoException().isThrownBy { authService.checkVerified(testMemberIdStr) }
        }

        @Test
        fun `checkVerified 미인증`() {
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("member-verify:$testMemberIdStr") } returns null

            assertThatThrownBy { authService.checkVerified(testMemberIdStr) }
                .isInstanceOf(NoAuthenticationException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as NoAuthenticationException).result).isEqualTo(AuthResult.VERIFY_REQUIRED)
                    },
                )
        }

        @Test
        fun `clearVerification은 Redis 인증 키를 삭제한다`() {
            every { redisTemplate.delete("member-verify:$testMemberIdStr") } returns true

            authService.clearVerification(testMemberIdStr)

            verify { redisTemplate.delete("member-verify:$testMemberIdStr") }
        }
    }

    @Nested
    @DisplayName("비밀번호 초기화")
    inner class PasswordReset {

        private val request = PasswordResetRequest(loginId = "testuser")

        private fun requestPasswordReset() {
            every { passwordResetValidator.validate(request) } just Runs
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.set(any(), any(), any<java.time.Duration>()) } just Runs

            authService.requestPasswordReset(request, CLIENT_IP)
        }

        private fun verifyTokenSaved(times: Int) = verify(exactly = times) {
            valueOps.set(match { it.startsWith("password-reset:") }, eq(testMemberIdStr), any<java.time.Duration>())
        }

        @Test
        fun `requestPasswordReset 정상`() {
            every { authMemberStore.findResettableMemberId(request) } returns testMemberId
            every { authRateLimiter.allowPasswordResetMail(testMemberId) } returns true

            requestPasswordReset()

            verifyTokenSaved(times = 1)
        }

        @Test
        fun `requestPasswordReset 회원 없음`() {
            every { authMemberStore.findResettableMemberId(request) } returns null

            requestPasswordReset()

            verifyTokenSaved(times = 0)
        }

        @Test
        fun `같은 회원에게 너무 자주 요청하면 오류 없이 토큰만 만들지 않는다`() {
            every { authMemberStore.findResettableMemberId(request) } returns testMemberId
            every { authRateLimiter.allowPasswordResetMail(testMemberId) } returns false

            requestPasswordReset()

            verifyTokenSaved(times = 0)
        }

        @Test
        fun `verifyPasswordResetToken 정상`() {
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("password-reset:valid-token") } returns testMemberIdStr

            assertThatNoException().isThrownBy { authService.verifyPasswordResetToken("valid-token", CLIENT_IP) }
        }

        @Test
        fun `verifyPasswordResetToken 만료`() {
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("password-reset:expired-token") } returns null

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
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("password-reset:reset-token") } returns testMemberIdStr
            every { passwordVerifier.encode("NewPass123!") } returns "newEncodedPassword"
            every { authMemberStore.resetPassword(testMemberId, "newEncodedPassword") } just Runs
            every { redisTemplate.delete("password-reset:reset-token") } returns true

            assertThatNoException().isThrownBy { authService.confirmPasswordReset(request, CLIENT_IP) }

            verifyOrder {
                authMemberStore.resetPassword(testMemberId, "newEncodedPassword")
                redisTemplate.delete("password-reset:reset-token")
                loginSessionService.endAll(testMemberId)
            }
        }

        @Test
        fun `confirmPasswordReset 유효하지 않은 토큰`() {
            val request = PasswordResetConfirmRequest(token = "bad-token", newPassword = "NewPass123!")
            every { redisTemplate.opsForValue() } returns valueOps
            every { valueOps.get("password-reset:bad-token") } returns null

            assertThatThrownBy { authService.confirmPasswordReset(request, CLIENT_IP) }
                .isInstanceOf(BusinessException::class.java)
                .satisfies(
                    Consumer { ex ->
                        assertThat((ex as BusinessException).result).isEqualTo(AuthResult.PASSWORD_RESET_TOKEN_INVALID)
                    },
                )
        }
    }

    @Nested
    @DisplayName("changePassword")
    inner class ChangePassword {

        private val request = PasswordChangeRequest(currentPassword = "Password123!", newPassword = "NewPass123!")

        private fun assertRejected(request: PasswordChangeRequest, result: AuthResult) {
            assertThatThrownBy { authService.changePassword(testMemberIdStr, request) }
                .extracting("result").isEqualTo(result)
            verify(exactly = 0) { authMemberStore.changePassword(any(), any()) }
        }

        @Test
        fun `changePassword 정상`() {
            val credential = givenCredential(matches = true)
            every { passwordVerifier.encode("NewPass123!") } returns "encodedNew"
            every { authMemberStore.changePassword(credential, "encodedNew") } just Runs

            authService.changePassword(testMemberIdStr, request)

            verifyOrder {
                authMemberStore.changePassword(credential, "encodedNew")
                loginSessionService.endAll(testMemberId)
            }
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
