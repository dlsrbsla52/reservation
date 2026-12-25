package com.media.bus.app.security

import com.media.bus.app.support.AuditRow
import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Configurator
import org.apache.logging.log4j.core.layout.PatternLayout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 최고 관리자가 회원의 비밀번호를 임시 비밀번호로 초기화하는 API를 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("관리자의 회원 비밀번호 초기화")
class AdminMemberPasswordResetSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Nested
    @DisplayName("권한")
    inner class Authorization {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["ADMIN_DEVELOPER", "ADMIN_USER"])
        fun `최고 관리자가 아닌 관리자는 모든 권한이 있어도 403이고 대상은 그대로다`(type: MemberType) =
            assertForbidden(api.admin(type))

        @Test
        fun `관리 권한이 없는 최고 관리자는 403이고 대상은 그대로다`() {
            val withoutManage = setOf(Permission.READ, Permission.WRITE, Permission.DELETE)
            val master = api.saveMember(MemberType.ADMIN_MASTER)

            assertForbidden(api.loggedIn(master, MemberType.ADMIN_MASTER, LoginSite.ADMIN, withoutManage))
        }

        @ParameterizedTest
        @CsvSource("PARTNER, ADMIN", "MEMBER, USER")
        fun `파트너와 일반 회원은 403이고 대상은 그대로다`(type: MemberType, site: LoginSite) =
            assertForbidden(api.loggedIn(api.saveMember(type), type, site))

        private fun assertForbidden(requester: LoggedIn) {
            val target = api.saveMember(MemberType.MEMBER)
            val session = logIn(target, LoginSite.USER)

            assertUnchangedBy(target) { api.assertRejected(reset(target.id, requester), 403, "00230") }

            api.assertLoggedIn(session)
            api.assertSuccess(api.requestLogIn(target.loginId, target.password, LoginSite.USER))
        }
    }

    @Nested
    @DisplayName("초기화한 뒤의 로그인")
    inner class LogInAfterReset {

        @ParameterizedTest
        @CsvSource("ADMIN_USER, ADMIN", "ADMIN_DEVELOPER, ADMIN", "ADMIN_MASTER, ADMIN", "MEMBER, USER")
        fun `옛 비밀번호로는 로그인되지 않고 임시 비밀번호로 로그인된다`(type: MemberType, site: LoginSite) {
            val target = api.saveMember(type)

            assertReset(reset(target.id))

            api.assertRejected(api.requestLogIn(target.loginId, target.password, site), 401, "00221")
            api.assertSuccess(api.requestLogIn(target.loginId, TEMPORARY_PASSWORD, site))
        }

        @ParameterizedTest
        @CsvSource("ADMIN_USER, ADMIN, /admin/users/search", "MEMBER, USER, /reservation/me")
        fun `임시 비밀번호로 로그인하면 내 정보 말고 다른 API는 A0034다`(
            type: MemberType,
            site: LoginSite,
            path: String,
        ) {
            val session = logInAfterReset(api.saveMember(type), site)

            api.assertLoggedIn(session)
            api.assertRejected(api.send("GET", path, session), 403, "A0034")
            api.assertRejected(api.send("GET", "/auth/sessions", session), 403, "A0034")
            api.assertRejected(api.send("POST", "/auth/verify", session, """{"password":"$TEMPORARY_PASSWORD"}"""), 403, "A0034")
        }

        @ParameterizedTest
        @CsvSource("ADMIN_USER, ADMIN, /auth/admin/logout", "MEMBER, USER, /auth/logout")
        fun `비밀번호를 바꾸기 전에도 로그아웃할 수 있다`(
            type: MemberType,
            site: LoginSite,
            path: String,
        ) {
            val session = logInAfterReset(api.saveMember(type), site)

            api.assertSuccess(api.send("POST", path, session))

            api.assertLoggedOut(session)
        }

        @ParameterizedTest
        @CsvSource("ADMIN_USER, ADMIN", "MEMBER, USER")
        fun `비밀번호를 바꾸고 다시 로그인하면 정상으로 쓸 수 있다`(type: MemberType, site: LoginSite) {
            val target = api.saveMember(type)
            val temporary = logInAfterReset(target, site)

            api.assertSuccess(api.changePassword(temporary, TEMPORARY_PASSWORD, CHANGED_PASSWORD))

            val changed = logIn(target.copy(password = CHANGED_PASSWORD), site)
            api.assertLoggedIn(changed)
            api.assertSuccess(api.send("GET", "/auth/sessions", changed))
        }

        private fun logInAfterReset(target: SavedMember, site: LoginSite): Map<String, String> {
            assertReset(reset(target.id))

            return logIn(target.copy(password = TEMPORARY_PASSWORD), site)
        }
    }

    @Nested
    @DisplayName("세션")
    inner class Sessions {

        @ParameterizedTest
        @CsvSource("ADMIN_USER, ADMIN", "MEMBER, USER")
        fun `대상 회원의 모든 세션이 끝나고 요청한 관리자의 세션은 살아 있다`(type: MemberType, site: LoginSite) {
            val admin = api.admin()
            val target = api.saveMember(type)
            val sessions = List(3) { logIn(target, site) }
            sessions.forEach(api::assertLoggedIn)

            assertReset(reset(target.id, admin))

            sessions.forEach(api::assertLoggedOut)
            api.assertLoggedIn(admin.headers)
        }
    }

    @Nested
    @DisplayName("비밀번호 형식")
    inner class PasswordFormat {

        @Test
        fun `형식이 틀리면 400이고 비밀번호와 세션이 그대로다`() {
            val admin = api.admin()
            val target = api.saveMember(MemberType.MEMBER)
            val session = logIn(target, LoginSite.USER)
            val invalid = listOf(
                "",
                " ".repeat(8),
                "Short1!",
                "Aa1!".padEnd(73, 'a'),
                "NoSpecial123",
                "NoDigits!!",
                "12345678!",
                "Hyphen-123!",
                "Space 123!",
                "한글Valid123!",
            )

            assertUnchangedBy(target) { invalid.forEach { api.assertRejected(reset(target.id, admin, it), 400, "00260") } }

            api.assertLoggedIn(session)
            api.assertSuccess(api.requestLogIn(target.loginId, target.password, LoginSite.USER))
        }

        @Test
        fun `8자와 72자와 허용한 특수문자를 모두 쓴 비밀번호로 초기화된다`() {
            val admin = api.admin()
            val target = api.saveMember(MemberType.MEMBER)

            listOf("Abcde12!", "Aa1!".padEnd(72, 'a'), "Valid123@$!%*#?&").forEach {
                assertReset(reset(target.id, admin, it))
                api.assertSuccess(api.requestLogIn(target.loginId, it, LoginSite.USER))
            }
        }
    }

    @Nested
    @DisplayName("초기화할 수 있는 회원")
    inner class Target {

        @Test
        fun `자기 자신은 A0064이고 비밀번호와 세션이 그대로다`() {
            val admin = api.admin()

            assertUnchangedBy(admin.member) { api.assertRejected(reset(admin.member.id, admin), 400, "A0064") }

            api.assertLoggedIn(admin.headers)
            api.assertSuccess(api.requestLogIn(admin.member.loginId, admin.member.password))
        }

        @Test
        fun `없는 회원은 A0010이다`() = api.assertRejected(reset(UUID.randomUUID()), 404, "A0010")

        @Test
        fun `탈퇴한 회원은 A0013이고 비밀번호와 상태가 그대로다`() {
            val target = saveWithdrawn()

            assertUnchangedBy(target) { api.assertRejected(reset(target.id), 400, "A0013") }
        }

        @Test
        fun `정지된 회원은 초기화되지만 정지는 풀리지 않는다`() {
            val target = api.saveMember(MemberType.MEMBER)
            api.inTransaction { MemberEntity[target.id].status = MemberStatus.SUSPENDED }

            assertReset(reset(target.id))

            assertThat(api.statusOf(target.id)).isEqualTo(MemberStatus.SUSPENDED)
            api.assertRejected(api.requestLogIn(target.loginId, TEMPORARY_PASSWORD, LoginSite.USER), 401, "00253")
            api.assertRejected(api.requestLogIn(target.loginId, target.password, LoginSite.USER), 401, "00221")
        }
    }

    @Nested
    @DisplayName("감사 로그와 비밀번호 노출")
    inner class AuditAndPrivacy {

        @Test
        fun `성공하면 요청한 관리자와 대상 회원이 한 줄 남는다`() {
            val admin = api.admin()
            val target = api.saveMember(MemberType.MEMBER)

            assertReset(reset(target.id, admin))

            val row = resetRowsBy(admin).single()
            assertThat(row.actorType).isEqualTo(AuditActorType.ADMIN)
            assertThat(row.targetId).isEqualTo(target.id.toString())
            assertThat(row.result).isEqualTo(AuditResult.SUCCESS)
        }

        @Test
        fun `거절된 요청은 성공 기록을 남기지 않는다`() {
            val admin = api.admin()
            val developer = api.admin(MemberType.ADMIN_DEVELOPER)
            val target = api.saveMember(MemberType.MEMBER)

            api.assertRejected(reset(target.id, developer), 403, "00230")
            api.assertRejected(reset(target.id, admin, "Short1!"), 400, "00260")
            api.assertRejected(reset(admin.member.id, admin), 400, "A0064")
            api.assertRejected(reset(UUID.randomUUID(), admin), 404, "A0010")
            api.assertRejected(reset(saveWithdrawn().id, admin), 400, "A0013")

            assertThat(resetRowsBy(admin) + resetRowsBy(developer)).noneMatch { it.result == AuditResult.SUCCESS }
        }

        @Test
        fun `성공해도 거절돼도 응답과 감사 로그와 앱 로그에 비밀번호와 해시가 없다`() {
            val admin = api.admin()
            val target = api.saveMember(MemberType.MEMBER)
            val oldHash = stateOf(target.id).password
            val valid = "Valid1!${randomText()}"
            val withoutSpecial = "NoSpecial1${randomText()}"
            val tooLong = "TooLong1!${randomText()}".padEnd(73, 'a')
            val forbiddenCharacter = "Forbidden1!-${randomText()}"
            val toSelf = "Self1!${randomText()}"
            val invalid = listOf(withoutSpecial, tooLong, forbiddenCharacter)
            val responses = mutableListOf<HttpResponse<String>>()

            val logs = logsOf {
                invalid.forEach { responses += reset(target.id, admin, it) }
                responses += reset(admin.member.id, admin, toSelf)
                responses += reset(target.id, admin, valid)
            }

            responses.take(invalid.size).forEach { api.assertRejected(it, 400, "00260") }
            api.assertRejected(responses[invalid.size], 400, "A0064")
            assertReset(responses.last())
            val secrets = invalid + toSelf + valid + PASSWORD + oldHash + stateOf(target.id).password
            val auditTexts = api.auditRows { Op.TRUE }.map { listOfNotNull(it.actorId, it.targetId, it.detail).joinToString() }
            assertThat(responses.map { it.body() }).allSatisfy { assertThat(it).doesNotContain(secrets) }
            assertThat(auditTexts).isNotEmpty().allSatisfy { assertThat(it).doesNotContain(secrets) }
            assertThat(logs).contains("/temporary-password").doesNotContain(secrets)
        }

        private fun resetRowsBy(admin: LoggedIn): List<AuditRow> =
            api.auditRows { AuditLogTable.actorId eq admin.member.id.toString() }.filter { it.action == "MEMBER_PASSWORD_RESET" }

        private fun randomText(): String = UUID.randomUUID().toString().replace("-", "")
    }

    private fun reset(
        memberId: UUID,
        requester: LoggedIn = api.admin(),
        password: String = TEMPORARY_PASSWORD,
    ): HttpResponse<String> =
        api.send("POST", "/admin/members/$memberId/temporary-password", requester.headers, """{"password":"$password"}""")

    private fun assertReset(response: HttpResponse<String>) {
        api.assertSuccess(response)
        assertThat(response.statusCode()).isEqualTo(200)
    }

    /** 로그인 API로 사이트에 로그인하고 다음 요청에 붙일 헤더를 돌려준다 */
    private fun logIn(member: SavedMember, site: LoginSite): Map<String, String> {
        val response = api.requestLogIn(member.loginId, member.password, site)
        api.assertSuccess(response)

        return siteHeader(site) + ("Cookie" to response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';'))
    }

    private fun saveWithdrawn(): SavedMember {
        val member = api.saveMember(MemberType.MEMBER)
        api.inTransaction { MemberEntity[member.id].status = MemberStatus.WITHDRAWN }

        return member
    }

    private fun assertUnchangedBy(member: SavedMember, request: () -> Unit) {
        val before = stateOf(member.id)

        request()

        assertThat(stateOf(member.id)).isEqualTo(before)
    }

    private fun stateOf(memberId: UUID): AccountState = api.inTransaction {
        MemberEntity[memberId].let { AccountState(it.password, it.passwordRevision, it.passwordChangeRequired, it.status) }
    }

    /** 블록을 실행하는 동안 앱이 남긴 모든 로그를 예외 스택트레이스까지 한 문자열로 모은다 */
    private fun logsOf(block: () -> Unit): String {
        val lines = ConcurrentLinkedQueue<String>()
        val drained = CountDownLatch(1)
        val layout = PatternLayout.newBuilder().withPattern("%-5level %logger - %msg%n%throwable").build()
        val appender = object : AbstractAppender("비밀번호초기화로그검증", null, layout, false, emptyArray()) {
            override fun append(event: LogEvent) {
                if (event.message.formattedMessage == DRAIN_MARKER) drained.countDown()
                else lines += layout.toSerializable(event)
            }
        }
        val context = LogManager.getContext(false) as LoggerContext
        appender.start()
        context.configuration.rootLogger.addAppender(appender, null, null)
        Configurator.setLevel(APP_LOGGER, Level.DEBUG)

        try {
            block()
            LogManager.getLogger(APP_LOGGER).info(DRAIN_MARKER)
            assertThat(drained.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            context.configuration.removeLogger(APP_LOGGER)
            context.configuration.rootLogger.removeAppender(appender.name)
            context.updateLoggers()
            appender.stop()
        }

        return lines.joinToString("")
    }

    /** 초기화가 바꿀 수 있는 계정 상태 */
    private data class AccountState(
        val password: String,
        val passwordRevision: UUID?,
        val passwordChangeRequired: Boolean,
        val status: MemberStatus,
    )

    private companion object {

        const val APP_LOGGER = "com.media.bus"
        const val DRAIN_MARKER = "비밀번호 초기화 로그 수집 끝"
    }
}
