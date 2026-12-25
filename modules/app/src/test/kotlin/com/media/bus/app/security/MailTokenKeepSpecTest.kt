package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.support.whileFull
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.net.http.HttpResponse
import java.time.Duration
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

/** 메일로 보낸 토큰이 저장에 실패하면 남고 성공하면 다시 쓸 수 없는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("메일 토큰을 지우는 시점")
class MailTokenKeepSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    @Autowired
    private lateinit var dataSource: DataSource

    private lateinit var tokens: TokenMemory

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        tokens = TokenMemory(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @Nested
    @DisplayName("이메일 인증")
    inner class EmailVerification {

        @Test
        fun `DB 자리가 꽉 차 429면 토큰이 남아 자리가 난 뒤 인증된다`() {
            val (memberId, token) = register()

            val response = whileDatabaseFull { verifyEmail(token) }

            assertTooManyRequests(response)
            assertThat(emailVerifiedOf(memberId)).isFalse()
            api.assertSuccess(verifyEmail(token))
            assertThat(emailVerifiedOf(memberId)).isTrue()
        }

        @Test
        fun `DB 오류로 저장하지 못하면 토큰이 남아 다음 시도에 인증된다`() {
            val (memberId, token) = register()

            val response = whileRowLocked(memberId) { verifyEmail(token) }

            assertServerError(response)
            assertThat(emailVerifiedOf(memberId)).isFalse()
            api.assertSuccess(verifyEmail(token))
            assertThat(emailVerifiedOf(memberId)).isTrue()
        }

        @Test
        fun `인증에 성공한 토큰은 다시 쓸 수 없다`() {
            val (_, token) = register()
            api.assertSuccess(verifyEmail(token))

            api.assertRejected(verifyEmail(token), 401, CommonResult.EMAIL_TOKEN_INVALID_FAIL.code)
        }

        @Test
        fun `저장한 뒤 토큰 지우기만 실패해도 성공이고 인증된 상태로 남는다`() {
            val (memberId, token) = register()

            val response = tokens.whileDeleteFails { verifyEmail(token) }

            api.assertSuccess(response)
            assertThat(emailVerifiedOf(memberId)).isTrue()
        }

        private fun verifyEmail(token: String): HttpResponse<String> = api.send("GET", "/auth/verify-email?token=$token", emptyMap())

        /** 회원가입 API로 가입하고 회원 ID와 이메일 인증 토큰을 돌려준다 */
        private fun register(): Pair<UUID, String> {
            val loginId = api.newLoginId()
            val body = """{"memberName":"홍길동","loginId":"$loginId","password":"$PASSWORD","email":"${api.emailOf(loginId)}",""" +
                """"phoneNumber":"$PHONE_NUMBER","memberType":"MEMBER"}"""
            val token = tokens.issuedBy(EMAIL_PREFIX) { api.assertSuccess(api.send("POST", "/auth/register", emptyMap(), body)) }
            val memberId = api.inTransaction { MemberEntity.find { MemberTable.loginId eq loginId }.single().id.value }

            return memberId to token
        }

        private fun emailVerifiedOf(memberId: UUID): Boolean = api.inTransaction { MemberEntity[memberId].emailVerified }
    }

    @Nested
    @DisplayName("비밀번호 재설정 확정")
    inner class PasswordReset {

        @Test
        fun `DB 자리가 꽉 차 429면 토큰이 남아 자리가 난 뒤 확정된다`() {
            val member = api.saveMember(MemberType.MEMBER)
            val token = issueToken(member)

            assertPasswordUnchangedBy(member) {
                assertTooManyRequests(whileDatabaseFull { confirm(token) })
            }

            assertConfirmed(confirm(token), member)
        }

        @Test
        fun `DB 오류로 저장하지 못하면 토큰이 남아 다음 시도에 확정된다`() {
            val member = api.saveMember(MemberType.MEMBER)
            val token = issueToken(member)

            assertPasswordUnchangedBy(member) {
                assertServerError(whileRowLocked(member.id) { confirm(token) })
            }

            assertConfirmed(confirm(token), member)
        }

        @Test
        fun `확정에 성공한 토큰을 다시 쓰면 A0008이고 비밀번호가 그대로다`() {
            val member = api.saveMember(MemberType.MEMBER)
            val token = issueToken(member)
            assertConfirmed(confirm(token), member)

            assertPasswordUnchangedBy(member) {
                api.assertRejected(confirm(token, OTHER_PASSWORD), 400, "A0008")
            }
        }

        @Test
        fun `저장한 뒤 토큰 지우기만 실패해도 성공이고 남은 토큰은 A0008이다`() {
            val member = api.saveMember(MemberType.MEMBER)
            val token = issueToken(member)

            assertConfirmed(tokens.whileDeleteFails { confirm(token) }, member)

            assertPasswordUnchangedBy(member) {
                api.assertRejected(confirm(token, OTHER_PASSWORD), 400, "A0008")
            }
        }

        private fun issueToken(member: SavedMember): String = tokens.issuedBy(RESET_PREFIX) {
            api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
        }

        private fun confirm(token: String, newPassword: String = RESET_PASSWORD): HttpResponse<String> = api.send(
            "POST",
            "/auth/password-reset/confirm",
            emptyMap(),
            """{"token":"$token","newPassword":"$newPassword"}""",
        )

        private fun assertConfirmed(response: HttpResponse<String>, member: SavedMember) {
            api.assertSuccess(response)
            api.assertSuccess(api.requestLogIn(member.loginId, RESET_PASSWORD, LoginSite.USER))
        }

        private fun assertPasswordUnchangedBy(member: SavedMember, request: () -> Unit) {
            val before = passwordOf(member)

            request()

            assertThat(passwordOf(member)).isEqualTo(before)
        }

        private fun passwordOf(member: SavedMember): String = api.inTransaction { MemberEntity[member.id].password }
    }

    private fun <T> whileDatabaseFull(block: () -> T): T = bulkheadRegistry.bulkhead(DATABASE_BULKHEAD).whileFull(block)

    /** 회원 행을 다른 연결로 잠가, 그 회원을 저장하는 요청이 잠금 대기 시간을 넘겨 DB 오류로 끝나게 한다 */
    private fun <T> whileRowLocked(memberId: UUID, block: () -> T): T = dataSource.connection.use { holder ->
        holder.autoCommit = false

        try {
            holder.createStatement().use { it.execute("SELECT id FROM auth.member WHERE id = '$memberId' FOR UPDATE") }
            block()
        } finally {
            holder.rollback()
        }
    }

    private fun assertTooManyRequests(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(429)
    }

    private fun assertServerError(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(500, 599)
    }

    private companion object {

        const val DATABASE_BULKHEAD = "orderDatabase"
        const val EMAIL_PREFIX = "email-verify:"
        const val RESET_PREFIX = "password-reset:"
        const val RESET_PASSWORD = "ResetPass123!"
        const val OTHER_PASSWORD = "OtherPass123!"
    }
}

/** 목 Redis가 값을 실제로 저장하게 하고, 지우기만 실패하게 만들 수 있는 메모리 맵 */
private class TokenMemory(
    redisTemplate: StringRedisTemplate,
) {

    private val values = ConcurrentHashMap<String, String>()

    @Volatile
    private var deleteFails = false

    init {
        val operations = mockk<ValueOperations<String, String>>()
        every { operations.set(any(), any(), any<Duration>()) } answers { values[firstArg()] = secondArg() }
        every { operations.get(any()) } answers { values[firstArg<String>()] }
        every { operations.getAndDelete(any()) } answers { remove(firstArg()) }
        every { redisTemplate.opsForValue() } returns operations
        every { redisTemplate.delete(any<String>()) } answers { remove(firstArg()) != null }
    }

    /** 요청이 [prefix]로 새로 저장한 토큰 하나를 돌려준다 */
    fun issuedBy(prefix: String, request: () -> Unit): String {
        val before = values.keys.toSet()

        request()

        return (values.keys - before).single { it.startsWith(prefix) }.removePrefix(prefix)
    }

    fun <T> whileDeleteFails(block: () -> T): T {
        deleteFails = true

        try {
            return block()
        } finally {
            deleteFails = false
        }
    }

    private fun remove(key: String): String? {
        if (deleteFails) throw RedisConnectionFailureException("Unable to connect to Redis")

        return values.remove(key)
    }
}
