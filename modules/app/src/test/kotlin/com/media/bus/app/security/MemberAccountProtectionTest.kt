package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.RedisAuditMockTestConfig
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.JwtProvider
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.TokenAudience
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.*

/** 탈퇴·정지 회원 차단, 회원 정보 수정, 비밀번호 재설정을 실제 DB와 요청으로 확인한다 */
@BusAppContextTest
@Import(RedisAuditMockTestConfig::class)
@DisplayName("회원 계정 보호")
class MemberAccountProtectionTest {

    @Autowired
    private lateinit var jwtProvider: JwtProvider

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private val valueOps = mockk<ValueOperations<String, String>>(relaxed = true)
    private val hashOps = mockk<HashOperations<String, String, String>>(relaxed = true)

    private lateinit var memberId: UUID
    private lateinit var loginId: String
    private lateinit var email: String

    @BeforeEach
    fun setUp() {
        clearMocks(redisTemplate)
        every { redisTemplate.opsForValue() } returns valueOps
        every { redisTemplate.opsForHash<String, String>() } returns hashOps

        loginId = "user_${UUID.randomUUID().toString().take(8)}"
        email = "$loginId@example.com"
        memberId = inTransaction {
            TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(MemberTable)
            MemberEntity.create(loginId, "encoded", email, OLD_PHONE, null, "홍길동").id.value
        }
        every { valueOps.get("member-verify:$memberId") } returns "verified"
    }

    private fun <T : Any> inTransaction(block: () -> T): T =
        TransactionTemplate(transactionManager).execute { block() }

    private fun savedPhone(): String = inTransaction { MemberEntity[memberId].phoneNumber }

    private fun savedEmail(): String = inTransaction { MemberEntity[memberId].email }

    private fun savedStatus(): MemberStatus = inTransaction { MemberEntity[memberId].status }

    private fun send(method: String, path: String, body: String? = null, vararg headers: Pair<String, String>): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun bearer(): Pair<String, String> {
        val principal = MemberPrincipal(memberId, loginId, email, MemberType.MEMBER, true, emptySet())
        return "Authorization" to "Bearer ${jwtProvider.generateAccessToken(principal, emptySet(), TokenAudience.USER)}"
    }

    private fun modify(body: String): HttpResponse<String> = send("POST", "/api/v1/member/modify", body, bearer())

    @Nested
    @DisplayName("회원 정보 수정")
    inner class Modify {

        @Test
        fun `전화번호를 바꾸면 DB에 저장된다`() {
            val response = modify("""{"phoneNumber":"$NEW_PHONE"}""")

            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(savedPhone()).isEqualTo(NEW_PHONE)
            assertThat(savedEmail()).isEqualTo(email)
        }

        @Test
        fun `지금과 같은 이메일을 함께 보내면 전화번호만 바뀐다`() {
            val response = modify("""{"phoneNumber":"$NEW_PHONE","email":"$email"}""")

            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(savedPhone()).isEqualTo(NEW_PHONE)
            assertThat(savedEmail()).isEqualTo(email)
        }

        @Test
        fun `다른 이메일을 보내면 400이고 아무것도 바뀌지 않는다`() {
            val response = modify("""{"phoneNumber":"$NEW_PHONE","email":"attacker@example.com"}""")

            assertThat(response.statusCode()).isEqualTo(400)
            assertThat(response.body()).contains("\"code\":\"A0030\"")
            assertThat(savedPhone()).isEqualTo(OLD_PHONE)
            assertThat(savedEmail()).isEqualTo(email)
        }

        @ParameterizedTest
        @ValueSource(strings = ["", "010-1234-5678", "0212345678", "010123456789"])
        fun `전화번호 형식이 틀리면 400이고 아무것도 바뀌지 않는다`(phoneNumber: String) {
            val response = modify("""{"phoneNumber":"$phoneNumber","email":"$email"}""")

            assertThat(response.statusCode()).isEqualTo(400)
            assertThat(savedPhone()).isEqualTo(OLD_PHONE)
        }
    }

    @Nested
    @DisplayName("비밀번호 재설정 요청")
    inner class PasswordReset {

        private fun verifyTokenSaved() = verify(exactly = 1) {
            valueOps.set(match { it.startsWith("password-reset:") }, memberId.toString(), any<Duration>())
        }

        @Test
        fun `아이디로 요청하면 회원을 찾아 토큰을 저장한다`() {
            val response = send("POST", "/api/v1/auth/password-reset/request", """{"loginId":"$loginId"}""")

            assertThat(response.statusCode()).isEqualTo(200)
            verifyTokenSaved()
        }

        @Test
        fun `이메일로 요청하면 회원을 찾아 토큰을 저장한다`() {
            val response = send("POST", "/api/v1/auth/password-reset/request", """{"email":"$email"}""")

            assertThat(response.statusCode()).isEqualTo(200)
            verifyTokenSaved()
        }
    }

    @Nested
    @DisplayName("활성 상태가 아닌 회원 차단")
    inner class InactiveMember {

        private fun issueRefreshToken(): String {
            val session = slot<String>()
            every { hashOps.get("refresh:$memberId", SESSION_ID) } answers { if (session.isCaptured) session.captured else null }
            every { hashOps.put("refresh:$memberId", SESSION_ID, capture(session)) } just Runs
            return jwtProvider.generateRefreshToken(memberId.toString(), SESSION_ID, null, null, TokenAudience.USER)
        }

        private fun refresh(token: String): HttpResponse<String> =
            send("POST", "/api/v1/auth/token/refresh", null, "Cookie" to "refresh_token=$token")

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `활성 상태가 아니면 토큰 갱신이 401이고 세션을 모두 지운다`(status: MemberStatus) {
            val token = issueRefreshToken()
            inTransaction { MemberEntity[memberId].status = status }

            val response = refresh(token)

            assertThat(response.statusCode()).isEqualTo(401)
            assertThat(response.headers().firstValue("Set-Cookie")).isEmpty
            verify { redisTemplate.delete("refresh:$memberId") }
            verify(exactly = 1) { hashOps.put(any(), any(), any()) }
        }

        @Test
        fun `탈퇴하면 세션을 모두 지운다`() {
            val response = send("DELETE", "/api/v1/member/withdraw", null, bearer())

            assertThat(response.statusCode()).isEqualTo(200)
            assertThat(savedStatus()).isEqualTo(MemberStatus.WITHDRAWN)
            verify { redisTemplate.delete("refresh:$memberId") }
        }
    }

    private companion object {
        const val OLD_PHONE = "01012345678"
        const val NEW_PHONE = "01099998888"
        const val SESSION_ID = "session-1"
    }
}
