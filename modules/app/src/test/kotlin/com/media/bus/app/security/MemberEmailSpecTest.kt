package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.MEMBER_NAME
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.net.http.HttpResponse
import java.util.*

/** 이메일의 대소문자와 앞뒤 공백을 어떻게 다루는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("회원 이메일의 대소문자와 공백")
class MemberEmailSpecTest {

    /** 회원을 만드는 세 경로 */
    enum class JoinPath { REGISTER, ADMIN_ACCOUNT, PARTNER_ACCOUNT }

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    private lateinit var redis: MemoryRedis

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        redis = MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @Nested
    @DisplayName("가입")
    inner class Join {

        @ParameterizedTest
        @EnumSource(JoinPath::class)
        fun `대문자가 섞인 이메일을 소문자로 저장한다`(path: JoinPath) {
            val loginId = api.newLoginId()

            api.assertSuccess(join(path, loginId, "Mixed.$loginId@Example.COM"))

            assertThat(savedEmails(loginId)).containsExactly("mixed.$loginId@example.com")
        }

        @ParameterizedTest
        @EnumSource(JoinPath::class)
        fun `앞뒤 공백이 붙은 이메일은 공백이 붙은 채로 저장되지 않는다`(path: JoinPath) {
            val loginId = api.newLoginId()

            val response = join(path, loginId, "  Mixed.$loginId@Example.COM ")

            assertThat(response.statusCode()).describedAs(response.body()).isIn(200, 201, 400)
            assertThat(savedEmails(loginId)).isSubsetOf("mixed.$loginId@example.com")
        }

        @ParameterizedTest
        @EnumSource(JoinPath::class)
        fun `대소문자만 다른 이메일이 있으면 중복이고 회원을 만들지 않는다`(path: JoinPath) {
            val tag = api.newLoginId()
            val lower = "dup.$tag@example.com"
            val mixed = "Dup.$tag.Old@Example.com"
            saveMember(lower)
            saveMember(mixed)

            listOf(lower.uppercase(), mixed.lowercase()).forEach { email ->
                val loginId = api.newLoginId()

                api.assertRejected(join(path, loginId, email), 409, "00251")

                assertThat(api.existsLoginId(loginId)).isFalse()
            }
        }

        private fun join(
            path: JoinPath,
            loginId: String,
            email: String,
        ): HttpResponse<String> = when (path) {
            JoinPath.REGISTER -> api.send("POST", "/auth/register", emptyMap(), typedBody(loginId, email, MemberType.MEMBER))

            JoinPath.ADMIN_ACCOUNT ->
                api.send("POST", "/admin/members", api.admin().headers, typedBody(loginId, email, MemberType.ADMIN_USER))

            JoinPath.PARTNER_ACCOUNT ->
                api.send("POST", api.accountsPath(api.saveAgency()), api.admin().headers, api.accountBody(loginId, email))
        }

        private fun typedBody(
            loginId: String,
            email: String,
            type: MemberType,
        ): String =
            """{"loginId":"$loginId","password":"$PASSWORD","email":"$email","phoneNumber":"$PHONE_NUMBER",
            "memberType":"$type","memberName":"$MEMBER_NAME"}"""

        private fun savedEmails(loginId: String): List<String> =
            api.inTransaction { MemberEntity.find { MemberTable.loginId eq loginId }.map { it.email } }
    }

    @Nested
    @DisplayName("재설정 요청과 아이디 찾기")
    inner class Lookup {

        @Test
        fun `저장된 이메일과 대소문자나 앞뒤 공백이 달라도 재설정 토큰을 만든다`() {
            membersWithEmail().forEach { member ->
                variantsOf(member.email).forEachIndexed { index, email ->
                    val password = "ResetPass$index!"

                    val token = resetTokensFor(email).single()

                    api.assertSuccess(confirm(token, password))
                    api.assertSuccess(api.requestLogIn(member.loginId, password, LoginSite.USER))
                }
            }
        }

        @Test
        fun `저장된 이메일과 대소문자나 앞뒤 공백이 달라도 아이디를 찾는다`() {
            membersWithEmail().forEach { member ->
                variantsOf(member.email).forEach { assertFound(findLoginId(it), member) }
            }
        }

        @Test
        fun `전화번호가 공백이어도 이메일이 맞으면 아이디를 찾는다`() {
            val member = saveMember("blank.${api.newLoginId()}@example.com")

            assertFound(findLoginId(member.email, phoneNumber = " "), member)
        }

        /** 소문자로 저장된 회원과 대문자가 섞인 옛 회원 */
        private fun membersWithEmail(): List<SavedMember> {
            val tag = api.newLoginId()

            return listOf(saveMember("new.$tag@example.com"), saveMember("Old.$tag@Example.com"))
        }

        private fun variantsOf(email: String): List<String> =
            listOf(email, email.lowercase(), email.uppercase(), "  $email ", " ${email.uppercase()} ")
    }

    @Nested
    @DisplayName("대소문자만 다른 이메일의 회원이 둘일 때")
    inner class SameEmailInDifferentCase {

        private lateinit var lower: SavedMember
        private lateinit var mixed: SavedMember

        @BeforeEach
        fun saveBoth() {
            val tag = api.newLoginId()
            lower = saveMember("same.$tag@example.com")
            mixed = saveMember("Same.$tag@Example.com")
        }

        @Test
        fun `재설정 요청은 글자가 정확히 같은 회원의 토큰을 만든다`() {
            listOf(lower, mixed).forEach { member ->
                val token = resetTokensFor(member.email).single()

                api.assertSuccess(confirm(token, "ResetPass1!"))
                api.assertSuccess(api.requestLogIn(member.loginId, "ResetPass1!", LoginSite.USER))
            }
        }

        @Test
        fun `아이디 찾기는 글자가 정확히 같은 회원을 찾는다`() {
            listOf(lower, mixed).forEach { assertFound(findLoginId(it.email), it) }
        }

        @Test
        fun `정확히 같은 회원이 없으면 재설정 요청은 성공으로 응답하고 토큰을 만들지 않는다`() {
            assertThat(resetTokensFor(lower.email.uppercase())).isEmpty()
        }

        @Test
        fun `정확히 같은 회원이 없으면 아이디 찾기는 회원 없음이다`() {
            api.assertRejected(findLoginId(lower.email.uppercase()), 404, "00256")
        }

        @Test
        fun `두 회원 모두 아이디로 로그인할 수 있다`() {
            listOf(lower, mixed).forEach { api.assertSuccess(api.requestLogIn(it.loginId, it.password, LoginSite.USER)) }
        }
    }

    @Nested
    @DisplayName("회원 정보 수정")
    inner class Modify {

        @Test
        fun `지금 이메일과 대소문자나 공백만 다르면 통과하고 저장된 이메일은 그대로다`() {
            val tag = api.newLoginId()

            listOf("new.$tag@example.com", "Old.$tag@Example.com").forEach { saved ->
                val member = saveMember(saved)
                val headers = verifiedSession(member)

                listOf(saved, saved.lowercase(), saved.uppercase(), "  $saved ").forEachIndexed { index, email ->
                    val phoneNumber = "0109999000$index"

                    api.assertSuccess(modify(headers, phoneNumber, email))

                    assertThat(contactOf(member.id)).isEqualTo(phoneNumber to saved)
                }
            }
        }

        @Test
        fun `실제로 다른 이메일이면 A0030이고 아무것도 바뀌지 않는다`() {
            val member = saveMember("keep.${api.newLoginId()}@example.com")

            val response = modify(verifiedSession(member), "01099990000", "other.${member.email}")

            api.assertRejected(response, 400, "A0030")
            assertThat(contactOf(member.id)).isEqualTo(PHONE_NUMBER to member.email)
        }

        private fun verifiedSession(member: SavedMember): Map<String, String> {
            val headers = api.loggedIn(member, MemberType.MEMBER, LoginSite.USER).headers
            api.assertSuccess(api.send("POST", "/auth/verify", headers, """{"password":"${member.password}"}"""))

            return headers
        }

        private fun modify(
            headers: Map<String, String>,
            phoneNumber: String,
            email: String,
        ): HttpResponse<String> =
            api.send("POST", "/member/modify", headers, """{"phoneNumber":"$phoneNumber","email":"$email"}""")

        private fun contactOf(memberId: UUID): Pair<String, String> =
            api.inTransaction { MemberEntity[memberId].let { it.phoneNumber to it.email } }
    }

    /** 이메일을 정규화하지 않고 DB에 그대로 넣은 활성 회원을 만든다 */
    private fun saveMember(savedEmail: String): SavedMember {
        val member = api.saveMember(MemberType.MEMBER)
        api.inTransaction { MemberTable.update({ MemberTable.id eq member.id }) { it[MemberTable.email] = savedEmail } }

        return member.copy(email = savedEmail)
    }

    /** 이메일로 재설정을 요청하고, 성공 응답과 함께 새로 생긴 토큰을 돌려준다 */
    private fun resetTokensFor(email: String): Set<String> = redis.resetTokensBy {
        api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"email":"$email"}"""))
    }

    private fun confirm(token: String, newPassword: String): HttpResponse<String> = api.send(
        "POST",
        "/auth/password-reset/confirm",
        emptyMap(),
        """{"token":"$token","newPassword":"$newPassword"}""",
    )

    private fun findLoginId(email: String, phoneNumber: String? = null): HttpResponse<String> {
        val phone = phoneNumber?.let { ""","phoneNumber":"$it"""" }.orEmpty()

        return api.send("POST", "/member/find/me", emptyMap(), """{"memberName":"$MEMBER_NAME","email":"$email"$phone}""")
    }

    private fun assertFound(response: HttpResponse<String>, member: SavedMember) {
        api.assertSuccess(response)
        assertThat(api.data(response).path("loginId").asString()).isEqualTo(member.loginId)
    }
}
