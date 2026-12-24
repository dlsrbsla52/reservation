package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.support.whileFull
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.types.Expiration
import java.net.http.HttpResponse
import java.time.Duration
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/** 비밀번호 재설정 토큰을 언제까지 쓸 수 있는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("비밀번호 재설정 토큰")
class PasswordResetTokenSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    private lateinit var redis: MemoryRedis

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        redis = MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @Test
    fun `비밀번호 계산이 밀려 429가 나도 토큰이 남아 다시 확정할 수 있다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)

        assertUnchangedBy(member) {
            val response = bulkheadRegistry.bulkhead(PASSWORD_BULKHEAD).whileFull { confirm(token) }
            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(429)
        }

        api.assertSuccess(confirm(token))
        api.assertSuccess(api.requestLogIn(member.loginId, RESET_PASSWORD, LoginSite.USER))
    }

    @Test
    fun `재설정에 성공한 토큰을 다시 쓰면 A0008이고 비밀번호가 그대로다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)
        api.assertSuccess(confirm(token))

        assertUnchangedBy(member) { assertInvalid(confirm(token, OTHER_PASSWORD)) }
    }

    @Test
    fun `토큰 두 개 중 하나로 재설정하면 나머지는 A0008이다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val first = issueToken(member)
        val second = issueToken(member)
        api.assertSuccess(confirm(first))

        assertUnchangedBy(member) { assertInvalid(confirm(second, OTHER_PASSWORD)) }

        api.assertSuccess(api.requestLogIn(member.loginId, RESET_PASSWORD, LoginSite.USER))
    }

    @Test
    fun `토큰을 받은 뒤 본인이 비밀번호를 바꾸면 A0008이다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)
        val session = api.loggedIn(member, MemberType.MEMBER, LoginSite.USER)
        api.assertSuccess(api.changePassword(session.headers, member.password, CHANGED_PASSWORD))

        assertUnchangedBy(member) { assertInvalid(confirm(token)) }

        api.assertSuccess(api.requestLogIn(member.loginId, CHANGED_PASSWORD, LoginSite.USER))
    }

    @Test
    fun `토큰을 받은 뒤 관리자가 비밀번호를 초기화하면 A0008이다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)
        val body = """{"password":"$TEMPORARY_PASSWORD"}"""
        api.assertSuccess(api.send("POST", "/admin/members/${member.id}/temporary-password", api.admin().headers, body))

        assertUnchangedBy(member) { assertInvalid(confirm(token)) }

        api.assertSuccess(api.requestLogIn(member.loginId, TEMPORARY_PASSWORD, LoginSite.USER))
    }

    @ParameterizedTest
    @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
    fun `토큰을 받은 뒤 활성 상태가 아니게 된 회원의 확정은 A0008이다`(status: MemberStatus) {
        val member = api.saveMember(MemberType.MEMBER)
        val token = issueToken(member)
        api.inTransaction { MemberEntity[member.id].status = status }

        assertUnchangedBy(member) { assertInvalid(confirm(token)) }
    }

    @Test
    fun `회원 ID만 담긴 옛 형식의 토큰은 A0008이다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val token = redis.saveResetToken(member.id.toString())

        assertUnchangedBy(member) { assertInvalid(confirm(token)) }
    }

    @Test
    fun `해석할 수 없는 값의 토큰은 A0008이다`() {
        val member = api.saveMember(MemberType.MEMBER)
        val id = member.id
        val unreadable = listOf("", " ", "해석할 수 없는 값", "{", "{}", ":", "$id:", ":$id", "$id:잘못된 값", "잘못된 값:$id", "$id|")

        assertUnchangedBy(member) {
            unreadable.forEach { assertInvalid(confirm(redis.saveResetToken(it))) }
        }
    }

    private fun issueToken(member: SavedMember): String = redis.resetTokensBy {
        api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
    }.single()

    private fun confirm(token: String, newPassword: String = RESET_PASSWORD): HttpResponse<String> = api.send(
        "POST",
        "/auth/password-reset/confirm",
        emptyMap(),
        """{"token":"$token","newPassword":"$newPassword"}""",
    )

    private fun assertInvalid(response: HttpResponse<String>) = api.assertRejected(response, 400, "A0008")

    private fun assertUnchangedBy(member: SavedMember, request: () -> Unit) {
        val before = stateOf(member.id)

        request()

        assertThat(stateOf(member.id)).isEqualTo(before)
    }

    private fun stateOf(memberId: UUID): AccountState = api.inTransaction {
        MemberEntity[memberId].let { AccountState(it.password, it.passwordRevision, it.passwordChangeRequired, it.status) }
    }

    /** 거절된 확정이 바꾸면 안 되는 계정 상태 */
    private data class AccountState(
        val password: String,
        val passwordRevision: UUID?,
        val passwordChangeRequired: Boolean,
        val status: MemberStatus,
    )

    private companion object {

        const val PASSWORD_BULKHEAD = "passwordHash"
        const val RESET_PASSWORD = "ResetPass123!"
        const val OTHER_PASSWORD = "OtherPass123!"
    }
}

/** 목 Redis가 문자열 값을 실제로 저장하고 지우게 하는 메모리 맵 */
internal class MemoryRedis(
    redisTemplate: StringRedisTemplate,
) {

    private val values = ConcurrentHashMap<String, String>()

    init {
        val operations = mockk<ValueOperations<String, String>>()
        every { operations.set(any(), any()) } answers { store(firstArg(), secondArg()) }
        every { operations.set(any(), any(), any<Duration>()) } answers { store(firstArg(), secondArg()) }
        every { operations.set(any(), any(), any<Expiration>()) } answers { store(firstArg(), secondArg()) }
        every { operations.get(any()) } answers { values[firstArg<String>()] }
        every { operations.getAndDelete(any()) } answers { values.remove(firstArg<String>()) }
        every { redisTemplate.opsForValue() } returns operations
        every { redisTemplate.delete(any<String>()) } answers { values.remove(firstArg<String>()) != null }
    }

    /** 재설정 토큰을 정한 값으로 직접 저장하고 그 토큰을 돌려준다 */
    fun saveResetToken(value: String): String {
        val token = UUID.randomUUID().toString()
        store(RESET_PREFIX + token, value)

        return token
    }

    /** 요청이 새로 저장한 재설정 토큰을 돌려준다 */
    fun resetTokensBy(request: () -> Unit): Set<String> {
        val before = resetTokens()

        request()

        return resetTokens() - before
    }

    private fun resetTokens(): Set<String> =
        values.keys.filter { it.startsWith(RESET_PREFIX) }.map { it.removePrefix(RESET_PREFIX) }.toSet()

    private fun store(key: String, value: String) {
        values[key] = value
    }

    private companion object {

        const val RESET_PREFIX = "password-reset:"
    }
}
